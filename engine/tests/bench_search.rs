//! In-memory benchmark: no filesystem, JNI, FTS or response cache in the timed path.
//! cargo test --release --test bench_search -- --ignored --nocapture
use anything::nameindex::NameIndex;
use anything::query::HitFilter;
use anything::search_page::{PageRequest, SortKey, Tab};
use std::hint::black_box;
use std::time::Instant;

#[test]
#[ignore = "manual large-index benchmark"]
fn name_search() {
    for n in [100_000, 500_000] {
        let index = NameIndex::new("file");
        let start = Instant::now();
        for i in 0..n {
            let tag = if i % 1000 == 0 { "会议纪要" } else { "IMG" };
            let path = format!("/storage/emulated/0/DCIM/{}/{tag}_{i:06}.jpg", i % 97);
            index.add(&path, i * 1024, 1_700_000_000 + i);
        }
        eprintln!("docs={n} build={:?}", start.elapsed());
        for (q, count) in [
            ("IMG_012345", 1),
            ("会议纪要", n / 1000),
            ("会", n / 1000),
            (".jpg", n),
        ] {
            let mut timings = Vec::new();
            for round in 0..12 {
                let start = Instant::now();
                let (hits, total) = black_box(index.search_all(black_box(q), 5000));
                let micros = start.elapsed().as_micros();
                assert_eq!(hits.len(), (count as usize).min(5000));
                assert_eq!(total, count as usize);
                if round > 0 {
                    timings.push(micros);
                }
            }
            timings.sort_unstable();
            eprintln!(
                "{n} {q} median={}us range={}..{}us",
                timings[5], timings[0], timings[10]
            );
        }
        // 单独测宿主默认排序与页大小；不计 JSON/JNI 开销。
        for offset in [0, n as usize / 2] {
            let req = PageRequest {
                query: ".jpg".into(),
                tab: Tab::Name,
                sort: SortKey::NameLength,
                descending: false,
                extensions: vec![],
                offset,
                limit: 200,
            };
            let filter = HitFilter::default();
            let mut timings = Vec::new();
            for round in 0..12 {
                let start = Instant::now();
                let page = black_box(index.search_page(None, &req.query, &filter, &req));
                let micros = start.elapsed().as_micros();
                assert_eq!(page.total, n as usize);
                assert_eq!(page.hits.len(), 200);
                assert!(page.total_exact && page.has_more);
                if round > 0 {
                    timings.push(micros);
                }
            }
            timings.sort_unstable();
            eprintln!(
                "{n} .jpg offset={offset} limit=200 median={}us range={}..{}us",
                timings[5], timings[0], timings[10]
            );
        }
    }
}
