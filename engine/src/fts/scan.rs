//! 扫描期写事务：worker 的小批次只入有界 Tantivy writer，最后统一发布。
//!
//! 正文不积存在 session：一次仅保留调用者的一批，Tantivy 继续使用固定堆预算、
//! 背压和磁盘段；session 只保留每个变动路径的最终操作。持 writer 锁隔离 SAF/
//! 普通写入/重建；读端始终使用上一份已提交快照，直到最终 commit + reload。
use super::{
    ContentStore, EngineError, EngineResult, HashMap, IndexWriter, MAX_FTS_TEXT, Mutex, StoreCore,
    TantivyDocument, Term,
};

struct ScanState<'a> {
    writer: &'a mut Option<IndexWriter>,
    // true = upsert，false = delete；只存路径，不存整个扫描的正文。
    changes: HashMap<String, bool>,
    dirty: bool,
    failure: Option<String>,
    finished: bool,
}

/// 只能在 `with_scan_writer` 闭包期间借用，可安全共享给 scoped parser workers。
/// staging 返回成功不代表已经持久化；最终结果以外层事务返回值为准。
pub(crate) struct ScanWriter<'a> {
    pub(super) core: &'a StoreCore,
    state: Mutex<ScanState<'a>>,
}

impl ContentStore {
    /// 闭包结束后统一提交（包括正常取消后退出）；无变动时不 commit/reload。
    /// 返回闭包结果与本事务最终 upsert 的去重文档数，纯删除计 0。
    /// 任一 staging/commit 失败都会回滚；panic unwind 同样回滚。若 commit
    /// 已成功但 reader.reload 失败，报“已提交但发布失败”，保留旧读快照供重试。
    ///
    /// 闭包内禁止调用本库的其他写方法（包括 SAF/reset/close），它们会等待同一
    /// writer 锁。has/count/search 可用，看到的是上次已发布快照。
    pub(crate) fn with_scan_writer<R>(
        &self,
        f: impl FnOnce(&ScanWriter<'_>) -> R,
    ) -> EngineResult<(R, usize)> {
        let core = self
            .core()
            .ok_or_else(|| EngineError::new("core: 全文索引不可用"))?;
        let mut guard = core
            .writer
            .lock()
            .map_err(|_| EngineError::new("core: 正文写入器不可用"))?;
        if guard.is_none() {
            return Err(EngineError::new("core: 正文写入器已关闭"));
        }
        let scan = ScanWriter {
            core: &core,
            state: Mutex::new(ScanState {
                writer: &mut guard,
                changes: HashMap::new(),
                dirty: false,
                failure: None,
                finished: false,
            }),
        };
        // 先截住闭包/worker/finish 的 unwind，在非 panicking 上下文释放扫描事务
        // 与共享 writer 锁，再恢复原 panic。否则即使 Drop 回滚成功，跨出本函数的
        // unwind 仍会 poison core.writer，导致之后所有普通写入与扫描永久失败。
        let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            let result = f(&scan);
            let count = scan.finish()?;
            Ok((result, count))
        }));
        drop(scan);
        drop(guard);
        match result {
            Ok(result) => result,
            Err(panic) => std::panic::resume_unwind(panic),
        }
    }
}

impl ScanWriter<'_> {
    /// 归一化/截断/同批去重规则与 add_batch 相同；批间同路径后写覆盖前写。
    pub(crate) fn add_batch(&self, docs: &[(String, String)]) -> EngineResult<usize> {
        self.add_prepared(&prepare_batch(docs))
    }

    pub(super) fn add_prepared(&self, docs: &[(String, String)]) -> EngineResult<usize> {
        let mut state = self
            .state
            .lock()
            .map_err(|_| EngineError::new("core: 扫描正文事务不可用"))?;
        state.check()?;
        for (path, text) in docs {
            // 在触碰 writer 前标脏，确保内部调用若 panic 也会回滚已排队的 delete。
            state.dirty = true;
            let writer = state.writer.as_mut().unwrap();
            writer.delete_term(Term::from_field_text(self.core.f_path, path));
            let mut doc = TantivyDocument::new();
            doc.add_text(self.core.f_path, path.as_str());
            doc.add_text(self.core.f_big, text.as_str());
            doc.add_text(self.core.f_words, text.as_str());
            doc.add_text(self.core.f_text, text.as_str());
            let result = writer.add_document(doc);
            // delete 已暂存，即使 add 失败也必须 rollback，不能把旧正文误删。
            if let Err(e) = result {
                return Err(state.fail(format!("core: 扫描正文暂存失败: {e}")));
            }
            state.changes.insert(path.clone(), true);
        }
        Ok(docs.len())
    }

    /// 暂存删除；重复/不存在路径不计数。可与 upsert 合入同一次 commit。
    pub(crate) fn remove_batch(&self, paths: &[String]) -> EngineResult<usize> {
        let mut state = self
            .state
            .lock()
            .map_err(|_| EngineError::new("core: 扫描正文事务不可用"))?;
        state.check()?;
        let ids = self
            .core
            .id_set
            .read()
            .map_err(|_| state.fail("core: 正文路径集合不可用".into()))?;
        let mut count = 0;
        for path in paths {
            let exists = state
                .changes
                .get(path)
                .copied()
                .unwrap_or_else(|| ids.contains(path));
            if exists {
                state.dirty = true;
                state
                    .writer
                    .as_mut()
                    .unwrap()
                    .delete_term(Term::from_field_text(self.core.f_path, path));
                state.changes.insert(path.clone(), false);
                count += 1;
            }
        }
        Ok(count)
    }

    fn finish(&self) -> EngineResult<usize> {
        let mut state = self
            .state
            .lock()
            .map_err(|_| EngineError::new("core: 扫描正文事务不可用"))?;
        if let Err(e) = state.check() {
            state.rollback()?;
            return Err(e);
        }
        if !state.dirty {
            state.finished = true;
            return Ok(0);
        }
        if let Err(e) = state.writer.as_mut().unwrap().commit() {
            let error = state.fail(format!("core: 扫描正文提交失败: {e}"));
            state.rollback()?;
            return Err(error);
        }
        // commit 已落盘，reload 失败不能假称已回滚磁盘；保持旧 id_set 与旧 reader
        // 一致并报错。后续成功 reload 会从索引完整校准 id_set，可安全重试 upsert。
        state.finished = true;
        if let Err(e) = self.core.reader.reload() {
            self.core
                .ids_need_reload
                .store(true, std::sync::atomic::Ordering::Release);
            return Err(EngineError::new(format!(
                "core: 正文已提交但发布失败，可重试: {e}"
            )));
        }
        if self
            .core
            .ids_need_reload
            .swap(false, std::sync::atomic::Ordering::AcqRel)
        {
            ContentStore::reload_id_set_impl(self.core);
        } else {
            let mut ids = self.core.id_set.write().unwrap();
            for (path, upsert) in &state.changes {
                if *upsert {
                    ids.insert(path.clone());
                } else {
                    ids.remove(path);
                }
            }
        }
        Ok(state.changes.values().filter(|upsert| **upsert).count())
    }
}

impl ScanState<'_> {
    fn check(&self) -> EngineResult<()> {
        if let Some(e) = &self.failure {
            return Err(EngineError::new(e.clone()));
        }
        if self.finished || self.writer.is_none() {
            return Err(EngineError::new("core: 扫描正文事务已结束"));
        }
        Ok(())
    }

    fn fail(&mut self, message: String) -> EngineError {
        self.failure = Some(message.clone());
        EngineError::new(message)
    }

    fn rollback(&mut self) -> EngineResult<()> {
        self.finished = true;
        if self.dirty
            && let Some(writer) = self.writer.as_mut()
            && let Err(e) = writer.rollback()
        {
            // 无法确认 writer 干净时封闭后续写入，绝不让未来事务提交残留操作。
            self.writer.take();
            return Err(EngineError::new(format!(
                "core: 正文事务回滚失败，写入已停用: {e}"
            )));
        }
        Ok(())
    }
}

impl Drop for ScanWriter<'_> {
    fn drop(&mut self) {
        // 即使 worker panic 导致 mutex poison，也要清掉未提交操作。
        let state = self.state.get_mut().unwrap_or_else(|e| e.into_inner());
        if !state.finished {
            let _ = state.rollback();
        }
    }
}

/// 与原 add_batch 一致：先跳过空白，再按路径保留最后一个有效正文。
pub(super) fn prepare_batch(docs: &[(String, String)]) -> Vec<(String, String)> {
    let mut prepared: Vec<(String, String)> = Vec::with_capacity(docs.len());
    let mut seen: HashMap<&str, usize> = HashMap::with_capacity(docs.len());
    for (path, text) in docs {
        let text = crate::textutil::normalize_for_store(text);
        if text.trim().is_empty() {
            continue;
        }
        let text = crate::textutil::truncate_runes(&text, MAX_FTS_TEXT).to_string();
        if text.is_empty() {
            continue;
        }
        if let Some(i) = seen.get(path.as_str()) {
            prepared[*i].1 = text;
        } else {
            seen.insert(path, prepared.len());
            prepared.push((path.clone(), text));
        }
    }
    prepared
}

#[cfg(test)]
mod tests {
    use super::*;

    fn docs(path: &str, text: &str) -> Vec<(String, String)> {
        vec![(path.into(), text.into())]
    }

    fn generation(store: &ContentStore) -> u64 {
        store
            .core()
            .unwrap()
            .reader
            .searcher()
            .generation()
            .generation_id()
    }

    fn opstamp(store: &ContentStore) -> u64 {
        store.core().unwrap().index.load_metas().unwrap().opstamp
    }

    #[test]
    fn workers_stage_many_small_batches_without_committing_or_reloading() {
        let tmp = tempfile::tempdir().unwrap();
        let store = ContentStore::new(tmp.path().to_str().unwrap());
        store.add("/old.txt", "旧正文快照").unwrap();
        let old_stamp = opstamp(&store);
        let old_generation = generation(&store);
        let (result, count) = store
            .with_scan_writer(|scan| {
                std::thread::scope(|scope| {
                    for worker in 0..4 {
                        let store = &store;
                        scope.spawn(move || {
                            for i in 0..8 {
                                let path = format!("/worker{worker}/{i}.txt");
                                assert_eq!(scan.add_batch(&docs(&path, "新批量正文")).unwrap(), 1);
                                assert!(!store.has(&path), "暂存文档不能抢先进入 id_set");
                            }
                        });
                    }
                });
                assert_eq!(opstamp(&store), old_stamp, "worker 小批不得 commit");
                assert_eq!(generation(&store), old_generation, "worker 小批不得 reload");
                assert_eq!(store.search_all("新批量正文", 0).1, 0);
                assert_eq!(store.search_all("旧正文快照", 0).1, 1);
                "completed"
            })
            .unwrap();
        assert_eq!(result, "completed");
        assert_eq!(count, 32);
        assert_eq!(store.count(), 33);
        assert_eq!(store.search_all("新批量正文", 0).1, 32);
        assert!(opstamp(&store) > old_stamp);
        assert!(generation(&store) > old_generation);
    }

    #[test]
    fn empty_scan_does_not_commit_or_reload() {
        let tmp = tempfile::tempdir().unwrap();
        let store = ContentStore::new(tmp.path().to_str().unwrap());
        let old_stamp = opstamp(&store);
        let old_generation = generation(&store);
        let (_, count) = store
            .with_scan_writer(|scan| {
                assert_eq!(scan.add_batch(&[]).unwrap(), 0);
                assert_eq!(scan.add_batch(&docs("/blank", " \n\t ")).unwrap(), 0);
                assert_eq!(scan.remove_batch(&["/missing".into()]).unwrap(), 0);
            })
            .unwrap();
        assert_eq!(count, 0);
        assert_eq!(opstamp(&store), old_stamp);
        assert_eq!(generation(&store), old_generation);
    }

    #[test]
    fn scan_merges_deletes_and_upserts_with_last_operation_winning() {
        let tmp = tempfile::tempdir().unwrap();
        let store = ContentStore::new(tmp.path().to_str().unwrap());
        store.add("/changed", "旧版本正文").unwrap();
        store.add("/stale", "消失文件正文").unwrap();
        let (_, count) = store
            .with_scan_writer(|scan| {
                assert_eq!(
                    scan.remove_batch(&["/changed".into(), "/stale".into()])
                        .unwrap(),
                    2
                );
                scan.add_batch(&docs("/changed", "中间版本正文")).unwrap();
                scan.add_batch(&docs("/changed", "最终版本正文")).unwrap();
                scan.add_batch(&docs("/temporary", "不应发布正文")).unwrap();
                assert_eq!(
                    scan.remove_batch(&["/temporary".into(), "/temporary".into()])
                        .unwrap(),
                    1
                );
                assert!(store.has("/stale"), "删除同样在最终发布后才修改 id_set");
            })
            .unwrap();
        assert_eq!(count, 1);
        assert_eq!(store.count(), 1);
        assert!(store.has("/changed"));
        assert!(!store.has("/stale"));
        assert!(!store.has("/temporary"));
        assert_eq!(store.search_all("最终版本正文", 0).1, 1);
        assert_eq!(store.search_all("中间版本正文", 0).1, 0);
        assert_eq!(store.search_all("旧版本正文", 0).1, 0);
    }

    #[test]
    fn normal_early_exit_commits_already_completed_content() {
        let tmp = tempfile::tempdir().unwrap();
        let store = ContentStore::new(tmp.path().to_str().unwrap());
        // 取消由调度层处理；只要正常退出闭包，已解析/暂存内容仍会统一提交。
        let (_, count) = store
            .with_scan_writer(|scan| {
                scan.add_batch(&docs("/completed", "取消前完成的正文"))
                    .unwrap();
            })
            .unwrap();
        assert_eq!(count, 1);
        assert!(store.has("/completed"));
        assert_eq!(store.search_all("取消前完成", 0).1, 1);
    }

    #[test]
    fn failed_scan_rolls_back_deletes_and_upserts_without_leaking_to_next_commit() {
        let tmp = tempfile::tempdir().unwrap();
        let store = ContentStore::new(tmp.path().to_str().unwrap());
        store.add("/old", "应保留的旧正文").unwrap();
        let result = store.with_scan_writer(|scan| {
            scan.remove_batch(&["/old".into()]).unwrap();
            scan.add_batch(&docs("/failed", "失败事务正文")).unwrap();
            // 故障注入：模拟 writer.add_document/commit 失败后的毒化状态。
            scan.state.lock().unwrap().fail("injected failure".into());
            assert!(scan.add_batch(&docs("/later", "不能继续暂存")).is_err());
        });
        assert!(result.is_err());
        assert!(store.has("/old"));
        assert!(!store.has("/failed"));
        assert_eq!(store.search_all("应保留的旧正文", 0).1, 1);
        store.add("/next", "后续正常事务").unwrap();
        assert_eq!(store.search_all("失败事务正文", 0).1, 0);
        assert!(store.has("/old"), "下一次 commit 不能带上失败的删除操作");
        assert_eq!(store.count(), 2);
    }

    #[test]
    fn panic_rolls_back_poisoned_session_without_poisoning_shared_writer() {
        let tmp = tempfile::tempdir().unwrap();
        let store = ContentStore::new(tmp.path().to_str().unwrap());
        store.add("/old", "异常后仍保留旧正文").unwrap();
        let old_stamp = opstamp(&store);
        let old_generation = generation(&store);
        let panic = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            store.with_scan_writer(|scan| {
                scan.remove_batch(&["/old".into()]).unwrap();
                scan.add_batch(&docs("/failed", "异常事务不能发布"))
                    .unwrap();
                // 真实 worker panic，同时 poison session 私有锁，模拟 writer 调用
                // 或 worker 在临界区异常。外层共享 writer 锁必须保持可继续使用。
                std::thread::scope(|scope| {
                    scope.spawn(|| {
                        let _state = scan.state.lock().unwrap();
                        panic!("injected parser worker panic");
                    });
                });
            })
        }));
        assert!(panic.is_err(), "原始 panic 应在清理锁后继续传播");
        assert!(!store.core().unwrap().writer.is_poisoned());
        assert_eq!(opstamp(&store), old_stamp);
        assert_eq!(generation(&store), old_generation);
        assert!(store.has("/old"));
        assert!(!store.has("/failed"));
        assert_eq!(store.search_all("异常后仍保留旧正文", 0).1, 1);

        store.add("/next", "异常之后普通写入成功").unwrap();
        let (_, count) = store
            .with_scan_writer(|scan| scan.add_batch(&docs("/next-scan", "异常之后扫描成功")))
            .unwrap();
        assert_eq!(count, 1);
        assert_eq!(store.count(), 3);
        assert!(store.has("/old"));
        assert_eq!(store.search_all("异常事务不能发布", 0).1, 0);
        assert_eq!(store.search_all("异常之后普通写入成功", 0).1, 1);
        assert_eq!(store.search_all("异常之后扫描成功", 0).1, 1);
    }

    #[test]
    fn saf_failure_does_not_rollback_scan_or_leak_into_next_scan() {
        let tmp = tempfile::tempdir().unwrap();
        let store = ContentStore::new(tmp.path().to_str().unwrap());
        store
            .with_scan_writer(|scan| scan.add_batch(&docs("/local", "扫描提交的正文")))
            .unwrap()
            .0
            .unwrap();
        let row = crate::types::IngestEntry {
            path: "content://tree/document".into(),
            name: "document.txt".into(),
            size: 20,
            mtime: 1,
            kind: "file".into(),
            content: "授权目录失败正文".into(),
            reuse_content: false,
        };
        let rows = vec![Ok(row), Err(EngineError::new("invalid manifest row"))];
        assert!(
            store
                .sync_saf(rows.into_iter(), |p| p.starts_with("content:"))
                .is_err()
        );
        store
            .with_scan_writer(|scan| scan.add_batch(&docs("/next", "后续扫描正文")))
            .unwrap()
            .0
            .unwrap();
        assert_eq!(store.count(), 2);
        assert_eq!(store.search_all("扫描提交的正文", 0).1, 1);
        assert_eq!(store.search_all("授权目录失败正文", 0).1, 0);
        assert!(!store.has("content://tree/document"));
    }
}
