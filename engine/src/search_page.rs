//! 单页 JNI 协议：只检索请求的页签，计数在筛选之后、切页之前。
pub use crate::sort::{SortItem, SortKey};
use crate::types::FileHit;

/// JNI 层提供请求独立的探针；`None` 表示本次工作被取消，不是空结果。
pub(crate) type CancelProbe<'a> = &'a mut dyn FnMut() -> bool;

pub(crate) fn checkpoint(cancel: &mut CancelProbe<'_>) -> Option<()> {
    (!cancel()).then_some(())
}

#[derive(Debug, Clone, Copy, serde::Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Tab {
    Name,
    Content,
    Dir,
}

#[derive(Debug, serde::Deserialize)]
pub struct PageRequest {
    pub query: String,
    pub tab: Tab,
    pub sort: SortKey,
    pub descending: bool,
    pub extensions: Vec<String>,
    pub offset: usize,
    pub limit: usize,
}

impl PageRequest {
    pub(crate) fn original(limit: usize) -> Self {
        Self {
            query: String::new(),
            tab: Tab::Name,
            sort: SortKey::Original,
            descending: false,
            extensions: vec![],
            offset: 0,
            limit,
        }
    }

    pub fn compare(&self, a: SortItem<'_>, b: SortItem<'_>) -> std::cmp::Ordering {
        crate::sort::compare(self.sort, self.descending, a, b)
    }
}

/// 在全局顺序中定位页边界，仅对当前页排序。优先切掉较长的一侧。
pub(crate) fn select_page<T>(
    items: &mut [T],
    offset: usize,
    limit: usize,
    cmp: impl Fn(&T, &T) -> std::cmp::Ordering,
) -> &mut [T] {
    let start = offset.min(items.len());
    let end = start.saturating_add(limit).min(items.len());
    if start == end {
        return &mut items[start..end];
    }
    if start > items.len() - end {
        items.select_nth_unstable_by(start, &cmp);
        if end < items.len() {
            items[start..].select_nth_unstable_by(end - start, &cmp);
        }
    } else {
        if end < items.len() {
            items.select_nth_unstable_by(end, &cmp);
        }
        if start > 0 {
            items[..end].select_nth_unstable_by(start, &cmp);
        }
    }
    let page = &mut items[start..end];
    page.sort_unstable_by(cmp);
    page
}

#[derive(Debug, serde::Serialize)]
pub struct PageResult {
    pub hits: Vec<FileHit>,
    pub total: usize,
    pub total_exact: bool,
    pub has_more: bool,
}

impl Default for PageResult {
    fn default() -> Self {
        Self {
            hits: vec![],
            total: 0,
            total_exact: true,
            has_more: false,
        }
    }
}

#[derive(serde::Serialize)]
pub(crate) struct PageResponse {
    #[serde(flatten)]
    pub page: PageResult,
    pub elapsed_ms: u64,
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn partial_sort_matches_full_order_at_both_edges() {
        for n in [0, 1, 7, 42, 301] {
            let data: Vec<_> = (0..n).map(|i| (i * 71 % 31, i)).collect();
            let mut sorted = data.clone();
            sorted.sort_unstable();
            for start in 0..=n + 1 {
                for limit in [0, 1, 7, 200, usize::MAX] {
                    let mut input = data.clone();
                    let actual = select_page(&mut input, start, limit, Ord::cmp);
                    assert_eq!(
                        actual,
                        &sorted[start.min(n)..start.saturating_add(limit).min(n)]
                    );
                }
            }
        }
    }
}
