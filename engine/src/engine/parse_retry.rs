//! 有界的文档解析失败缓存；元数据变化、显式失效或退避到期后仍会重试。
//!
//! 只保存失败元数据，不保存正文，也不依据文档路径执行任何文件写入/删除。

use std::collections::BTreeMap;
use std::fs::{self, File, OpenOptions};
use std::io::{self, Read, Write};
use std::path::Path;
use std::sync::atomic::{AtomicU64, Ordering};

use serde::{Deserialize, Serialize};

// 解析器语义变化时递增，旧缓存自动失效。
const REVISION: u32 = 1;
const FILE_NAME: &str = "parse-retry.json";
const MAX_FILE_BYTES: usize = 2 * 1024 * 1024;
const MAX_ENTRIES: usize = 1024;
const MAX_PATH_BYTES: usize = 4096;
// JSON 最坏转义为每字节 6 字节；此预算也给条目元数据留下足够空间。
const MAX_TOTAL_PATH_BYTES: usize = MAX_FILE_BYTES / 8;
const BASE_RETRY_MS: i64 = 60_000;
const MAX_RETRY_MS: i64 = 15 * 60_000;
const MAX_FAILURES: u8 = 5;
static TEMP_SEQUENCE: AtomicU64 = AtomicU64::new(0);

#[derive(Debug, Deserialize, Serialize)]
struct Failure {
    size: u64,
    mtime: i64,
    failed_at_ms: i64,
    failures: u8,
}

impl Failure {
    fn delay_ms(&self) -> i64 {
        (BASE_RETRY_MS * (1_i64 << self.failures.saturating_sub(1).min(4))).min(MAX_RETRY_MS)
    }

    fn matches(&self, size: u64, mtime: i64) -> bool {
        self.size == size && self.mtime == mtime
    }
}

#[derive(Deserialize, Serialize)]
struct SavedCache {
    revision: u32,
    entries: BTreeMap<String, Failure>,
}

#[derive(Debug, Default)]
pub(super) struct ParseRetryCache {
    entries: BTreeMap<String, Failure>,
    dirty: bool,
}

impl ParseRetryCache {
    /// 空目录表示仅内存使用。缺失、损坏、过大及旧版本缓存均静默忽略。
    pub(super) fn load(data_dir: &str) -> Self {
        if data_dir.is_empty() {
            return Self::default();
        }
        let load = || -> Option<SavedCache> {
            let file = File::open(Path::new(data_dir).join(FILE_NAME)).ok()?;
            let metadata = file.metadata().ok()?;
            if !metadata.is_file() || metadata.len() > MAX_FILE_BYTES as u64 {
                return None;
            }
            // metadata 检查后文件也可能增长，take 是真正的读取硬上限。
            let mut bytes = Vec::new();
            file.take(MAX_FILE_BYTES as u64 + 1)
                .read_to_end(&mut bytes)
                .ok()?;
            if bytes.len() > MAX_FILE_BYTES {
                return None;
            }
            let saved: SavedCache = serde_json::from_slice(&bytes).ok()?;
            if saved.revision != REVISION
                || saved.entries.len() > MAX_ENTRIES
                || saved.entries.keys().map(String::len).sum::<usize>() > MAX_TOTAL_PATH_BYTES
                || saved.entries.iter().any(|(path, entry)| {
                    path.len() > MAX_PATH_BYTES || !(1..=MAX_FAILURES).contains(&entry.failures)
                })
            {
                return None;
            }
            Some(saved)
        };
        load().map_or_else(Self::default, |saved| Self {
            entries: saved.entries,
            dirty: false,
        })
    }

    pub(super) fn should_skip(&self, path: &str, size: u64, mtime: i64, now_ms: i64) -> bool {
        self.entries.get(path).is_some_and(|entry| {
            entry.matches(size, mtime)
                // 时钟回退不能让旧的未来重试时间无限延长等待。
                && now_ms >= entry.failed_at_ms
                && now_ms.saturating_sub(entry.failed_at_ms) < entry.delay_ms()
        })
    }

    pub(super) fn record_failure(&mut self, path: &str, size: u64, mtime: i64, now_ms: i64) {
        if path.len() > MAX_PATH_BYTES {
            return;
        }
        let failures = self.entries.get(path).map_or(1, |entry| {
            if entry.matches(size, mtime) && now_ms >= entry.failed_at_ms {
                entry.failures.saturating_add(1).min(MAX_FAILURES)
            } else {
                1
            }
        });
        self.entries.insert(
            path.to_owned(),
            Failure {
                size,
                mtime,
                failed_at_ms: now_ms,
                failures,
            },
        );
        self.dirty = true;
        let mut path_bytes: usize = self.entries.keys().map(String::len).sum();
        while self.entries.len() > MAX_ENTRIES || path_bytes > MAX_TOTAL_PATH_BYTES {
            // 先淘汰最久未失败的条目；同一毫秒以路径排序保证结果稳定。
            let oldest = self
                .entries
                .iter()
                .min_by_key(|(_, entry)| entry.failed_at_ms)
                .map(|(path, _)| path.clone())
                .expect("over-budget cache cannot be empty");
            path_bytes -= oldest.len();
            self.entries.remove(&oldest);
        }
    }

    pub(super) fn remove(&mut self, path: &str) {
        self.dirty |= self.entries.remove(path).is_some();
    }

    pub(super) fn clear(&mut self) {
        if !self.entries.is_empty() {
            self.entries.clear();
            self.dirty = true;
        }
    }

    pub(super) fn retain(&mut self, mut exists: impl FnMut(&str) -> bool) {
        let old_len = self.entries.len();
        self.entries.retain(|path, _| exists(path));
        self.dirty |= self.entries.len() != old_len;
    }

    /// 失败不清 dirty，供下一轮重试；只清理本方法独占创建的临时文件。
    pub(super) fn save_if_dirty(&mut self, data_dir: &str) -> io::Result<()> {
        if !self.dirty || data_dir.is_empty() {
            return Ok(());
        }
        #[derive(Serialize)]
        struct SavedCacheRef<'a> {
            revision: u32,
            entries: &'a BTreeMap<String, Failure>,
        }
        let bytes = serde_json::to_vec(&SavedCacheRef {
            revision: REVISION,
            entries: &self.entries,
        })?;
        if bytes.len() > MAX_FILE_BYTES {
            return Err(io::Error::new(
                io::ErrorKind::InvalidData,
                "parse retry cache too large",
            ));
        }
        let dir = Path::new(data_dir);
        fs::create_dir_all(dir)?;
        let mut attempts = 0;
        let (temp_path, mut file) = loop {
            attempts += 1;
            let sequence = TEMP_SEQUENCE.fetch_add(1, Ordering::Relaxed);
            let path = dir.join(format!(
                ".{FILE_NAME}.{}.{sequence}.tmp",
                std::process::id()
            ));
            match OpenOptions::new().write(true).create_new(true).open(&path) {
                Ok(file) => break (path, file),
                Err(error) if error.kind() == io::ErrorKind::AlreadyExists && attempts < 16 => {
                    continue;
                }
                Err(error) => return Err(error),
            }
        };
        let result = (|| {
            file.write_all(&bytes)?;
            file.sync_all()?;
            drop(file);
            fs::rename(&temp_path, dir.join(FILE_NAME))
        })();
        if result.is_err() {
            let _ = fs::remove_file(&temp_path);
        } else {
            self.dirty = false;
        }
        result
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn matching_metadata_skips_until_first_retry_and_changes_do_not_skip() {
        let mut cache = ParseRetryCache::load("");
        cache.record_failure("/empty.pdf", 12, 34, 1_000);
        assert!(cache.should_skip("/empty.pdf", 12, 34, 1_000));
        assert!(cache.should_skip("/empty.pdf", 12, 34, 60_999));
        assert!(!cache.should_skip("/empty.pdf", 12, 34, 61_000));
        assert!(!cache.should_skip("/empty.pdf", 13, 34, 1_001));
        assert!(!cache.should_skip("/empty.pdf", 12, 35, 1_001));
        assert!(!cache.should_skip("/other.pdf", 12, 34, 1_001));
    }

    #[test]
    fn repeated_failures_back_off_but_never_longer_than_fifteen_minutes() {
        let mut cache = ParseRetryCache::default();
        let mut now = 1_000;
        for delay in [60_000, 120_000, 240_000, 480_000, 900_000, 900_000] {
            cache.record_failure("/bad.pdf", 1, 2, now);
            assert!(cache.should_skip("/bad.pdf", 1, 2, now + delay - 1));
            assert!(!cache.should_skip("/bad.pdf", 1, 2, now + delay));
            now += delay;
        }
        cache.record_failure("/bad.pdf", 2, 2, now);
        assert!(!cache.should_skip("/bad.pdf", 2, 2, now + BASE_RETRY_MS));
    }

    #[test]
    fn cache_is_bounded_and_evicts_oldest_failures() {
        let mut cache = ParseRetryCache::default();
        for n in 0..MAX_ENTRIES + 10 {
            cache.record_failure(&format!("/{n}.pdf"), 1, 2, n as i64);
        }
        assert_eq!(cache.entries.len(), MAX_ENTRIES);
        assert!(!cache.entries.contains_key("/0.pdf"));
        assert!(
            cache
                .entries
                .contains_key(&format!("/{}.pdf", MAX_ENTRIES + 9))
        );
        for n in 0..100 {
            cache.record_failure(&format!("/{n}{}", "x".repeat(4000)), 1, 2, 10_000 + n);
        }
        assert!(cache.entries.keys().map(String::len).sum::<usize>() <= MAX_TOTAL_PATH_BYTES);
        cache.record_failure(&"x".repeat(MAX_PATH_BYTES + 1), 1, 2, 20_000);
        assert!(
            cache
                .entries
                .keys()
                .all(|path| path.len() <= MAX_PATH_BYTES)
        );
    }

    #[test]
    fn save_reopen_preserves_backoff_and_clean_saves_do_not_write() {
        let tmp = tempfile::tempdir().unwrap();
        let dir = tmp.path().to_str().unwrap();
        let mut cache = ParseRetryCache::load(dir);
        cache.save_if_dirty(dir).unwrap();
        assert!(!tmp.path().join(FILE_NAME).exists());
        cache.record_failure("/bad.pdf", 1, 2, 1_000);
        cache.record_failure("/bad.pdf", 1, 2, 61_000);
        cache.save_if_dirty(dir).unwrap();
        assert!(!cache.dirty);
        let reopened = ParseRetryCache::load(dir);
        assert!(reopened.should_skip("/bad.pdf", 1, 2, 180_999));
        assert!(!reopened.should_skip("/bad.pdf", 1, 2, 181_000));
        assert_eq!(fs::read_dir(tmp.path()).unwrap().count(), 1);
    }

    #[test]
    fn corrupt_oversized_and_old_revision_files_are_ignored() {
        let tmp = tempfile::tempdir().unwrap();
        let dir = tmp.path().to_str().unwrap();
        let path = tmp.path().join(FILE_NAME);
        for bytes in [
            b"not json".as_slice(),
            br#"{"revision":0,"entries":{}}"#,
            br#"{"revision":1,"entries":{"/a":{"size":1,"mtime":2,"failed_at_ms":3,"failures":0}}}"#,
        ] {
            fs::write(&path, bytes).unwrap();
            assert!(ParseRetryCache::load(dir).entries.is_empty());
        }
        File::create(&path)
            .unwrap()
            .set_len(MAX_FILE_BYTES as u64 + 1)
            .unwrap();
        assert!(ParseRetryCache::load(dir).entries.is_empty());
    }

    #[test]
    fn clock_rollback_invalidates_entry_and_resets_next_failure_delay() {
        let mut cache = ParseRetryCache::default();
        cache.record_failure("/bad.pdf", 1, 2, 1_000_000);
        cache.record_failure("/bad.pdf", 1, 2, 1_060_000);
        assert!(!cache.should_skip("/bad.pdf", 1, 2, 900_000));
        cache.record_failure("/bad.pdf", 1, 2, 900_000);
        assert!(cache.should_skip("/bad.pdf", 1, 2, 959_999));
        assert!(!cache.should_skip("/bad.pdf", 1, 2, 960_000));
        cache.record_failure("/edge.pdf", 1, 2, i64::MIN);
        assert!(!cache.should_skip("/edge.pdf", 1, 2, i64::MAX));
    }

    #[test]
    fn remove_retain_and_clear_persist_invalidations() {
        let tmp = tempfile::tempdir().unwrap();
        let dir = tmp.path().to_str().unwrap();
        let mut cache = ParseRetryCache::load(dir);
        for path in ["/a.pdf", "/b.pdf", "/c.pdf"] {
            cache.record_failure(path, 1, 2, 1_000);
        }
        cache.save_if_dirty(dir).unwrap();
        cache.remove("/a.pdf");
        assert!(!cache.should_skip("/a.pdf", 1, 2, 1_000));
        cache.retain(|path| path == "/b.pdf");
        assert_eq!(cache.entries.len(), 1);
        cache.save_if_dirty(dir).unwrap();
        let mut reopened = ParseRetryCache::load(dir);
        assert!(reopened.should_skip("/b.pdf", 1, 2, 1_000));
        reopened.clear();
        assert!(reopened.dirty);
        reopened.save_if_dirty(dir).unwrap();
        assert!(ParseRetryCache::load(dir).entries.is_empty());
    }

    #[test]
    fn failed_save_remains_dirty_and_empty_data_dir_does_not_write() {
        let tmp = tempfile::tempdir().unwrap();
        let blocker = tmp.path().join("not-a-directory");
        fs::write(&blocker, b"keep").unwrap();
        let mut cache = ParseRetryCache::default();
        cache.record_failure("/bad.pdf", 1, 2, 1_000);
        cache.save_if_dirty("").unwrap();
        assert!(cache.dirty);
        assert!(cache.save_if_dirty(blocker.to_str().unwrap()).is_err());
        assert!(cache.dirty);
        assert_eq!(fs::read(&blocker).unwrap(), b"keep");
        cache.save_if_dirty(tmp.path().to_str().unwrap()).unwrap();
        assert!(!cache.dirty);
    }
}
