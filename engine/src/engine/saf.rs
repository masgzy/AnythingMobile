//! SAF 私有暂存清单。只接收引擎目录下的临时文件名，不接受任意路径。
use super::{AtomicBool, EngineError, EngineResult, HashSet, IngestEntry, Ordering, Path};
use std::io::{BufRead, BufReader, Read};

pub(super) struct ScanGuard<'a>(pub &'a AtomicBool);
impl Drop for ScanGuard<'_> {
    fn drop(&mut self) {
        self.0.store(false, Ordering::Release);
    }
}

#[derive(serde::Deserialize)]
#[serde(deny_unknown_fields)]
struct Envelope {
    saf: Option<Vec<IngestEntry>>,
    saf_stage: Option<Stage>,
}

#[derive(serde::Deserialize)]
struct Stage {
    file: String,
    count: usize,
    merge: bool,
    sources: HashSet<String>,
    preserve: HashSet<String>,
}

pub(super) struct Scope {
    pub merge: bool,
    preserve: HashSet<String>,
}

fn source(path: &str) -> Option<&str> {
    // DocumentsContract 将整个 documentId 编为单个 URI 段（包括其中的斜杠）。
    path.rsplit_once('/')
        .filter(|(_, id)| !id.is_empty())
        .map(|(tree, _)| tree)
}

impl Scope {
    pub fn contains(&self, path: &str) -> bool {
        if !path.starts_with("content://") {
            return !self.merge;
        }
        !source(path).is_some_and(|tree| self.preserve.contains(tree))
    }
}

pub(super) struct Feed {
    pub scope: Scope,
    pub entries: Box<dyn Iterator<Item = EngineResult<IngestEntry>>>,
}

fn invalid() -> EngineError {
    EngineError::new("core: 授权目录清单不完整或来源无效")
}

impl Feed {
    pub fn open(json: &str, dir: &str) -> EngineResult<Self> {
        let merge = json.trim_start().starts_with('{');
        let items: Vec<IngestEntry> = if merge {
            let feed: Envelope = serde_json::from_str(json)?;
            match (feed.saf, feed.saf_stage) {
                (Some(items), None) => items,
                (None, Some(stage)) => return Self::staged(stage, dir),
                _ => return Err(invalid()),
            }
        } else {
            serde_json::from_str(json)?
        };
        if merge && items.iter().any(|e| !e.path.starts_with("content://")) {
            return Err(invalid());
        }
        Ok(Self {
            scope: Scope {
                merge,
                preserve: HashSet::new(),
            },
            entries: Box::new(
                items
                    .into_iter()
                    .filter(|e| !e.path.is_empty() && !e.name.is_empty())
                    .map(Ok),
            ),
        })
    }

    fn staged(stage: Stage, dir: &str) -> EngineResult<Self> {
        let Stage {
            file,
            count,
            merge,
            sources,
            preserve,
        } = stage;
        let suffix = file
            .strip_prefix("saf-")
            .and_then(|s| s.strip_suffix(".jsonl"))
            .ok_or_else(invalid)?;
        if dir.is_empty()
            || suffix.is_empty()
            || !suffix.bytes().all(|b| b.is_ascii_digit())
            || count > 80_000
            || sources.is_empty()
            || !sources.is_disjoint(&preserve)
            || !sources.iter().chain(&preserve).all(|s| {
                s.starts_with("content://") && s.ends_with("/document") && s.contains("/tree/")
            })
        {
            return Err(invalid());
        }
        let path = Path::new(dir).join(file);
        if !path.symlink_metadata()?.is_file() {
            return Err(invalid());
        }
        let mut input = BufReader::with_capacity(64 << 10, std::fs::File::open(path)?);
        let mut line = Vec::new();
        let mut remaining = count;
        let entries = std::iter::from_fn(move || {
            line.clear();
            // 1 MiB 正文加 JSON 转义和 URI 余量。缺尾换行、缺行或多行均拒绝提交。
            let len = match input.by_ref().take(8 << 20).read_until(b'\n', &mut line) {
                Ok(n) => n,
                Err(e) => return Some(Err(e.into())),
            };
            if len == 0 && remaining == 0 {
                return None;
            }
            if remaining == 0 || line.last() != Some(&b'\n') {
                return Some(Err(invalid()));
            }
            remaining -= 1;
            let row = serde_json::from_slice::<IngestEntry>(&line)
                .map_err(EngineError::from)
                .and_then(|e| {
                    if e.name.is_empty()
                        || !matches!(e.kind.as_str(), "file" | "folder")
                        || !source(&e.path).is_some_and(|s| sources.contains(s))
                    {
                        return Err(invalid());
                    }
                    Ok(e)
                });
            Some(row)
        });
        Ok(Self {
            scope: Scope { merge, preserve },
            entries: Box::new(entries),
        })
    }
}

#[cfg(test)]
mod tests {
    use crate::engine::EngineImpl;
    use serde_json::json;
    use std::io::Write;

    const A: &str = "content://p/tree/A/document";
    const AB: &str = "content://p/tree/AB/document";

    fn row(tree: &str, id: &str, text: &str) -> serde_json::Value {
        json!({"path":format!("{tree}/{id}"),"name":format!("{id}.pdf"),"kind":"file","size":10,"mtime":5,"content":text})
    }

    fn manifest(count: usize, merge: bool) -> String {
        json!({"saf_stage":{"file":"saf-1.jsonl","merge":merge,"sources":[AB],"preserve":[A],"count":count}}).to_string()
    }

    #[test]
    fn saf_stage_preserves_failed_tree_not_similarly_named_or_removed_sources() {
        let tmp = tempfile::tempdir().unwrap();
        let dir = tmp.path().to_str().unwrap();
        let e = EngineImpl::new(1, dir).unwrap();
        let mut folder = row(A, "文件夹", "");
        folder["kind"] = json!("folder");
        let seed = json!([
            row(A, "旧件", "保留正文"),
            folder,
            row(AB, "旧件", "删除正文"),
            row("content://p/tree/C/document", "移除授权", "不再收录"),
            row("/disk", "磁盘", "物理正文")
        ]);
        e.ingest(&seed.to_string()).unwrap();
        let file = tmp.path().join("saf-1.jsonl");
        let mut output = std::io::BufWriter::new(std::fs::File::create(&file).unwrap());
        for i in 0..1500 {
            writeln!(
                output,
                "{}",
                row(
                    AB,
                    &format!("新件%2F{i}"),
                    if i % 50 == 0 { "更新正文" } else { "" }
                )
            )
            .unwrap();
        }
        output.flush().unwrap();
        e.ingest(&manifest(1500, true)).unwrap();
        e.close();
        let e = EngineImpl::new(1, dir).unwrap();
        assert_eq!(e.names.count(), 1502);
        assert_eq!(e.dirs.count(), 1);
        assert_eq!(e.content.search_all("更新", 40).1, 30);
        assert_eq!(e.content.search_all("删除", 10).1, 0);
        assert_eq!(e.content.search_all("物理", 10).1, 1);
        assert_eq!(e.content.search_all("保留", 10).1, 1);
        assert_eq!(e.content.search_all("不再", 10).1, 0);
        std::fs::write(file, "").unwrap();
        e.ingest(&manifest(0, false)).unwrap();
        assert_eq!(e.names.count(), 1);
        assert_eq!(e.content.count(), 1);
        assert!(e.can_reuse_saf(&format!("{A}/旧件"), "旧件.pdf", 10, 5));
        e.close();
    }

    #[test]
    fn saf_stage_errors_rollback_pending_text_and_do_not_leak_into_next_commit() {
        let tmp = tempfile::tempdir().unwrap();
        let e = EngineImpl::new(1, tmp.path().to_str().unwrap()).unwrap();
        e.ingest(&json!([row(AB, "旧件", "原始正文")]).to_string())
            .unwrap();
        let file = tmp.path().join("saf-1.jsonl");
        let first = row(AB, "旧件", "错误正文");
        for tail in [
            String::new(),
            "bad\n".to_owned(),
            format!("{}\n", row(A, "越界", "不能更新")),
            format!("{}", row(AB, "未完成", "缺换行")),
        ] {
            std::fs::write(&file, format!("{first}\n{tail}")).unwrap();
            assert!(e.ingest(&manifest(2, true)).is_err());
            assert!(!e.is_scanning());
            assert_eq!(e.content.search_all("原始", 5).1, 1);
            assert_eq!(e.names.count(), 1);
        }
        assert!(
            e.ingest(&manifest(1, true).replace("saf-1.jsonl", "../saf-1.jsonl"))
                .is_err()
        );
        let mut reuse = row(AB, "旧件", "");
        reuse["reuse_content"] = json!(true);
        std::fs::write(&file, format!("{reuse}\n{}\n", row(AB, "新增", "有效正文"))).unwrap();
        e.ingest(&manifest(2, true)).unwrap();
        assert_eq!(e.content.search_all("错误", 10).1, 0);
        assert_eq!(e.content.search_all("原始", 10).1, 1);
        assert_eq!(e.content.search_all("有效", 10).1, 1);
        e.close();
    }
}
