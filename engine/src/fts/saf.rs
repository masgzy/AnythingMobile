//! 每次只把一条正文交给 Tantivy 的有界 writer。reader 在完整清单提交后才刷新。
use super::{
    ContentStore, EngineError, EngineResult, HashSet, MAX_FTS_TEXT, TantivyDocument, Term,
};
use crate::types::IngestEntry;

#[derive(Default)]
pub(crate) struct Batch {
    pub metadata: Vec<IngestEntry>,
    pub found: i64,
    pub indexed: i64,
}

impl ContentStore {
    pub(crate) fn sync_saf(
        &self,
        rows: impl Iterator<Item = EngineResult<IngestEntry>>,
        in_scope: impl Fn(&str) -> bool,
    ) -> EngineResult<Batch> {
        let mut batch = Batch::default();
        let Some(core) = self.core() else {
            // 全文库不可用时仍保留按名称搜索的降级路径。
            for row in rows {
                let mut row = row?;
                if !row.content.is_empty() {
                    batch.found += 1;
                }
                row.content = String::new();
                batch.metadata.push(row);
            }
            return Ok(batch);
        };
        let mut lock = core
            .writer
            .lock()
            .map_err(|_| EngineError::new("core: 正文写入器不可用"))?;
        let writer = lock
            .as_mut()
            .ok_or_else(|| EngineError::new("core: 正文写入器已关闭"))?;
        let mut retained = HashSet::new();
        let mut dirty = false;
        let failure = |e| EngineError::new(format!("core: 授权目录正文写入失败: {e}"));
        let result: EngineResult<()> = (|| {
            for row in rows {
                let mut row = row?;
                let text = std::mem::take(&mut row.content);
                if row.reuse_content {
                    retained.insert(row.path.clone());
                } else if row.kind != "folder" && !text.is_empty() {
                    batch.found += 1;
                    let clean = crate::textutil::normalize_for_store(&text);
                    let clean = crate::textutil::truncate_runes(&clean, MAX_FTS_TEXT);
                    if !clean.trim().is_empty() {
                        let mut doc = TantivyDocument::new();
                        doc.add_text(core.f_path, &row.path);
                        doc.add_text(core.f_big, clean);
                        doc.add_text(core.f_words, clean);
                        doc.add_text(core.f_text, clean);
                        dirty = true;
                        writer.delete_term(Term::from_field_text(core.f_path, &row.path));
                        writer.add_document(doc).map_err(failure)?;
                        retained.insert(row.path.clone());
                        batch.indexed += 1;
                    }
                }
                batch.metadata.push(row);
            }
            for path in core.id_set.read().unwrap().iter() {
                if in_scope(path) && !retained.contains(path) {
                    dirty = true;
                    writer.delete_term(Term::from_field_text(core.f_path, path));
                }
            }
            if dirty {
                writer.commit().map_err(failure)?;
            }
            Ok(())
        })();
        if let Err(e) = result {
            if dirty && let Err(rollback_error) = writer.rollback() {
                // 与扫描事务一致：回滚失败后不允许后续提交残留操作。
                lock.take();
                return Err(failure(rollback_error));
            }
            return Err(e);
        }
        if dirty {
            if let Err(e) = core.reader.reload() {
                core.ids_need_reload
                    .store(true, std::sync::atomic::Ordering::Release);
                return Err(EngineError::new(format!(
                    "core: 授权目录正文已提交但发布失败，可重试: {e}"
                )));
            }
            if core
                .ids_need_reload
                .swap(false, std::sync::atomic::Ordering::AcqRel)
            {
                ContentStore::reload_id_set_impl(&core);
            } else {
                let mut ids = core.id_set.write().unwrap();
                ids.retain(|p| !in_scope(p));
                ids.extend(retained);
            }
        }
        Ok(batch)
    }
}
