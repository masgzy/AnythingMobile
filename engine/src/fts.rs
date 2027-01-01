//! 全文内容库 —— 移植 Go `core/fts.go` + `ftsquery.go`（bleve scorch → tantivy）。
//!
//! 与 Go 版的对应关系：
//! - bleve scorch → tantivy（持久化倒排 + 文档存储 + mmap）；
//! - gse 分词 → jieba（[`crate::segment`]，词典同源）；
//! - 三字段设计逐字保留：
//!   * `path`  —— 文档 ID（唯一键，删除依据；raw 索引 + 存储）；
//!   * `big`   —— unigram+bigram 索引：候选集收敛（倒排求交），
//!     邻接校验走"存储文本子串验证"而非位置向量（Go 同款，省位置数组）；
//!   * `words` —— jieba 分词索引：词边界相关性加权（排序质量）；
//!   * `text`  —— 仅存储：精确校验与命中摘要的文本来源。
//! - `id_set` 维护路径集合缓存，支撑 Has/RemoveExcept 的 O(1) 判定，
//!   打开时从索引词枚举真实重建（单一事实源是索引本身，Go 同款）。
//!
//! 降级语义（Go `broken` 同款）：底层索引打开/创建失败时所有读写降级为
//! 无害空操作，搜索返回空、Add 报错，绝不 panic。
//!
//! 查询层三阶段（Go `ftsquery.go` 精确移植）：
//! 1. bigram/unigram 倒排收敛候选集（AND 语义：任一词无候选即整体空）；
//! 2. jieba 整词命中频次（词边界加权，score = bigram 频次 + 4×整词频次）；
//! 3. 先按路径过滤、全局排序，再依次校验正文；仅为当前页生成摘要。

use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, RwLock, Weak};

use tantivy::postings::Postings;
use tantivy::schema::{IndexRecordOption, Schema, TextFieldIndexing, TextOptions, Value};
use tantivy::tokenizer::RawTokenizer;
use tantivy::{DocAddress, DocSet, Index, IndexReader, IndexWriter, TantivyDocument, Term};

use crate::error::{EngineError, EngineResult};
use crate::nameindex::NameIndex;
use crate::query::HitFilter;
use crate::search_page::{CancelProbe, PageRequest, PageResult, SortItem, SortKey, checkpoint};
use crate::segment::{CjkBigramTokenizer, JiebaTokenizer};
use crate::textutil::base_name;
use crate::types::FileHit;

mod saf;

/// 单文档入库文本上限（1MB，超出按 rune 截断；Go `maxFTSText` 同款）。
pub(crate) const MAX_FTS_TEXT: usize = 1 << 20;
/// 词边界命中相对 bigram 命中的权重（Go `wordBonusScore` 同款）。
const WORD_BONUS_SCORE: i64 = 4;
/// 全文索引子目录名（Go `ftsDirName` 同款；旧 Go 版目录损坏时走重建路径）。
const FTS_DIR_NAME: &str = "fts";
/// 写线程与内存预算（移动端取向：小堆、少线程）。
const WRITER_THREADS: usize = 1;
const WRITER_HEAP_BYTES: usize = 24 << 20;
/// 只保留一个长词分页会话，超过此预算的检索仍可正常翻页（不保留会话）。
const PAGE_CACHE_BYTES: usize = 8 << 20;

/// 存储文本命中的候选（排序 + 验证条目）。
struct OrderItem {
    addr: DocAddress,
    score: i64,
    path: String,
    display: Option<Box<str>>,
    size: i64,
    mtime: i64,
}

impl OrderItem {
    fn name(&self) -> &str {
        self.display
            .as_deref()
            .unwrap_or_else(|| base_name(&self.path))
    }

    fn sort_item(&self) -> SortItem<'_> {
        SortItem {
            name: self.name(),
            path: &self.path,
            size: self.size,
            mtime: self.mtime,
            folder: false,
        }
    }

    fn hit(&self, snippet: String) -> FileHit {
        FileHit {
            name: self.name().to_string(),
            path: self.path.clone(),
            size: self.size,
            mtime: self.mtime,
            matched: "content".to_string(),
            kind: "file".to_string(),
            snippet,
        }
    }
}

struct VerifiedHit {
    candidate: usize,
    snippet: Box<str>,
}

/// 先入库一次候选全序；cursor 之前的假阳性已跳过，verified 单调保存真实命中。
#[derive(Default)]
struct PageProgress {
    order: Vec<OrderItem>,
    cursor: usize,
    verified: Vec<VerifiedHit>,
}

struct PageCacheEntry {
    core: Weak<StoreCore>,
    generation: u64,
    query: String,
    filter: HitFilter,
    sort: SortKey,
    descending: bool,
    progress: PageProgress,
}

#[derive(Default)]
struct PageCache {
    serial: u64,
    entry: Option<PageCacheEntry>,
}

impl PageProgress {
    /// 包含空闲容量及每条命中可能生成的最大摘要，不按平均路径长度猜测预算。
    fn fits_budget(&self, query: &str, filter: &HitFilter, term_bytes: usize) -> bool {
        let fixed = size_of::<PageCacheEntry>() + query.len() + filter.heap_bytes();
        let order = self.order.capacity() * size_of::<OrderItem>();
        // Vec 扩容至多保留约两倍槽位；每条摘要不超过词长 + 80B 上下文、UTF-8 对齐和省略号。
        let verified = self
            .order
            .len()
            .max(4)
            .saturating_mul(size_of::<VerifiedHit>() * 2 + term_bytes.saturating_add(96));
        let mut bytes = fixed.saturating_add(order).saturating_add(verified);
        for it in &self.order {
            if bytes > PAGE_CACHE_BYTES {
                return false;
            }
            bytes = bytes
                .saturating_add(it.path.capacity() + it.display.as_deref().map_or(0, str::len));
        }
        bytes <= PAGE_CACHE_BYTES
    }

    fn advance(
        &mut self,
        request: &PageRequest,
        cancel: &mut CancelProbe<'_>,
        mut verify: impl FnMut(DocAddress) -> Option<String>,
    ) -> Option<PageResult> {
        let end = request.offset.saturating_add(request.limit);
        // 向前多核验一个真实命中，分清「有下一页」和「尾部全是假阳性」。
        while self.verified.len() < end.saturating_add(1) && self.cursor < self.order.len() {
            checkpoint(cancel)?;
            if let Some(snippet) = verify(self.order[self.cursor].addr) {
                self.verified.push(VerifiedHit {
                    candidate: self.cursor,
                    snippet: snippet.into_boxed_str(),
                });
            }
            self.cursor += 1;
        }
        checkpoint(cancel)?;
        let total = self.verified.len();
        let hits = self.verified[request.offset.min(total)..end.min(total)]
            .iter()
            .map(|it| self.order[it.candidate].hit(it.snippet.to_string()))
            .collect();
        Some(PageResult {
            hits,
            total,
            total_exact: self.cursor == self.order.len(),
            has_more: total > end,
        })
    }
}

/// 可替换的索引核心（Reset 整体重建时被换出；Arc 保活读端安全过渡）。
struct StoreCore {
    index: Index,
    writer: Mutex<Option<IndexWriter>>,
    reader: IndexReader,
    f_path: tantivy::schema::Field,
    f_big: tantivy::schema::Field,
    f_words: tantivy::schema::Field,
    f_text: tantivy::schema::Field,
    id_set: RwLock<HashSet<String>>,
}

pub struct ContentStore {
    core: RwLock<Option<Arc<StoreCore>>>,
    idx_dir: PathBuf,
    page_cache: Mutex<PageCache>,
    #[cfg(test)]
    verified_docs: std::sync::atomic::AtomicUsize,
}

impl ContentStore {
    /// 打开（或创建）持久化全文索引。
    /// `data_dir` 为空时使用临时目录（无持久化语义，供测试与降级场景）。
    pub fn new(data_dir: &str) -> Self {
        // 预热分词词典（约 150ms，一次性；Go 同款时机）
        let _ = crate::segment::shared_jieba();

        let dir = if data_dir.is_empty() {
            match tempfile_dir() {
                Some(d) => d,
                None => return Self::broken(PathBuf::from("")),
            }
        } else {
            PathBuf::from(data_dir)
        };
        let idx_dir = dir.join(FTS_DIR_NAME);

        match Self::open_or_create(&idx_dir) {
            Ok(core) => ContentStore {
                core: RwLock::new(Some(Arc::new(core))),
                idx_dir,
                page_cache: Mutex::default(),
                #[cfg(test)]
                verified_docs: std::sync::atomic::AtomicUsize::new(0),
            },
            Err(_) => Self::broken(idx_dir),
        }
    }

    pub(crate) fn broken(idx_dir: PathBuf) -> Self {
        ContentStore {
            core: RwLock::new(None),
            idx_dir,
            page_cache: Mutex::default(),
            #[cfg(test)]
            verified_docs: std::sync::atomic::AtomicUsize::new(0),
        }
    }

    /// 当前核心快照；broken 返回 None（Go `broken.Load()` 同判）。
    fn core(&self) -> Option<Arc<StoreCore>> {
        self.core.read().ok()?.clone()
    }

    pub fn is_broken(&self) -> bool {
        self.core().is_none()
    }

    /// 打开已有索引；不存在则按 schema 创建；创建失败清理目录后重试一次。
    /// 与 Go `openOrCreateFTS` 同构（tantivy 的独占锁由 writer 创建阶段获取，
    /// 被其他实例占用时报错 → 上层降级，绝不挂死）。
    fn open_or_create(idx_dir: &Path) -> EngineResult<StoreCore> {
        let (schema, f_path, f_big, f_words, f_text) = build_schema();
        let open = || -> EngineResult<Index> {
            if let Ok(idx) = Index::open_in_dir(idx_dir) {
                return Ok(idx);
            }
            // tantivy create_in_dir 要求目录已存在（bleve 自动创建，Go 同款行为）
            if std::fs::create_dir_all(idx_dir).is_err() {
                return Err(EngineError::new("core: 全文索引目录创建失败"));
            }
            match Index::create_in_dir(idx_dir, schema.clone()) {
                Ok(idx) => Ok(idx),
                Err(first_err) => {
                    // 目录损坏（半写状态等）：删除重建一次，仍失败则降级
                    let _ = std::fs::remove_dir_all(idx_dir);
                    let _ = std::fs::create_dir_all(idx_dir);
                    Index::create_in_dir(idx_dir, schema.clone()).map_err(|e| {
                        EngineError::new(format!("core: 全文索引创建失败: {first_err}/{e}"))
                    })
                }
            }
        };
        let index = open()?;
        // 自定义分词器注册（打开/创建后、任何读写前）
        index
            .tokenizers()
            .register("cjk_bigram", CjkBigramTokenizer);
        index.tokenizers().register("cjk_gse", JiebaTokenizer);
        index
            .tokenizers()
            .register("raw_path", RawTokenizer::default());

        let writer = index
            .writer_with_num_threads::<TantivyDocument>(WRITER_THREADS, WRITER_HEAP_BYTES)
            .map_err(|e| EngineError::new(format!("core: 全文索引不可用: {e}")))?;
        let reader = index
            .reader_builder()
            .reload_policy(tantivy::ReloadPolicy::Manual)
            .try_into()
            .map_err(|e| EngineError::new(format!("core: 全文索引 reader 失败: {e}")))?;

        let core = StoreCore {
            index,
            writer: Mutex::new(Some(writer)),
            reader,
            f_path,
            f_big,
            f_words,
            f_text,
            id_set: RwLock::new(HashSet::new()),
        };
        Self::reload_id_set_impl(&core);
        Ok(core)
    }

    // ------------------------------------------------------------ 写通道

    /// 写入/更新一个文档的全文。空正文返回错误（与 Go 语义一致）。
    pub fn add(&self, path: &str, text: &str) -> EngineResult<()> {
        if path.is_empty() {
            return Err(EngineError::new("core: path 为空"));
        }
        if self.is_broken() {
            return Err(EngineError::new("core: 全文索引不可用"));
        }
        let normalized = crate::textutil::normalize_for_store(text);
        if normalized.trim().is_empty() {
            return Err(EngineError::new("core: 文档正文为空"));
        }
        let t = crate::textutil::truncate_runes(&normalized, MAX_FTS_TEXT);
        if t.is_empty() {
            return Err(EngineError::new("core: 文档正文为空"));
        }
        let n = self.add_batch(&[(path.to_string(), t.to_string())]);
        if n == 0 {
            return Err(EngineError::new("core: 全文索引不可用"));
        }
        Ok(())
    }

    /// 批量写入：单次 commit 提交。全量建索引时数千文档逐条提交会把
    /// 段生成/合并开销放大数十倍（Go alpha16 攒批优化同款）。任意环节
    /// 整体失败时回退逐条 Add，隔离坏文档；返回成功数。
    /// 同路径重复时后者覆盖前者（Go/bleve 语义一致）。
    pub fn add_batch(&self, docs: &[(String, String)]) -> usize {
        if self.is_broken() || docs.is_empty() {
            return 0;
        }
        // 预处理与 add 逐条一致：归一化 → 空判断 → 截断；同路径去重保尾
        let mut prepared: Vec<(String, String)> = Vec::with_capacity(docs.len());
        let mut seen: HashMap<&str, usize> = HashMap::with_capacity(docs.len());
        for (path, text) in docs {
            let t = crate::textutil::normalize_for_store(text);
            if t.trim().is_empty() {
                continue;
            }
            let t = crate::textutil::truncate_runes(&t, MAX_FTS_TEXT).to_string();
            if t.is_empty() {
                continue;
            }
            if let Some(i) = seen.get(path.as_str()) {
                prepared[*i].1 = t;
                continue;
            }
            seen.insert(path, prepared.len());
            prepared.push((path.clone(), t));
        }
        if prepared.is_empty() {
            return 0;
        }

        let core = match self.core() {
            Some(c) => c,
            None => return 0,
        };
        if self.commit_batch(&core, &prepared) {
            let mut ids = core.id_set.write().unwrap();
            for (p, _) in &prepared {
                ids.insert(p.clone());
            }
            return prepared.len();
        }
        // 整批失败：回退逐条隔离坏文档（Go addOneByOne 同款）
        let mut ok = 0;
        for (p, t) in &prepared {
            if self.commit_batch(&core, &[(p.clone(), t.clone())]) {
                core.id_set.write().unwrap().insert(p.clone());
                ok += 1;
            }
        }
        ok
    }

    /// 单次 commit 提交一批 upsert（delete+add）。
    fn commit_batch(&self, core: &StoreCore, batch: &[(String, String)]) -> bool {
        let mut guard = match core.writer.lock() {
            Ok(g) => g,
            Err(_) => return false,
        };
        let Some(writer) = guard.as_mut() else {
            return false; // 已关闭/重置中
        };
        let mut ok = true;
        for (path, text) in batch {
            writer.delete_term(Term::from_field_text(core.f_path, path));
            let mut doc = TantivyDocument::new();
            doc.add_text(core.f_path, path.as_str());
            doc.add_text(core.f_big, text.as_str());
            doc.add_text(core.f_words, text.as_str());
            doc.add_text(core.f_text, text.as_str());
            if writer.add_document(doc).is_err() {
                ok = false;
            }
        }
        if ok && writer.commit().is_err() {
            ok = false;
        }
        if ok {
            let _ = core.reader.reload();
        }
        ok
    }

    /// 移除一个文档；返回是否存在。
    pub fn remove(&self, path: &str) -> bool {
        self.remove_batch(std::slice::from_ref(&path.to_string())) > 0
    }

    /// 批量移除多个文档：单次 commit 提交（alpha26 增量优化 —— 变更文档
    /// 在旧实现里逐条 remove，每个文档都触发一次 tantivy commit +
    /// reader.reload，多文档变更时提交次数线性放大，Android flash 上
    /// 单次 commit 可达百毫秒级）。返回实际移除的路径数；commit 失败
    /// 仍按移除计数返回（与 remove/remove_except 语义一致）。
    pub fn remove_batch(&self, paths: &[String]) -> usize {
        if paths.is_empty() {
            return 0;
        }
        let core = match self.core() {
            Some(c) => c,
            None => return 0,
        };
        let victims: Vec<String> = {
            let mut ids = match core.id_set.write() {
                Ok(g) => g,
                Err(_) => return 0,
            };
            paths.iter().filter(|p| ids.remove(*p)).cloned().collect()
        };
        if victims.is_empty() {
            return 0;
        }
        if !self.commit_deletes(&core, victims.iter().cloned()) {
            return victims.len();
        }
        victims.len()
    }

    /// 文件清理后直接与名称索引对照，不再为全部文件另存一份路径集合。
    pub(crate) fn remove_missing(&self, names: &NameIndex) {
        let Some(core) = self.core() else {
            return;
        };
        let missing = names.missing_paths(&core.id_set.read().unwrap());
        self.remove_batch(&missing);
    }

    /// 仅保留 seen 中的文档，其余移除；返回被移除的路径数。
    pub fn remove_except(&self, seen: &HashSet<String>) -> usize {
        self.remove_where(|path| !seen.contains(path))
    }

    pub(crate) fn remove_where(&self, matches: impl Fn(&str) -> bool) -> usize {
        let core = match self.core() {
            Some(c) => c,
            None => return 0,
        };
        let victims: Vec<String> = {
            let ids = core.id_set.read().unwrap();
            ids.iter().filter(|p| matches(p)).cloned().collect()
        };
        if victims.is_empty() {
            return 0;
        }
        {
            let mut ids = core.id_set.write().unwrap();
            for p in &victims {
                ids.remove(p);
            }
        }
        if !self.commit_deletes(&core, victims.iter().cloned()) {
            return victims.len(); // 与 Go 一致：删除批次失败仍按移除计数返回
        }
        victims.len()
    }

    fn commit_deletes(&self, core: &StoreCore, paths: impl Iterator<Item = String>) -> bool {
        let mut guard = match core.writer.lock() {
            Ok(g) => g,
            Err(_) => return false,
        };
        let Some(writer) = guard.as_mut() else {
            return false;
        };
        for p in paths {
            writer.delete_term(Term::from_field_text(core.f_path, &p));
        }
        let ok = writer.commit().is_ok();
        if ok {
            let _ = core.reader.reload();
        }
        ok
    }

    /// 全文库中是否已存在该路径的正文（增量扫描补解析判据）。
    pub fn has(&self, path: &str) -> bool {
        self.core()
            .map(|c| c.id_set.read().map(|s| s.contains(path)).unwrap_or(false))
            .unwrap_or(false)
    }

    /// 已收录文档数。
    pub fn count(&self) -> i64 {
        self.core()
            .map(|c| c.id_set.read().map(|s| s.len() as i64).unwrap_or(0))
            .unwrap_or(0)
    }

    /// 清空并重建索引（"重建索引"入口）。
    pub fn reset(&self) {
        if self.is_broken() {
            return;
        }
        // 独占锁：换出旧核心（持有旧 Arc 的读端安全过渡，段文件延迟释放）
        let mut guard = match self.core.write() {
            Ok(g) => g,
            Err(_) => return,
        };
        if let Some(old) = guard.take() {
            // 等待后台合并线程退出后再删目录，避免 Windows/Android 文件占用
            if let Ok(mut w) = old.writer.lock()
                && let Some(writer) = w.take()
            {
                let _ = writer.wait_merging_threads();
            }
        }
        let _ = std::fs::remove_dir_all(&self.idx_dir);
        *guard = match Self::open_or_create(&self.idx_dir) {
            Ok(core) => Some(Arc::new(core)),
            Err(_) => None,
        };
    }

    /// 关闭底层索引（进程退出前或测试收尾调用；此后对象不可再用）。
    pub fn close(&self) {
        if let Ok(mut guard) = self.core.write()
            && let Some(old) = guard.take()
            && let Ok(mut w) = old.writer.lock()
            && let Some(writer) = w.take()
        {
            let _ = writer.wait_merging_threads();
        }
    }

    /// 从索引词枚举全部文档 ID（启动时的单一事实源校准，Go `reloadIDSet`
    /// 同语义：path 字段每个词条即一个文档路径）。
    fn reload_id_set_impl(core: &StoreCore) {
        let searcher = core.reader.searcher();
        let mut set: HashSet<String> = HashSet::with_capacity(1024);
        for seg in searcher.segment_readers() {
            let Ok(inv) = seg.inverted_index(core.f_path) else {
                continue;
            };
            let Ok(mut stream) = inv.terms().stream() else {
                continue;
            };
            while let Some((key, info)) = stream.next() {
                // 未合并段的词典仍含已删除的路径。不能误判为已有正文而跳过补解析。
                if seg.num_deleted_docs() != 0 {
                    let Ok(mut postings) =
                        inv.read_postings_from_terminfo(info, IndexRecordOption::Basic)
                    else {
                        continue;
                    };
                    while postings.doc() != tantivy::TERMINATED && seg.is_deleted(postings.doc()) {
                        postings.advance();
                    }
                    if postings.doc() == tantivy::TERMINATED {
                        continue;
                    }
                }
                if let Ok(s) = std::str::from_utf8(key) {
                    set.insert(s.to_string());
                }
            }
        }
        *core.id_set.write().unwrap() = set;
    }

    // ------------------------------------------------------------ 查询通道

    /// 返回命中（按相关性降序，截断到 verify_cap）与命中总数。
    /// verify_cap <= 0 表示不设上限（全量验证；兼容旧调用方与测试）。
    ///
    /// 性能模型（Go alpha16 同款）：
    /// - ≤2 rune 词的候选集即精确命中：unigram/bigram 倒排命中 ⟺ 该词是
    ///   归一化文本的精确子串，total 恒精确；验证阶段只为取摘要，
    ///   只对前 verify_cap 个候选读取存储正文；
    /// - ≥3 rune 词存在跨 bigram 假阳性，需逐文档读正文校验：候选数
    ///   超预算时按预评分降序验证、凑满即停，total 为已验证数（下界）。
    pub fn search_all(&self, q: &str, verify_cap: usize) -> (Vec<FileHit>, usize) {
        self.search_filtered(q, verify_cap, &HitFilter::default(), None)
    }

    /// 旧接口的验证预算只计算过滤后的真实命中，不预读下一条。
    pub fn search_filtered(
        &self,
        q: &str,
        verify_cap: usize,
        filter: &HitFilter,
        names: Option<&NameIndex>,
    ) -> (Vec<FileHit>, usize) {
        let limit = if verify_cap == 0 {
            usize::MAX
        } else {
            verify_cap
        };
        let result = self
            .search_impl(q, filter, limit, None, names, &mut || false)
            .expect("legacy search never cancels");
        (result.hits, result.total)
    }

    /// 过滤和排序均作用于全体候选，offset 只跳过已经确认的命中。
    pub fn search_page(
        &self,
        q: &str,
        request: &PageRequest,
        filter: &HitFilter,
        names: &NameIndex,
    ) -> PageResult {
        // 通用入口接收任意 NameIndex；只有引擎负责在名称元数据变化时清缓存。
        self.search_page_cancellable(q, request, filter, (names, false), &mut || false)
            .expect("uncancellable page")
    }

    /// 可中断的正文分页；取消返回 None，调用方不得把它解释为空页。
    pub(crate) fn search_page_cancellable(
        &self,
        q: &str,
        request: &PageRequest,
        filter: &HitFilter,
        (names, cache_allowed): (&NameIndex, bool),
        mut cancel: CancelProbe<'_>,
    ) -> Option<PageResult> {
        checkpoint(&mut cancel)?;
        let Some(core) = self.core() else {
            return Some(PageResult::default());
        };
        let query = crate::textutil::lower_simple(&crate::textutil::normalize_for_store(q.trim()));
        let terms: Vec<&str> = query.split_whitespace().collect();
        let exact = terms.iter().all(|t| t.chars().count() <= 2);
        if !cache_allowed || exact {
            return self.search_impl(q, filter, request.limit, Some(request), Some(names), cancel);
        }

        let searcher = core.reader.searcher();
        let generation = searcher.generation().generation_id();
        // 取走缓存后不持锁做 I/O。serial 阻止正在核验的旧请求回填已失效/替换的会话。
        let (serial, mut entry) = {
            let Ok(mut cache) = self.page_cache.lock() else {
                return self.search_impl(
                    q,
                    filter,
                    request.limit,
                    Some(request),
                    Some(names),
                    cancel,
                );
            };
            cache.serial = cache.serial.wrapping_add(1);
            let hit = cache.entry.take().filter(|last| {
                last.core.as_ptr() == Arc::as_ptr(&core)
                    && last.generation == generation
                    && last.query == query
                    && last.filter == *filter
                    && last.sort == request.sort
                    && last.descending == request.descending
            });
            (cache.serial, hit)
        };
        if entry.is_none() {
            let mut order = self.build_order(
                &searcher,
                &core,
                &query,
                &terms,
                filter,
                Some(request),
                Some(names),
                &mut cancel,
            )?;
            self.sort_order(&mut order, Some(request), None);
            checkpoint(&mut cancel)?;
            let progress = PageProgress {
                order,
                ..PageProgress::default()
            };
            if !progress.fits_budget(&query, filter, terms[0].len()) {
                return self.uncached_page(
                    progress.order,
                    &searcher,
                    &core,
                    &terms,
                    false,
                    request.offset,
                    request.limit,
                    true,
                    &mut cancel,
                );
            }
            entry = Some(PageCacheEntry {
                core: Arc::downgrade(&core),
                generation,
                query: query.clone(),
                filter: filter.clone(),
                sort: request.sort,
                descending: request.descending,
                progress,
            });
        }
        let mut entry = entry.expect("complete cache key");
        let result = entry.progress.advance(request, &mut cancel, |addr| {
            let (doc, tl, first_off) = self.verify_doc(&searcher, &core, addr, &terms, false)?;
            document_snippet(&doc, core.f_text, &tl, first_off, terms[0].len())
        });
        if let Ok(mut cache) = self.page_cache.lock()
            && cache.serial == serial
        {
            cache.entry = Some(entry);
        }
        result
    }

    pub(crate) fn invalidate_page_cache(&self) {
        if let Ok(mut cache) = self.page_cache.lock() {
            cache.serial = cache.serial.wrapping_add(1);
            cache.entry = None;
        }
    }

    fn search_impl(
        &self,
        q: &str,
        filter: &HitFilter,
        limit: usize,
        page: Option<&PageRequest>,
        names: Option<&NameIndex>,
        mut cancel: CancelProbe<'_>,
    ) -> Option<PageResult> {
        checkpoint(&mut cancel)?;
        let Some(core) = self.core() else {
            return Some(PageResult::default());
        };
        let ql = crate::textutil::lower_simple(&crate::textutil::normalize_for_store(q.trim()));
        let terms: Vec<&str> = ql.split_whitespace().collect();
        if terms.is_empty() {
            return Some(PageResult::default());
        }

        let searcher = core.reader.searcher();
        let exact = terms.iter().all(|t| t.chars().count() <= 2);
        let offset = page.map_or(0, |req| req.offset);
        let mut order = self.build_order(
            &searcher,
            &core,
            &ql,
            &terms,
            filter,
            page,
            names,
            &mut cancel,
        )?;
        self.sort_order(&mut order, page, exact.then_some((offset, limit)));
        self.uncached_page(
            order,
            &searcher,
            &core,
            &terms,
            exact,
            offset,
            limit,
            page.is_some(),
            &mut cancel,
        )
    }

    #[allow(clippy::too_many_arguments)]
    fn build_order(
        &self,
        searcher: &tantivy::Searcher,
        core: &StoreCore,
        ql: &str,
        terms: &[&str],
        filter: &HitFilter,
        page: Option<&PageRequest>,
        names: Option<&NameIndex>,
        cancel: &mut CancelProbe<'_>,
    ) -> Option<Vec<OrderItem>> {
        // ---- 第一阶段：bigram/unigram 倒排收敛候选集 ----
        // cand: (seg, doc) -> Σ(各词各 bigram 频次)
        let mut cand: HashMap<(u32, u32), i64> = HashMap::new();
        for term in terms {
            let next = candidates_for_term(searcher, core.f_big, term, cancel)?;
            if next.is_empty() {
                return Some(vec![]); // 任一词无候选 => AND 不可能命中
            }
            if cand.is_empty() {
                cand = next;
                continue;
            }
            cand.retain(|k, freq| {
                let Some(nf) = next.get(k) else { return false };
                *freq += nf;
                true
            });
            if cand.is_empty() {
                return Some(vec![]);
            }
        }

        // ---- 第二阶段：先按路径过滤，按最终顺序排列候选 ----
        let mut order = resolve_paths(searcher, core.f_path, cand, cancel)?;
        if let Some(names) = names {
            names.visit_metadata(
                &mut order,
                |it| &it.path,
                |it, name, size, mtime| {
                    if name != base_name(&it.path) {
                        it.display = Some(name.into());
                    }
                    it.size = size;
                    it.mtime = mtime;
                },
            );
        }
        checkpoint(cancel)?;
        order.retain(|it| filter.matches(&it.path, it.name(), false));
        if order.is_empty() {
            return Some(order);
        }
        if page.is_none_or(|req| req.sort == SortKey::Original) {
            // 原相关性：bigram 频次 + 4×jieba 整词频次，同分按路径升序。
            let word_freq = word_frequencies(searcher, core.f_words, ql, cancel)?;
            for it in &mut order {
                let key = (it.addr.segment_ord, it.addr.doc_id);
                it.score += word_freq.get(&key).copied().unwrap_or(0) * WORD_BONUS_SCORE;
            }
        }
        checkpoint(cancel)?;
        Some(order)
    }

    fn sort_order(
        &self,
        order: &mut [OrderItem],
        page: Option<&PageRequest>,
        exact_slice: Option<(usize, usize)>,
    ) {
        let custom = page.filter(|req| req.sort != SortKey::Original);
        let cmp = |a: &OrderItem, b: &OrderItem| match custom {
            Some(request) => request.compare(a.sort_item(), b.sort_item()),
            None => b.score.cmp(&a.score).then_with(|| a.path.cmp(&b.path)),
        };
        if let Some((offset, limit)) = exact_slice {
            crate::search_page::select_page(order, offset, limit, cmp);
        } else {
            // 尚有假阳性，无法按候选数切页。
            order.sort_unstable_by(cmp);
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn uncached_page(
        &self,
        order: Vec<OrderItem>,
        searcher: &tantivy::Searcher,
        core: &StoreCore,
        terms: &[&str],
        exact: bool,
        offset: usize,
        limit: usize,
        paginated: bool,
        cancel: &mut CancelProbe<'_>,
    ) -> Option<PageResult> {
        // ---- 第三阶段：短词可直接跳到当前页；长词多验证一个真实命中，
        // 以区分还有下一页和尾部仅剩跨 bigram 假阳性的情况。----
        let count = order.len();
        let end = offset.saturating_add(limit);
        let budget = if !exact && paginated {
            end.saturating_add(1)
        } else {
            end
        };
        let mut total = if exact { offset.min(count) } else { 0 };
        let mut remaining = order
            .into_iter()
            .skip(total)
            .take(if exact { limit } else { count });
        let mut hits = Vec::new();
        while total < budget
            && let Some(it) = remaining.next()
        {
            checkpoint(cancel)?;
            let Some((doc, tl, first_off)) = self.verify_doc(searcher, core, it.addr, terms, exact)
            else {
                continue;
            };
            total += 1;
            if total <= offset || total > end {
                continue;
            }
            if let Some(snippet) =
                document_snippet(&doc, core.f_text, &tl, first_off, terms[0].len())
            {
                hits.push(it.hit(snippet));
            }
        }
        if exact {
            total = count;
        }
        checkpoint(cancel)?;
        Some(PageResult {
            hits,
            total,
            total_exact: exact || remaining.len() == 0,
            has_more: total > end,
        })
    }

    fn verify_doc(
        &self,
        searcher: &tantivy::Searcher,
        core: &StoreCore,
        addr: DocAddress,
        terms: &[&str],
        exact: bool,
    ) -> Option<(TantivyDocument, String, usize)> {
        #[cfg(test)]
        self.verified_docs
            .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
        let doc = searcher.doc::<TantivyDocument>(addr).ok()?;
        let text = doc.get_first(core.f_text).and_then(|v| v.as_str())?;
        let tl = crate::textutil::lower_simple(text);
        let first_off = tl.find(terms[0])?;
        (exact || terms[1..].iter().all(|term| tl.contains(*term))).then_some((doc, tl, first_off))
    }
}

impl Drop for ContentStore {
    fn drop(&mut self) {
        // 尽力关闭；等待合并线程退出避免资源悬挂（Go Close 幂等语义）
        if let Ok(mut guard) = self.core.write()
            && let Some(core) = guard.take()
            && let Ok(mut w) = core.writer.lock()
            && let Some(writer) = w.take()
        {
            let _ = writer.wait_merging_threads();
        }
    }
}

// ---------------------------------------------------------------- 内部工具

fn tempfile_dir() -> Option<PathBuf> {
    let base = std::env::temp_dir();
    for i in 0..64 {
        let d = base.join(format!("anything-fts-{}-{}", std::process::id(), i));
        if std::fs::create_dir(&d).is_ok() {
            return Some(d);
        }
    }
    None
}

fn build_schema() -> (
    Schema,
    tantivy::schema::Field,
    tantivy::schema::Field,
    tantivy::schema::Field,
    tantivy::schema::Field,
) {
    let mut sb = Schema::builder();
    let f_path = sb.add_text_field(
        "path",
        TextOptions::default().set_stored().set_indexing_options(
            TextFieldIndexing::default()
                .set_tokenizer("raw_path")
                .set_index_option(IndexRecordOption::Basic),
        ),
    );
    // 邻接校验走"存储文本子串验证"而非位置向量：关闭位置可省去海量
    // 位置数组（长文档 OOM 风险），倒排仅存词频，候选集收敛不受影响。
    let f_big = sb.add_text_field(
        "big",
        TextOptions::default().set_indexing_options(
            TextFieldIndexing::default()
                .set_tokenizer("cjk_bigram")
                .set_index_option(IndexRecordOption::WithFreqs),
        ),
    );
    let f_words = sb.add_text_field(
        "words",
        TextOptions::default().set_indexing_options(
            TextFieldIndexing::default()
                .set_tokenizer("cjk_gse")
                .set_index_option(IndexRecordOption::WithFreqs),
        ),
    );
    let f_text = sb.add_text_field("text", TextOptions::default().set_stored());
    let schema = sb.build();
    (schema, f_path, f_big, f_words, f_text)
}

/// 宽泛查询从 raw_path 词典反查文档，避免为了取路径解压全部候选的正文。
/// 候选稀疏时不遍历整库；词典未覆盖的路径也按文档地址回退。
fn resolve_paths(
    searcher: &tantivy::Searcher,
    field: tantivy::schema::Field,
    mut cand: HashMap<(u32, u32), i64>,
    cancel: &mut CancelProbe<'_>,
) -> Option<Vec<OrderItem>> {
    let mut order = Vec::new();
    let mut accept = |addr: DocAddress, score: i64, path: &str| {
        order.push(OrderItem {
            display: None,
            addr,
            score,
            path: path.to_string(),
            size: 0,
            mtime: 0,
        });
    };
    let mut checked = 0usize;
    // 限制扫描放大率：平均每个候选至多遍历约 32 个路径词条。
    if cand.len() as u64 * 32 >= searcher.num_docs() {
        'segments: for (seg, reader) in searcher.segment_readers().iter().enumerate() {
            checkpoint(cancel)?;
            let Ok(inv) = reader.inverted_index(field) else {
                continue;
            };
            let Ok(mut stream) = inv.terms().stream() else {
                continue;
            };
            while let Some((key, info)) = stream.next() {
                checked += 1;
                if checked % 256 == 0 {
                    checkpoint(cancel)?;
                }
                let Ok(path) = std::str::from_utf8(key) else {
                    continue;
                };
                let Ok(mut docs) = inv.read_postings_from_terminfo(info, IndexRecordOption::Basic)
                else {
                    continue;
                };
                while docs.doc() != tantivy::TERMINATED {
                    let id = (seg as u32, docs.doc());
                    if let Some(score) = cand.remove(&id) {
                        accept(DocAddress::new(id.0, id.1), score, path);
                        if cand.is_empty() {
                            break 'segments;
                        }
                    }
                    docs.advance();
                }
            }
        }
    }
    for ((seg, doc), score) in cand {
        checkpoint(cancel)?;
        let addr = DocAddress::new(seg, doc);
        if let Ok(doc) = searcher.doc::<TantivyDocument>(addr)
            && let Some(path) = doc.get_first(field).and_then(|v| v.as_str())
        {
            accept(addr, score, path);
        }
    }
    Some(order)
}

/// 单个词的候选集：unigram 直查或 bigram 交集（Go `candidatesForTerm` 同款）。
fn candidates_for_term(
    searcher: &tantivy::Searcher,
    field: tantivy::schema::Field,
    term: &str,
    cancel: &mut CancelProbe<'_>,
) -> Option<HashMap<(u32, u32), i64>> {
    let runes: Vec<char> = term.chars().collect();
    if runes.is_empty() {
        return Some(HashMap::new());
    }
    if runes.len() == 1 {
        return collect_postings(searcher, field, term, cancel);
    }
    let mut out: HashMap<(u32, u32), i64> = HashMap::new();
    for i in 0..=runes.len() - 2 {
        let gram: String = runes[i..i + 2].iter().collect();
        let next = collect_postings(searcher, field, &gram, cancel)?;
        if next.is_empty() {
            return Some(HashMap::new());
        }
        if out.is_empty() {
            out = next;
            continue;
        }
        out.retain(|key, freq| {
            let Some(nf) = next.get(key) else {
                return false;
            };
            *freq += nf;
            true
        });
        if out.is_empty() {
            return Some(HashMap::new());
        }
    }
    Some(out)
}

/// 枚举一个 term 的倒排（Go `collectPostings` 同款：全量收集 freq）。
fn collect_postings(
    searcher: &tantivy::Searcher,
    field: tantivy::schema::Field,
    term_text: &str,
    cancel: &mut CancelProbe<'_>,
) -> Option<HashMap<(u32, u32), i64>> {
    checkpoint(cancel)?;
    let term = Term::from_field_text(field, term_text);
    let mut out = HashMap::new();
    for (seg_ord, seg) in searcher.segment_readers().iter().enumerate() {
        let Ok(inv) = seg.inverted_index(field) else {
            continue;
        };
        let Ok(Some(mut postings)) = inv.read_postings(&term, IndexRecordOption::WithFreqs) else {
            continue;
        };
        // tantivy 0.27 语义：read_postings 返回的游标初始即定位在首个文档，
        // 先 advance() 会跳过它 —— 正确模式是 doc() → 处理 → advance()。
        let mut doc = postings.doc();
        let mut checked = 0usize;
        while doc != tantivy::TERMINATED {
            checked += 1;
            if checked % 256 == 0 {
                checkpoint(cancel)?;
            }
            // 直接遍历倒排不会自动排除已删除文档，不能让旧版本占据分页名额。
            if !seg.is_deleted(doc) {
                out.insert((seg_ord as u32, doc), postings.term_freq() as i64);
            }
            doc = postings.advance();
        }
    }
    Some(out)
}

/// 查询词经 jieba 切词后，各整词在 words 字段的命中频次合计
/// （Go `wordFrequencies` 同款：长度 ≥2 的词才参与加权）。
fn word_frequencies(
    searcher: &tantivy::Searcher,
    field: tantivy::schema::Field,
    ql: &str,
    cancel: &mut CancelProbe<'_>,
) -> Option<HashMap<(u32, u32), i64>> {
    let Some(jieba) = crate::segment::shared_jieba() else {
        return Some(HashMap::new());
    };
    let tokens: Vec<String> = jieba
        .cut(ql, false)
        .into_iter()
        .map(|t| t.word.trim().to_string())
        .filter(|w| !w.is_empty() && w.chars().count() >= 2)
        .collect();
    let mut out: HashMap<(u32, u32), i64> = HashMap::new();
    for tok in tokens {
        for (k, f) in collect_postings(searcher, field, &tok, cancel)? {
            *out.entry(k).or_insert(0) += f;
        }
    }
    Some(out)
}

fn document_snippet(
    doc: &TantivyDocument,
    field: tantivy::schema::Field,
    lower: &str,
    first_off: usize,
    len: usize,
) -> Option<String> {
    let text = doc.get_first(field).and_then(|v| v.as_str())?;
    // 小写映射改变字节长度时，偏移只能用于小写正文（如土耳其 İ）。
    let src = if lower.len() == text.len()
        && text.is_char_boundary(first_off)
        && text.is_char_boundary(first_off + len)
    {
        text
    } else {
        lower
    };
    Some(snippet(src, first_off, len))
}

/// 生成命中位置前后的摘要（前后各取约 40 字节）。
/// 切片必须对齐 UTF-8 字符边界：start 回退到 rune 起点、end 前扩到
/// rune 边界，否则半个多字节序列在 UI 上渲染为 U+FFFD（菱形）。
pub fn snippet(text: &str, idx: usize, q_len: usize) -> String {
    const CTX: usize = 40;
    let (idx, q_len) = if idx > text.len() || idx + q_len > text.len() {
        // 偏移异常（不应发生）：退化为开头截取，保证不越界
        (0usize, 0usize)
    } else {
        (idx, q_len)
    };
    let mut start = idx.saturating_sub(CTX);
    if start > 0 {
        while start < idx && !text.is_char_boundary(start) {
            start += 1;
        }
    }
    let mut end = (idx + q_len + CTX).min(text.len());
    while end < text.len() && !text.is_char_boundary(end) {
        end += 1;
    }
    let mut s = text[start..end].replace('\n', " ");
    s = s.trim().to_string();
    if start > 0 {
        s.insert(0, '…');
    }
    if end < text.len() {
        s.push('…');
    }
    s
}

/// 供引擎层复用的搜索入口包装（Go Engine 直接调 content.searchAll）。
pub type SharedContentStore = Arc<ContentStore>;

// ---------------------------------------------------------------- 测试

#[cfg(test)]
mod tests {
    use super::*;

    fn store(tmp: &Path) -> ContentStore {
        let s = ContentStore::new(tmp.to_str().unwrap());
        assert!(!s.is_broken(), "临时目录索引不应失败");
        s
    }

    #[test]
    fn add_search_basic_substring() {
        let tmp = tempfile::tempdir().unwrap();
        let s = store(tmp.path());
        assert!(
            s.add("/a/报告.docx", "项目会议纪要：预算为 120 万元")
                .is_ok()
        );
        assert!(s.add("/b/notes.txt", "buy milk tomorrow").is_ok());

        // 中文子串（bigram 倒排 + 邻接验证）
        let (hits, total) = s.search_all("会议纪要", 0);
        assert_eq!(total, 1);
        assert_eq!(hits[0].path, "/a/报告.docx");
        assert_eq!(hits[0].matched, "content");
        assert!(hits[0].snippet.contains("会议纪要"));

        // 英文大小写不敏感
        let (hits, total) = s.search_all("MILK", 0);
        assert_eq!(total, 1);
        assert_eq!(hits[0].path, "/b/notes.txt");

        // 无命中
        assert_eq!(s.search_all("不存在的词组合xyz", 0).1, 0);
    }

    #[test]
    fn cross_bigram_false_positive_filtered() {
        let tmp = tempfile::tempdir().unwrap();
        let s = store(tmp.path());
        // "会议…纪要"：各 bigram 命中但位置不相邻 —— 必须被精确校验剔除
        s.add("/a/x.txt", "会议已延期，纪要另发").unwrap();
        assert_eq!(s.search_all("会议纪要", 0).1, 0, "跨 bigram 假阳性应被剔除");
        s.add("/b/y.txt", "会议纪要已发").unwrap();
        let (hits, total) = s.search_all("会议纪要", 0);
        assert_eq!(total, 1);
        assert_eq!(hits[0].path, "/b/y.txt");
    }

    #[test]
    fn multi_term_and_semantics() {
        let tmp = tempfile::tempdir().unwrap();
        let s = store(tmp.path());
        s.add("/a/1.txt", "合同 编号 甲乙丙").unwrap();
        s.add("/b/2.txt", "只有合同没有清单").unwrap();
        let (hits, total) = s.search_all("合同 编号", 0);
        assert_eq!(total, 1);
        assert_eq!(hits[0].path, "/a/1.txt");
    }

    #[test]
    fn upsert_and_remove_and_has() {
        let tmp = tempfile::tempdir().unwrap();
        let s = store(tmp.path());
        s.add("/a/doc.txt", "旧内容 alpha").unwrap();
        assert!(s.has("/a/doc.txt"));
        s.add("/a/doc.txt", "新内容 beta").unwrap(); // upsert
        assert_eq!(s.search_all("alpha", 0).1, 0, "旧正文应被覆盖");
        assert_eq!(s.search_all("beta", 0).1, 1);
        assert_eq!(s.count(), 1);

        assert!(s.remove("/a/doc.txt"));
        assert!(!s.has("/a/doc.txt"));
        assert!(!s.remove("/a/doc.txt"), "重复删除返回 false");
        assert_eq!(s.count(), 0);
    }

    #[test]
    fn add_batch_dedupe_keep_last_and_blank_skip() {
        let tmp = tempfile::tempdir().unwrap();
        let s = store(tmp.path());
        let n = s.add_batch(&[
            ("/a/1.txt".into(), "旧版甲乙丙".into()),
            ("/a/1.txt".into(), "新版丁戊己".into()), // 同路径保尾（upsert）
            ("/a/2.txt".into(), "   ".into()),        // 空白：跳过
        ]);
        assert_eq!(n, 1);
        assert_eq!(s.search_all("新版丁戊己", 0).1, 1);
        assert_eq!(s.search_all("甲乙丙", 0).1, 0, "旧文本被同路径后者覆盖");
    }

    #[test]
    fn remove_except_keeps_seen() {
        let tmp = tempfile::tempdir().unwrap();
        let s = store(tmp.path());
        s.add("/a/1.txt", "aaa bbb ccc").unwrap();
        s.add("/a/2.txt", "ddd eee fff").unwrap();
        s.add("/a/3.txt", "ggg hhh iii").unwrap();
        let seen: HashSet<String> = ["/a/1.txt".to_string()].into();
        assert_eq!(s.remove_except(&seen), 2);
        assert_eq!(s.count(), 1);
        assert_eq!(s.search_all("bbb", 0).1, 1);
        assert_eq!(s.search_all("eee", 0).1, 0);
    }

    #[test]
    fn reset_clears_everything() {
        let tmp = tempfile::tempdir().unwrap();
        let s = store(tmp.path());
        s.add("/a/1.txt", "重置前内容").unwrap();
        s.reset();
        assert_eq!(s.count(), 0);
        assert_eq!(s.search_all("重置前", 0).1, 0);
        // reset 后可继续使用
        s.add("/a/2.txt", "重置后内容").unwrap();
        assert_eq!(s.search_all("重置后", 0).1, 1);
    }

    #[test]
    fn persistence_reopen_recovers_idset_and_text() {
        let tmp = tempfile::tempdir().unwrap();
        let dir = tmp.path().join("data");
        let text = "持久化验证正文：全球唯一标识符";
        {
            let s = ContentStore::new(dir.to_str().unwrap());
            s.add_batch(&[
                ("/x/persist.txt".into(), text.into()),
                ("/x/deleted.txt".into(), "已删除的内容".into()),
            ]);
            assert!(s.remove("/x/deleted.txt"));
        }
        // 重新打开：id_set 与全文均可恢复
        let s2 = ContentStore::new(dir.to_str().unwrap());
        assert!(!s2.is_broken());
        assert!(!s2.has("/x/deleted.txt"));
        assert_eq!(s2.count(), 1);
        assert!(s2.has("/x/persist.txt"), "重开后 id_set 应从索引重建");
        let (hits, total) = s2.search_all("唯一标识符", 0);
        assert_eq!(total, 1);
        assert_eq!(hits[0].path, "/x/persist.txt");
    }

    #[test]
    fn ranking_prefers_word_boundary_hits() {
        // Go TestFTSWordBoundaryRanking 同款数据：整词高频文档排在前
        let tmp = tempfile::tempdir().unwrap();
        let s = store(tmp.path());
        s.add("/a/合同.txt", &"签署合同需要注意条款。".repeat(5))
            .unwrap();
        s.add("/b/汇总.txt", "单位面积合同量同比下降。").unwrap();
        let (hits, total) = s.search_all("合同", 0);
        assert_eq!(total, 2);
        assert_eq!(hits[0].path, "/a/合同.txt", "整词高频文档应排在前");
    }

    #[test]
    fn verify_cap_limits_results_but_reports_total() {
        let tmp = tempfile::tempdir().unwrap();
        let s = store(tmp.path());
        for i in 0..30 {
            let _ = s.add(
                &format!("/d/f{i:02}.txt"),
                &format!("公共词出现第{i}篇 正文公共词"),
            );
        }
        let (hits, total) = s.search_all("公共词", 10);
        // "公共词"为 3 rune 长词：候选超预算时按预评分序验证、凑满即停，
        // total 为已验证数（下界，Go alpha16 同语义）
        assert_eq!(total, 10);
        assert_eq!(hits.len(), 10);
        // ≤2 rune 短词：候选集即精确命中，total 不受 cap 影响
        let (_, total_short) = s.search_all("公共", 5);
        assert_eq!(total_short, 30, "短词 total 恒精确");
    }

    fn request(offset: usize, limit: usize, sort: SortKey) -> PageRequest {
        PageRequest {
            query: String::new(),
            tab: crate::search_page::Tab::Content,
            offset,
            limit,
            sort,
            descending: false,
            extensions: Vec::new(),
        }
    }

    #[test]
    fn short_terms_filter_before_cap_and_page_in_relevance_order() {
        let tmp = tempfile::tempdir().unwrap();
        let s = store(tmp.path());
        let names = NameIndex::new("file");
        names.add("/keep/a.txt", 55, 66);
        s.add_batch(&[
            ("/other/top.txt".into(), "合同".repeat(12)),
            ("/keep/top.mp4".into(), "合同".repeat(10)),
            ("/keep/z.txt".into(), "合同".repeat(5)),
            ("/keep/b.txt".into(), "合同".into()),
            ("/keep/a.txt".into(), "合同".into()),
        ]);
        let filter = HitFilter::new(&crate::query::parse_query("dir:keep type:doc"), &[]);
        let (hits, total) = s.search_filtered("合同", 1, &filter, Some(&names));
        assert_eq!((hits.len(), total), (1, 3));
        assert_eq!(hits[0].path, "/keep/z.txt");

        let req = request(1, 1, SortKey::Original);
        let page = s.search_page("合同", &req, &filter, &names);
        assert_eq!(page.total, 3);
        assert!(page.total_exact && page.has_more);
        assert_eq!(page.hits.len(), 1);
        let hit = &page.hits[0];
        assert_eq!(hit.path, "/keep/a.txt");
        assert_eq!((hit.size, hit.mtime), (55, 66));
        assert_eq!(hit.snippet, "合同");

        let req = request(usize::MAX, 1, SortKey::Original);
        let page = s.search_page("合同", &req, &filter, &names);
        assert!(page.hits.is_empty() && !page.has_more && page.total_exact);
        assert_eq!(page.total, 3);
    }

    #[test]
    fn long_term_page_counts_verified_matches_in_global_size_order() {
        let tmp = tempfile::tempdir().unwrap();
        let s = store(tmp.path());
        let names = NameIndex::new("file");
        // ab 和 bc 都命中，但中间隔开的文档不能占据 offset、当前页或预读名额。
        let docs = ["ab-bc", "abc", "ab-bc", "ABC", "abc", "abc abc", "ab-bc"];
        let batch: Vec<_> = docs
            .iter()
            .enumerate()
            .map(|(i, text)| {
                let path = format!("/d/{i}.txt");
                names.add(&path, i as i64 + 1, 100 - i as i64);
                (path, text.to_string())
            })
            .collect();
        s.add_batch(&batch);
        let filter = HitFilter::default();
        let mut req = request(1, 1, SortKey::Size);
        let page = s.search_page("abc", &req, &filter, &names);
        assert_eq!(page.total, 3);
        assert!(!page.total_exact && page.has_more);
        assert_eq!(page.hits.len(), 1);
        let hit = &page.hits[0];
        assert_eq!(hit.path, "/d/3.txt");
        assert_eq!((hit.size, hit.mtime), (4, 97));
        assert_eq!(hit.snippet, "ABC");

        req.offset = 3;
        let page = s.search_page("abc", &req, &filter, &names);
        assert_eq!(page.hits[0].path, "/d/5.txt");
        assert_eq!(page.total, 4);
        assert!(page.total_exact && !page.has_more);

        req.offset = 0;
        req.descending = true;
        let page = s.search_page("abc", &req, &filter, &names);
        assert_eq!(page.hits[0].path, "/d/5.txt");
        req.sort = SortKey::Modified;
        let page = s.search_page("abc", &req, &filter, &names);
        assert_eq!(page.hits[0].path, "/d/1.txt");
    }

    #[test]
    fn long_term_cache_resumes_after_false_positives_and_reuses_lookahead() {
        use std::sync::atomic::Ordering::Relaxed;

        let tmp = tempfile::tempdir().unwrap();
        let s = store(tmp.path());
        let names = NameIndex::new("file");
        let batch: Vec<_> = (0..750)
            .map(|i| {
                let path = format!("/d/{i:03}.txt");
                names.add(&path, i, 0);
                let text = if i % 3 == 1 { "abc" } else { "ab-bc" };
                (path, text.to_string())
            })
            .collect();
        assert_eq!(s.add_batch(&batch), batch.len());
        let filter = HitFilter::default();
        let load = |offset| {
            s.search_page_cancellable(
                "abc",
                &request(offset, 40, SortKey::Size),
                &filter,
                (&names, true),
                &mut || false,
            )
            .unwrap()
        };
        let mut paths = Vec::new();
        for offset in (0..250).step_by(40) {
            let page = load(offset);
            let has_more = offset + 40 < 250;
            assert_eq!((page.has_more, page.total_exact), (has_more, !has_more));
            assert_eq!(page.total, (offset + 41).min(250));
            paths.extend(page.hits.into_iter().map(|hit| hit.path));
        }
        assert_eq!(
            paths,
            (1..750)
                .step_by(3)
                .map(|i| format!("/d/{i:03}.txt"))
                .collect::<Vec<_>>()
        );
        assert_eq!(s.verified_docs.load(Relaxed), 750);
        let backwards = load(40);
        assert_eq!(backwards.hits[0].path, paths[40]);
        assert_eq!(s.verified_docs.load(Relaxed), 750, "往回翻页不重新读正文");

        // 即使不经过引擎入口，Tantivy 新一代快照也不能用旧 DocAddress/进度。
        s.add("/d/001.txt", "ab-bc").unwrap();
        assert_eq!(load(0).hits[0].path, "/d/004.txt");
        assert!(s.remove("/d/004.txt"));
        assert_eq!(load(0).hits[0].path, "/d/007.txt");
        s.reset();
        s.add("/d/019.txt", "abc").unwrap();
        let reset = load(0);
        assert_eq!(reset.total, 1);
        assert_eq!(reset.hits[0].path, "/d/019.txt");
    }

    #[test]
    fn cancellation_stops_verified_docs_without_losing_safe_progress() {
        use std::sync::atomic::Ordering::Relaxed;

        let tmp = tempfile::tempdir().unwrap();
        let s = store(tmp.path());
        let names = NameIndex::new("file");
        let batch: Vec<_> = (0..32)
            .map(|i| {
                (
                    format!("/d/{i:02}.txt"),
                    if i % 2 == 0 { "abc" } else { "ab-bc" }.into(),
                )
            })
            .collect();
        s.add_batch(&batch);
        let filter = HitFilter::default();
        let req = request(8, 8, SortKey::Path);
        assert!(
            s.search_page_cancellable("abc", &req, &filter, (&names, true), &mut || true)
                .is_none()
        );
        assert_eq!(s.verified_docs.load(Relaxed), 0);
        let cancelled =
            s.search_page_cancellable("abc", &req, &filter, (&names, true), &mut || {
                s.verified_docs.load(Relaxed) >= 10
            });
        assert!(cancelled.is_none());
        assert_eq!(s.verified_docs.load(Relaxed), 10);
        let page = s
            .search_page_cancellable("abc", &req, &filter, (&names, true), &mut || false)
            .unwrap();
        assert_eq!(page.hits[0].path, "/d/16.txt");
        assert_eq!(page.total, 16);
        assert!(!page.has_more && page.total_exact);
        assert_eq!(
            s.verified_docs.load(Relaxed),
            32,
            "恢复后不重新读已核验的十篇正文"
        );
    }

    #[test]
    fn oversized_page_cache_bypasses_retention_without_losing_hits() {
        let tmp = tempfile::tempdir().unwrap();
        let s = store(tmp.path());
        let names = NameIndex::new("file");
        // 元数据可长于 Tantivy 的索引词上限；缓存按实际候选堆占用判断。
        names.add_named("/a", &"X".repeat(PAGE_CACHE_BYTES), 0, 0);
        s.add("/a", "abc").unwrap();
        let page = s
            .search_page_cancellable(
                "abc",
                &request(0, 1, SortKey::Size),
                &HitFilter::default(),
                (&names, true),
                &mut || false,
            )
            .unwrap();
        assert_eq!(page.total, 1);
        assert_eq!(page.hits[0].path, "/a");
        assert!(s.page_cache.lock().unwrap().entry.is_none());
    }

    #[test]
    fn sparse_candidates_and_deletions_in_a_live_segment() {
        let tmp = tempfile::tempdir().unwrap();
        let s = store(tmp.path());
        let mut batch: Vec<_> = (0..40)
            .map(|i| (format!("/d/{i}.txt"), "普通".to_string()))
            .collect();
        batch.push(("/d/unique.txt".into(), "罕见".into()));
        s.add_batch(&batch);
        assert_eq!(s.search_all("罕见", 1).0[0].path, "/d/unique.txt");
        assert!(s.remove("/d/unique.txt"));
        assert_eq!(s.search_all("罕见", 1).1, 0);
        assert_eq!(s.search_all("普通", 1).1, 40);
    }

    #[test]
    fn snippet_utf8_boundary_and_ellipsis() {
        let long = format!("{}目标词{}", "汉".repeat(50), "字".repeat(50));
        let idx = long.find("目标词").unwrap();
        let snip = snippet(&long, idx, "目标词".len());
        assert!(snip.starts_with('…') && snip.ends_with('…'));
        assert!(!snip.contains('\u{FFFD}'), "摘要不得含半个多字节序列");
        // 短文本无省略号
        assert_eq!(snippet("目标词", 0, 9), "目标词");
    }

    #[test]
    fn empty_and_invalid_inputs() {
        let tmp = tempfile::tempdir().unwrap();
        let s = store(tmp.path());
        assert!(s.add("", "x").is_err());
        assert!(s.add("/a.txt", "   ").is_err());
        assert_eq!(s.search_all("   ", 0).1, 0);
    }

    #[test]
    fn oversize_text_truncated_not_rejected() {
        let tmp = tempfile::tempdir().unwrap();
        let s = store(tmp.path());
        let big = "长".repeat(MAX_FTS_TEXT); // 3 字节/char，远超上限
        s.add("/a/big.txt", &big).unwrap();
        // 截断后仍可搜到（前 MAX_FTS_TEXT 字节内的词）
        let (hits, _) = s.search_all("长长长", 0);
        assert_eq!(hits.len(), 1);
        assert_eq!(hits[0].path, "/a/big.txt");
    }
}
