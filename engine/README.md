# AnythingMobile Rust 引擎

alpha20 起由 Rust 取代 Go / gomobile 引擎。通过 JNI 连接 Kotlin 宿主；文件名和目录名使用内存倒排，文档正文由 Tantivy 持久化，jieba 用于相关性排序。

## 构建

```bash
# 桌面测试（CI 同款）
cargo fmt --check
cargo clippy --all-targets -- -D warnings
cargo test

# 名称检索基准（10 万和 50 万条合成记录，手动运行）
cargo test --release --locked --test bench_search -- --ignored --nocapture

# 扫描和快照基准（手动运行；可调 BENCH_FILES、BENCH_DOCS、BENCH_NAMES）
cargo test --release --locked --test bench_scan -- --ignored --nocapture --test-threads=1

# Android .so（需 NDK，输出到 app/src/main/jniLibs/）
./build-so.sh
# 或指定输出目录（CI 冒烟防污染 app 打包）
./build-so.sh dist/
```

Android 产物为 `libanything.so`，16 KiB 页对齐。已核对 [alpha32+sig 的 8 个发布 APK](https://github.com/masgzy/AnythingMobile/releases/tag/v1.0.0-alpha32%2Bsig)
的 SHA-256 与 GitHub 资产摘要一致，签名证书与 alpha31+sig 相同，均通过 `zipalign -c -P 16 4` 和 `apksigner verify`。
未压缩的 arm64-v8a / armeabi-v7a / x86_64 引擎分别为 **7.11 / 5.06 / 7.71 MiB**。
完整字节数见[项目首页](../README.md#引擎实测)。后续 `build-so.sh` 以文件长度而非磁盘分配块计量，向 Actions 摘要写入各架构打包前体积。

## 扫描、快照与内存

2026-12-28，同一 ARM64 手机 Ubuntu / proot，Rust 1.101.0 release，3 次独立运行取中位数。旧版为 `v1.0.0-alpha31+sig`，
其 `engine/` 源码与 `1f17137` 一致。中间列是完成候选检索和分页后、尚未改动快照及倒排存储的本地版本，不是发布版。

| 测量项 | alpha31+sig | 仅检索优化 | 开发版 |
|---|---:|---:|---:|
| 纯目录遍历 | 132.0 ms | 131.1 ms | 133.5 ms |
| 全量扫描 | 850.0 ms | 447.2 ms | 387.2 ms |
| 随后的无变化增量 | 187.4 ms | 172.8 ms | 131.4 ms |
| 变更 50 个已有文件 | 175.7 ms | 182.7 ms | 144.8 ms |
| 关闭后重开引擎 | 65.5 ms | 37.9 ms | 22.2 ms |
| 50 万条：保存 | 471.8 ms | 376.3 ms | 118.9 ms |
| 50 万条：恢复 | 3.718 s | 3.055 s | 1.045 s |
| 50 万条：建库并保存峰值 RSS | 444.2 MiB | 360.5 MiB | 148.4 MiB |
| 50 万条：恢复峰值 RSS | 403.4 MiB | 295.5 MiB | 203.2 MiB |

- 扫描基准在临时目录实际创建 12,000 个文件（含 250 份 DOCX），4 个遍历线程。扫描计时截止 `is_scanning=false`，紧跟全量的增量扫描可能等待上一轮异步写入。重启前显式 `close()` 等待写入结束，核对恢复条数。纯遍历没有明显变化，收益主要来自索引处理。手机负载会影响结果，旧版全量三轮为 689–1068 ms，开发版为 366–393 ms。
- 补充取消扫描与全文库重开检查后，单独复测开发版：全量 462.9 ms、无变化增量 169.4 ms、修改 50 个已有文件后 143.9 ms，50 万条快照保存 126.8 ms、恢复 961.6 ms。这次复测不混入上表三轮中位数。
- 快照基准独立生成 50 万条 `IMG_编号.jpg` 路径，无文档正文。保存计时从建库完成开始；保存和恢复分别启动进程读取 Linux `VmHWM`，包含进程运行期间的全部内存峰值，并非只测压缩缓冲区或 Android 应用整体。对照旧源码时把 `save_indexes` 换回 `save_snapshot` 加 `export_records`，其余输入保持相同。
- 高频字符对在稀疏集合和位图间切换。文件增量扫描用槽位轮次标记，元数据更新不重建倒排；仅目录需要记录实际访问成功的路径。未变化且快照有效时跳过写入，取消轮不执行删除清理。
- 保存时逐表借用读锁，按 128 KiB 缓冲区流式写入 gzip，完成后原子重命名。读取时先检查 gzip、JSON 和版本，再填充索引，避免留下半份快照；恢复仍需暂存解压后的 JSON，不能视为零内存开销。

## 名称检索基准

在同一台 ARM64 手机的 Ubuntu / proot 下，用 Rust 1.101.0 release 分别编译 `v1.0.0-alpha31+sig` 和第二阶段开发版。
[检索基准](tests/bench_search.rs) 生成 `IMG_编号.jpg`，每千条将一条的 `IMG` 换成「会议纪要」。每组预热一次后取 11 次查询中位数，单位 **ms**。
直接查询内存索引，不走结果缓存，不含文件 I/O、全文、JSON、JNI、输入防抖或界面渲染。运行命令见[构建](#构建)。

| `search_all(q, 5000)` | 10 万 · alpha31+sig | 10 万 · 开发版 | 50 万 · alpha31+sig | 50 万 · 开发版 |
|---|---:|---:|---:|---:|
| `IMG_012345` | 21.653 | 0.120 | 292.627 | 1.467 |
| `会议纪要` | 3.184 | 0.026 | 16.035 | 0.154 |
| `会` | 15.596 | 4.991 | 131.767 | 24.285 |
| `.jpg` | 18.062 | 8.891 | 179.072 | 37.282 |

两版最多返回 5000 项。旧版 `.jpg` 收到 5000 项即停，计数是下界；新版在完整匹配集内选择排序靠前的 5000 项并给出精确总数。
复测旧标签时，只运行同一基准中的建库和 `search_all` 部分，允许 `.jpg` 的总数返回 5000。单次建库耗时（含生成路径）：10 万条 377.2 → 178.0 ms，
50 万条 3.239 → 1.127 s。手机调频、负载和名称分布会影响结果，不作为 CI 固定阈值。

开发版另测 `.jpg` 的 `NAME_LENGTH` 升序，每页 200 项：10 万条首页 / 中间页为 9.833 / 10.873 ms，
50 万条首页 / 中间页为 45.291 / 49.624 ms。中间页的 `offset` 为总数的一半；每次均独立查询。

名称查询借用最小的相邻字符倒排表并做完整子串验证；单字及高频候选改为顺序扫描。
排序阶段只收集命中引用，按页边界分区后仅排序、复制当前页。宽泛查询仍需要线性扫描和与命中数成正比的引用空间。

## 与宿主的契约

- 当前 ABI 3：增加局部变更和排除路径、单轮并发上限、监听目录候选、内存回收、可取消分页和 SAF 分批接口。保留 ABI 2 引入的 `searchPage(handle, requestJson)`、旧 `search` 混合查询和 `FileHit` 字段；v4 名称快照格式未变；
- `startScan` 始终传原始 `roots`。可选 `changes` 只在增量模式接受，限制为根内 1–256 个绝对路径；普通文件按哈希表清理，旧目录按路径边界清理子树。`exclude_dirs` 优先于显式根和变更路径，`worker_limit` 不得突破引擎并发上限；
- `ingest` 兼容旧数组和 `{"saf":[...]}`；Android 端通过 `saf_stage` 描述私有 JSONL 清单，分批读入正文、按来源处理失败，详见[同步协议](../docs/architecture.md#saf-分批同步)。混合模式物理扫描传 `keep_saf: true`，虚拟目录由手动同步刷新；
- 空闲时的批量删除只清理成功删除的路径并登记一次快照。扫描中断后暂缓保存，避免后续扩展表更新把不完整的主表写回磁盘；
- JNI 符号 `Java_com_masgzy_anything_rust_RustEngine_*` 与
  `app/.../rust/RustEngine.kt` 双侧同步（`ABI_VERSION` 锁版本）；
- 错误统一抛 Java `RuntimeException`（gomobile 时代 error→throws Exception 等价物）；
- panic 永不出 FFI 边界（catch_unwind 护罩 + Cargo profile 保持 unwind，
  **禁改 panic=abort**）；
- 回调（ProgressListener / ExternalParser）失败时吞掉 Java 异常，
  等价 Go 版 safeCall recover。

### 分页查询

```json
{"query":"type:doc dir:Download 报告","tab":"name","sort":"NAME_LENGTH","descending":false,"extensions":["pdf"],"offset":0,"limit":200}
```

`tab` 取 `name`、`dir`、`content` 之一；`sort` 取 `NATURAL_NAME`、`NAME_LENGTH`、`MODIFIED`、
`SIZE`、`TYPE`、`EXTENSION`、`PATH`、`ORIGINAL`。`ORIGINAL` 忽略方向，正文使用相关性，
名称使用 UTF-8 字节长度升序、修改时间降序，最终以路径消除并列。`extensions` 为空表示不限，
否则与 `type:`、`dir:` 取交集。`offset` 从 0 开始，`limit` 为 1–1000。只有过滤器没有关键词时返回错误。

响应含 `hits`、`total`、`total_exact`、`has_more`、`elapsed_ms`。主索引与扩展索引按路径去重（主索引优先）。
分页不冻结索引，索引变动后当前页可能变化。客户端用 `has_more` 翻页，不能用下界推算总页数。

正文按空白分词并要求所有词同时出现。每个词均不超过两个字符时，倒排命中精确；更长的词须验证正文，
排除相邻字符对分散在不同位置的假阳性。找到下一页第一个真实命中后可以停止，仍有候选时 `total_exact=false`。
`searchPageCancellable` 通过每次请求独立的取消标志提前停止正文核验；取消返回 null，不等价于零命中。连续翻页可复用同一查询的排序候选、已核验命中和进度。只缓存一个长词查询，估算上限 8 MiB，超限或正在扫描时仍可翻页，但会重新核验。全文基准不包含在上表中。

## 模块地图

```
engine/
├── Cargo.toml / .cargo/config.toml   # opt-level="s" + fat LTO + strip + 16KB 对齐
│                                      # [patch.crates-io] pdf-extract → vendor/ 本地补丁
├── build-so.sh                        # cargo-ndk 三 ABI 构建 + llvm-readelf 对齐校验
├── data/dict_zh_min.txt.gz            # jieba 词典（与 Go 时代 core/data 同源，gzip 内嵌）
├── testdata/*.pdf                     # PDF 解析样张（与 Go 时代同源）
├── vendor/pdf-extract/                # pdf-extract 0.12.1 本地补丁版（alpha24）：
│                                      #   UniGB-UCS2 家族 CMap 中文盲区修复（详见 VENDOR-NOTES.md）
└── src/
    ├── lib.rs          # 模块划分 + ABI 版本 + 版本串
    ├── types.rs        # JSON 契约（与 Go tag 一一对应）
    ├── error.rs        # "core: ..." 前缀错误
    ├── engine.rs       # 状态机（扫描/索引/搜索/注入/外部通道/统计/搜索缓存）
    ├── engine/saf.rs   # 授权树来源、清单校验与流式读取
    ├── engine/staged_content.rs # 全文库并行准备、首次访问及关闭时汇合
    ├── fts/saf.rs      # 流式写入、失效正文清理与失败回滚
    ├── walker.rs       # 全深度并行遍历（批次钩子，Go dirWalker 同款）
    ├── nameindex.rs    # 2-gram 稀疏集合/位图、槽位回收与增量标记
    ├── search_page.rs  # 分页请求、响应和页边界选择
    ├── sort.rs         # 全局排序、UTF-16 名称比较和类型映射
    ├── fts.rs          # tantivy 全文内容库（查询三阶段 + 批量 add/remove）
    ├── segment.rs      # jieba 单例 + unigram+bigram 分词器
    ├── query.rs        # M4 搜索语法 type:/dir:（别名/引号值/过滤）
    ├── textutil.rs     # 清洗/归一化/Go 同款单字符小写映射
    ├── docparse.rs     # OOXML（手写 XML 扫描器直译）+ PDF（vendor pdf-extract）
    ├── persist.rs      # 快照 v4（JSON+gzip 流式写入）+ SaveGate 落盘串行化
    ├── parsequeue.rs   # 解析流水线（worker 池攒批 32 条提交）
    ├── callback.rs     # Rust→Kotlin 回调（Listener/ExternalParser）
    ├── registry.rs     # 句柄表（jlong → Arc<EngineImpl>，不持锁调用）
    └── jni_bridge.rs   # JNI 导出（Java_com_masgzy_anything_rust_RustEngine_*）
```

## 索引格式与升级

- 快照 `index.snap`（JSON v4）：名称/目录/外部条目；可选 `display` 保存不同于路径末段的显示名，旧快照无该字段，需重新导入才能补齐原本丢失的名称。损坏或版本不符静默放弃，
  由全量扫描兜底；旧 Go 快照（v3 gob）同路径解析失败 → 自动全量重建；
- 全文库 `fts/`：tantivy 段格式；打开失败（含旧 bleve 目录混入）先删后建一次，
  再失败降级（broken：搜索空、写入报错，绝不挂死）。
