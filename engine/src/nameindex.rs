//! 名称索引 —— 移植 Go `core/nameindex.go`（2-gram 倒排，文件/目录通用）。
//!
//! - 查询词 >= 2 字符：只借用最小 bigram 倒排表，直接验证完整子串；
//! - 单字符查询：退化为全量线性扫描（名称基数通常在十万级，可接受）；
//! - `by_path` 提供路径到文档的 O(1) 映射，支撑增量扫描的批量查重 /
//!   RemovePath / RemoveExcept；
//! - 排序：名称更短（**字节长度**，Go `len(name)` 同口径）优先、
//!   修改时间更新优先。
//!
//! 并发模型：单 `RwLock` 包裹全部内部状态；写路径提供批量接口
//! （AddBatch 摊薄锁竞争，Go 同款）。

use crate::query::HitFilter;
use crate::search_page::{PageRequest, PageResult, SortItem, SortKey, select_page};
use std::collections::{HashMap, HashSet};
use std::sync::{Arc, RwLock};

use crate::types::FileHit;

/// 单条名称记录（持久化条目，Go `nameRecord` 同款）。
#[derive(Debug, Clone, serde::Serialize, serde::Deserialize)]
pub struct NameRecord {
    pub path: String,
    /// 仅保存无法从路径还原的显示名；普通路径和旧 v4 快照均可缺省。
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub display: Option<Box<str>>,
    #[serde(default)]
    pub size: i64,
    #[serde(default)]
    pub mtime: i64,
}

struct DocInfo {
    path: Arc<str>,
    name: Box<str>,
    lower: Box<str>,
    ascii: bool,
    seen: u32,
    size: i64,
    mtime: i64,
}

#[derive(Default)]
struct Inner {
    kind: &'static str, // "file" | "folder"，写入搜索结果的 Kind 字段
    // 顺序存放使单字/高频查询不必散列查找；删除后回收槽位。
    docs: Vec<Option<DocInfo>>,
    by_path: HashMap<Arc<str>, u32>,
    grams: HashMap<(char, char), Posting>,
    free: Vec<u32>,
    scan: u32,
}

/// 低频字符对使用稀疏集合；常见后缀等高频对每个文档只需一位。
/// 两个转换阈值留出滞回区，避免增量增删在边界反复转换。
enum Posting {
    Sparse(HashSet<u32>),
    Dense { words: Vec<u64>, count: usize },
}

impl Default for Posting {
    fn default() -> Self {
        Self::Sparse(HashSet::new())
    }
}

impl Posting {
    fn len(&self) -> usize {
        match self {
            Self::Sparse(ids) => ids.len(),
            Self::Dense { count, .. } => *count,
        }
    }

    fn visit(&self, mut f: impl FnMut(u32)) {
        match self {
            Self::Sparse(ids) => ids.iter().copied().for_each(f),
            Self::Dense { words, .. } => {
                for (i, &word) in words.iter().enumerate() {
                    let mut bits = word;
                    while bits != 0 {
                        f(i as u32 * 64 + bits.trailing_zeros());
                        bits &= bits - 1;
                    }
                }
            }
        }
    }

    fn insert(&mut self, id: u32, slots: usize) {
        let i = id as usize / 64;
        match self {
            Self::Sparse(ids) => {
                ids.insert(id);
                if ids.len() >= 128 && ids.len() >= slots / 16 {
                    let mut words = vec![0; slots.div_ceil(64)];
                    for &n in ids.iter() {
                        words[n as usize / 64] |= 1 << (n % 64);
                    }
                    *self = Self::Dense {
                        words,
                        count: ids.len(),
                    };
                }
            }
            Self::Dense { words, count } => {
                if i >= words.len() {
                    if i > *count {
                        // 早期密集的字符对隔很久才再次出现，不能为中间大片空槽分配位图。
                        let mut ids = HashSet::with_capacity(*count + 1);
                        self.visit(|n| {
                            ids.insert(n);
                        });
                        ids.insert(id);
                        *self = Self::Sparse(ids);
                        return;
                    }
                    words.resize(i + 1, 0);
                }
                let mask = 1 << (id % 64);
                if words[i] & mask == 0 {
                    words[i] |= mask;
                    *count += 1;
                }
            }
        }
    }

    fn remove(&mut self, id: u32) {
        match self {
            Self::Sparse(ids) => {
                ids.remove(&id);
            }
            Self::Dense { words, count } => {
                let word = &mut words[id as usize / 64];
                let mask = 1 << (id % 64);
                if *word & mask != 0 {
                    *word &= !mask;
                    *count -= 1;
                }
            }
        }
    }
}

fn pairs(s: &str) -> impl Iterator<Item = (char, char)> + '_ {
    s.chars().zip(s.chars().skip(1))
}

impl DocInfo {
    fn item(&self, folder: bool) -> SortItem<'_> {
        SortItem {
            name: &self.name,
            path: &self.path,
            size: self.size,
            mtime: self.mtime,
            folder,
        }
    }
}

impl Inner {
    fn import_record(&mut self, row: &NameRecord) {
        if row.path.is_empty() {
            return;
        }
        let name = row
            .display
            .as_deref()
            .unwrap_or_else(|| crate::textutil::base_name(&row.path));
        self.insert_named(&row.path, name, row.size, row.mtime);
    }

    /// 按给定显示名插入（同路径先删旧记录）。调用方需持有写锁。
    fn insert_named(&mut self, path: &str, name: &str, size: i64, mtime: i64) {
        let lower = crate::textutil::lower_simple(name);
        if lower.is_empty() {
            return;
        }
        if let Some(id) = self.by_path.get(path).copied() {
            self.remove(id);
        }
        let id = self.free.pop().unwrap_or_else(|| {
            let id = self.docs.len() as u32;
            self.docs.push(None);
            id
        });
        for g in pairs(&lower) {
            self.grams.entry(g).or_default().insert(id, self.docs.len());
        }
        let path: Arc<str> = path.into();
        self.by_path.insert(path.clone(), id);
        self.docs[id as usize] = Some(DocInfo {
            path,
            name: name.into(),
            lower: lower.into(),
            ascii: name.is_ascii(),
            seen: self.scan,
            size,
            mtime,
        });
    }

    /// 删除指定 id 的文档及其全部倒排记录。调用方需持有写锁。
    fn remove(&mut self, id: u32) {
        let Some(doc) = self.docs[id as usize].take() else {
            return;
        };
        self.free.push(id);
        for g in pairs(&doc.lower) {
            if let Some(set) = self.grams.get_mut(&g) {
                set.remove(id);
                if set.len() == 0 {
                    self.grams.remove(&g);
                }
            }
        }
        self.by_path.remove(&doc.path);
    }

    /// 完整子串必然包含每一对相邻字符，最小的倒排表就是充分的候选超集。
    fn collect_matches<'a>(
        &'a self,
        q: &str,
        filter: &HitFilter,
        primary: Option<&Inner>,
        out: &mut Vec<&'a DocInfo>,
    ) {
        let mut smallest: Option<&Posting> = None;
        for g in pairs(q) {
            let Some(ids) = self.grams.get(&g) else {
                return;
            };
            if smallest.is_none_or(|best| ids.len() < best.len()) {
                smallest = Some(ids);
            }
        }
        let mut visit = |doc: &'a DocInfo| {
            if doc.lower.contains(q)
                && filter.matches(&doc.path, &doc.name, self.kind == "folder")
                && !primary.is_some_and(|p| p.by_path.contains_key(&doc.path))
            {
                out.push(doc);
            }
        };
        if let Some(ids) = smallest
            && ids.len() < self.docs.len() / 4
        {
            ids.visit(|id| {
                if let Some(doc) = &self.docs[id as usize] {
                    visit(doc);
                }
            });
        } else {
            self.docs.iter().flatten().for_each(visit);
        }
    }
}

/// 线程安全的名称索引（Go `NameIndex` 等价物）。
pub struct NameIndex {
    inner: RwLock<Inner>,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub(crate) enum Change {
    Added,
    Updated,
    Unchanged,
}

/// 仅在编码一张表时借用读锁，不克隆路径或构造整张 NameRecord 数组。
pub(crate) struct SnapshotRows<'a>(pub &'a NameIndex);

/// 解码期间直接建倒排表，整份快照校验通过后才移动给正式索引。
#[derive(Default)]
pub(crate) struct RestoredRows(Inner);

impl<'de> serde::Deserialize<'de> for RestoredRows {
    fn deserialize<D: serde::Deserializer<'de>>(decoder: D) -> Result<Self, D::Error> {
        struct Rows;
        impl<'de> serde::de::Visitor<'de> for Rows {
            type Value = RestoredRows;

            fn expecting(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
                f.write_str("名称快照条目数组")
            }

            fn visit_seq<A: serde::de::SeqAccess<'de>>(
                self,
                mut seq: A,
            ) -> Result<Self::Value, A::Error> {
                let mut rows = Inner::default();
                // 小表原地恢复；大表用一个工作线程建倒排表，解压和解析无需等待插入。
                for _ in 0..4096 {
                    let Some(row) = seq.next_element::<NameRecord>()? else {
                        return Ok(RestoredRows(rows));
                    };
                    rows.import_record(&row);
                }
                std::thread::scope(|scope| -> Result<(), A::Error> {
                    const BATCH: usize = 1024;
                    let (send, recv) = std::sync::mpsc::sync_channel::<Vec<NameRecord>>(2);
                    let builder = std::thread::Builder::new().name("snapshot-index".into());
                    let worker = builder.spawn_scoped(scope, || {
                        for batch in recv {
                            for row in batch {
                                rows.import_record(&row);
                            }
                        }
                    });
                    let mut batch = Vec::with_capacity(BATCH);
                    while let Some(row) = seq.next_element::<NameRecord>()? {
                        batch.push(row);
                        if batch.len() == BATCH {
                            send.send(batch).map_err(serde::de::Error::custom)?;
                            batch = Vec::with_capacity(BATCH);
                        }
                    }
                    if !batch.is_empty() {
                        send.send(batch).map_err(serde::de::Error::custom)?;
                    }
                    drop(send);
                    worker
                        .map_err(serde::de::Error::custom)?
                        .join()
                        .map_err(|_| serde::de::Error::custom("恢复名称索引失败"))
                })?;
                Ok(RestoredRows(rows))
            }
        }
        decoder.deserialize_seq(Rows)
    }
}

impl serde::Serialize for SnapshotRows<'_> {
    fn serialize<S: serde::Serializer>(&self, serializer: S) -> Result<S::Ok, S::Error> {
        use serde::ser::SerializeSeq;
        #[derive(serde::Serialize)]
        struct Row<'a> {
            path: &'a str,
            #[serde(skip_serializing_if = "Option::is_none")]
            display: Option<&'a str>,
            size: i64,
            mtime: i64,
        }
        let inner = self
            .0
            .inner
            .read()
            .map_err(|_| serde::ser::Error::custom("名称索引不可读"))?;
        let mut rows = serializer.serialize_seq(Some(inner.by_path.len()))?;
        for doc in inner.docs.iter().flatten() {
            rows.serialize_element(&Row {
                path: &doc.path,
                display: (doc.name.as_ref() != crate::textutil::base_name(&doc.path))
                    .then_some(&doc.name),
                size: doc.size,
                mtime: doc.mtime,
            })?;
        }
        rows.end()
    }
}

impl NameIndex {
    /// 创建空的名称索引；kind 取 "file" 或 "folder"。
    pub fn new(kind: &'static str) -> Self {
        NameIndex {
            inner: RwLock::new(Inner {
                kind,
                ..Default::default()
            }),
        }
    }

    /// 每轮文件扫描有独立标记；取消只丢弃当前轮，下一轮不继承旧标记。
    pub(crate) fn begin_scan(&self) {
        let mut inner = self.inner.write().unwrap();
        inner.scan = inner.scan.wrapping_add(1);
        if inner.scan == 0 {
            for doc in inner.docs.iter_mut().flatten() {
                doc.seen = 0;
            }
            inner.scan = 1;
        }
    }

    /// 借用 walker 的路径，单次加锁查重并更新。普通元数据变动无需重建倒排。
    pub(crate) fn scan_batch<'a>(
        &self,
        records: impl Iterator<Item = (&'a str, i64, i64)>,
    ) -> Vec<Change> {
        let mut inner = self.inner.write().unwrap();
        let scan = inner.scan;
        records
            .map(|(path, size, mtime)| {
                if let Some(&id) = inner.by_path.get(path) {
                    let doc = inner.docs[id as usize].as_mut().unwrap();
                    doc.seen = scan;
                    if doc.size == size && doc.mtime == mtime {
                        return Change::Unchanged;
                    }
                    doc.size = size;
                    doc.mtime = mtime;
                    Change::Updated
                } else {
                    inner.insert_named(path, crate::textutil::base_name(path), size, mtime);
                    Change::Added
                }
            })
            .collect()
    }

    pub(crate) fn prune_unseen(&self, keep_saf: bool) -> usize {
        self.prune_unseen_where(|path| !keep_saf || !path.starts_with("content://"))
    }

    /// 普通文件事件走路径哈希表，避免每次写入都持写锁遍历整个索引。
    pub(crate) fn prune_changed(&self, paths: &[&str], subtrees: &[String]) -> Vec<String> {
        let mut inner = self.inner.write().unwrap();
        let mut removed = Vec::new();
        let mut prune = |inner: &mut Inner, id: u32| {
            if let Some(doc) = &inner.docs[id as usize]
                && doc.seen != inner.scan
            {
                removed.push(doc.path.to_string());
                inner.remove(id);
            }
        };
        for path in paths {
            if let Some(&id) = inner.by_path.get(*path) {
                prune(&mut inner, id);
            }
        }
        if !subtrees.is_empty() {
            for id in 0..inner.docs.len() {
                if inner.docs[id].as_ref().is_some_and(|doc| {
                    // 子树前缀含末尾斜杠，已去掉重叠范围；只需检查前驱，A 不匹配 AB。
                    let next = subtrees.partition_point(|dir| dir.as_str() <= doc.path.as_ref());
                    next > 0 && doc.path.starts_with(&subtrees[next - 1])
                }) {
                    prune(&mut inner, id as u32);
                }
            }
        }
        removed
    }

    pub(crate) fn prune_unseen_where(&self, in_scope: impl Fn(&str) -> bool) -> usize {
        let mut inner = self.inner.write().unwrap();
        let mut removed = 0;
        for id in 0..inner.docs.len() {
            if inner.docs[id]
                .as_ref()
                .is_some_and(|doc| doc.seen != inner.scan && in_scope(&doc.path))
            {
                inner.remove(id as u32);
                removed += 1;
            }
        }
        removed
    }

    pub(crate) fn matches_named(&self, path: &str, name: &str, size: i64, mtime: i64) -> bool {
        let inner = self.inner.read().unwrap();
        inner
            .by_path
            .get(path)
            .and_then(|&id| inner.docs[id as usize].as_ref())
            .is_some_and(|doc| doc.name.as_ref() == name && doc.size == size && doc.mtime == mtime)
    }

    /// SAF 的路径是 URI，显示名变化时即使大小、时间没变也要重建倒排。
    pub(crate) fn scan_named(&self, path: &str, name: &str, size: i64, mtime: i64) -> Change {
        let mut inner = self.inner.write().unwrap();
        let scan = inner.scan;
        let existing = inner.by_path.get(path).copied();
        if let Some(id) = existing {
            let doc = inner.docs[id as usize].as_mut().unwrap();
            if doc.name.as_ref() == name {
                doc.seen = scan;
                if doc.size == size && doc.mtime == mtime {
                    return Change::Unchanged;
                }
                doc.size = size;
                doc.mtime = mtime;
                return Change::Updated;
            }
        }
        inner.insert_named(path, name, size, mtime);
        if existing.is_some() {
            Change::Updated
        } else {
            Change::Added
        }
    }

    /// 混合重建时仅复制需要保留的虚拟项，不为全部物理文件创建待删路径副本。
    pub(crate) fn reset_physical(&self) {
        let mut inner = self.inner.write().unwrap();
        let mut kept = Inner {
            kind: inner.kind,
            ..Default::default()
        };
        for doc in inner
            .docs
            .iter()
            .flatten()
            .filter(|d| d.path.starts_with("content://"))
        {
            kept.insert_named(&doc.path, &doc.name, doc.size, doc.mtime);
        }
        *inner = kept;
    }

    pub(crate) fn missing_paths(&self, paths: &HashSet<String>) -> Vec<String> {
        let inner = self.inner.read().unwrap();
        paths
            .iter()
            .filter(|p| !inner.by_path.contains_key(p.as_str()))
            .cloned()
            .collect()
    }

    /// 将一个名称加入索引；同路径重复加入会先移除旧记录（支持增量重扫）。
    pub fn add(&self, path: &str, size: i64, mtime: i64) {
        let name = crate::textutil::base_name(path);
        self.add_named(path, name, size, mtime);
    }

    /// 显式指定显示名加入索引（SAF/DocumentsProvider 注入通道：
    /// 条目路径可能是 content URI，取不到真实文件名）。
    pub fn add_named(&self, path: &str, name: &str, size: i64, mtime: i64) {
        if let Ok(mut inner) = self.inner.write() {
            inner.insert_named(path, name, size, mtime);
        }
    }

    /// 批量加入名称，语义与多次调用 add 完全一致（同路径先删旧记录），
    /// 但全程只获取一次写锁（Go `AddBatch` 同款，摊薄锁竞争）。
    pub fn add_batch(&self, items: &[NameRecord]) {
        if items.is_empty() {
            return;
        }
        if let Ok(mut inner) = self.inner.write() {
            for it in items {
                let name = it
                    .display
                    .as_deref()
                    .unwrap_or_else(|| crate::textutil::base_name(&it.path));
                inner.insert_named(&it.path, name, it.size, it.mtime);
            }
        }
    }

    /// 一把读锁补齐全文候选的显示名（可能不同于 URI 末段）、大小和修改时间。
    /// 调用方只在此回调内填充字段，不在锁内排序或读取正文。
    pub(crate) fn visit_metadata<T>(
        &self,
        items: &mut [T],
        path: fn(&T) -> &str,
        apply: fn(&mut T, &str, i64, i64),
    ) {
        let Ok(inner) = self.inner.read() else {
            return;
        };
        for item in items {
            if let Some(&id) = inner.by_path.get(path(item))
                && let Some(doc) = &inner.docs[id as usize]
            {
                apply(item, &doc.name, doc.size, doc.mtime);
            }
        }
    }

    /// 批量查询路径的 size/mtime（增量扫描的变更检测依据），
    /// 全程只获取一次读锁。未命中的槽位 found[i]=false。
    pub fn lookup_batch(&self, paths: &[String]) -> (Vec<i64>, Vec<i64>, Vec<bool>) {
        let mut sizes = vec![0i64; paths.len()];
        let mut mtimes = vec![0i64; paths.len()];
        let mut found = vec![false; paths.len()];
        if let Ok(inner) = self.inner.read() {
            for (i, p) in paths.iter().enumerate() {
                if let Some(id) = inner.by_path.get(p.as_str())
                    && let Some(d) = &inner.docs[*id as usize]
                {
                    sizes[i] = d.size;
                    mtimes[i] = d.mtime;
                    found[i] = true;
                }
            }
        }
        (sizes, mtimes, found)
    }

    /// 浅层优先，同层优先最近变化的目录。复用已有目录索引，不二次遍历存储。
    pub(crate) fn watch_candidates(&self, limit: usize) -> Vec<String> {
        let inner = self.inner.read().unwrap();
        let mut best = std::collections::BinaryHeap::with_capacity(limit + 1);
        for doc in inner
            .docs
            .iter()
            .flatten()
            .filter(|d| d.path.starts_with('/'))
        {
            let depth = doc.path.bytes().filter(|&b| b == b'/').count();
            let key = (depth, std::cmp::Reverse(doc.mtime), doc.path.as_ref());
            if best.len() < limit || best.peek().is_some_and(|worst| key < *worst) {
                best.push(key);
                if best.len() > limit {
                    best.pop();
                }
            }
        }
        best.into_sorted_vec()
            .into_iter()
            .map(|(_, _, path)| path.to_owned())
            .collect()
    }

    /// 判断路径仍在主表，用于清理已删除文件的轻量重试记录。
    pub(crate) fn contains(&self, path: &str) -> bool {
        self.inner
            .read()
            .map(|inner| inner.by_path.contains_key(path))
            .unwrap_or(false)
    }

    /// 已索引条目数。
    pub fn count(&self) -> i64 {
        self.inner
            .read()
            .map(|i| i.by_path.len() as i64)
            .unwrap_or(0)
    }

    /// 从索引移除一个路径；返回是否存在。
    pub fn remove_path(&self, path: &str) -> bool {
        let Ok(mut inner) = self.inner.write() else {
            return false;
        };
        match inner.by_path.get(path).copied() {
            Some(id) => {
                inner.remove(id);
                true
            }
            None => false,
        }
    }

    /// 仅保留 seen 中的路径，其余全部移除（增量扫描的删除检测）。
    /// 返回被移除的路径列表（供上层联动清理全文库）。
    pub fn remove_except(&self, seen: &HashSet<String>) -> Vec<String> {
        self.remove_where(|path| !seen.contains(path))
    }

    pub(crate) fn remove_where(&self, matches: impl Fn(&str) -> bool) -> Vec<String> {
        let Ok(mut inner) = self.inner.write() else {
            return Vec::new();
        };
        let victims: Vec<u32> = inner
            .by_path
            .iter()
            .filter(|(p, _)| matches(p.as_ref()))
            .map(|(_, &id)| id)
            .collect();
        let mut removed = Vec::with_capacity(victims.len());
        for id in victims {
            if let Some(doc) = &inner.docs[id as usize] {
                removed.push(doc.path.to_string());
            }
            inner.remove(id);
        }
        removed
    }

    /// 清空索引（"重建索引"入口）。
    pub fn reset(&self) {
        if let Ok(mut inner) = self.inner.write() {
            inner.docs.clear();
            inner.by_path.clear();
            inner.grams.clear();
            inner.free.clear();
        }
    }

    /// 按子串查询名称，结果按"名称更短优先、修改时间更新优先"排序，
    /// 截断到 limit。
    pub fn search(&self, q: &str, limit: usize) -> Vec<FileHit> {
        self.search_page(
            None,
            q,
            &HitFilter::default(),
            &PageRequest::original(limit),
        )
        .hits
    }

    /// `cap` 仅控制返回条数，0 表示不限；总数始终精确。
    pub fn search_all(&self, q: &str, cap: usize) -> (Vec<FileHit>, usize) {
        let limit = if cap == 0 { usize::MAX } else { cap };
        let page = self.search_page(
            None,
            q,
            &HitFilter::default(),
            &PageRequest::original(limit),
        );
        (page.hits, page.total)
    }

    /// 合并同页签的主索引与外部索引。只分配命中引用，只有最终页复制字符串。
    pub fn search_page(
        &self,
        external: Option<&NameIndex>,
        q: &str,
        filter: &HitFilter,
        req: &PageRequest,
    ) -> PageResult {
        let q = crate::textutil::lower_simple(q.trim());
        if q.is_empty() {
            return PageResult::default();
        }
        let Ok(main) = self.inner.read() else {
            return PageResult::default();
        };
        let external = external
            .filter(|e| !std::ptr::eq(self, *e))
            .and_then(|e| e.inner.read().ok());
        let mut docs = Vec::new();
        main.collect_matches(&q, filter, None, &mut docs);
        if let Some(ext) = external.as_ref().filter(|e| e.kind == main.kind) {
            ext.collect_matches(&q, filter, Some(&main), &mut docs);
        }
        let total = docs.len();
        let folder = main.kind == "folder";
        let page = select_page(&mut docs, req.offset, req.limit, |a, b| {
            // 默认排序下纯 ASCII 的 UTF-16 长度和小写键已经就绪，避免逐对重新转换。
            if req.sort == SortKey::NameLength && a.ascii && b.ascii {
                return crate::sort::compare_ascii_length(
                    req.descending,
                    a.item(folder),
                    b.item(folder),
                    &a.lower,
                    &b.lower,
                );
            }
            req.compare(a.item(folder), b.item(folder))
        });
        let hits = page
            .iter()
            .map(|d| FileHit {
                path: d.path.to_string(),
                name: d.name.to_string(),
                size: d.size,
                mtime: d.mtime,
                matched: "name".into(),
                kind: main.kind.into(),
                snippet: String::new(),
            })
            .collect();
        PageResult {
            hits,
            total,
            total_exact: true,
            has_more: req.offset.saturating_add(req.limit) < total,
        }
    }

    // ------------------------------------------------------------ 持久化

    /// 导出全部记录（快照落盘用，Go `exportRecords` 同款）。
    pub fn export_records(&self) -> Vec<NameRecord> {
        let inner = match self.inner.read() {
            Ok(i) => i,
            Err(_) => return Vec::new(),
        };
        inner
            .docs
            .iter()
            .flatten()
            .map(|d| NameRecord {
                path: d.path.to_string(),
                display: (d.name.as_ref() != crate::textutil::base_name(&d.path))
                    .then(|| d.name.clone()),
                size: d.size,
                mtime: d.mtime,
            })
            .collect()
    }

    pub(crate) fn install_snapshot(&self, mut rows: RestoredRows) {
        if let Ok(mut inner) = self.inner.write() {
            rows.0.kind = inner.kind;
            *inner = rows.0;
        }
    }

    /// 恢复时优先使用显式显示名，未存储时退回路径末段。
    pub fn import_records(&self, recs: &[NameRecord]) {
        if recs.is_empty() {
            return;
        }
        if let Ok(mut inner) = self.inner.write() {
            inner.docs.reserve(recs.len());
            inner.by_path.reserve(recs.len());
            for r in recs {
                inner.import_record(r);
            }
        }
    }
}

// ---------------------------------------------------------------- 测试

#[cfg(test)]
mod tests {
    use super::*;

    fn rec(path: &str, size: i64, mtime: i64) -> NameRecord {
        NameRecord {
            path: path.into(),
            display: None,
            size,
            mtime,
        }
    }

    #[test]
    fn add_search_and_ordering() {
        let idx = NameIndex::new("file");
        idx.add("/x/longer_name.txt", 1, 100);
        idx.add("/x/短.txt", 2, 300);
        idx.add("/x/mid_name.txt", 3, 200);
        let (hits, total) = idx.search_all("name", 0);
        assert_eq!(total, 2);
        // 名称更短优先：mid_name(12) < longer_name(15)
        assert_eq!(hits[0].name, "mid_name.txt");
        assert_eq!(hits[1].name, "longer_name.txt");
        assert_eq!(hits[0].matched, "name");
        assert_eq!(hits[0].kind, "file");
    }

    #[test]
    fn ordering_same_length_prefers_newer_mtime() {
        let idx = NameIndex::new("file");
        idx.add("/x/a.txt", 1, 100);
        idx.add("/x/b.txt", 1, 200);
        let (hits, _) = idx.search_all(".txt", 0);
        assert_eq!(hits[0].name, "b.txt", "同长取 mtime 更新者");
    }

    #[test]
    fn case_insensitive_substring() {
        let idx = NameIndex::new("file");
        idx.add("/x/Report.PDF", 1, 1);
        assert_eq!(idx.search_all("report", 0).1, 1);
        assert_eq!(idx.search_all("PDF", 0).1, 1);
        // 中文 bigram
        idx.add("/x/会议纪要.docx", 1, 1);
        assert_eq!(idx.search_all("会议", 0).1, 1);
        assert_eq!(idx.search_all("议纪", 0).1, 1, "跨字符 bigram 命中");
        assert_eq!(idx.search_all("会要", 0).1, 0, "非连续子串不命中");
    }

    #[test]
    fn single_char_query_scans_all() {
        let idx = NameIndex::new("file");
        idx.add("/x/a.txt", 1, 1);
        idx.add("/x/ba.txt", 1, 1);
        assert_eq!(idx.search_all("a", 0).1, 2);
        assert_eq!(idx.search_all("中", 0).1, 0);
        idx.add("/x/中文.txt", 1, 1);
        assert_eq!(idx.search_all("文", 0).1, 1);
    }

    #[test]
    fn dedupe_same_path_replaces_old() {
        let idx = NameIndex::new("file");
        idx.add("/x/report.docx", 1, 1);
        idx.add("/x/report.docx", 2, 9); // 同路径重复加入
        assert_eq!(idx.count(), 1);
        let (hits, _) = idx.search_all("report", 0);
        assert_eq!(hits[0].size, 2);
        assert_eq!(hits[0].mtime, 9);
    }

    #[test]
    fn dense_postings_handle_repeated_pairs_deletion_and_sparse_growth() {
        let mut p = Posting::default();
        for id in 0..256 {
            p.insert(id, 256);
            p.insert(id, 256);
        }
        assert!(matches!(p, Posting::Dense { .. }));
        assert_eq!(p.len(), 256);
        for id in (0..256).step_by(2) {
            p.remove(id);
            p.remove(id);
        }
        let mut actual = HashSet::new();
        p.visit(|id| {
            actual.insert(id);
        });
        assert_eq!(actual, (1..256).step_by(2).collect());
        p.insert(500_000, 500_001);
        assert!(matches!(p, Posting::Sparse(_)));
        assert_eq!(p.len(), 129);
    }

    #[test]
    fn aborted_scan_marks_cannot_protect_missing_files_in_next_scan() {
        let idx = NameIndex::new("file");
        idx.add("/x/keep", 1, 2);
        idx.begin_scan();
        idx.scan_batch([("/x/aborted", 1, 2)].into_iter());
        idx.begin_scan();
        idx.scan_batch([("/x/keep", 3, 4)].into_iter());
        assert_eq!(idx.prune_unseen(false), 1);
        assert!(idx.search("aborted", 1).is_empty());
        assert_eq!(idx.search("keep", 1)[0].size, 3);
    }

    #[test]
    fn reused_ids_do_not_leak_old_grams_or_disturb_tied_pages() {
        let idx = NameIndex::new("file");
        for n in (0..100).rev() {
            idx.add_named(&format!("/{n:02}"), "aaaa", 1, 1);
        }
        for n in 0..100 {
            let path = format!("/{n:02}");
            assert!(idx.remove_path(&path));
            idx.add_named(&path, "报告", 1, 1);
        }
        assert_eq!(idx.inner.read().unwrap().docs.len(), 100);
        assert_eq!(idx.search_all("aa", 5).1, 0);
        assert_eq!(idx.search_all("报告", 5).1, 100);
        let mut req = PageRequest::original(7);
        for start in (0..100).step_by(7) {
            req.offset = start;
            let page = idx.search_page(None, "报告", &HitFilter::default(), &req);
            for (i, hit) in page.hits.iter().enumerate() {
                assert_eq!(hit.path, format!("/{:02}", start + i));
            }
        }
    }

    #[test]
    fn lookup_batch_and_remove() {
        let idx = NameIndex::new("file");
        idx.add("/x/a.txt", 11, 111);
        idx.add("/x/b.txt", 22, 222);
        let (sizes, mtimes, found) = idx.lookup_batch(&["/x/a.txt".into(), "/x/none".into()]);
        assert_eq!(sizes, vec![11, 0]);
        assert_eq!(mtimes, vec![111, 0]);
        assert_eq!(found, vec![true, false]);
        assert!(idx.remove_path("/x/a.txt"));
        assert!(!idx.remove_path("/x/a.txt"));
        assert_eq!(idx.count(), 1);
    }

    #[test]
    fn remove_except_keeps_seen() {
        let idx = NameIndex::new("file");
        for p in ["/x/a", "/x/b", "/x/c"] {
            idx.add(p, 1, 1);
        }
        let seen: HashSet<String> = ["/x/a".to_string(), "/x/c".to_string()].into();
        let removed = idx.remove_except(&seen);
        assert_eq!(removed.len(), 1);
        assert_eq!(removed[0], "/x/b");
        assert_eq!(idx.count(), 2);
    }

    #[test]
    fn add_named_supports_uri_paths() {
        let idx = NameIndex::new("folder");
        idx.add_named("content://com.android.providers/term", "自定义名", 0, 5);
        let (hits, total) = idx.search_all("自定义", 0);
        assert_eq!(total, 1);
        assert_eq!(hits[0].kind, "folder");
    }

    #[test]
    fn add_batch_single_lock_same_semantics() {
        let idx = NameIndex::new("file");
        idx.add_batch(&[
            rec("/x/one.txt", 1, 1),
            rec("/x/two.txt", 2, 2),
            rec("/x/one.txt", 3, 3), // 批内重复：后者胜
        ]);
        assert_eq!(idx.count(), 2);
        let (sizes, _, _) = idx.lookup_batch(&["/x/one.txt".into()]);
        assert_eq!(sizes[0], 3);
    }

    #[test]
    fn reset_clears_everything() {
        let idx = NameIndex::new("file");
        idx.add("/x/a.txt", 1, 1);
        idx.reset();
        assert_eq!(idx.count(), 0);
        assert_eq!(idx.search_all("a", 0).1, 0);
        // reset 后可继续使用
        idx.add("/x/b.txt", 1, 1);
        assert_eq!(idx.search_all("b", 0).1, 1);
    }

    #[test]
    fn snapshot_preserves_uri_names_and_accepts_old_records() {
        let src = NameIndex::new("file");
        src.add_named("content://provider/42", "纪要.pdf", 1, 9);
        let records = serde_json::to_string(&src.export_records()).unwrap();
        let dst = NameIndex::new("file");
        dst.import_records(&serde_json::from_str::<Vec<NameRecord>>(&records).unwrap());
        dst.import_records(&[serde_json::from_str(r#"{"path":"/x/纪要.txt"}"#).unwrap()]);
        assert_eq!(dst.search_all("纪要", 0).1, 2);
        assert_eq!(dst.search(".pdf", 1)[0].path, "content://provider/42");
    }

    #[test]
    fn export_import_roundtrip() {
        let src = NameIndex::new("folder");
        src.add("/d/中文目录", 7, 77);
        src.add("/d/sub2", 0, 42);
        let recs = src.export_records();
        let dst = NameIndex::new("folder");
        dst.import_records(&recs);
        assert_eq!(dst.count(), 2);
        assert_eq!(dst.search_all("中文", 0).1, 1);
        let (sizes, mtimes, _) = dst.lookup_batch(&["/d/sub2".into()]);
        assert_eq!((sizes[0], mtimes[0]), (0, 42));
    }

    #[test]
    fn empty_name_and_empty_path_ignored() {
        let idx = NameIndex::new("file");
        idx.add("/x/.hidden", 1, 1); // lower 为 ".hidden"，非空，正常入册
        assert_eq!(idx.count(), 1);
    }
}
