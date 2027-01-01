//! 索引磁盘持久化 —— 移植 Go `core/persist.go`（格式 v3(gob) → v4(JSON)）。
//!
//! 工作方式：
//! 1. 引擎构造时同步加载快照（若存在），引擎一就绪即可搜索（"秒开"）；
//! 2. 每次扫描成功收尾后异步落盘（编码 + 临时文件原子重命名）；
//! 3. "重建索引"等全量模式结束后同样覆盖旧快照。
//!
//! v4 起正文不进快照：全文库由 tantivy 持久化（见 fts.rs），快照只保存
//! 名称/目录/外部条目。旧 Go 版快照（v3，gob+gzip）与
//! 旧 bleve 全文目录对本实现而言均为"无法解析"：加载静默放弃，退回
//! 全量首次建索引；全文目录损坏走 open_or_create 的"删除重建"路径 ——
//! 从 alpha19（Go）升级到 alpha20（Rust）后首次启动自动全量重建。
//!
//! 一致性设计（Go 同款）：
//! - 快照保存与下一次扫描互斥（save_wg 串行化），避免读到半新半旧状态；
//! - 加载失败（文件损坏/版本不符）静默放弃，由全量扫描兜底。

use std::io::{BufReader, BufWriter};
use std::path::Path;
use std::sync::{Arc, Condvar, Mutex};

use serde::{Deserialize, Serialize};

use crate::nameindex::{NameIndex, NameRecord, RestoredRows, SnapshotRows};

/// 快照格式版本（v4：Rust 版 JSON 格式首发；Go v3 的 gob 格式无法解析
/// 即静默放弃恢复，与"损坏快照"同一降级路径）。
pub const SNAPSHOT_VERSION: i64 = 4;

/// 名称索引（文件/目录通用）的持久化条目（复用 [`NameRecord`]）。
pub type NameRec = NameRecord;

/// 快照文件结构（JSON）。
#[derive(Debug, Serialize, Deserialize)]
struct Snapshot<T = Vec<NameRec>> {
    version: i64,
    saved_at: i64,
    #[serde(default)]
    names: T,
    #[serde(default)]
    dirs: T,
    #[serde(default)]
    ext_names: T,
    #[serde(default)]
    ext_dirs: T,
}

/// 快照文件最终路径；临时文件为其加 .tmp 后缀（Go 同款）。
pub fn snapshot_path(data_dir: &str) -> String {
    Path::new(data_dir)
        .join("index.snap")
        .to_string_lossy()
        .into_owned()
}

/// 将四张索引编码落盘（JSON + gzip level 1，Go `gzip.BestSpeed` 同级：
/// 快照以"文本为主"，压缩比 4~6x 而 CPU 开销约 1/3 —— 手机上落盘更快省电）。
/// 写入临时文件后原子重命名，任意时刻崩溃都不会破坏上一次的有效快照。
pub fn save_snapshot(
    data_dir: &str,
    names: &[NameRec],
    dirs: &[NameRec],
    ext_names: &[NameRec],
    ext_dirs: &[NameRec],
) -> crate::error::EngineResult<()> {
    write_snapshot(data_dir, [names, dirs, ext_names, ext_dirs])
}

pub fn save_indexes(data_dir: &str, indexes: [&NameIndex; 4]) -> crate::error::EngineResult<()> {
    write_snapshot(data_dir, indexes.map(SnapshotRows))
}

fn write_snapshot<T: Serialize>(
    data_dir: &str,
    [names, dirs, ext_names, ext_dirs]: [T; 4],
) -> crate::error::EngineResult<()> {
    if data_dir.is_empty() {
        return Err(crate::error::EngineError::new(
            "core: 未设置数据目录，无法保存索引",
        ));
    }
    std::fs::create_dir_all(data_dir)
        .map_err(|e| crate::error::EngineError::new(format!("core: 创建索引目录失败: {e}")))?;

    let snap = Snapshot {
        version: SNAPSHOT_VERSION,
        saved_at: crate::types::now_millis(),
        names,
        dirs,
        ext_names,
        ext_dirs,
    };
    let final_path = snapshot_path(data_dir);
    let tmp_path = format!("{final_path}.tmp");
    // 缓冲在压缩器之前，合并 serde 的细碎写入。只有尾部 CRC 和全部字节
    // 写入成功才发布；不依赖 BufWriter::drop（会吞掉写入错误）。
    let write = || -> std::io::Result<()> {
        let file = std::fs::File::create(&tmp_path)?;
        let gz = flate2::write::GzEncoder::new(file, flate2::Compression::fast());
        let mut out = BufWriter::with_capacity(128 << 10, gz);
        serde_json::to_writer(&mut out, &snap)?;
        out.into_inner().map_err(|e| e.into_error())?.finish()?;
        Ok(())
    };
    write().map_err(|e| crate::error::EngineError::new(format!("core: 快照写入失败: {e}")))?;
    std::fs::rename(&tmp_path, &final_path)
        .map_err(|e| crate::error::EngineError::new(format!("core: 快照重命名失败: {e}")))?;
    Ok(())
}

/// 从磁盘恢复索引（进程内只执行一次，引擎构造时调用）。
/// 首次使用（无快照）与加载失败均静默返回，由后续全量扫描兜底。
pub fn restore_snapshot(data_dir: &str, targets: &[&NameIndex]) {
    if data_dir.is_empty() || targets.len() < 4 {
        return;
    }
    let Ok(data) = std::fs::File::open(snapshot_path(data_dir)) else {
        return; // 无快照：首次使用
    };
    // 解压前后都缓冲：避免逐字节调用解压器，同时不保留整份 JSON 或记录数组。
    // from_reader 会读到 EOF（包括 gzip 尾部 CRC 校验），失败时四张临时表一起丢弃。
    let gz = flate2::bufread::GzDecoder::new(BufReader::with_capacity(128 << 10, data));
    let Ok(snap) = serde_json::from_reader::<_, Snapshot<RestoredRows>>(BufReader::with_capacity(
        128 << 10,
        gz,
    )) else {
        return;
    };
    if snap.version != SNAPSHOT_VERSION {
        return; // 版本不符：放弃恢复
    }
    for (target, rows) in targets
        .iter()
        .zip([snap.names, snap.dirs, snap.ext_names, snap.ext_dirs])
    {
        target.install_snapshot(rows);
    }
}

// ---------------------------------------------------------------- 落盘串行化

/// 扫描落盘等待门（Go `saveWG` 的 Rust 等价物）：
/// StartScan 入口 wait() 保证"上一次快照落盘"与"本次扫描"互斥，
/// 避免"保存的是扫描进行到一半的状态"。
#[derive(Default)]
pub struct SaveGate {
    writer: Mutex<()>,   // 同一引擎的多次异步保存不可并发覆盖同一临时文件
    state: Mutex<usize>, // 在飞落盘任务数
    idle: Condvar,
}

impl SaveGate {
    pub fn new() -> Self {
        Self::default()
    }

    /// 注册一次异步落盘（Go saveWG.Add(1) 同款）。
    pub fn begin(&self) {
        if let Ok(mut n) = self.state.lock() {
            *n += 1;
        }
    }

    /// 落盘任务收尾（Go saveWG.Done() 同款）。
    pub fn end(&self) {
        if let Ok(mut n) = self.state.lock() {
            *n = n.saturating_sub(1);
            if *n == 0 {
                self.idle.notify_all();
            }
        }
    }

    /// 阻塞至全部在飞落盘完成（Go saveWG.Wait() 同款）。
    pub fn wait(&self) {
        let mut n = match self.state.lock() {
            Ok(n) => n,
            Err(_) => return,
        };
        while *n > 0 {
            n = match self.idle.wait(n) {
                Ok(n) => n,
                Err(_) => return,
            };
        }
    }
}

/// 异步落盘入口：注册门 → 后台线程执行 → 收尾。任何失败不拖垮进程
/// （Go 的 recover 语义由线程边界天然保证：panic 只杀死该线程的闭包，
/// Rust 线程 panic 不影响进程，但为防锁中毒仍全路径 catch_unwind）。
pub fn spawn_save(
    gate: Arc<SaveGate>,
    data_dir: String,
    names: Vec<NameRec>,
    dirs: Vec<NameRec>,
    ext_names: Vec<NameRec>,
    ext_dirs: Vec<NameRec>,
) {
    spawn_save_lazy(gate, data_dir, move || (names, dirs, ext_names, ext_dirs));
}

/// 异步落盘（延迟导出变体，alpha26）：把记录导出（上万条目时是
/// 全表遍历 + 字符串克隆，可达上百毫秒）一并移入落盘线程执行，
/// 扫描收尾的关键路径（OnFinished 通知）只负责注册门与启动线程。
/// 闭包内持有引擎 Arc，执行时机由 SaveGate 串行化保证：下一次
/// StartScan 会先 wait 上一次落盘完成，导出看到的是稳定状态。
pub fn spawn_save_lazy<F>(gate: Arc<SaveGate>, data_dir: String, export: F)
where
    F: FnOnce() -> (Vec<NameRec>, Vec<NameRec>, Vec<NameRec>, Vec<NameRec>) + Send + 'static,
{
    spawn_write(gate, move || {
        let (names, dirs, ext_names, ext_dirs) = export();
        let _ = save_snapshot(&data_dir, &names, &dirs, &ext_names, &ext_dirs);
    });
}

pub(crate) fn spawn_write(gate: Arc<SaveGate>, write: impl FnOnce() + Send + 'static) {
    gate.begin();
    let gate_in_thread = Arc::clone(&gate);
    let spawned = std::thread::Builder::new()
        .name("anything-snapshot".to_string())
        .spawn(move || {
            let _writer = gate_in_thread
                .writer
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(write));
            gate_in_thread.end();
        });
    if spawned.is_err() {
        gate.end(); // 线程创建失败：立即释放门
    }
}

// ---------------------------------------------------------------- 测试

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;

    #[test]
    fn streamed_snapshot_roundtrips_and_rejects_a_truncated_footer() {
        let tmp = tempfile::tempdir().unwrap();
        let dir = tmp.path().to_str().unwrap();
        let files = NameIndex::new("file");
        let empty = NameIndex::new("folder");
        files.add_named("content://docs/42", "中文\"名.pdf", 123, 456);
        for n in 0..5000 {
            files.add(&format!("/photos/IMG_{n}.jpg"), n, n);
        }
        save_indexes(dir, [&files, &empty, &empty, &empty]).unwrap();
        let restored = NameIndex::new("file");
        restore_snapshot(dir, &[&restored, &empty, &empty, &empty]);
        assert_eq!(restored.count(), 5001);
        assert_eq!(restored.search("中文", 1)[0].name, "中文\"名.pdf");
        let data = std::fs::read(snapshot_path(dir)).unwrap();
        std::fs::write(snapshot_path(dir), &data[..data.len() - 5]).unwrap();
        restored.reset();
        restore_snapshot(dir, &[&restored, &empty, &empty, &empty]);
        assert_eq!(restored.count(), 0);
    }

    #[test]
    fn invalid_last_table_or_crc_never_publishes_a_partial_snapshot() {
        let tmp = tempfile::tempdir().unwrap();
        let dir = tmp.path().to_str().unwrap();
        let files = NameIndex::new("file");
        files.add("/previous.txt", 1, 2);
        let other = NameIndex::new("folder");
        for (tail, corrupt_crc) in [("null", false), ("[]", true), ("[]", false)] {
            let json = format!(
                r#"{{"version":4,"saved_at":0,"names":[{{"path":"/next.txt"}}],"ext_dirs":{tail}}}"#
            );
            let mut enc = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::fast());
            enc.write_all(json.as_bytes()).unwrap();
            let mut data = enc.finish().unwrap();
            if corrupt_crc {
                let footer = data.len() - 8;
                data[footer] ^= 1;
            }
            std::fs::write(snapshot_path(dir), data).unwrap();
            restore_snapshot(dir, &[&files, &other, &other, &other]);
            let valid = tail == "[]" && !corrupt_crc;
            assert_eq!(files.search("next", 1).len(), usize::from(valid));
            assert_eq!(files.search("previous", 1).len(), usize::from(!valid));
        }
    }

    #[test]
    fn save_restore_roundtrip() {
        let tmp = tempfile::tempdir().unwrap();
        let dir = tmp.path().to_str().unwrap();

        let names = NameIndex::new("file");
        let dirs = NameIndex::new("folder");
        let ext_names = NameIndex::new("file");
        let ext_dirs = NameIndex::new("folder");
        names.add("/x/报告.docx", 100, 111);
        names.add("/x/photo.jpg", 2048, 222);
        dirs.add("/x/下载目录", 0, 333);
        ext_names.add("/s/Android/data/a.txt", 1, 444);

        save_snapshot(
            dir,
            &names.export_records(),
            &dirs.export_records(),
            &ext_names.export_records(),
            &ext_dirs.export_records(),
        )
        .unwrap();

        // 全新索引恢复
        let n2 = NameIndex::new("file");
        let d2 = NameIndex::new("folder");
        let en2 = NameIndex::new("file");
        let ed2 = NameIndex::new("folder");
        restore_snapshot(dir, &[&n2, &d2, &en2, &ed2]);
        assert_eq!(n2.count(), 2);
        assert_eq!(d2.count(), 1);
        assert_eq!(en2.count(), 1);
        assert_eq!(ed2.count(), 0);
        assert_eq!(n2.search_all("报告", 0).1, 1);
        assert_eq!(d2.search_all("下载", 0).1, 1);
        let (sizes, mtimes, found) = n2.lookup_batch(&["/x/photo.jpg".into()]);
        assert_eq!((sizes[0], mtimes[0], found[0]), (2048, 222, true));
    }

    #[test]
    fn missing_or_corrupt_snapshot_is_silent() {
        let tmp = tempfile::tempdir().unwrap();
        let dir = tmp.path().to_str().unwrap();
        // 无快照：静默
        let n = NameIndex::new("file");
        restore_snapshot(dir, &[&n, &n, &n, &n]);
        assert_eq!(n.count(), 0);

        // 损坏快照：静默放弃
        std::fs::write(snapshot_path(dir), b"garbage not gzip").unwrap();
        restore_snapshot(dir, &[&n, &n, &n, &n]);
        assert_eq!(n.count(), 0);

        // 非 JSON 的 gzip 内容（旧 Go gob 快照模拟）：静默放弃
        let mut enc = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::fast());
        enc.write_all(b"\x1f gob binary junk").unwrap();
        std::fs::write(snapshot_path(dir), enc.finish().unwrap()).unwrap();
        restore_snapshot(dir, &[&n, &n, &n, &n]);
        assert_eq!(n.count(), 0);
    }

    #[test]
    fn version_mismatch_discards() {
        let tmp = tempfile::tempdir().unwrap();
        let dir = tmp.path().to_str().unwrap();
        let snap = Snapshot {
            version: 99,
            saved_at: 1,
            names: vec![NameRecord {
                path: "/a".into(),
                display: None,
                size: 1,
                mtime: 1,
            }],
            dirs: vec![],
            ext_names: vec![],
            ext_dirs: vec![],
        };
        let json = serde_json::to_vec(&snap).unwrap();
        let mut enc = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::fast());
        enc.write_all(&json).unwrap();
        std::fs::write(snapshot_path(dir), enc.finish().unwrap()).unwrap();
        let n = NameIndex::new("file");
        restore_snapshot(dir, &[&n, &n, &n, &n]);
        assert_eq!(n.count(), 0, "版本不符必须放弃恢复");
    }

    #[test]
    fn atomic_write_leaves_no_tmp() {
        let tmp = tempfile::tempdir().unwrap();
        let dir = tmp.path().to_str().unwrap();
        save_snapshot(dir, &[], &[], &[], &[]).unwrap();
        assert!(Path::new(&snapshot_path(dir)).exists());
        assert!(!Path::new(&format!("{}.tmp", snapshot_path(dir))).exists());
    }

    #[test]
    fn save_gate_serialization() {
        let gate = Arc::new(SaveGate::new());
        gate.begin();
        gate.begin();
        let g2 = Arc::clone(&gate);
        let t = std::thread::spawn(move || {
            std::thread::sleep(std::time::Duration::from_millis(50));
            g2.end();
            g2.end();
        });
        // wait 必须等到两个 end 全部完成才返回
        gate.wait();
        t.join().unwrap();
        gate.wait(); // 幂等
    }
}
