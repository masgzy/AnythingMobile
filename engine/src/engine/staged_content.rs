//! 后台准备全文库；首次正文读写或关闭才汇合，名称快照可独立使用。

use std::ops::Deref;
use std::sync::{Mutex, OnceLock};
use std::thread::{Builder, JoinHandle};

use crate::fts::ContentStore;

pub(super) struct StagedContent {
    store: OnceLock<ContentStore>,
    worker: Mutex<Option<JoinHandle<ContentStore>>>,
}

impl StagedContent {
    pub(super) fn start(
        data_dir: &str,
        open: impl FnOnce(&str) -> ContentStore + Send + 'static,
    ) -> Self {
        let dir = data_dir.to_owned();
        let worker = Builder::new()
            .name("anything-fts".into())
            .spawn(move || open(&dir));
        let store = OnceLock::new();
        if worker.is_err() {
            // 系统拒绝创建线程时回退到原来的同步打开，不留下无人完成的等待。
            store.get_or_init(|| {
                std::panic::catch_unwind(|| ContentStore::new(data_dir))
                    .unwrap_or_else(|_| ContentStore::broken(Default::default()))
            });
        }
        Self {
            store,
            worker: Mutex::new(worker.ok()),
        }
    }

    pub(super) fn ready(&self) -> Option<&ContentStore> {
        self.store.get()
    }

    pub(super) fn wait(&self) -> &ContentStore {
        // 只由第一个访问者取走句柄；即使初始化 panic，也发布统一的降级实例。
        self.store.get_or_init(|| {
            let worker = self.worker.lock().unwrap().take().unwrap();
            worker
                .join()
                .unwrap_or_else(|_| ContentStore::broken(Default::default()))
        })
    }
}

impl Deref for StagedContent {
    type Target = ContentStore;

    fn deref(&self) -> &Self::Target {
        self.wait()
    }
}

impl Drop for StagedContent {
    fn drop(&mut self) {
        // 构造中途退出或未显式 close：不能 detach 仍可能持有目录写锁的线程。
        if let Some(worker) = self.worker.get_mut().unwrap().take() {
            let _ = worker.join();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::ContentStore;
    use crate::engine::EngineImpl;
    use std::sync::{Arc, mpsc};
    use std::time::Duration;

    // 让后台线程持有真实的 writer 但暂不交给引擎。超时仅用于防止回归时死锁。
    fn paused_open(dir: &str) -> (Arc<EngineImpl>, mpsc::Sender<()>) {
        let (opened, started) = mpsc::channel();
        let (release, gate) = mpsc::channel();
        let engine = EngineImpl::new_staged(1, dir, move |dir| {
            let store = ContentStore::new(dir);
            assert!(!store.is_broken());
            opened.send(()).unwrap();
            gate.recv_timeout(Duration::from_secs(20)).unwrap();
            store
        })
        .unwrap();
        started.recv_timeout(Duration::from_secs(20)).unwrap();
        (engine, release)
    }

    fn total(engine: &EngineImpl, tab: &str) -> usize {
        let request = serde_json::json!({
            "query":"星辰", "tab":tab, "sort":"ORIGINAL", "descending":false,
            "extensions":[], "offset":0, "limit":10
        });
        let page = engine.search_page(&request.to_string()).unwrap();
        serde_json::from_str::<serde_json::Value>(&page).unwrap()["total"]
            .as_u64()
            .unwrap() as usize
    }

    #[test]
    fn snapshot_and_trim_do_not_wait_for_content_but_reads_and_writes_share_it() {
        let tmp = tempfile::tempdir().unwrap();
        let dir = tmp.path().to_str().unwrap();
        let seed = EngineImpl::new(1, dir).unwrap();
        seed.names.add("/星辰.pdf", 10, 1);
        seed.dirs.add("/星辰目录", 0, 1);
        seed.add_document_text("/星辰.pdf", "星辰大海").unwrap();
        seed.schedule_snapshot();
        seed.close();

        let (engine, release) = paused_open(dir);
        std::thread::scope(|scope| {
            let read = scope.spawn(|| total(&engine, "content"));
            let write = scope.spawn(|| engine.add_document_text("/新增.pdf", "山川"));
            assert_eq!(total(&engine, "name"), 1);
            assert_eq!(total(&engine, "dir"), 1);
            engine.trim_memory();
            assert!(engine.content.ready().is_none());
            assert!(!read.is_finished() && !write.is_finished());
            release.send(()).unwrap();
            assert_eq!(read.join().unwrap(), 1);
            write.join().unwrap().unwrap();
        });
        assert!(engine.content.has("/新增.pdf"));
        engine.close();
    }

    #[test]
    fn close_and_drop_release_unclaimed_writer_before_reopen() {
        let tmp = tempfile::tempdir().unwrap();
        let dir = tmp.path().to_str().unwrap();
        let (engine, release) = paused_open(dir);
        release.send(()).unwrap();
        // 仍有 Arc 引用时 close 也必须释放写锁，不可仅依赖最后一次 drop。
        Arc::clone(&engine).close();
        assert!(engine.content.ready().unwrap().is_broken());
        let (next, release) = paused_open(dir);
        release.send(()).unwrap();
        drop(next);
        assert!(!ContentStore::new(dir).is_broken());
    }

    #[test]
    fn failed_background_open_degrades_only_content() {
        let engine = EngineImpl::new_staged(1, "", |_| panic!("injected open failure")).unwrap();
        engine.names.add("/星辰.pdf", 10, 1);
        assert!(engine.add_document_text("/星辰.pdf", "星辰").is_err());
        assert_eq!(total(&engine, "content"), 0);
        assert_eq!(total(&engine, "name"), 1);
        engine.close();
    }
}
