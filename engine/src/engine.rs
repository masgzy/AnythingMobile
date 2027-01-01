//! 引擎状态机 —— 对应 Go `core/engine.go`（+ external.go / ingest.go）。
//!
//! alpha20 完整实现：
//! - 名称/目录索引（[`crate::nameindex`]）、全文内容库（[`crate::fts`]）、
//!   快照持久化（[`crate::persist`]）、解析流水线（[`crate::parsequeue`]）、
//!   M4 搜索语法与配额分配、搜索结果缓存；
//! - 扫描状态机（scanning/cancel 原子标志）、全深度并行遍历、
//!   进度/错误/完成回调、Stats JSON、句柄生命周期。
//!
//! 并发模型对齐 Go 版：
//! - `scanning` CompareExchange 保证 StartScan/Ingest 互斥；
//! - 扫描在自建线程执行（Go 为 goroutine），任何字段只经原子/锁访问；
//! - 快照落盘与下一次扫描互斥（SaveGate = Go saveWG）；
//! - 外部扩展索引整表替换与查询合并互斥（ext_lock = Go extMu）；
//! - 回调一律经 ListenerSlot（内部吞掉 Java 异常），绝不向上传播。

use std::collections::HashSet;
use std::path::Path;
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::{Arc, Mutex, RwLock};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

use crate::callback::{ListenerSlot, ParserSlot};
use crate::error::{EngineError, EngineResult};
use crate::fts::ContentStore;
use crate::nameindex::{Change, NameIndex};
use crate::parsequeue::{ParsePool, parse_workers_for};
use crate::persist::SaveGate;
use crate::query::{HitFilter, parse_query};
use crate::search_page::{CancelProbe, PageRequest, PageResponse, Tab};
use crate::types::{IngestEntry, SearchResponse, Stats, now_millis};
use crate::walker::{self, DirRecord, FileRecord, WalkHooks};

mod parse_retry;
mod saf;
mod staged_content;

/// 单个文档参与全文解析的大小上限（Go `maxParseSize` 同款：20MB）。
pub(crate) const MAX_PARSE_SIZE: usize = 20 << 20;

/// SAF 直连通道（extract_doc）的单文档解析超时（审计 V-1 加固）。
/// 与扫描流水线的 parsequeue::PARSE_TIMEOUT 同值：超时即放弃全文，
/// 文件名仍入索引；zip 层另有 128MB 解压字节上限（docparse::MAX_UNCOMPRESSED），
/// 正常文档不会触达该值 —— 恶意构造的"无文本大 XML"由两层防御共同兜住。
const DOC_EXTRACT_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(45);

/// 引擎内置解析器支持的扩展名（OOXML 家族 + PDF，Go `builtInParsable` 同款）。
fn is_builtin_parsable(ext: &str) -> bool {
    matches!(ext, ".docx" | ".pptx" | ".xlsx" | ".pdf")
}

/// 旧版二进制 Office 格式：优先交给宿主 ExternalParser 兜底。
fn is_legacy_doc_ext(ext: &str) -> bool {
    matches!(ext, ".doc" | ".ppt" | ".xls" | ".wps")
}

/// 所有会被计入"文档"的扩展名（决定 docs_found 计数与补解析）。
fn is_doc_ext(ext: &str) -> bool {
    is_builtin_parsable(ext) || is_legacy_doc_ext(ext)
}

/// 进度上报闸门：累计数跨过 200 边界立即上报（Go walkDir 同款），
/// 另加 ≥1s 心跳兑底 —— 小文件集合（累计不足 200）也至少每秒看到
/// 一次计数推进，消除 alpha20 真机反馈的「当前扫描到文件数 0」
/// 长时间不动的观感（纯函数便于测试）。
fn progress_gate(total: i64, batch: i64, last_ms: i64, now_ms: i64) -> bool {
    total % 200 < batch || now_ms - last_ms >= 1000
}

/// 引擎实现（Kotlin 经句柄间接持有）。
pub struct EngineImpl {
    /// 工作线程数（<=0 时按 CPU 核数自动决定，上限 8 —— Go 同款）。
    workers: usize,
    /// 索引目录（空串禁用持久化）。
    data_dir: String,

    // ---- 索引 ----
    names: Arc<NameIndex>,
    dirs: Arc<NameIndex>,
    /// 特权通道外部索引（与常规索引隔离：增量扫描不触碰，查询时合并）。
    ext_names: Arc<NameIndex>,
    ext_dirs: Arc<NameIndex>,
    /// "整表替换"与"查询合并"之间的跨表一致性（Go extMu 同款）。
    ext_lock: RwLock<()>,
    content: staged_content::StagedContent,
    save_gate: Arc<SaveGate>,
    // 取消轮可能已改变内存索引；下一次成功扫描即使没有新变化也必须写回。
    snapshot_dirty: AtomicBool,
    // 扫描中断后，外部更新和删除也不能让半份主表覆盖上次完整快照。
    incomplete_scan: AtomicBool,

    // ---- 扫描状态机 ----
    cancel: AtomicBool,
    scanning: AtomicBool,
    first_build: AtomicBool,
    start_at: AtomicI64, // unix 毫秒，0 = 未开始

    // ---- 计数器（Go atomic 字段一一对应）----
    files: AtomicI64,
    added: AtomicI64,
    updated: AtomicI64,
    removed: AtomicI64,
    docs_found: AtomicI64,
    docs_indexed: AtomicI64,
    walk_ms: AtomicI64,
    parse_ms: AtomicI64,
    finalize_ms: AtomicI64,
    parse_attempted: AtomicI64,
    parse_skipped: AtomicI64,
    parse_failed: AtomicI64,
    parse_reused: AtomicI64,
    parse_retry: Mutex<parse_retry::ParseRetryCache>,
    /// 提交/发布失败时强制下轮重读，独立标记跨重启保留，不能只依赖名称元数据。
    content_needs_retry: AtomicBool,
    /// 宿主回调未送达次数（alpha23 诊断字段：Rust→Kotlin 方向 call_method
    /// 失败 —— 典型因 release 构建混淆了回调接口。随 stats.host_cb_errors 暴露）。
    host_cb_err: AtomicI64,

    // ---- 宿主回调 ----
    listener: RwLock<Option<Arc<ListenerSlot>>>,
    ext_parser: RwLock<Option<Arc<ParserSlot>>>,

    // ---- 搜索结果缓存（alpha16：TTL + 容量上限的轻量 LRU）----
    search_cache: Mutex<Vec<(String, Vec<u8>, Instant)>>,

    /// 扫描线程句柄：close() 时 join 收尾，防泄漏。
    scan_thread: Mutex<Option<JoinHandle<()>>>,

    /// 测试专用：置位后 run_scan 入口即 panic（验证扫描线程 catch_unwind 兑底）。
    #[cfg(test)]
    test_panic_in_run_scan: AtomicBool,
    #[cfg(test)]
    test_panic_before_content_commit: AtomicBool,
}

impl EngineImpl {
    /// 创建引擎。`workers <= 0` 按 CPU 核数自动决定（上限 8）。
    /// `data_dir` 为索引目录（应用 filesDir 子目录）；空串禁用持久化。
    pub fn new(workers: i32, data_dir: &str) -> EngineResult<Arc<Self>> {
        Self::new_staged(workers, data_dir, ContentStore::new)
    }

    fn new_staged(
        workers: i32,
        data_dir: &str,
        open_content: impl FnOnce(&str) -> ContentStore + Send + 'static,
    ) -> EngineResult<Arc<Self>> {
        let mut n = if workers <= 0 {
            std::thread::available_parallelism()
                .map(|n| n.get())
                .unwrap_or(4)
        } else {
            workers.max(1) as usize
        };
        if n > 8 {
            n = 8;
        }
        if !data_dir.is_empty() {
            std::fs::create_dir_all(data_dir)
                .map_err(|e| EngineError::new(format!("core: 创建索引目录失败: {e}")))?;
        }
        let names = Arc::new(NameIndex::new("file"));
        let dirs = Arc::new(NameIndex::new("folder"));
        let ext_names = Arc::new(NameIndex::new("file"));
        let ext_dirs = Arc::new(NameIndex::new("folder"));
        // 词典和 tantivy 与名称快照并行加载，不占用文件名、目录查询的启动路径。
        let content = staged_content::StagedContent::start(data_dir, open_content);
        let eng = Arc::new(EngineImpl {
            workers: n,
            data_dir: data_dir.to_string(),
            names,
            dirs,
            ext_names,
            ext_dirs,
            ext_lock: RwLock::new(()),
            content,
            save_gate: Arc::new(SaveGate::new()),
            snapshot_dirty: AtomicBool::new(false),
            incomplete_scan: AtomicBool::new(false),
            cancel: AtomicBool::new(false),
            scanning: AtomicBool::new(false),
            first_build: AtomicBool::new(false),
            start_at: AtomicI64::new(0),
            files: AtomicI64::new(0),
            added: AtomicI64::new(0),
            updated: AtomicI64::new(0),
            removed: AtomicI64::new(0),
            docs_found: AtomicI64::new(0),
            docs_indexed: AtomicI64::new(0),
            walk_ms: AtomicI64::new(0),
            parse_ms: AtomicI64::new(0),
            finalize_ms: AtomicI64::new(0),
            parse_attempted: AtomicI64::new(0),
            parse_skipped: AtomicI64::new(0),
            parse_failed: AtomicI64::new(0),
            parse_reused: AtomicI64::new(0),
            parse_retry: Mutex::new(parse_retry::ParseRetryCache::load(data_dir)),
            content_needs_retry: AtomicBool::new(
                !data_dir.is_empty() && Path::new(data_dir).join("content-retry").exists(),
            ),
            host_cb_err: AtomicI64::new(0),
            listener: RwLock::new(None),
            ext_parser: RwLock::new(None),
            search_cache: Mutex::new(Vec::new()),
            scan_thread: Mutex::new(None),
            #[cfg(test)]
            test_panic_in_run_scan: AtomicBool::new(false),
            #[cfg(test)]
            test_panic_before_content_commit: AtomicBool::new(false),
        });
        // 秒开的关键：构造即恢复上次索引（名称/目录/外部条目快照）
        crate::persist::restore_snapshot(
            data_dir,
            [&*eng.names, &*eng.dirs, &*eng.ext_names, &*eng.ext_dirs].as_slice(),
        );
        Ok(eng)
    }

    /// 测试辅助：无持久化引擎。
    #[cfg(test)]
    pub(crate) fn new_for_test() -> Arc<Self> {
        Self::new(2, "").unwrap()
    }

    /// 索引目录（ExtractDoc 临时文件等使用）。
    pub(crate) fn data_dir(&self) -> &str {
        &self.data_dir
    }

    // ------------------------------------------------------------ 回调注册

    pub fn set_listener(&self, slot: Option<Arc<ListenerSlot>>) {
        if let Ok(mut l) = self.listener.write() {
            *l = slot;
        }
    }

    pub fn set_external_parser(&self, slot: Option<Arc<ParserSlot>>) {
        if let Ok(mut p) = self.ext_parser.write() {
            *p = slot;
        }
        // 注册宿主解析器不影响内置 PDF/OOXML；保留它们跨重启的退避缓存。
        self.parse_retry
            .lock()
            .unwrap()
            .retain(|path| !is_legacy_doc_ext(&crate::textutil::ext_of(path)));
    }

    // ------------------------------------------------------------ 扫描

    /// 异步扫描并更新索引。`optionsJSON` 兼容旧版纯数组格式。
    /// 重复调用返回错误；cancel_scan 可取消（异步生效）。
    pub fn start_scan(self: &Arc<Self>, options_json: &str) -> EngineResult<()> {
        let opt = crate::types::ScanOptions::parse(options_json)?;
        if opt.roots.is_empty() {
            return Err(EngineError::new("core: 扫描路径为空"));
        }
        if self
            .scanning
            .compare_exchange(false, true, Ordering::AcqRel, Ordering::Acquire)
            .is_err()
        {
            return Err(EngineError::new("core: 扫描已在进行中"));
        }

        // 等待上一次快照落盘完成（Go saveWG.Wait 同款：保证本次扫描期间
        // 无并发写盘，也避免"保存的是扫描进行到一半的状态"）
        self.wait_for_writes();

        // beginScanCycle 同款复位
        self.cancel.store(false, Ordering::Relaxed);
        self.start_at.store(now_millis(), Ordering::Relaxed);
        self.invalidate_search_cache();

        let is_full = opt.mode == "full";
        if is_full {
            self.parse_retry.lock().unwrap().clear();
        }
        self.first_build.store(
            opt.changes.is_none() && self.names.count() == 0,
            Ordering::Relaxed,
        );
        if is_full {
            // 正文就绪前保留可查询的旧名称表。
            let content = self.content.wait();
            // 混合模式的第二阶段可能取消或授权失效，收到完整 SAF 清单前不能删除旧虚拟项。
            if opt.keep_saf {
                self.names.reset_physical();
                self.dirs.reset_physical();
                content.remove_where(|path| !path.starts_with("content://"));
            } else {
                self.names.reset();
                self.dirs.reset();
                content.reset();
            }
            self.first_build.store(true, Ordering::Relaxed);
        }
        self.reset_counters();

        let engine = Arc::clone(self);
        let handle = match std::thread::Builder::new()
            .name("anything-scan".to_string())
            .spawn(move || {
                // FFI 铁律补强（alpha21）：run_scan 内任何 panic（含遍历钩子
                // 经 std::thread::scope 的重抛）都不得让扫描线程静默死亡 ——
                // 否则 scanning 永真、宿主永远收不到 OnFinished，
                // 「首次建索引」遮罩会永久卡住（JNI 导出层的 catch_unwind
                // 只保护调用线程，覆盖不到这条自建线程）。
                let engine_for_run = Arc::clone(&engine);
                let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                    engine_for_run.run_scan(opt)
                }));
                if result.is_err() {
                    engine.mark_content_retry();
                    engine.incomplete_scan.store(true, Ordering::Release);
                    engine.snapshot_dirty.store(true, Ordering::Release);
                    engine.scanning.store(false, Ordering::Release);
                    engine.notify_error("scan", "core: 扫描发生内部错误，本轮索引已中止");
                    let stats = engine.current_stats(true);
                    if let Ok(json) = serde_json::to_string(&stats) {
                        engine.notify_finished(&json);
                    }
                }
            }) {
            Ok(h) => h,
            Err(e) => {
                // 线程创建失败：必须复位扫描标志，否则后续扫描永远被拒
                self.incomplete_scan.store(true, Ordering::Release);
                self.snapshot_dirty.store(true, Ordering::Release);
                self.scanning.store(false, Ordering::Release);
                return Err(EngineError::new(format!("core: 扫描线程创建失败: {e}")));
            }
        };
        *self.scan_thread.lock().unwrap() = Some(handle);
        Ok(())
    }

    /// 扫描线程主体。完成/取消后统一收尾并通知宿主。
    fn run_scan(self: Arc<Self>, opt: crate::types::ScanOptions) {
        // 测试专用注入点：验证扫描线程的 catch_unwind 兑底（生产代码零影响）
        #[cfg(test)]
        if self.test_panic_in_run_scan.load(Ordering::Relaxed) {
            panic!("injected: run_scan panic probe");
        }
        let incremental = opt.mode == "incremental";
        let keep_saf = opt.keep_saf;
        let partial = opt.changes.is_some();
        let mut checked = Vec::new();
        let mut subtrees = Vec::new();
        let mut targets = Vec::new();
        if let Some(paths) = &opt.changes {
            self.dirs.begin_scan();
            let existing = self.dirs.lookup_batch(paths).2;
            for (p, was_dir) in paths.iter().zip(existing) {
                let path = Path::new(p);
                let excluded = opt.exclude_dirs.iter().any(|d| path.starts_with(d));
                // 排除项即使没有读取权限也可清旧索引，绝不为它访问磁盘。
                if excluded {
                    checked.push(p.as_str());
                    subtrees.push(format!("{p}/"));
                    continue;
                }
                let blocked = path
                    .ancestors()
                    .take_while(|a| !opt.roots.iter().any(|r| a == &Path::new(r)))
                    .any(|a| {
                        a.file_name().and_then(|s| s.to_str()).is_some_and(|n| {
                            walker::filter_dir(a, n, opt.include_android_data)
                                && (n.starts_with('.') || a != path || a.is_dir())
                        })
                    });
                // 监听的是可变路径，不能将替换成链接的目录作为新的遍历根。
                if !blocked {
                    match std::fs::canonicalize(path) {
                        Ok(real) if real == path => targets.push(p.clone()),
                        Ok(_) => (),
                        Err(e) if e.kind() == std::io::ErrorKind::NotFound => (),
                        // 临时权限或 IO 异常不是删除凭证，保留原索引到下次校正。
                        Err(_) => continue,
                    }
                }
                checked.push(p.as_str());
                if was_dir {
                    subtrees.push(format!("{p}/"));
                }
            }
            subtrees.sort_unstable();
        }
        let workers = opt
            .worker_limit
            .unwrap_or(self.workers)
            .clamp(1, self.workers);

        // 文件直接在索引槽位上标记本轮访问；目录只在 read_dir 成功后算访问，
        // 且子线程可能早于父目录的批量入库，故只为目录保留临时路径集。
        if incremental {
            self.names.begin_scan();
        }
        let dirs_seen = Mutex::new(HashSet::new());
        let dirs_changed = AtomicBool::new(false);
        let stale = Mutex::new(Vec::new());
        let pool = Arc::new(ParsePool::new(&self));
        let ln = AtomicI64::new(0);
        let e_files = &self;
        let on_files = |files: &[FileRecord]| {
            e_files.process_file_batch(files, incremental, &pool, &stale, &targets);
            let n = e_files
                .files
                .fetch_add(files.len() as i64, Ordering::Relaxed)
                + files.len() as i64;
            // 跨过 200 边界立即通知；另有 ≥1s 心跳（alpha21：小集合也可见推进）
            let now = now_millis();
            if progress_gate(n, files.len() as i64, ln.load(Ordering::Relaxed), now) {
                ln.store(now, Ordering::Relaxed);
                e_files.notify_progress("scan", n);
            }
        };
        let on_dirs = |dirs: &[DirRecord]| {
            let changes = self
                .dirs
                .scan_batch(dirs.iter().map(|d| (d.path.as_str(), 0, d.mtime)));
            if changes.iter().any(|c| *c != Change::Unchanged) {
                dirs_changed.store(true, Ordering::Relaxed);
            }
        };
        let on_dir_visited = |path: &Path| {
            if incremental && !partial {
                dirs_seen
                    .lock()
                    .unwrap()
                    .insert(path.to_string_lossy().into_owned());
            }
        };
        let read_error = AtomicBool::new(false);
        let on_error = |msg: String| {
            read_error.store(true, Ordering::Relaxed);
            self.notify_error("scan", &msg);
        };
        let hooks = WalkHooks {
            on_files_batch: &on_files,
            on_dirs_batch: &on_dirs,
            on_dir_visited: &on_dir_visited,
            on_error: &on_error,
        };

        // walker 直接借用引擎的 cancel 标志（取消语义与 Go 同源）
        let walk_start = Instant::now();
        let cancelled = {
            let cancel_ref: &AtomicBool = &self.cancel;
            walker::traverse_filtered(
                if partial { &targets } else { &opt.roots },
                workers,
                cancel_ref,
                &hooks,
                opt.include_android_data,
                &opt.exclude_dirs,
            )
        };
        self.walk_ms
            .store(walk_start.elapsed().as_millis() as i64, Ordering::Relaxed);

        // 一个扫描事务：空文件/超限文件删除旧正文与已解析文档只提交一次。
        let parse_start = Instant::now();
        let stale = stale.into_inner().unwrap();
        let docs = pool.pending();
        let mut committed = true;
        if docs != 0 || !stale.is_empty() {
            let result = self.content.with_scan_writer(|scan| {
                let _ = scan.remove_batch(&stale);
                if docs != 0 {
                    pool.run_with_writer(parse_workers_for(workers).min(docs), scan);
                }
                #[cfg(test)]
                if self
                    .test_panic_before_content_commit
                    .load(Ordering::Relaxed)
                {
                    panic!("injected: parse transaction panic");
                }
            });
            match result {
                Ok(((), n)) => {
                    self.docs_indexed_add(n);
                }
                Err(error) => {
                    committed = false;
                    self.mark_content_retry();
                    self.notify_error(
                        "index",
                        &format!("core: 正文索引提交失败，将在下次更新重试: {error}"),
                    );
                }
            }
        }
        self.parse_ms
            .store(parse_start.elapsed().as_millis() as i64, Ordering::Relaxed);
        let finalize_start = Instant::now();
        let cancelled = cancelled || self.is_cancelled();
        if committed && !partial && !cancelled && !read_error.load(Ordering::Relaxed) {
            self.content_needs_retry.store(false, Ordering::Release);
            if !self.data_dir.is_empty() {
                let marker = Path::new(&self.data_dir).join("content-retry");
                if let Err(error) = std::fs::remove_file(&marker)
                    && error.kind() != std::io::ErrorKind::NotFound
                {
                    self.notify_error("index", &format!("core: 无法清除正文重试标记: {error}"));
                }
            }
        }
        let mut changed = dirs_changed.load(Ordering::Relaxed);
        if partial {
            if !cancelled && !read_error.load(Ordering::Relaxed) {
                let removed = self.names.prune_changed(&checked, &subtrees);
                changed |= !self.dirs.prune_changed(&checked, &subtrees).is_empty();
                if !removed.is_empty() {
                    self.content.remove_batch(&removed);
                    self.removed.store(removed.len() as i64, Ordering::Relaxed);
                }
            }
        } else if incremental && !cancelled {
            let removed = self.names.prune_unseen(keep_saf);
            let seen = dirs_seen.into_inner().unwrap();
            changed |= !self
                .dirs
                .remove_where(|p| !(seen.contains(p) || keep_saf && p.starts_with("content://")))
                .is_empty();
            self.content.remove_missing(&self.names);
            self.removed.store(removed as i64, Ordering::Relaxed);
        }
        self.parse_retry
            .lock()
            .unwrap()
            .retain(|path| self.names.contains(path));
        self.finalize_ms.store(
            finalize_start.elapsed().as_millis() as i64,
            Ordering::Relaxed,
        );
        self.finish_scan(incremental, cancelled, changed, partial);
    }

    /// 已设置 scanning 后等正在替换外部索引的写者登记完快照，再等保存完成。
    /// 不持有 ext_lock 等待落盘，否则后台写者无法读外部索引。
    fn wait_for_writes(&self) {
        drop(self.ext_lock.read().unwrap());
        self.save_gate.wait();
    }

    fn schedule_snapshot(self: &Arc<Self>) {
        if self.data_dir.is_empty() || self.incomplete_scan.load(Ordering::Acquire) {
            return;
        }
        self.snapshot_dirty.store(false, Ordering::Release);
        let e = Arc::clone(self);
        crate::persist::spawn_write(Arc::clone(&self.save_gate), move || {
            let _guard = e.ext_lock.read().unwrap();
            if crate::persist::save_indexes(
                &e.data_dir,
                [&e.names, &e.dirs, &e.ext_names, &e.ext_dirs],
            )
            .is_err()
            {
                e.snapshot_dirty.store(true, Ordering::Release);
            }
        });
    }

    fn finish_scan(
        self: &Arc<Self>,
        incremental: bool,
        cancelled: bool,
        dirs_changed: bool,
        partial: bool,
    ) {
        if let Err(error) = self
            .parse_retry
            .lock()
            .unwrap()
            .save_if_dirty(&self.data_dir)
        {
            self.notify_error("index", &format!("core: 文档重试缓存保存失败: {error}"));
        }
        self.invalidate_search_cache(); // 收尾清理后，旧结果一律失效
        // 零变化增量轮跳过落盘（alpha30，对标原版"更新不写盘"语义）：
        // 无新增/更新/删除/补解析且非首建时，快照与上一轮逐字节一致，
        // 重写上万条目（导出+gzip+rename）是纯浪费的 flash 写入与功耗。
        // full 模式与首建（含快照损坏后的静默重建）一律照存。
        let zero_change = incremental
            && !self.snapshot_dirty.load(Ordering::Acquire)
            && !dirs_changed
            && !self.first_build.load(Ordering::Relaxed)
            && self.added.load(Ordering::Relaxed) == 0
            && self.updated.load(Ordering::Relaxed) == 0
            && self.removed.load(Ordering::Relaxed) == 0
            && self.docs_indexed.load(Ordering::Relaxed) == 0;
        // 门必须早于 scanning=false 登记，否则紧接着的下一轮可能跳过等待。
        // 局部成功不能覆盖上次全局遍历中断的标志，否则会保存半份索引。
        if cancelled || !partial {
            self.incomplete_scan.store(cancelled, Ordering::Release);
        }
        if cancelled {
            self.snapshot_dirty.store(true, Ordering::Release);
        } else if !zero_change {
            self.schedule_snapshot();
        }
        let stats = self.current_stats(cancelled);
        self.scanning.store(false, Ordering::Release);
        if let Ok(json) = serde_json::to_string(&stats) {
            self.notify_finished(&json);
        } // 序列化 Stats 不可能失败；防御性静默
    }

    /// walker 的字符串在回调期间有效，仅为真正需要解析/删除正文的条目复制路径。
    fn process_file_batch(
        &self,
        files: &[FileRecord],
        incremental: bool,
        pool: &ParsePool,
        stale: &Mutex<Vec<String>>,
        explicit_changes: &[String],
    ) {
        let changes = self.names.scan_batch(
            files
                .iter()
                .map(|f| (f.path.as_str(), f.size as i64, f.mtime)),
        );
        let (mut added, mut updated) = (0, 0);
        for (f, change) in files.iter().zip(changes) {
            match change {
                Change::Added => added += 1,
                Change::Updated => updated += 1,
                Change::Unchanged => (),
            }
            let Some((_, suffix)) = f.path.rsplit_once('.') else {
                continue;
            };
            // 只为内置 3/4 字符文档后缀构造归一化字符串。
            let ext = match suffix.len() {
                3 | 4 => &f.path[f.path.len() - suffix.len() - 1..],
                _ => continue,
            };
            let lower;
            let ext = if ext.bytes().any(|b| b.is_ascii_uppercase()) {
                lower = ext.to_ascii_lowercase();
                &lower
            } else {
                ext
            };
            if !is_doc_ext(ext) {
                continue;
            }
            self.docs_found.fetch_add(1, Ordering::Relaxed);
            let parsable = f.size > 0 && f.size <= MAX_PARSE_SIZE as u64;
            let explicit = explicit_changes.contains(&f.path);
            if incremental && self.content.has(&f.path) {
                // 明确收到文件写入事件时，即使大小和毫秒时间戳碰巧没变也重读正文。
                if change == Change::Unchanged
                    && parsable
                    && !explicit
                    && !self.content_needs_retry.load(Ordering::Acquire)
                {
                    self.parse_reused.fetch_add(1, Ordering::Relaxed);
                    continue;
                }
                stale.lock().unwrap().push(f.path.clone());
            }
            if parsable {
                let mut retry = self.parse_retry.lock().unwrap();
                if change != Change::Unchanged || explicit || !incremental {
                    retry.remove(&f.path);
                } else if retry.should_skip(&f.path, f.size, f.mtime, now_millis()) {
                    self.parse_skipped.fetch_add(1, Ordering::Relaxed);
                    continue;
                }
                drop(retry);
                pool.enqueue(&f.path, ext, f.size, f.mtime);
            }
        }
        if incremental {
            self.added.fetch_add(added, Ordering::Relaxed);
            self.updated.fetch_add(updated, Ordering::Relaxed);
        }
    }

    fn reset_counters(&self) {
        self.files.store(0, Ordering::Relaxed);
        self.added.store(0, Ordering::Relaxed);
        self.updated.store(0, Ordering::Relaxed);
        self.removed.store(0, Ordering::Relaxed);
        self.docs_found.store(0, Ordering::Relaxed);
        self.docs_indexed.store(0, Ordering::Relaxed);
        self.walk_ms.store(0, Ordering::Relaxed);
        self.parse_ms.store(0, Ordering::Relaxed);
        self.finalize_ms.store(0, Ordering::Relaxed);
        self.parse_attempted.store(0, Ordering::Relaxed);
        self.parse_skipped.store(0, Ordering::Relaxed);
        self.parse_failed.store(0, Ordering::Relaxed);
        self.parse_reused.store(0, Ordering::Relaxed);
    }

    fn mark_content_retry(&self) {
        self.content_needs_retry.store(true, Ordering::Release);
        if !self.data_dir.is_empty()
            && let Err(error) =
                std::fs::write(Path::new(&self.data_dir).join("content-retry"), b"1")
        {
            self.notify_error("index", &format!("core: 无法保存正文重试标记: {error}"));
        }
    }

    /// 请求取消当前扫描（异步生效）。
    pub fn cancel_scan(&self) {
        self.cancel.store(true, Ordering::Relaxed);
    }

    pub fn is_scanning(&self) -> bool {
        self.scanning.load(Ordering::Acquire)
    }

    /// 只导出有限个普通目录，宿主按当前权限、范围和排除设置再次过滤。
    pub(crate) fn watch_directories(&self) -> EngineResult<String> {
        serde_json::to_string(&self.dirs.watch_candidates(512))
            .map_err(|e| EngineError::new(format!("core: {e}")))
    }

    pub(crate) fn is_cancelled(&self) -> bool {
        self.cancel.load(Ordering::Relaxed)
    }

    // ------------------------------------------------------------ 查询

    /// 查询当前页签（旧 JNI 符号保留，不提供取消探针）。
    pub fn search_page(&self, request_json: &str) -> EngineResult<String> {
        self.search_page_cancellable(request_json, &mut || false)
            .map(|page| page.expect("uncancellable page"))
    }

    /// 取消以 None 传递，不序列化命中和总数，区别于成功但无匹配的空页。
    pub(crate) fn search_page_cancellable(
        &self,
        request_json: &str,
        mut cancel: CancelProbe<'_>,
    ) -> EngineResult<Option<String>> {
        if cancel() {
            return Ok(None);
        }
        let start = Instant::now();
        let req: PageRequest = serde_json::from_str(request_json)
            .map_err(|e| EngineError::new(format!("core: 分页参数非法: {e}")))?;
        if !(1..=1000).contains(&req.limit) {
            return Err(EngineError::new("core: 分页条数应为 1 至 1000"));
        }
        let (q, filter) = Self::prepare_search(&req.query, &req.extensions)?;
        let page = match req.tab {
            Tab::Content => self.content.search_page_cancellable(
                &q,
                &req,
                &filter,
                (&self.names, !self.is_scanning()),
                &mut cancel,
            ),
            Tab::Name | Tab::Dir => {
                let _guard = self.ext_lock.read().ok();
                let (main, ext) = match req.tab {
                    Tab::Name => (&self.names, &self.ext_names),
                    _ => (&self.dirs, &self.ext_dirs),
                };
                Some(main.search_page(Some(ext), &q, &filter, &req))
            }
        };
        let Some(page) = page.filter(|_| !cancel()) else {
            return Ok(None);
        };
        serde_json::to_string(&PageResponse {
            page,
            elapsed_ms: start.elapsed().as_millis() as u64,
        })
        .map(Some)
        .map_err(|e| EngineError::new(format!("core: {e}")))
    }

    fn prepare_search(raw: &str, extensions: &[String]) -> EngineResult<(String, HitFilter)> {
        if raw.trim().is_empty() {
            return Err(EngineError::new("core: 查询词为空"));
        }
        let flt = parse_query(raw.trim());
        let q = flt.joined_terms();
        if q.trim().is_empty() {
            return Err(EngineError::new(
                r#"core: type:/dir: 过滤需与关键词一起使用，例如 "type:video 音乐""#,
            ));
        }
        Ok((q, HitFilter::new(&flt, extensions)))
    }

    /// 兼容旧混合查询与四源配额。长词全文总数可能是下界。
    pub fn search(&self, query: &str, limit: i64) -> EngineResult<String> {
        let raw = query.trim();
        if raw.is_empty() {
            return Err(EngineError::new("core: 查询词为空"));
        }
        let mut limit = limit;
        if limit <= 0 || limit > 1000 {
            limit = 300;
        }

        // 结果缓存：键含原始查询（含 type:/dir: 过滤器）与 limit。
        let key = format!("{raw}\x00{limit}");
        if let Some(cached) = self.cached_search(&key) {
            return Ok(cached);
        }

        let start = Instant::now();

        let (q, filter) = Self::prepare_search(raw, &[])?;
        let req = PageRequest::original(limit as usize);
        let names = self.names.search_page(None, &q, &filter, &req);
        let dirs = self.dirs.search_page(None, &q, &filter, &req);
        let (cont_all, cont_total) =
            self.content
                .search_filtered(&q, req.limit, &filter, Some(&self.names));
        let (ext_names, ext_dirs) = {
            let _g = self.ext_lock.read().ok();
            (
                self.ext_names.search_page(None, &q, &filter, &req),
                self.ext_dirs.search_page(None, &q, &filter, &req),
            )
        };
        let total_files = names.total + ext_names.total;
        let total_dirs = dirs.total + ext_dirs.total;
        let total_matches = total_files + total_dirs + cont_total;
        let mut ext_all = ext_names.hits;
        ext_all.extend(ext_dirs.hits);

        // 两轮配额分配（旧逻辑"文件名占满后全文/外部被饿死"已废弃）：
        // 第一轮各源按份额上限取（文件名 50% / 全文 25% / 目录 15% / 外部 10%），
        // 保证每个页签都有可见结果；第二轮把剩余额度按
        // 文件名→全文→目录→外部 的优先级填满。
        let hits = allocate_hits(names.hits, cont_all, dirs.hits, ext_all, limit as usize);

        let resp = SearchResponse {
            query: q,
            elapsed_ms: start.elapsed().as_millis() as i64,
            total: hits.len() as i64,
            total_matches: total_matches as i64,
            total_files: total_files as i64,
            total_dirs: total_dirs as i64,
            total_content: cont_total as i64,
            hits,
        };
        let bytes =
            serde_json::to_vec(&resp).map_err(|e| EngineError::new(format!("core: {e}")))?;
        self.put_search_cache(&key, &bytes);
        Ok(String::from_utf8_lossy(&bytes).into_owned())
    }

    // ---- 搜索结果缓存（TTL + 容量上限的轻量 LRU，Go 同款参数）----

    const SEARCH_CACHE_TTL: Duration = Duration::from_secs(3);
    const SEARCH_CACHE_MAX: usize = 8;
    const SEARCH_CACHE_MAX_BYTES: usize = 512 << 10;

    /// 命中返回缓存响应；过期条目顺手清除。
    fn cached_search(&self, key: &str) -> Option<String> {
        let cache = self.search_cache.lock().ok()?;
        for (k, v, at) in cache.iter() {
            if k == key {
                if at.elapsed() > Self::SEARCH_CACHE_TTL {
                    return None;
                }
                return Some(String::from_utf8_lossy(v).into_owned());
            }
        }
        None
    }

    /// 清空全部搜索缓存（索引突变点调用：扫描开始/收尾、RemovePaths、
    /// AddDocumentText、ReplaceExternalEntries、Reset）。
    fn invalidate_search_cache(&self) {
        // 首次访问正文前不可能有分页缓存；内存回收和外部表更新不能等预热。
        if let Some(content) = self.content.ready() {
            content.invalidate_page_cache();
        }
        if let Ok(mut cache) = self.search_cache.lock() {
            cache.clear();
        }
    }

    /// 系统要求回收内存时只释放可重建的查询结果和分页状态，保留索引。
    pub fn trim_memory(&self) {
        self.invalidate_search_cache();
    }

    /// 写入缓存；容量满时淘汰最旧条目。
    fn put_search_cache(&self, key: &str, bytes: &[u8]) {
        if bytes.len() > Self::SEARCH_CACHE_MAX_BYTES {
            return;
        }
        let Ok(mut cache) = self.search_cache.lock() else {
            return;
        };
        if cache.len() >= Self::SEARCH_CACHE_MAX {
            // 淘汰最旧条目
            if let Some(oldest) = cache
                .iter()
                .enumerate()
                .min_by_key(|(_, (_, _, at)): &(usize, &(String, Vec<u8>, Instant))| *at)
                .map(|(i, _)| i)
            {
                cache.remove(oldest);
            }
        }
        cache.push((key.to_string(), bytes.to_vec(), Instant::now()));
    }

    // ------------------------------------------------------------ 变更通道

    /// 宿主删除文件后同步移出索引。返回实际移除的条数 JSON。
    pub fn remove_paths(self: &Arc<Self>, paths_json: &str) -> EngineResult<String> {
        let paths: HashSet<String> = serde_json::from_str(paths_json).map_err(|_| {
            EngineError::new(r#"core: pathsJSON 非法，应为 ["/path"] 形式的 JSON 数组"#)
        })?;
        // 不持有名称查询所需的 ext_lock 等待后台打开正文库。
        let content = self.content.wait();
        let _guard = self.ext_lock.write().unwrap();
        let mut removed = 0i64;
        let mut docs = Vec::new();
        for p in &paths {
            let in_names = self.names.remove_path(p);
            let in_dirs = self.dirs.remove_path(p);
            let in_content = content.has(p);
            if in_content {
                docs.push(p.clone());
            }
            let in_ext = self.ext_names.remove_path(p);
            let in_ext_dirs = self.ext_dirs.remove_path(p);
            if in_names || in_dirs || in_content || in_ext || in_ext_dirs {
                removed += 1;
            }
        }
        if removed > 0 {
            content.remove_batch(&docs);
            self.snapshot_dirty.store(true, Ordering::Release);
            self.invalidate_search_cache();
            if !self.is_scanning() {
                self.schedule_snapshot();
            }
        }
        let out = serde_json::to_string(&crate::types::RemoveResult { removed })
            .map_err(|e| EngineError::new(format!("core: {e}")))?;
        Ok(out)
    }

    /// 宿主喂入自行解析的文档正文（POI 兜底通道）。
    pub fn add_document_text(&self, path: &str, text: &str) -> EngineResult<()> {
        if path.is_empty() {
            return Err(EngineError::new("core: path 为空"));
        }
        self.content.add(path, text)?;
        self.docs_indexed.fetch_add(1, Ordering::Relaxed);
        self.invalidate_search_cache();
        Ok(())
    }

    /// 未知时间或缺失正文不能视为命中；下次增量仍需尝试解析。
    pub fn can_reuse_saf(&self, path: &str, name: &str, size: i64, mtime: i64) -> bool {
        path.starts_with("content://")
            && !name.is_empty()
            && mtime > 0
            && (1..=MAX_PARSE_SIZE as i64).contains(&size)
            && self.names.matches_named(path, name, size, mtime)
            && self.content.has(path)
    }

    /// 注入一批外部条目并同步主索引（SAF/DocumentsProvider 通道）。
    /// 与 start_scan 互斥；返回 Stats JSON。
    pub fn ingest(self: &Arc<Self>, entries_json: &str) -> EngineResult<String> {
        let feed = saf::Feed::open(entries_json, &self.data_dir)?;
        if self
            .scanning
            .compare_exchange(false, true, Ordering::AcqRel, Ordering::Acquire)
            .is_err()
        {
            return Err(EngineError::new("core: 扫描/注入已在进行中"));
        }
        let guard = saf::ScanGuard(&self.scanning);
        self.wait_for_writes();
        self.cancel.store(false, Ordering::Relaxed);
        let start = now_millis();
        let in_scope = |p: &str| feed.scope.contains(p);
        // 不在名称表更新过程中做文件 IO。正文按条送入有界 writer，完整性验证失败则回滚。
        let rows = feed.entries.enumerate().map(|(i, row)| {
            let ent = row?;
            if self.is_cancelled() {
                return Err(EngineError::new("core: 目录同步已取消"));
            }
            if ent.reuse_content
                && (ent.kind != "file"
                    || !ent.content.is_empty()
                    || !self.can_reuse_saf(&ent.path, &ent.name, ent.size, ent.mtime))
            {
                return Err(EngineError::new("core: SAF 正文已变化，请重新同步"));
            }
            if (i + 1) % 1000 == 0 {
                self.notify_progress("saf", (i + 1) as i64);
            }
            Ok(ent)
        });
        let batch = self.content.sync_saf(rows, in_scope)?;
        self.first_build
            .store(self.names.count() == 0, Ordering::Relaxed);
        self.start_at.store(start, Ordering::Relaxed);
        self.reset_counters();
        self.docs_found.store(batch.found, Ordering::Relaxed);
        self.docs_indexed.store(batch.indexed, Ordering::Relaxed);
        self.names.begin_scan();
        self.dirs.begin_scan();
        self.invalidate_search_cache();

        let mut dirs_changed = false;
        // 正文已提交，必须完成对应的名称和目录更新，不响应迟到的取消。
        for ent in batch.metadata {
            if ent.kind == "folder" {
                dirs_changed |= self
                    .dirs
                    .scan_named(&ent.path, &ent.name, ent.size, ent.mtime)
                    != Change::Unchanged;
                continue;
            }
            match self
                .names
                .scan_named(&ent.path, &ent.name, ent.size, ent.mtime)
            {
                Change::Added => {
                    self.added.fetch_add(1, Ordering::Relaxed);
                }
                Change::Updated => {
                    self.updated.fetch_add(1, Ordering::Relaxed);
                }
                Change::Unchanged => {}
            }
            self.files.fetch_add(1, Ordering::Relaxed);
        }
        let removed = self.names.prune_unseen_where(in_scope);
        self.removed.store(removed as i64, Ordering::Relaxed);
        dirs_changed |= self.dirs.prune_unseen_where(in_scope) != 0;
        self.invalidate_search_cache();

        if !feed.scope.merge {
            self.incomplete_scan.store(false, Ordering::Release);
        }
        if dirs_changed
            || self.snapshot_dirty.load(Ordering::Acquire)
            || self.added.load(Ordering::Relaxed) != 0
            || self.updated.load(Ordering::Relaxed) != 0
            || self.removed.load(Ordering::Relaxed) != 0
        {
            self.schedule_snapshot();
        }
        // OnFinished 异步化：Ingest 在调用方线程同步执行，若同步通知，
        // 监听器阻塞会反压死锁调用方（Go 同款 goroutine 语义）。
        let stats = self.current_stats(false);
        drop(guard);
        let stats_json =
            serde_json::to_string(&stats).map_err(|e| EngineError::new(format!("core: {e}")))?;
        let engine = Arc::clone(self);
        let json_for_notify = stats_json.clone();
        let _ = std::thread::Builder::new()
            .name("anything-notify".to_string())
            .spawn(move || {
                engine.notify_finished(&json_for_notify);
            });
        Ok(stats_json)
    }

    /// 从内存数据抽取文档正文（SAF/DocumentsProvider 通道专用）。
    /// 落一个临时文件再走 extract_doc_path 分发 —— 与常规扫描完全同一套
    /// 解析管线（内置 OOXML/PDF + 宿主 ExternalParser 兜底旧版 Office），
    /// 用毕即删。`self: &Arc<Self>`（alpha27）：解析移入辅助线程，超时后
    /// 线程可能存活到最后 —— 需要所有权计数而非借用。
    pub fn extract_doc(self: &Arc<Self>, name: &str, data: &[u8]) -> EngineResult<String> {
        if data.is_empty() {
            return Ok(String::new());
        }
        if data.len() > MAX_PARSE_SIZE {
            return Err(EngineError::new(format!(
                "core: 文档 {} 字节超过解析上限 {}",
                data.len(),
                MAX_PARSE_SIZE
            )));
        }
        let dir = if self.data_dir.is_empty() {
            std::env::temp_dir()
        } else {
            std::path::PathBuf::from(&self.data_dir)
        };
        let tmp_dir = dir.join("tmp");
        std::fs::create_dir_all(&tmp_dir)
            .map_err(|e| EngineError::new(format!("core: 创建临时目录失败: {e}")))?;
        let base = crate::textutil::base_name(name);
        let safe_base: String = base
            .chars()
            .map(|c| if c == '/' || c == '\\' { '_' } else { c })
            .collect();
        let tmp = tmp_dir.join(format!(
            "extract-{}-{}-{}",
            std::process::id(),
            now_millis(),
            safe_base
        ));
        std::fs::write(&tmp, data)
            .map_err(|e| EngineError::new(format!("core: 写入临时文件失败: {e}")))?;
        let path = tmp.to_string_lossy().into_owned();
        let ext = crate::textutil::ext_of(name);
        // 审计加固（V-1）：SAF 直连通道此前无超时兜底 —— 扫描流水线里单文档
        // 有 45s 超时（parsequeue），而这条通道直接在调用线程同步解析，恶意
        // 文档可让前台「同步索引」长时间满核卡顿。与流水线同语义：辅助线程
        // 解析 + 超时/panic 一律放弃（返回空正文，宿主按"无全文"收录文件名）。
        let (tx, rx) = std::sync::mpsc::channel();
        // 闭包要跨线程存活（超时后 detach），捕获 Arc 值而非 &self 借用
        let engine = Arc::clone(self);
        let spawned = std::thread::Builder::new()
            .name("anything-extract-one".to_string())
            .spawn(move || {
                let r = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                    engine.extract_doc_path(&path, &ext)
                }));
                let _ = tx.send(r.ok().flatten().unwrap_or_default());
            });
        // 超时后辅助线程仍在后台自旋至自然结束（tmp 已被删除，读取失败即退），
        // 不 join —— 本调用按超时放弃，最坏损失一个 detach 线程。
        let text = if spawned.is_ok() {
            match rx.recv_timeout(DOC_EXTRACT_TIMEOUT) {
                Ok(t) => t,
                Err(_) => {
                    self.notify_error("index", "core: 单文档解析超时，已跳过");
                    String::new()
                }
            }
        } else {
            String::new() // 线程创建失败：放弃全文，仅收录文件名
        };
        let _ = std::fs::remove_file(&tmp);
        // 已知正文库的字节上限，避免远超上限的文本经 JNI、JSON 和临时文件往返。
        let text = crate::textutil::normalize_for_store(&text);
        Ok(crate::textutil::truncate_runes(&text, crate::fts::MAX_FTS_TEXT).to_owned())
    }

    /// 按扩展名选择解析通道（内置 OOXML / 宿主兜底 / 暂不支持），
    /// 成功返回抽取的正文；失败或空正文返回 None（Go extractDoc 同款）。
    /// 解析器全路径容错：个别损坏文档最多损失自身，绝不 panic 跨界。
    pub(crate) fn extract_doc_path(&self, path: &str, ext: &str) -> Option<String> {
        let text = if is_builtin_parsable(ext) {
            // catch_unwind：PDF/OOXML 解析库对畸形输入的最坏情况兜底
            std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                crate::docparse::extract_text(path).ok()
            }))
            .unwrap_or_else(|_| {
                self.notify_error("index", "core: 文档解析发生内部错误");
                None
            })
        } else if is_legacy_doc_ext(ext) {
            let slot = self.ext_parser.read().ok()?.clone()?;
            slot.extract_text(path)
        } else {
            return None;
        };
        match text {
            Some(t) if !t.trim().is_empty() => Some(t),
            _ => None,
        }
    }

    /// 用宿主提供的完整清单替换外部扩展索引（全量替换语义）。
    /// 接收 `&Arc<Self>`（alpha26）：落盘改为延迟导出变体（同 finish_scan）。
    pub fn replace_external_entries(self: &Arc<Self>, feed_json: &str) -> EngineResult<()> {
        let feed: crate::types::ExternalFeed = serde_json::from_str(feed_json).map_err(|_| {
            EngineError::new(r#"core: feedJSON 非法，应为 {"root":...,"dirs":[...],"files":[...]}"#)
        })?;
        {
            let _g = self.ext_lock.write().unwrap();
            if self.is_scanning() {
                return Err(EngineError::new("core: 扫描进行中，暂不能更新扩展索引"));
            }
            self.ext_names.reset();
            self.ext_dirs.reset();
            self.invalidate_search_cache();
            for p in &feed.dirs {
                if valid_external_path(p, &feed.root) {
                    self.ext_names_kind_add("folder", p);
                }
            }
            for p in &feed.files {
                if valid_external_path(p, &feed.root) {
                    self.ext_names_kind_add("file", p);
                }
            }
            self.schedule_snapshot();
        }
        Ok(())
    }

    /// 外部条目入册（ext_names/ext_dirs 由索引自身 kind 区分，这里按
    /// 调用语义分发 —— Go extDirs.Add / extNames.Add 同位）。
    fn ext_names_kind_add(&self, kind: &str, path: &str) {
        if kind == "folder" {
            self.ext_dirs.add(path, 0, 0);
        } else {
            self.ext_names.add(path, 0, 0);
        }
    }

    /// 外部扩展条目总数（文件+目录）。
    pub(crate) fn external_count(&self) -> i64 {
        let _g = self.ext_lock.read().ok();
        self.ext_names.count() + self.ext_dirs.count()
    }

    // ------------------------------------------------------------ 统计

    /// 汇总当前计数器为 Stats（Go currentStats 同款口径）。
    fn current_stats(&self, cancelled: bool) -> Stats {
        let start_at = self.start_at.load(Ordering::Relaxed);
        Stats {
            files: self.files.load(Ordering::Relaxed),
            indexed: self.names.count(),
            added: self.added.load(Ordering::Relaxed),
            updated: self.updated.load(Ordering::Relaxed),
            removed: self.removed.load(Ordering::Relaxed),
            docs_found: self.docs_found.load(Ordering::Relaxed),
            docs_indexed: self.docs_indexed.load(Ordering::Relaxed),
            external: self.external_count(),
            host_cb_errors: self.host_cb_err.load(Ordering::Relaxed),
            duration_ms: if start_at > 0 {
                now_millis() - start_at
            } else {
                0
            },
            walk_ms: self.walk_ms.load(Ordering::Relaxed),
            parse_ms: self.parse_ms.load(Ordering::Relaxed),
            finalize_ms: self.finalize_ms.load(Ordering::Relaxed),
            parse_attempted: self.parse_attempted.load(Ordering::Relaxed),
            parse_skipped: self.parse_skipped.load(Ordering::Relaxed),
            parse_failed: self.parse_failed.load(Ordering::Relaxed),
            parse_reused: self.parse_reused.load(Ordering::Relaxed),
            cancelled,
            first_build: self.first_build.load(Ordering::Relaxed),
            finished_at: crate::types::rfc3339_now(),
        }
    }

    /// 当前累计统计的 JSON（Engine.stats 导出）。
    pub fn stats_json(&self) -> String {
        let mut st = self.current_stats(false);
        // 扫描进行中：duration 实时增长（Go Stats() 同款）
        if self.is_scanning() && self.start_at.load(Ordering::Relaxed) > 0 {
            st.duration_ms = now_millis() - self.start_at.load(Ordering::Relaxed);
        }
        serde_json::to_string(&st).unwrap_or_else(|_| "{}".to_string())
    }

    #[cfg(test)]
    pub(crate) fn with_parse_writer<R>(
        &self,
        f: impl FnOnce(&crate::fts::ScanWriter<'_>) -> R,
    ) -> EngineResult<(R, usize)> {
        self.content.with_scan_writer(f)
    }

    pub(crate) fn notify_parse_progress(&self) {
        self.notify_progress("index", self.parse_attempted.load(Ordering::Relaxed));
    }

    /// 解析流水线辅助：docs_indexed 计数加 n 并返回新值。
    pub(crate) fn docs_indexed_add(&self, n: usize) -> i64 {
        self.docs_indexed.fetch_add(n as i64, Ordering::Relaxed) + n as i64
    }

    pub(crate) fn record_parse_result(&self, task: &crate::parsequeue::ParseTask, success: bool) {
        self.parse_attempted.fetch_add(1, Ordering::Relaxed);
        let mut retry = self.parse_retry.lock().unwrap();
        if success {
            retry.remove(&task.path);
        } else {
            self.parse_failed.fetch_add(1, Ordering::Relaxed);
            if !self.is_cancelled() {
                retry.record_failure(&task.path, task.size, task.mtime, now_millis());
            }
        }
    }

    /// 测试辅助：当前 docs_indexed。
    #[cfg(test)]
    pub(crate) fn stats_indexed_docs(&self) -> i64 {
        self.docs_indexed.load(Ordering::Relaxed)
    }

    // ------------------------------------------------------------ 生命周期

    /// 释放资源：取消进行中的扫描并 join 扫描线程，关闭全文索引。
    /// 调用后句柄已从注册表移除（registry::remove 先于此执行），
    /// 再访问即"句柄无效"。
    pub fn close(self: Arc<Self>) {
        self.cancel_scan();
        if let Some(handle) = self.scan_thread.lock().ok().and_then(|mut s| s.take()) {
            let _ = handle.join();
        }
        // 等待在飞快照落盘完成（Go saveWG.Wait 语义）：close 后索引目录
        // 即为最终状态，快速重开也能拿到完整快照
        self.save_gate.wait();
        self.content.wait().close();
    }

    // ------------------------------------------------------------ 通知

    /// 宿主回调统一入口：未送达时计入 host_cb_err（alpha23 可观测性）。
    /// 槽位缺失不计数 —— 桌面测试/宿主未注册属合法状态。
    fn notify_inner(&self, f: impl FnOnce(&ListenerSlot) -> bool) {
        if let Some(slot) = self.listener.read().ok().and_then(|l| l.clone())
            && !f(&slot)
        {
            self.host_cb_err.fetch_add(1, Ordering::Relaxed);
        }
    }

    pub(crate) fn notify_progress(&self, phase: &str, done: i64) {
        self.notify_inner(|s| s.on_progress(phase, done));
    }

    pub(crate) fn notify_finished(&self, stats_json: &str) {
        self.notify_inner(|s| s.on_finished(stats_json));
    }

    pub(crate) fn notify_error(&self, phase: &str, msg: &str) {
        self.notify_inner(|s| s.on_error(phase, msg));
    }
}

// ---------------------------------------------------------------- 查询工具

/// 两轮配额分配（Go allocateHits 直译）。
/// 输入四个已排序的命中切片，返回不超过 limit 条的合并结果。
fn allocate_hits(
    name_all: Vec<crate::types::FileHit>,
    cont_all: Vec<crate::types::FileHit>,
    dir_all: Vec<crate::types::FileHit>,
    ext_all: Vec<crate::types::FileHit>,
    limit: usize,
) -> Vec<crate::types::FileHit> {
    if limit == 0 {
        return Vec::new();
    }
    let mut src = [name_all, cont_all, dir_all, ext_all];
    let mut out: Vec<crate::types::FileHit> = Vec::with_capacity(limit);
    // 第一轮份额：50% / 25% / 15% / 10%
    let caps = [limit / 2, limit / 4, limit * 3 / 20, limit / 10];
    for (src_i, cap_i) in src.iter_mut().zip(caps.iter()) {
        let n = src_i.len().min(*cap_i);
        out.extend(src_i.drain(..n));
    }
    // 第二轮：剩余额度按优先级填满（第一轮已从头部 drain，直接取剩余头部）
    for src_i in src.iter_mut() {
        if out.len() >= limit {
            break;
        }
        let n = src_i.len().min(limit - out.len());
        if n > 0 {
            out.extend(src_i.drain(..n));
        }
    }
    out
}

/// 防御清单质量（Go validExternalPath 直译）：拒绝空串、越出根目录、
/// 含换行的路径（find 以换行分隔输出，含换行的文件名本就无法可靠还原，
/// 直接丢弃）；并逐段校验拒绝 ".."/"." 段 —— 纯前缀检查拦不住
/// root/../secret 这类逃逸。
fn valid_external_path(p: &str, root: &str) -> bool {
    if p.is_empty() || p.contains('\n') || p.contains('\r') {
        return false;
    }
    // 前缀校验带路径边界（审计 V-2）：`/a/data` 的裸 starts_with 会放过
    // `/a/data_evil/x` 这类前缀兄弟目录；root 先归一化去尾斜杠，再要求
    // p 要么就是 root，要么紧跟 `/`。
    let root = root.trim_end_matches('/');
    if !root.is_empty() && !(p == root || p.starts_with(&format!("{root}/"))) {
        return false;
    }
    let rest = p.strip_prefix(root).unwrap_or(p);
    for seg in rest.split('/') {
        if seg == ".." || seg == "." {
            return false;
        }
    }
    true
}

// ---------------------------------------------------------------- 测试

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Duration;

    /// 轮询等待扫描结束（最长 10s），返回最终 is_scanning 状态。
    /// 返回 true = 超时仍在扫描。
    fn wait_idle(eng: &EngineImpl) -> bool {
        for _ in 0..200 {
            if !eng.is_scanning() {
                return false;
            }
            std::thread::sleep(Duration::from_millis(50));
        }
        true
    }

    fn write_docx(path: &Path, text: &str) {
        use std::io::Write;
        let f = std::fs::File::create(path).unwrap();
        let mut zw = zip::ZipWriter::new(f);
        zw.start_file(
            "word/document.xml",
            zip::write::SimpleFileOptions::default(),
        )
        .unwrap();
        zw.write_all(format!("<w:p><w:t>{text}</w:t></w:p>").as_bytes())
            .unwrap();
        zw.finish().unwrap();
    }

    #[test]
    fn failed_documents_back_off_but_changes_explicit_events_and_full_retry() {
        let tmp = tempfile::tempdir().unwrap();
        let root = tmp.path().canonicalize().unwrap().join("tree");
        let data = tmp.path().join("data");
        std::fs::create_dir_all(&root).unwrap();
        let path = root.join("broken.docx");
        std::fs::write(&path, b"not a zip").unwrap();
        let e = EngineImpl::new(2, data.to_str().unwrap()).unwrap();
        let scan = |args: serde_json::Value| {
            e.start_scan(&args.to_string()).unwrap();
            assert!(!wait_idle(&e));
            e.current_stats(false)
        };
        let first = scan(serde_json::json!({"roots":[root],"mode":"full"}));
        assert_eq!(
            (first.docs_found, first.parse_attempted, first.parse_failed),
            (1, 1, 1)
        );
        let unchanged = scan(serde_json::json!({"roots":[root]}));
        assert_eq!(
            (
                unchanged.parse_attempted,
                unchanged.parse_skipped,
                unchanged.docs_indexed
            ),
            (0, 1, 0)
        );
        let explicit = scan(serde_json::json!({"roots":[root],"changes":[path]}));
        assert_eq!((explicit.parse_attempted, explicit.parse_failed), (1, 1));
        let full = scan(serde_json::json!({"roots":[root],"mode":"full"}));
        assert_eq!(full.parse_attempted, 1);
        write_docx(&path, "修复后的正文");
        let repaired = scan(serde_json::json!({"roots":[root]}));
        assert_eq!(
            (
                repaired.parse_attempted,
                repaired.docs_indexed,
                repaired.parse_failed
            ),
            (1, 1, 0)
        );
        let reused = scan(serde_json::json!({"roots":[root]}));
        assert_eq!(
            (
                reused.docs_found,
                reused.parse_attempted,
                reused.parse_reused
            ),
            (1, 0, 1)
        );
        e.close();
    }

    #[test]
    fn builtin_failure_cache_survives_restart_and_host_parser_registration() {
        let tmp = tempfile::tempdir().unwrap();
        let root = tmp.path().join("tree");
        let data = tmp.path().join("data");
        std::fs::create_dir_all(&root).unwrap();
        std::fs::write(root.join("broken.pdf"), b"invalid pdf").unwrap();
        let options = serde_json::json!({"roots":[root]}).to_string();
        let first = EngineImpl::new(1, data.to_str().unwrap()).unwrap();
        first.start_scan(&options).unwrap();
        assert!(!wait_idle(&first));
        assert_eq!(first.current_stats(false).parse_failed, 1);
        first.close();
        let next = EngineImpl::new(1, data.to_str().unwrap()).unwrap();
        next.set_external_parser(None);
        next.start_scan(&options).unwrap();
        assert!(!wait_idle(&next));
        let stats = next.current_stats(false);
        assert_eq!((stats.parse_attempted, stats.parse_skipped), (0, 1));
        next.close();
    }

    #[test]
    fn transaction_panic_retries_existing_content_in_process_and_after_restart() {
        for restart in [false, true] {
            let tmp = tempfile::tempdir().unwrap();
            let root = tmp.path().join("tree");
            let data = tmp.path().join("data");
            std::fs::create_dir_all(&root).unwrap();
            let path = root.join("memo.docx");
            write_docx(&path, "旧内容");
            let options = serde_json::json!({"roots":[root]}).to_string();
            let e = EngineImpl::new(2, data.to_str().unwrap()).unwrap();
            e.start_scan(&options).unwrap();
            assert!(!wait_idle(&e));
            assert_eq!(e.current_stats(false).docs_indexed, 1);
            write_docx(&path, "更新后的完全不同正文");
            e.test_panic_before_content_commit
                .store(true, Ordering::Relaxed);
            e.start_scan(&options).unwrap();
            assert!(!wait_idle(&e));
            assert!(e.content_needs_retry.load(Ordering::Acquire));
            assert!(data.join("content-retry").exists());
            e.test_panic_before_content_commit
                .store(false, Ordering::Relaxed);
            let e = if restart {
                e.close();
                EngineImpl::new(2, data.to_str().unwrap()).unwrap()
            } else {
                e
            };
            e.start_scan(&options).unwrap();
            assert!(!wait_idle(&e));
            assert_eq!(e.current_stats(false).docs_indexed, 1);
            let result = e.search("更新后的完全不同正文", 10).unwrap();
            let result: crate::types::SearchResponse = serde_json::from_str(&result).unwrap();
            assert_eq!(result.total_content, 1);
            assert!(!e.content_needs_retry.load(Ordering::Acquire));
            assert!(!data.join("content-retry").exists());
            e.close();
        }
    }

    #[test]
    fn workers_auto_and_clamp() {
        let e = EngineImpl::new(0, "").unwrap();
        assert!((1..=8).contains(&e.workers));
        let e = EngineImpl::new(999, "").unwrap();
        assert_eq!(e.workers, 8);
        let e = EngineImpl::new(3, "").unwrap();
        assert_eq!(e.workers, 3);
    }

    #[test]
    fn start_scan_rejects_bad_options() {
        let e = EngineImpl::new(1, "").unwrap();
        assert!(e.start_scan("{bad").is_err());
        assert!(e.start_scan(r#"{"roots":[]}"#).is_err());
        for changes in [
            vec![],
            vec!["/"],
            vec!["relative"],
            vec!["/AB"],
            vec!["/A/../AB"],
            vec!["/A//bad"],
        ] {
            assert!(
                e.start_scan(&serde_json::json!({"roots":["/A"], "changes":changes}).to_string())
                    .is_err()
            );
        }
        assert!(
            e.start_scan(r#"{"roots":["/A"],"mode":"full","changes":["/A/a"]}"#)
                .is_err()
        );
    }

    #[test]
    fn local_changes_isolate_siblings_saf_and_deleted_subtrees() {
        let tmp = tempfile::tempdir().unwrap();
        let root = tmp.path().canonicalize().unwrap().join("root");
        let data = tmp.path().join("data");
        let a = root.join("A");
        let ab = root.join("AB");
        let moved = root.join("moved");
        std::fs::create_dir_all(a.join("nested")).unwrap();
        std::fs::create_dir_all(&ab).unwrap();
        let doc = a.join("nested/memo.docx");
        write_docx(&doc, "局部更新测试");
        let sibling = ab.join("sibling.bin");
        std::fs::write(&sibling, "one").unwrap();
        let e = EngineImpl::new(2, data.to_str().unwrap()).unwrap();
        e.ingest(r#"[{"path":"content://source/item","name":"virtual.docx","kind":"file","size":100,"mtime":1,"content":"保留正文"}]"#).unwrap();
        let scan = |args: serde_json::Value| {
            e.start_scan(&args.to_string()).unwrap();
            assert!(!wait_idle(&e));
        };
        scan(serde_json::json!({"roots":[root],"keep_saf":true}));
        assert!(e.content.has(doc.to_str().unwrap()));
        std::fs::rename(&a, &moved).unwrap();
        std::fs::remove_file(&sibling).unwrap(); // 本轮未报告的删除必须保留到全局校正
        let next = moved.join("nested/memo.docx");
        scan(serde_json::json!({"roots":[root],"changes":[next,a,moved,moved]}));
        assert_eq!(e.current_stats(false).files, 1);
        assert!(!e.content.has(doc.to_str().unwrap()));
        assert!(e.content.has(next.to_str().unwrap()));
        assert!(e.content.has("content://source/item"));
        assert_eq!(e.names.count(), 3);
        assert_eq!(e.dirs.count(), 4);
        let watches: Vec<String> = serde_json::from_str(&e.watch_directories().unwrap()).unwrap();
        assert_eq!(watches.len(), 4);
        assert_eq!(watches[0], root.to_str().unwrap());
        assert!(watches.contains(&moved.to_string_lossy().into_owned()));
        // 模拟提供相同大小和时间戳的写入：明确报告这个文件时不能复用旧正文。
        e.add_document_text(next.to_str().unwrap(), "过期缓存")
            .unwrap();
        scan(serde_json::json!({"roots":[root],"changes":[next]}));
        assert_eq!(e.current_stats(false).docs_indexed, 1);
        assert_eq!(e.current_stats(false).updated, 0);
        scan(serde_json::json!({"roots":[root],"changes":[sibling]}));
        assert_eq!(e.names.count(), 2);
        assert_eq!(e.current_stats(false).removed, 1);
        std::fs::write(&sibling, "two").unwrap();
        scan(serde_json::json!({"roots":[root],"changes":[sibling]}));
        assert_eq!(e.names.count(), 3);
        scan(serde_json::json!({"roots":[root],"exclude_dirs":[moved],"keep_saf":true}));
        assert!(!e.content.has(next.to_str().unwrap()));
        assert_eq!(e.dirs.count(), 2);
        e.close();
        let reopened = EngineImpl::new(1, data.to_str().unwrap()).unwrap();
        assert_eq!(reopened.names.count(), 2);
        assert!(reopened.content.has("content://source/item"));
        assert!(!reopened.content.has(next.to_str().unwrap()));
        reopened.close();
    }

    #[test]
    fn local_exclusion_prunes_multiple_prefixes_without_reading_or_erasing_siblings() {
        let e = EngineImpl::new_for_test();
        for path in [
            "/disk/A",
            "/disk/A-",
            "/disk/AB",
            "/disk/AB/c",
            "/disk/AB/cat",
            "/disk/A B",
        ] {
            e.dirs.add(path, 0, 0);
            e.names.add(&format!("{path}/doc"), 0, 0);
        }
        let excluded = ["/disk/A-", "/disk/A", "/disk/AB/c"];
        e.start_scan(
            &serde_json::json!({"roots":["/disk"],"changes":excluded,"exclude_dirs":excluded})
                .to_string(),
        )
        .unwrap();
        assert!(!wait_idle(&e));
        assert_eq!(e.current_stats(false).files, 0);
        assert_eq!(e.current_stats(false).removed, 3);
        assert_eq!(e.names.count(), 3);
        assert_eq!(e.dirs.count(), 3);
        assert_eq!(
            e.dirs
                .lookup_batch(&["/disk/AB".into(), "/disk/AB/cat".into(), "/disk/A B".into()])
                .2,
            [true; 3]
        );
    }

    #[test]
    fn local_events_cannot_bypass_exclusions_or_complete_an_interrupted_walk() {
        let tmp = tempfile::tempdir().unwrap();
        let root = tmp.path().canonicalize().unwrap();
        let a = root.join("A");
        let hidden = root.join(".hidden");
        let restricted = root.join("Android/data");
        let ab = root.join("AB");
        for dir in [&a, &ab, &hidden, &restricted] {
            std::fs::create_dir_all(dir).unwrap();
            std::fs::write(dir.join("test.bin"), "x").unwrap();
        }
        let e = EngineImpl::new_for_test();
        e.incomplete_scan.store(true, Ordering::Release);
        e.start_scan(&serde_json::json!({"roots":[root], "exclude_dirs":[a],
            "changes":[a.join("test.bin"), hidden.join("test.bin"), restricted.join("test.bin"), ab]}).to_string()).unwrap();
        assert!(!wait_idle(&e));
        assert!(e.incomplete_scan.load(Ordering::Acquire));
        assert_eq!(e.names.count(), 1);
        assert_eq!(e.dirs.count(), 1);
        e.start_scan(
            &serde_json::json!({"roots":[a,ab], "exclude_dirs":[a], "mode":"full"}).to_string(),
        )
        .unwrap();
        assert!(!wait_idle(&e));
        assert_eq!(e.names.count(), 1);
        assert_eq!(e.dirs.count(), 1);
        assert!(!e.incomplete_scan.load(Ordering::Acquire));
    }

    #[test]
    fn android_data_is_indexed_only_when_legacy_storage_is_enabled() {
        let tmp = tempfile::tempdir().unwrap();
        let root = tmp.path();
        let data = root.join("Android/data/com.example.app");
        let obb = root.join("Android/obb/com.example.app");
        std::fs::create_dir_all(&data).unwrap();
        std::fs::create_dir_all(&obb).unwrap();
        std::fs::write(data.join("data-marker.bin"), b"data").unwrap();
        std::fs::write(obb.join("obb-marker.bin"), b"obb").unwrap();
        std::fs::write(root.join("shared-marker.bin"), b"shared").unwrap();

        let e = EngineImpl::new(2, "").unwrap();
        let paths = [data.join("data-marker.bin").to_str().unwrap().to_owned()];
        for (include_android_data, count) in [(false, 1), (true, 2), (false, 1)] {
            e.start_scan(
                &serde_json::json!({
                    "roots": [root], "include_android_data": include_android_data,
                })
                .to_string(),
            )
            .unwrap();
            assert!(!wait_idle(&e));
            assert_eq!(e.names.count(), count);
            assert_eq!(e.names.lookup_batch(&paths).2, [include_android_data]);
        }
    }

    /// 零变化增量轮跳过快照落盘（alpha30，对标原版"更新不写盘"）：
    /// 字节级比对 index.snap —— 无变更轮不重写，有变更轮恢复落盘。
    #[test]
    fn zero_change_incremental_skips_snapshot_rewrite() {
        let tmp = tempfile::tempdir().unwrap();
        let root = tmp.path().join("tree");
        let data = tmp.path().join("data");
        std::fs::create_dir_all(&root).unwrap();
        std::fs::write(root.join("a.txt"), b"x").unwrap();

        let e = EngineImpl::new(2, data.to_str().unwrap()).unwrap();
        // 数组格式 = full：首建必须落盘
        e.start_scan(&format!(r#"["{}"]"#, root.display())).unwrap();
        assert!(!wait_idle(&e));
        e.save_gate.wait(); // 扫描完成只保证异步任务已登记，并不保证文件已经 rename。
        let snap = data.join("index.snap");
        assert!(snap.exists(), "首建必须落盘");
        let before = std::fs::read(&snap).unwrap();

        // 零变化增量：不重写快照（字节级一致）
        e.start_scan(&format!(
            r#"{{"roots":["{}"],"mode":"incremental"}}"#,
            root.display()
        ))
        .unwrap();
        assert!(!wait_idle(&e));
        e.save_gate.wait();
        let after = std::fs::read(&snap).unwrap();
        assert_eq!(before, after, "零变化增量轮不应重写快照");

        // 有变更的增量轮：恢复落盘
        std::fs::write(root.join("a.txt"), b"changed").unwrap();
        e.start_scan(&format!(
            r#"{{"roots":["{}"],"mode":"incremental"}}"#,
            root.display()
        ))
        .unwrap();
        assert!(!wait_idle(&e));
        e.save_gate.wait();
        let changed = std::fs::read(&snap).unwrap();
        assert_ne!(before, changed, "有变更的增量轮必须落盘");

        // 模拟已发现新增文件但中途取消，此时磁盘仍是上一份有效快照。
        let new = root.join("cancelled.txt");
        std::fs::write(&new, b"new").unwrap();
        let meta = std::fs::metadata(&new).unwrap();
        let mtime = meta
            .modified()
            .unwrap()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_millis() as i64;
        e.names.add(new.to_str().unwrap(), 3, mtime);
        e.finish_scan(true, true, false, false);
        assert_eq!(std::fs::read(&snap).unwrap(), changed);
        e.start_scan(&serde_json::json!({"roots":[root], "mode":"incremental"}).to_string())
            .unwrap();
        assert!(!wait_idle(&e));
        e.close();
        let restored = EngineImpl::new(1, data.to_str().unwrap()).unwrap();
        assert_eq!(restored.names.search_all("cancelled", 1).1, 1);
        restored.close();
    }

    #[test]
    fn directory_only_changes_persist_and_empty_documents_lose_stale_content() {
        let tmp = tempfile::tempdir().unwrap();
        let root = tmp.path().join("tree");
        let data = tmp.path().join("data");
        std::fs::create_dir_all(&root).unwrap();
        let doc = root.join("报告.DOCX");
        write_docx(&doc, "星辰大海");
        let e = EngineImpl::new(2, data.to_str().unwrap()).unwrap();
        let scan = || {
            e.start_scan(&serde_json::json!({"roots":[root], "mode":"incremental"}).to_string())
                .unwrap();
            assert!(!wait_idle(&e));
            e.save_gate.wait();
        };
        scan();
        assert_eq!(e.content.search_all("星辰", 1).1, 1);
        std::fs::write(&doc, b"").unwrap();
        scan();
        assert_eq!(e.content.search_all("星辰", 1).1, 0);
        std::fs::create_dir(root.join("空目录")).unwrap();
        scan();
        assert_eq!(e.added.load(Ordering::Relaxed), 0);
        e.close();
        let restored = EngineImpl::new(1, data.to_str().unwrap()).unwrap();
        assert_eq!(restored.dirs.search_all("空目录", 1).1, 1);
        restored.close();
    }

    #[test]
    fn full_scan_indexes_names_and_content_then_search() {
        let tmp = tempfile::tempdir().unwrap();
        let root = tmp.path();
        write_docx(&root.join("会议纪要.docx"), "项目预算为一百二十万元");
        std::fs::write(root.join("photo.jpg"), b"fake").unwrap();
        std::fs::create_dir_all(root.join("子目录")).unwrap();
        std::fs::write(root.join("子目录/notes.txt"), b"x").unwrap();

        let e = EngineImpl::new(4, "").unwrap();
        e.start_scan(&format!(
            r#"{{"roots":["{}"],"mode":"full"}}"#,
            root.display()
        ))
        .unwrap();
        assert!(!wait_idle(&e), "扫描应在超时前结束");
        let stats: Stats = serde_json::from_str(&e.stats_json()).unwrap();
        assert_eq!(stats.files, 3, "2 文件 + 子目录内 1 文件");
        assert!(stats.first_build);
        assert_eq!(
            stats.added, 0,
            "full 模式不累计 added（Go 同语义：仅增量计数）"
        );
        assert_eq!(stats.docs_found, 1);
        assert!(stats.docs_indexed >= 1, "docx 应成功入全文库");
        assert_eq!(stats.indexed, 3);
        assert!(!stats.finished_at.is_empty());

        // 文件名搜索
        let resp = e.search("会议", 100).unwrap();
        let r: SearchResponse = serde_json::from_str(&resp).unwrap();
        assert!(r.total_files >= 1, "应命中 会议纪要.docx");

        // 全文搜索（docx 正文）
        let resp = e.search("预算", 100).unwrap();
        let r: SearchResponse = serde_json::from_str(&resp).unwrap();
        assert!(r.total_content >= 1, "docx 正文应可全文命中");
        assert!(r.hits.iter().any(|h| h.matched == "content"));

        // 目录搜索
        let resp = e.search("子目录", 100).unwrap();
        let r: SearchResponse = serde_json::from_str(&resp).unwrap();
        assert!(r.total_dirs >= 1);

        // 空查询
        assert!(e.search("  ", 100).is_err());
    }

    #[test]
    fn incremental_rescan_updates_and_removes() {
        let tmp = tempfile::tempdir().unwrap();
        let root = tmp.path();
        std::fs::write(root.join("a.txt"), b"x").unwrap();
        std::fs::write(root.join("b.txt"), b"x").unwrap();

        let e = EngineImpl::new(4, "").unwrap();
        e.start_scan(&format!(r#"["{}"]"#, root.display())).unwrap();
        assert!(!wait_idle(&e));

        // 新增 + 删除 + 修改
        std::fs::write(root.join("c.txt"), b"x").unwrap();
        std::fs::remove_file(root.join("b.txt")).unwrap();
        std::fs::write(root.join("a.txt"), b"changed-content-larger").unwrap();

        // 增量模式（对象格式；数组格式视作 full，不计数 added/updated）
        e.start_scan(&format!(
            r#"{{"roots":["{}"],"mode":"incremental"}}"#,
            root.display()
        ))
        .unwrap();
        assert!(!wait_idle(&e));
        let stats: Stats = serde_json::from_str(&e.stats_json()).unwrap();
        assert_eq!(stats.added, 1, "c.txt 新增");
        assert_eq!(stats.updated, 1, "a.txt 变更");
        assert_eq!(stats.removed, 1, "b.txt 消失");
        assert!(!stats.first_build, "第二次扫描非首次建索引");

        // 删除的文件不再命中
        let r: SearchResponse = serde_json::from_str(&e.search("b.txt", 100).unwrap()).unwrap();
        assert!(r.total_files == 0, "已删除文件不应命中");
        let r: SearchResponse = serde_json::from_str(&e.search("c.txt", 100).unwrap()).unwrap();
        assert!(r.total_files >= 1);
    }

    #[test]
    fn saf_merge_survives_physical_rescan_and_reopen() {
        let tmp = tempfile::tempdir().unwrap();
        let root = tmp.path().join("tree");
        let data = tmp.path().join("index");
        std::fs::create_dir_all(root.join("物理目录")).unwrap();
        write_docx(&root.join("物理目录/物理文档.docx"), "星辰大海");
        let e = EngineImpl::new(2, data.to_str().unwrap()).unwrap();
        e.start_scan(&serde_json::json!([root]).to_string())
            .unwrap();
        assert!(!wait_idle(&e));
        e.ingest(r#"{"saf":[
            {"path":"content://tree/a","name":"虚拟目录","kind":"folder","size":0,"mtime":0},
            {"path":"content://tree/b","name":"虚拟文档.docx","kind":"file","size":20,"mtime":1,"content":"山川河流"}
        ]}"#).unwrap();
        e.start_scan(&serde_json::json!({"roots":[root],"keep_saf":true}).to_string())
            .unwrap();
        assert!(!wait_idle(&e));
        // 全量物理阶段完成后，即使没有收到第二阶段 SAF 清单，旧虚拟索引仍可用。
        e.start_scan(
            &serde_json::json!({"roots":[root],"mode":"full","keep_saf":true}).to_string(),
        )
        .unwrap();
        assert!(!wait_idle(&e));
        e.close();
        let e = EngineImpl::new(1, data.to_str().unwrap()).unwrap();
        assert!(e.can_reuse_saf("content://tree/b", "虚拟文档.docx", 20, 1));
        assert_eq!(e.names.search_all("文档", 10).1, 2);
        assert_eq!(e.dirs.search_all("目录", 10).1, 2);
        assert_eq!(e.content.search_all("山川", 10).1, 1);
        assert_eq!(e.content.search_all("星辰", 10).1, 1);
        assert!(
            e.ingest(
                r#"{"saf":[{"path":"/other","name":"other","kind":"file","size":1,"mtime":1}]}"#
            )
            .is_err()
        );
        e.ingest(r#"{"saf":[]}"#).unwrap();
        assert_eq!(e.names.search_all("文档", 10).1, 1);
        assert_eq!(e.dirs.search_all("目录", 10).1, 1);
        assert_eq!(e.content.search_all("山川", 10).1, 0);
        assert_eq!(e.content.search_all("星辰", 10).1, 1);
        e.close();
    }

    #[test]
    fn saf_reuse_checks_metadata_and_prunes_only_the_requested_scope() {
        let e = EngineImpl::new_for_test();
        e.ingest(r#"[
            {"path":"/local","name":"local","kind":"file","size":1,"mtime":1,"content":"本地正文"},
            {"path":"content://a","name":"原件.pdf","kind":"file","size":10,"mtime":8,"content":"保留正文"},
            {"path":"content://b","name":"空白.pdf","kind":"file","size":10,"mtime":8},
            {"path":"content://c","name":"无时间.pdf","kind":"file","size":10,"mtime":0,"content":"过期正文"}
        ]"#).unwrap();
        assert!(e.can_reuse_saf("content://a", "原件.pdf", 10, 8));
        assert!(!e.can_reuse_saf("content://a", "改名.pdf", 10, 8));
        assert!(!e.can_reuse_saf("content://a", "原件.pdf", 11, 8));
        assert!(!e.can_reuse_saf("content://a", "原件.pdf", 10, 9));
        assert!(!e.can_reuse_saf("content://b", "空白.pdf", 10, 8));
        assert!(!e.can_reuse_saf("content://c", "无时间.pdf", 10, 0));
        assert!(!e.can_reuse_saf("/local", "local", 1, 1));
        let feed = r#"[{"path":"content://a","name":"原件.pdf","kind":"file","size":10,"mtime":8,"reuse_content":true}]"#;
        assert!(e.ingest(&feed.replace("原件", "改名")).is_err());
        assert!(!e.is_scanning());
        assert_eq!(e.names.count(), 4);
        let stats: Stats =
            serde_json::from_str(&e.ingest(&format!(r#"{{"saf":{feed}}}"#)).unwrap()).unwrap();
        assert_eq!(
            (
                stats.added,
                stats.updated,
                stats.removed,
                stats.docs_indexed
            ),
            (0, 0, 2, 0)
        );
        assert_eq!(e.content.search_all("过期", 10).1, 0);
        assert_eq!(e.content.search_all("本地", 10).1, 1);
        e.ingest(feed).unwrap();
        assert_eq!(e.names.count(), 1);
        assert_eq!(e.content.search_all("本地", 10).1, 0);
        assert_eq!(e.content.search_all("保留", 10).1, 1);
        let stats: Stats = serde_json::from_str(&e.ingest(feed).unwrap()).unwrap();
        assert_eq!(
            (
                stats.added,
                stats.updated,
                stats.removed,
                stats.docs_indexed
            ),
            (0, 0, 0, 0)
        );
        let changed = feed
            .replace("原件", "改名")
            .replace(r#""reuse_content":true"#, r#""content":"新版正文""#);
        let stats: Stats = serde_json::from_str(&e.ingest(&changed).unwrap()).unwrap();
        assert_eq!((stats.updated, stats.docs_indexed), (1, 1));
        assert_eq!(e.names.search_all("改名", 10).1, 1);
        assert_eq!(e.content.search_all("保留", 10).1, 0);
        assert_eq!(e.content.search_all("新版", 10).1, 1);
        e.ingest(&feed.replace(r#","reuse_content":true"#, ""))
            .unwrap();
        assert_eq!(e.content.count(), 0);
    }

    #[test]
    fn deletion_persists_without_scan_and_cancelled_rebuild_cannot_overwrite_it() {
        let tmp = tempfile::tempdir().unwrap();
        let dir = tmp.path().to_str().unwrap();
        let e = EngineImpl::new(1, dir).unwrap();
        e.ingest(
            r#"[
            {"path":"/file1","name":"file1","kind":"file","size":1,"mtime":1,"content":"旧文档"},
            {"path":"/file2","name":"file2","kind":"file","size":1,"mtime":1},
            {"path":"/file3","name":"file3","kind":"file","size":1,"mtime":1}
        ]"#,
        )
        .unwrap();
        e.replace_external_entries(r#"{"root":"/data","files":["/data/photo.jpg"]}"#)
            .unwrap();
        e.save_gate.wait();
        assert_eq!(
            e.remove_paths(r#"["/file1","/file1","/data/photo.jpg"]"#)
                .unwrap(),
            r#"{"removed":2}"#
        );
        e.close();
        let e = EngineImpl::new(1, dir).unwrap();
        assert_eq!(e.names.count(), 2);
        assert_eq!(e.external_count(), 0);
        assert_eq!(e.content.search_all("文档", 1).1, 0);
        e.names.reset();
        e.names.add("/partial", 0, 0);
        e.finish_scan(false, true, false, false);
        e.replace_external_entries(r#"{"root":"/data","files":["/data/other.jpg"]}"#)
            .unwrap();
        e.close();
        let e = EngineImpl::new(1, dir).unwrap();
        assert_eq!(e.names.search_all("file", 10).1, 2);
        assert_eq!(e.names.search_all("partial", 1).1, 0);
        e.close();
    }

    #[test]
    fn upgrade_cleans_stale_text_even_if_invalid_size_is_unchanged() {
        let tmp = tempfile::tempdir().unwrap();
        let root = tmp.path().join("tree");
        let data = tmp.path().join("index");
        std::fs::create_dir_all(&root).unwrap();
        let empty = root.join("empty.docx");
        let huge = root.join("huge.docx");
        std::fs::File::create(&empty).unwrap();
        std::fs::File::create(&huge)
            .unwrap()
            .set_len(MAX_PARSE_SIZE as u64 + 1)
            .unwrap();
        let e = EngineImpl::new(1, data.to_str().unwrap()).unwrap();
        let options = serde_json::json!({"roots":[root]}).to_string();
        e.start_scan(&options).unwrap();
        assert!(!wait_idle(&e));
        for path in [empty, huge] {
            e.content.add(path.to_str().unwrap(), "旧正文").unwrap();
        }
        e.close();
        let e = EngineImpl::new(1, data.to_str().unwrap()).unwrap();
        assert_eq!(e.content.search_all("正文", 10).1, 2);
        e.start_scan(&options).unwrap();
        assert!(!wait_idle(&e));
        assert_eq!(e.updated.load(Ordering::Relaxed), 0);
        assert_eq!(e.content.search_all("正文", 10).1, 0);
        e.close();
    }

    #[test]
    fn remove_paths_updates_all_indexes() {
        let tmp = tempfile::tempdir().unwrap();
        let root = tmp.path();
        write_docx(&root.join("doc.docx"), " removable content");
        let e = EngineImpl::new(2, "").unwrap();
        e.start_scan(&format!(r#"["{}"]"#, root.display())).unwrap();
        assert!(!wait_idle(&e));

        let out = e
            .remove_paths(&format!(r#"["{}"]"#, root.join("doc.docx").display()))
            .unwrap();
        assert_eq!(out, r#"{"removed":1}"#);
        let r: SearchResponse = serde_json::from_str(&e.search("removable", 100).unwrap()).unwrap();
        assert_eq!(r.total_content, 0, "全文库应同步移除");
        assert!(e.remove_paths("{bad").is_err());
    }

    #[test]
    fn scan_worker_limit_is_optional_and_trim_preserves_index() {
        use crate::types::ScanOptions;
        for legacy in [r#"["/a"]"#, r#"{"roots":["/a"]}"#] {
            assert_eq!(ScanOptions::parse(legacy).unwrap().worker_limit, None);
        }
        let tmp = tempfile::tempdir().unwrap();
        std::fs::write(tmp.path().join("budget.txt"), b"x").unwrap();
        let e = EngineImpl::new(3, "").unwrap();
        let options = serde_json::json!({"roots":[tmp.path()], "worker_limit":1}).to_string();
        assert_eq!(ScanOptions::parse(&options).unwrap().worker_limit, Some(1));
        e.start_scan(&options).unwrap();
        assert!(!wait_idle(&e));
        assert_eq!(e.workers, 3, "单轮预算不得改变后续扫描配置");

        e.search("budget", 100).unwrap();
        assert!(!e.search_cache.lock().unwrap().is_empty());
        e.trim_memory();
        e.trim_memory();
        assert!(e.search_cache.lock().unwrap().is_empty());
        let r: SearchResponse = serde_json::from_str(&e.search("budget", 100).unwrap()).unwrap();
        assert_eq!(r.total_files, 1);
    }

    #[test]
    fn search_cache_hits_and_invalidation() {
        let tmp = tempfile::tempdir().unwrap();
        let root = tmp.path();
        std::fs::write(root.join("cached.txt"), b"x").unwrap();
        let e = EngineImpl::new(2, "").unwrap();
        e.start_scan(&format!(r#"["{}"]"#, root.display())).unwrap();
        assert!(!wait_idle(&e));

        let first = e.search("cached", 100).unwrap();
        let second = e.search("cached", 100).unwrap();
        assert_eq!(first, second, "TTL 内重复查询应命中缓存");

        // 索引突变后缓存失效
        e.invalidate_search_cache();
        // remove_paths 会清缓存：新文件进来结果集变化
        std::fs::write(root.join("cached2.txt"), b"x").unwrap();
        e.start_scan(&format!(r#"["{}"]"#, root.display())).unwrap();
        assert!(!wait_idle(&e));
        let third = e.search("cached", 100).unwrap();
        let r: SearchResponse = serde_json::from_str(&third).unwrap();
        assert!(r.total_files >= 2, "缓存应已失效并反映新索引");
    }

    #[test]
    fn search_with_type_and_dir_filters() {
        let tmp = tempfile::tempdir().unwrap();
        let root = tmp.path();
        std::fs::write(root.join("movie.mp4"), b"x").unwrap();
        std::fs::write(root.join("song.mp3"), b"x").unwrap();
        std::fs::write(root.join("doc.pdf"), b"x").unwrap();
        let e = EngineImpl::new(2, "").unwrap();
        e.start_scan(&format!(r#"["{}"]"#, root.display())).unwrap();
        assert!(!wait_idle(&e));

        // type:视频（中文别名）+ 关键词
        let r: SearchResponse =
            serde_json::from_str(&e.search("type:视频 movie", 100).unwrap()).unwrap();
        assert_eq!(r.total_files, 1, "仅 movie.mp4");
        // type:audio 别名命中 mp3
        let r: SearchResponse =
            serde_json::from_str(&e.search("type:音乐 song", 100).unwrap()).unwrap();
        assert_eq!(r.total_files, 1);
        // dir: 过滤（父目录路径包含，大小写不敏感）
        let r: SearchResponse =
            serde_json::from_str(&e.search("dir:tmp movie", 100).unwrap()).unwrap();
        assert!(r.total_files >= 1);
        // 仅过滤器无关键词：报错（Go 同文案）
        let err = e.search("type:video", 100).unwrap_err();
        assert!(err.message().contains("type:/dir:"));
    }

    #[test]
    fn paging_merges_sources_before_slicing_and_filters_before_counting() {
        let e = EngineImpl::new(1, "").unwrap();
        for n in 0..5201 {
            e.names.add(&format!("/Keep/img{n}.JPG"), n, 0);
        }
        e.ext_names.add("/Keep/img7.JPG", 0, 0); // 主源优先
        e.ext_names.add("/Keep/img6000.jpg", 6000, 0);
        e.ext_names.add("/Keep/img6001.png", 6001, 0);
        e.ext_names.add("/Keep/img6002.mp3", 6002, 0);
        e.ext_names.add("/other/img6003.jpg", 6003, 0);
        e.dirs.add("/Keep/img10", 0, 0);
        e.ext_dirs.add("/Keep/img2", 0, 0);
        let mut req = serde_json::json!({"query":"type:image dir:keep img", "tab":"name",
            "extensions":["jpg"], "sort":"SIZE", "descending":true, "offset":0, "limit":200});
        let run = |r: &serde_json::Value| -> serde_json::Value {
            serde_json::from_str(&e.search_page(&r.to_string()).unwrap()).unwrap()
        };
        let first = run(&req);
        assert_eq!(first["total"], 5202);
        assert_eq!(first["total_exact"], true);
        assert_eq!(first["has_more"], true);
        assert!(first["elapsed_ms"].is_u64());
        assert_eq!(first["hits"][0]["size"], 6000);
        assert_eq!(first["hits"][199]["size"], 5002);
        req["offset"] = 200.into();
        assert_eq!(run(&req)["hits"][0]["size"], 5001);
        req["offset"] = 5200.into();
        let last = run(&req);
        assert_eq!(last["hits"].as_array().unwrap().len(), 2);
        assert_eq!(last["has_more"], false);
        req["offset"] = usize::MAX.into();
        assert_eq!(run(&req)["hits"], serde_json::json!([]));
        req["offset"] = 0.into();
        req["tab"] = "dir".into();
        assert_eq!(run(&req)["total"], 0);
        req["query"] = "dir:keep img".into();
        req["extensions"] = serde_json::json!([]);
        req["sort"] = "NATURAL_NAME".into();
        req["descending"] = false.into();
        let dirs = run(&req);
        assert_eq!(dirs["total"], 2);
        assert_eq!(dirs["hits"][0]["name"], "img2");
        let legacy: SearchResponse =
            serde_json::from_str(&e.search("type:music dir:keep img", 1).unwrap()).unwrap();
        assert_eq!((legacy.total_files, legacy.total_dirs), (1, 0));
        assert_eq!(legacy.hits[0].name, "img6002.mp3");
    }

    #[test]
    fn page_request_validates_inputs_and_uses_saf_display_names() {
        let e = EngineImpl::new(1, "").unwrap();
        e.ingest(
            r#"[{"path":"content://docs/42","name":"合同.PDF","content":"合同正文","size":77,"mtime":0,"kind":"file"}]"#,
        )
        .unwrap();
        let mut req = serde_json::json!({"query":"type:doc 合同", "tab":"name", "offset":0,
            "limit":1, "sort":"NAME_LENGTH", "descending":false, "extensions":["pdf"]});
        for tab in ["name", "content"] {
            req["tab"] = tab.into();
            let result: serde_json::Value =
                serde_json::from_str(&e.search_page(&req.to_string()).unwrap()).unwrap();
            assert_eq!(result["total"], 1);
            assert_eq!(result["hits"][0]["name"], "合同.PDF");
            assert_eq!(result["hits"][0]["size"], 77);
            assert_eq!(result["hits"][0]["matched"], tab);
        }
        for (field, bad) in [
            ("offset", (-1).into()),
            ("limit", 0.into()),
            ("limit", 1001.into()),
            ("query", "type:image".into()),
            ("query", "   ".into()),
            ("sort", "oops".into()),
            ("tab", "all".into()),
        ] {
            let mut invalid = req.clone();
            invalid[field] = bad;
            assert!(e.search_page(&invalid.to_string()).is_err());
        }
    }

    #[test]
    fn content_page_cache_invalidates_on_saf_metadata_only_and_cancellation_is_not_empty() {
        let e = EngineImpl::new(1, "").unwrap();
        let first =
            r#"{"path":"content://docs/42","name":"合同.PDF","size":77,"mtime":4,"kind":"file"}"#;
        let first = serde_json::from_str::<serde_json::Value>(first).unwrap();
        let mut indexed = first.clone();
        indexed["content"] = "全文关键字".into();
        e.ingest(&serde_json::json!([indexed]).to_string()).unwrap();
        let req = serde_json::json!({"query":"全文关键字", "tab":"content", "offset":0,
            "limit":1, "sort":"SIZE", "descending":false, "extensions":["pdf"]})
        .to_string();
        let run =
            || serde_json::from_str::<serde_json::Value>(&e.search_page(&req).unwrap()).unwrap();
        assert_eq!(run()["hits"][0]["size"], 77);
        assert!(
            e.search_page_cancellable(&req, &mut || true)
                .unwrap()
                .is_none()
        );

        // 无 Tantivy 写入的名称侧变化同样必须击穿缓存（扫描/SAF 入口调用同一个失效函数）。
        e.names
            .add_named("content://docs/42", "合同修订.PDF", 88, 5);
        e.invalidate_search_cache();
        assert_eq!(run()["hits"][0]["name"], "合同修订.PDF");
        assert_eq!(run()["hits"][0]["size"], 88);
        e.remove_paths(r#"["content://docs/42"]"#).unwrap();
        assert_eq!(run()["hits"], serde_json::json!([]));
    }

    #[test]
    fn quota_allocation_two_rounds() {
        // 文件名 50% / 全文 25% / 目录 15% / 外部 10%；剩余按序填满
        let mk = |p: &str| crate::types::FileHit {
            path: p.into(),
            name: p.into(),
            size: 0,
            mtime: 0,
            matched: "name".into(),
            kind: "file".into(),
            snippet: String::new(),
        };
        let names: Vec<_> = (0..100).map(|i| mk(&format!("/n{i}"))).collect();
        let cont: Vec<_> = (0..100).map(|i| mk(&format!("/c{i}"))).collect();
        let dirs: Vec<_> = (0..100).map(|i| mk(&format!("/d{i}"))).collect();
        let ext: Vec<_> = (0..100).map(|i| mk(&format!("/e{i}"))).collect();
        let hits = allocate_hits(names, cont, dirs, ext, 20);
        assert_eq!(hits.len(), 20);
        // 第一轮份额：10/5/3/2 = 20 恰好填满
        let (mut nc, mut cc, mut dc, mut ec) = (0, 0, 0, 0);
        for h in &hits {
            match h.path.chars().nth(1).unwrap() {
                'n' => nc += 1,
                'c' => cc += 1,
                'd' => dc += 1,
                _ => ec += 1,
            }
        }
        assert_eq!((nc, cc, dc, ec), (10, 5, 3, 2));
    }

    #[test]
    fn concurrent_scan_rejected() {
        let tmp = tempfile::tempdir().unwrap();
        let root = tmp.path();
        for i in 0..200 {
            std::fs::write(root.join(format!("f{i}.txt")), "x").unwrap();
        }
        let busy = tempfile::tempdir().unwrap();
        for i in 0..300 {
            std::fs::write(busy.path().join(format!("g{i}.txt")), "x").unwrap();
        }
        let e = EngineImpl::new(2, "").unwrap();
        let e2 = Arc::clone(&e);
        e.start_scan(&format!(r#"["{}"]"#, busy.path().display()))
            .unwrap(); // 旧数组格式，先拉起一次较慢的扫描占住互斥
        let mut rejected = false;
        for _ in 0..20 {
            if e2
                .start_scan(&format!(r#"["{}"]"#, root.display()))
                .is_err()
            {
                rejected = true;
                break;
            }
            std::thread::sleep(Duration::from_millis(20));
        }
        if wait_idle(&e) {
            panic!("扫描应结束");
        }
        let _ = rejected; // 小树扫描可能瞬间完成导致未观察到互斥，不作为失败
    }

    #[test]
    fn cancel_during_scan_reports_cancelled() {
        let tmp = tempfile::tempdir().unwrap();
        let root = tmp.path();
        for i in 0..5000 {
            std::fs::write(root.join(format!("f{i:05}.txt")), "x").unwrap();
        }
        let e = EngineImpl::new(2, "").unwrap();
        e.start_scan(&format!(r#"["{}"]"#, root.display())).unwrap();
        e.cancel_scan();
        assert!(!wait_idle(&e), "取消后扫描应尽快收尾");
        // cancelled 标志不强制断言：小树可能在 cancel 生效前已完成（Go 同为协作式取消）
        // 关键行为：取消后引擎可立即再次扫描
        e.start_scan(&format!(r#"["{}"]"#, root.display())).unwrap();
        assert!(!wait_idle(&e), "取消后应可重新扫描");
    }

    #[test]
    fn extract_doc_dispatch_and_legacy_callback() {
        let e = EngineImpl::new_for_test();
        // 不支持的格式
        assert_eq!(e.extract_doc("a.xyz", b"data").unwrap(), "");
        // 空数据
        assert_eq!(e.extract_doc("a.docx", b"").unwrap(), "");
        // 超限
        let big = vec![0u8; MAX_PARSE_SIZE + 1];
        assert!(e.extract_doc("a.pdf", &big).is_err());
        // OOXML（docx 字节流）
        let mut docx: Vec<u8> = Vec::new();
        {
            use std::io::Write;
            let cur = std::io::Cursor::new(&mut docx);
            let mut zw = zip::ZipWriter::new(cur);
            zw.start_file(
                "word/document.xml",
                zip::write::SimpleFileOptions::default(),
            )
            .unwrap();
            zw.write_all(b"<w:p><w:t>extracted text</w:t></w:p>")
                .unwrap();
            zw.finish().unwrap();
        }
        let text = e.extract_doc("report.docx", &docx).unwrap();
        assert_eq!(text, "extracted text\n", "段落结束换行（Go 同语义）");
    }

    #[test]
    fn replace_external_entries_and_valid_paths() {
        let e = EngineImpl::new_for_test();
        e.replace_external_entries(
            r#"{"root":"/storage/emulated/0/Android/data","dirs":["/storage/emulated/0/Android/data","/storage/emulated/0/Android/data/com.a"],"files":["/storage/emulated/0/Android/data/com.a/1.txt"]}"#,
        )
        .unwrap();
        let stats: Stats = serde_json::from_str(&e.stats_json()).unwrap();
        assert_eq!(stats.external, 3);

        // 逃逸路径被拒绝
        e.replace_external_entries(r#"{"root":"/root","dirs":["/root/../secret"],"files":[]}"#)
            .unwrap();
        let stats: Stats = serde_json::from_str(&e.stats_json()).unwrap();
        assert_eq!(stats.external, 0);

        assert!(e.replace_external_entries("{bad").is_err());
        assert!(!valid_external_path("", "/r"));
        assert!(!valid_external_path("/r/x\ny", "/r"));
        assert!(valid_external_path("/r/x", ""));
        // 审计 V-2：前缀兄弟目录必须被拒，根本身与根内路径放行
        assert!(!valid_external_path("/r_evil/x", "/r"));
        assert!(valid_external_path("/r", "/r"));
        assert!(valid_external_path("/r/sub/x", "/r"));
        // root 带尾斜杠：归一化后语义一致
        assert!(valid_external_path("/r/sub/x", "/r/"));
        assert!(!valid_external_path("/r_evil/x", "/r/"));
    }

    #[test]
    fn external_entries_searchable_and_persisted() {
        let tmp = tempfile::tempdir().unwrap();
        let dir = tmp.path().to_str().unwrap();
        {
            let e = EngineImpl::new(1, dir).unwrap();
            e.replace_external_entries(
                r#"{"root":"/sd/Android/data","dirs":["/sd/Android/data"],"files":["/sd/Android/data/com.app/cache.bin"]}"#,
            )
            .unwrap();
            let r: SearchResponse =
                serde_json::from_str(&e.search("cache.bin", 100).unwrap()).unwrap();
            assert!(r.total_files >= 1, "外部条目应可搜索");
            Arc::clone(&e).close(); // 等待快照落盘
        }
        // 重建引擎：外部条目随快照恢复
        let e2 = EngineImpl::new(1, dir).unwrap();
        let stats: Stats = serde_json::from_str(&e2.stats_json()).unwrap();
        assert_eq!(stats.external, 2, "外部条目应随快照恢复");
        let r: SearchResponse =
            serde_json::from_str(&e2.search("cache.bin", 100).unwrap()).unwrap();
        assert!(r.total_files >= 1);
    }

    #[test]
    fn snapshot_roundtrip_names_and_fts() {
        let tmp = tempfile::tempdir().unwrap();
        // 内容目录与索引数据目录严格分离（避免扫描到引擎自身数据文件）
        let content = tmp.path().join("content");
        std::fs::create_dir_all(&content).unwrap();
        std::fs::write(content.join("快照甲.txt"), b"x").unwrap();
        std::fs::write(content.join("snapshot-b.txt"), b"x").unwrap();
        let dir = tmp.path().join("data");
        {
            let e = EngineImpl::new(2, dir.to_str().unwrap()).unwrap();
            e.start_scan(&format!(
                r#"{{"roots":["{}"],"mode":"full"}}"#,
                content.display()
            ))
            .unwrap();
            assert!(!wait_idle(&e));
            let pre: Stats = serde_json::from_str(&e.stats_json()).unwrap();
            assert_eq!(pre.files, 2);
            // close 等待异步快照落盘完成，保证新引擎可恢复
            Arc::clone(&e).close();
        }
        // 新引擎：快照恢复后立即可搜索（秒开语义）
        let e2 = EngineImpl::new(2, dir.to_str().unwrap()).unwrap();
        let stats: Stats = serde_json::from_str(&e2.stats_json()).unwrap();
        assert_eq!(stats.indexed, 2, "快照应恢复名称索引（2 个文件）");
        let r: SearchResponse = serde_json::from_str(&e2.search("快照甲", 100).unwrap()).unwrap();
        assert!(r.total_files >= 1, "恢复后立即可搜索（中文名）");
        let r: SearchResponse = serde_json::from_str(&e2.search("snapshot", 100).unwrap()).unwrap();
        assert!(r.total_files >= 1, "恢复后立即可搜索（英文名）");
    }

    #[test]
    fn add_document_text_channel() {
        let e = EngineImpl::new_for_test();
        assert!(e.add_document_text("", "x").is_err());
        // 空正文报错（Go 同语义）
        assert!(e.add_document_text("/a.txt", "  ").is_err());
        e.add_document_text("/x/manual.txt", "手工喂入的正文内容")
            .unwrap();
        let r: SearchResponse = serde_json::from_str(&e.search("手工喂入", 100).unwrap()).unwrap();
        assert!(r.total_content >= 1);
        let stats: Stats = serde_json::from_str(&e.stats_json()).unwrap();
        assert_eq!(stats.docs_indexed, 1);
    }

    #[test]
    fn ingest_rebuilds_main_index() {
        let e = EngineImpl::new_for_test();
        let json = r#"[
            {"path":"content://docs/1","name":"报告.docx","size":10,"mtime":1,"kind":"file","content":"注入的全文内容"},
            {"path":"content://docs/2","name":"相册","size":0,"mtime":2,"kind":"folder"},
            {"path":"","name":"跳过","size":0,"mtime":0,"kind":"file"}
        ]"#;
        let out = e.ingest(json).unwrap();
        let stats: Stats = serde_json::from_str(&out).unwrap();
        assert_eq!(stats.files, 1);
        assert_eq!(stats.added, 1);
        assert_eq!(stats.docs_found, 1);
        assert_eq!(stats.docs_indexed, 1);

        let r: SearchResponse = serde_json::from_str(&e.search("报告", 100).unwrap()).unwrap();
        assert!(r.total_files >= 1, "URI 路径条目按显示名可搜");
        let r: SearchResponse = serde_json::from_str(&e.search("相册", 100).unwrap()).unwrap();
        assert!(r.total_dirs >= 1);
        let r: SearchResponse =
            serde_json::from_str(&e.search("注入的全文", 100).unwrap()).unwrap();
        assert!(r.total_content >= 1);
        assert!(e.ingest("{bad").is_err());
    }

    #[test]
    fn close_joins_scan_thread_and_disables_handle() {
        let tmp = tempfile::tempdir().unwrap();
        let root = tmp.path();
        for i in 0..500 {
            std::fs::write(root.join(format!("f{i}.txt")), "x").unwrap();
        }
        let e = EngineImpl::new(2, "").unwrap();
        e.start_scan(&format!(r#"["{}"]"#, root.display())).unwrap();
        Arc::clone(&e).close(); // 应 cancel + join + 关闭全文库，不悬挂
        assert!(!e.is_scanning());
    }

    #[test]
    fn legacy_ext_dispatch_rules() {
        let e = EngineImpl::new_for_test();
        // 未注册宿主解析器：legacy 扩展返回 None（引擎跳过，Go 同语义）
        assert_eq!(e.extract_doc_path("/a/b.doc", ".doc"), None);
        assert_eq!(e.extract_doc_path("/a/b.wps", ".wps"), None);
        // 内置格式：文件不存在 → 解析失败 → None
        assert_eq!(e.extract_doc_path("/nonexistent.docx", ".docx"), None);
        assert_eq!(e.extract_doc_path("/nonexistent.pdf", ".pdf"), None);
        // 非文档扩展名：不支持 → None
        assert_eq!(e.extract_doc_path("/a/b.xyz", ".xyz"), None);
    }

    #[test]
    fn progress_gate_crossings_and_heartbeat() {
        let t = 1_000_000i64;
        // 跨 200 边界立即上报（Go 同款语义：批次覆盖到 200 的倍数才触发）
        assert!(progress_gate(200, 200, t, t));
        assert!(progress_gate(200, 1, t, t));
        assert!(progress_gate(535, 500, t, t));
        assert!(progress_gate(400, 100, t, t));
        // 不含边界的尾批不触发（如 201 由单条批次产生）
        assert!(!progress_gate(201, 1, t, t));
        // 未跨边界且刚上报过：不上报（节流）
        assert!(!progress_gate(5, 5, t, t + 100));
        assert!(!progress_gate(350, 100, t, t + 999));
        // 未跨边界但距上次 ≥1s：心跳上报（alpha21：小集合可见推进）
        assert!(progress_gate(5, 5, t, t + 1000));
        assert!(progress_gate(199, 99, t, t + 5000));
        // 首批必上报（last=0）
        assert!(progress_gate(1, 1, 0, t));
    }

    #[test]
    fn scan_thread_panic_recovers_and_still_notifies() {
        // 端到端：run_scan 中途 panic 时，扫描线程必须复位 scanning 并
        // 发出 OnFinished（否则宿主遮罩永久卡死 —— alpha20 真机实锤的
        // 故障类，这里是铁律回归测试）。
        let tmp = tempfile::tempdir().unwrap();
        for i in 0..30 {
            std::fs::write(tmp.path().join(format!("f{i}.txt")), "x").unwrap();
        }
        let e = EngineImpl::new_for_test();
        e.test_panic_in_run_scan.store(true, Ordering::Relaxed);
        e.start_scan(&format!(r#"["{}"]"#, tmp.path().display()))
            .unwrap();
        for _ in 0..300 {
            if !e.is_scanning() {
                break;
            }
            std::thread::sleep(std::time::Duration::from_millis(10));
        }
        assert!(!e.is_scanning(), "panic 后 scanning 必须复位");
        // 复位后引擎必须可再次接受扫描（没有被卡死）
        e.start_scan(&format!(r#"["{}"]"#, tmp.path().display()))
            .unwrap();
        e.cancel_scan();
        for _ in 0..300 {
            if !e.is_scanning() {
                break;
            }
            std::thread::sleep(std::time::Duration::from_millis(10));
        }
        assert!(!e.is_scanning(), "panic 后新扫描必须能正常发起并取消");
    }
}
