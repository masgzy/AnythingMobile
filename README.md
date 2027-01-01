<div align="center">

# Anything

**安卓本地文件毫秒级搜索 —— 文件名 + Office 文档全文检索**

[![Release](https://img.shields.io/github/v/release/masgzy/AnythingMobile?include_prereleases&style=flat-square&label=%E6%9C%80%E6%96%B0%E7%89%88)](https://github.com/masgzy/AnythingMobile/releases)
[![CI](https://img.shields.io/github/actions/workflow/status/masgzy/AnythingMobile/ci.yml?branch=main&style=flat-square&label=CI)](https://github.com/masgzy/AnythingMobile/actions/workflows/ci.yml)
[![Stars](https://img.shields.io/github/stars/masgzy/AnythingMobile?style=flat-square&logo=github)](https://github.com/masgzy/AnythingMobile/stargazers)
[![License](https://img.shields.io/github/license/masgzy/AnythingMobile?style=flat-square&label=%E8%AE%B8%E5%8F%AF%E8%AF%81)](LICENSE)

![Rust](https://img.shields.io/badge/Rust-stable%20%C2%B7%202024-DEA584?style=flat-square&logo=rust&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.4.10-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Android](https://img.shields.io/badge/Android-7.0%2B%20%7C%20API%2024%2B-3DDC84?style=flat-square&logo=android&logoColor=white)

[![Material Design 3](https://img.shields.io/badge/UI-Material%20Design%203-6750A4?style=flat-square)](docs/ui-design.md)
[![Miuix](https://img.shields.io/badge/UI-Miuix%20%C2%B7%20HyperOS-1677FF?style=flat-square)](docs/ui-design.md)
[![Mochi](https://img.shields.io/badge/UI-Mochi%20%C2%B7%20%E9%BA%BB%E8%96%AF-D65F86?style=flat-square)](docs/ui-design.md)

致敬 Windows 平台的 [Everything](https://www.voidtools.com/)，安卓端开源实现。
**Rust 检索引擎**（Tantivy + jieba）× **Kotlin / Jetpack Compose** · 本地搜索 · 无广告 · 无追踪

[下载安装](#下载安装) · [引擎实测](#引擎实测) · [更新历程](#更新历程) · [更新日志](CHANGELOG.md) · [路线图与 TODO](docs/ROADMAP.md)

</div>

> [!CAUTION]
> **`+sig` 是发布签名标记**（signature），表示使用从 [alpha31+sig](https://github.com/masgzy/AnythingMobile/releases/tag/v1.0.0-alpha31%2Bsig) 起启用的新签名。它不是独立分支或安装包变体，也不表示每版都换签。标准版、离线版均使用这套发布签名。
>
> - **alpha31+sig → alpha32+sig**：沿用同一签名，可直接覆盖。旧版可能漏报带 `+sig` 的更新，请从 [Releases](https://github.com/masgzy/AnythingMobile/releases) 手动下载本次更新。
> - **alpha30 及更早版本**：旧版可能把带 `+sig` 的更新误报为「已是最新」，请从 [Releases](https://github.com/masgzy/AnythingMobile/releases) 手动下载。旧共享密钥存在泄露风险，目前没有已知泄露事件。Android 不允许跨签名覆盖安装，请先备份重要数据，卸载旧版再安装。CI 体验包使用独立 `.ci` 包名，可与发布版并装。

---

## 它能做什么

以下说明对应 **[alpha32+sig](https://github.com/masgzy/AnythingMobile/releases/tag/v1.0.0-alpha32%2Bsig)**。从旧版升级前，请先阅读上方签名提示。

| 功能 | 说明 |
|------|------|
| 三页签搜索 | 文件名 / 文档正文 / 目录名。仅搜索停留的页签，搜名称时不读取正文 |
| 结果排序 | 在全部匹配结果中按自然名称、名称长度、修改时间、大小、类型、扩展名或路径升降序排列，也可保留原始顺序 |
| 分页浏览 | 每页 200 项，类别快筛和排序均在切页前执行。全选只选中当前页，翻页后清除选择 |
| 底栏导航 | 三种风格均可拖动切页并开启液态玻璃。Mochi 在 Android 10–12L 支持的设备上使用 OpenGL ES 3；Android 13+ 可为底栏开启「不使用 AGSL」 |
| 设计风格 | 设置 → 外观 → 设计风格：**Material Design 3**（默认）、**Miuix · HyperOS 风格** 或 **Mochi · 麻薯**。切换即时生效，保留原有配色偏好 |
| 自选搜索目录 | 系统文件夹选择器（SAF / 文件提供器 API）授权任意目录纳入索引；索引范围三模式可选：**全盘+目录** / **仅目录** / **仅全盘**（alpha26） |
| 文件名秒搜 | 2-gram 倒排索引，边输入边出结果 |
| 文档全文搜索 | docx / xlsx / pptx / pdf 正文内容也能搜；旧版 .doc / .xls / .ppt / .wps 由内置解析器兜底 |
| 持久化全文索引 | tantivy + jieba 中文分词的倒排索引落盘应用私有目录，搜索时按需读取正文 |
| 搜索语法 | `type:视频` 限定文件类别、`dir:Download` 限定目录、空格分隔多词。详见搜索页右上或设置里的「搜索语法教程」 |
| 自动更新索引 | 进入应用时增量检查，前台合并文件变动并局部更新；按设备内存、核心数和温控调整扫描并发 |
| 排除目录 | 在「目录 → 排除目录」选择主存储子目录，保存后清理对应的本地索引，不删除文件 |
| 类别快筛 | 文件名页可筛视频 / 音乐 / 图片 / 文档；正文页可筛 Word / Excel / PPT |
| 结果管理 | 点击看详情（位置/大小/时间）、直接打开或发送，长按多选批量删除 |
| 外观设置 | 主题模式（跟随系统/浅色/深色）、动态取色开关、12 色主题色板、AMOLED 纯黑（对齐 ImageToolbox） |
| 快捷磁贴 | 下拉通知栏点击磁贴，一键直达搜索 |
| Android/data | Android 7–9（以及仍允许传统存储模式的 Android 10）使用存储空间权限收录可读项目，无需 Shizuku / Stellar；受分区存储限制的系统可在「目录」页单独授权扩展收录。两种模式均不支持递归删除 Android/data 目录 |
| 调试日志 | 设置内可切换记录等级（Verbose~Error），日志页筛选查看、一键导出分享，用于远程问题定位 |
| 引擎性能测试 | 设置 → 其他 → 性能测试：在 Android 上经真实 JNI 测量受控样本建索引、DOCX 解析、增量和搜索；标准样本为 1.2 万文件（含 90 文档），使用独立临时索引，结束清理，不改用户索引 |
| 检查更新 | 设置中可选**正式版 / CI 版**，手动和启动自动检查共用选择；跨渠道是独立安装包，不能覆盖、数据不互通。**离线版**（下表 `_offline` 后缀）不提供联网检查入口，也不声明 INTERNET 权限 |
| 纯本地索引 | 索引/搜索/解析零网络请求，数据不出设备；INTERNET 权限仅用于检查更新（GitHub API），无任何遥测 |

## 引擎实测

### Android 引擎体积 · alpha32+sig

**arm64 标准版为 [9.62 MiB](https://github.com/masgzy/AnythingMobile/releases/download/v1.0.0-alpha32%2Bsig/AnythingMobile-1.0.0-alpha32%2Bsig-arm64-v8a.apk)，离线版为 [9.61 MiB](https://github.com/masgzy/AnythingMobile/releases/download/v1.0.0-alpha32%2Bsig/AnythingMobile-1.0.0-alpha32%2Bsig-arm64-v8a_offline.apk)，其中引擎为 7.11 MiB**。[标准版通用 APK](https://github.com/masgzy/AnythingMobile/releases/download/v1.0.0-alpha32%2Bsig/AnythingMobile-1.0.0-alpha32%2Bsig-universal.apk) 整包为 22.44 MiB，包含三份未压缩的 `libanything.so`，设备只加载对应架构。

| 架构 | alpha31+sig | alpha32+sig | 新版引擎字节数 |
|---|---:|---:|---:|
| arm64-v8a | 7.08 MiB | 7.11 MiB | 7,451,480 |
| armeabi-v7a | 5.04 MiB | 5.06 MiB | 5,301,244 |
| x86_64 | 7.69 MiB | 7.71 MiB | 8,080,928 |

已核对 [8 个发布包](https://github.com/masgzy/AnythingMobile/releases/tag/v1.0.0-alpha32%2Bsig) 的 SHA-256、签名证书、版本号和联网权限；同架构引擎在两渠道及单架构包、通用包中逐字节一致。[Android CI](https://github.com/masgzy/AnythingMobile/actions/workflows/ci.yml) 也会在构建摘要中单列每个 ABI 的打包前体积。

### alpha32+sig 发布前实测 · 名称检索提速

在 **50 万条合成文件名**中查询，最多返回 5000 项。耗时为同一台 ARM64 手机上 Rust release 构建预热后 11 次查询的中位数，不含扫描、全文检索、JNI、输入防抖和界面渲染。

| 关键词 | alpha31+sig | 开发版 | 旧耗时 / 新耗时 |
|---|---:|---:|---:|
| `IMG_012345` | 292.627 ms | 1.467 ms | 199.5× |
| `会议纪要` | 16.035 ms | 0.154 ms | 104.1× |
| `会` | 131.767 ms | 24.285 ms | 5.4× |
| `.jpg` | 179.072 ms | 37.282 ms | 4.8× |

`.jpg` 命中全部 50 万条。旧版找到 5000 条就停止，新版统计全部命中，并按全局排序取前 5000 条。另按应用默认的名称长度升序、每页 200 项测试，新版 `.jpg` 首页为 **45.3 ms**，从第 250,001 条开始的一页为 **49.6 ms**。详见[名称检索基准与复测方法](engine/README.md#名称检索基准)。

### alpha32+sig 发布前实测 · 扫描与快照

| 场景 | alpha31+sig | 开发版 |
|---|---:|---:|
| 1.2 万文件（含 250 份 DOCX）全量建索引 | 850.0 ms | 387.2 ms |
| 无变化增量扫描 | 187.4 ms | 131.4 ms |
| 修改 50 个已有文件后重扫 | 175.7 ms | 144.8 ms |
| 50 万名称记录 · 保存快照 | 472 ms | 119 ms |
| 50 万名称记录 · 从快照恢复 | 3.72 s | 1.04 s |
| 建库并保存的进程峰值内存 | 444.2 MiB | 148.4 MiB |
| 恢复时的进程峰值内存 | 403.4 MiB | 203.2 MiB |

新版把常见字符对的倒排表改为位图，增量扫描直接标记已有文件，保存时分块压缩，避免在内存中同时堆积多份路径和完整 JSON。以上为同一台 ARM64 手机、Ubuntu / proot、Rust release 构建各 3 次的中位数；快照使用合成路径，峰值为独立测试进程的 `VmHWM`，不是 Android 应用常驻内存。

## 下载安装

**系统要求**：Android 7.0（API 24）及以上；已适配 Android 15 的 16KB 内存页设备。

### 发布版（推荐）

在 [Releases](https://github.com/masgzy/AnythingMobile/releases) 页面下载对应机型的 APK 安装
（当前处于 alpha 阶段，功能快速迭代中）：

| 文件 | 适合谁 |
|------|--------|
| `AnythingMobile-…-arm64-v8a.apk` | 2016 年后的绝大多数手机（推荐） |
| `AnythingMobile-…-armeabi-v7a.apk` | 更早期的 32 位手机 |
| `AnythingMobile-…-x86_64.apk` | 模拟器 / ChromeOS 设备 |
| `AnythingMobile-…-universal.apk` | 不确定就选它，通吃所有机型（体积稍大） |
| `AnythingMobile-…-<abi>_offline.apk` | **离线版**：不检查更新，不声明 `INTERNET` 权限。用离线版覆盖安装标准版后，系统会移除该应用的联网权限，保留原有设置和索引。 |

> 标准版与离线版使用相同包名；仅相同签名且版本号允许时才能覆盖安装。

### 体验版（CI 构建）

主分支每次提交默认构建 4 个 CI 体验包，每个同时上传裸 APK 和供 nightly.link 下载的 ZIP 副本；PR 只运行检查，不上传安装包：

1. 前往 [Actions · Android CI](https://github.com/masgzy/AnythingMobile/actions/workflows/ci.yml)；
2. 点开最新一次成功的主分支运行，将运行页地址中的 `github.com` 换成 `nightly.link`，其余路径不变，即可免登录打开该轮下载页。选择**不带 `.apk` 后缀**的归档条目，下载得到 ZIP；带 `.apk` 的裸文件条目暂不受 nightly.link 支持。`standard` 为标准版，`offline` 为离线版；现代手机选 `arm64-v8a`，32 位手机、模拟器或不确定架构时选 `universal`；
3. 解压 ZIP，允许"安装未知来源应用"后安装其中的 APK。已登录 GitHub 的用户也可直接在 Actions 的 **Artifacts** 区域下载裸 APK，无需解压。旧运行若只有裸 APK，仍需通过 GitHub 下载。

CI 可与正常版共存。体验包版本形如 `1.0.0-alpha32-ci.123`，末尾是 Android CI 运行序号，同一轮重跑不加号。在「设置 → 其他 → 更新渠道」选择正式版或 CI 版，手动和自动检查均遵循该选择；首次默认与安装包一致。正式版查询 Releases；CI 查询 `main` 最近 10 次成功运行中仍有非空、未过期标准通用 ZIP 副本的构建，下载时跳转**该次运行**的 nightly.link 页面，无需登录 GitHub。同渠道仅提示新版，跨渠道展示可安装构建但不比较两个包的版本号，并提示不能覆盖、设置和索引独立。nightly.link 只是 CI 产物下载服务，不是额外的 Nightly 构建渠道；离线版不联网检查。

### Android 引擎性能定位

「设置 → 其他 → 性能测试」可选快速（1000 文件 / 12 DOCX）或标准（12000 文件 / 90 DOCX）样本。测量独立引擎初始化、首次建索引、DOCX 字节解析、无变更与少量变更增量、名称与正文分页搜索；报告可复制。测试样本生成不计入索引耗时，扫描计时截止完成回调，异步快照写入可能延至下一轮或最终关闭。受控 DOCX 和应用私有缓存目录不能代表真实 PDF、旧版 Office、共享存储或 SAF 的耗时；上文 Ubuntu/proot 的历史数字也不是 Android 应用实测。

实际本地扫描完成后，「目录」页显示最近一轮的遍历、正文、收尾耗时，以及尝试、入库、复用、失败和退避数量。正文阶段包含解析、分词和批量提交。损坏或无正文文档短期内按 60 秒至 15 分钟退避重试，不会每次增量都重解析；文件元数据变化、明确写入事件或重建索引会绕过退避。退避不表示已成功全文收录。

[Actions · Android Emulator](https://github.com/masgzy/AnythingMobile/actions/workflows/emulator.yml) 会独立运行同一套 Android JNI 引擎性能测试，默认标准样本；手动 **Run workflow** 时可通过 `engine_benchmark_size` 选择 `standard` 或 `quick`。耗时报告写入运行页面 **Summary**，同时提供 `engine-benchmark-report.txt` 和原始 logcat 下载（保留 14 天）。覆盖首次建索引、独立 DOCX 解析、两种增量和分页搜索，并检查实际入库/增改删数量及资源清理；功能失败、报告缺失或超时会使步骤失败。这里使用 **x86_64 Android 模拟器 + Debug 包**，共享 runner 数据只供同类环境趋势参考，不等于手机真机或 Release 跑分，也不设置固定毫秒门槛。

## 三步上手

1. **授权**：首次启动点击"去授权"，授予「所有文件访问」权限（全盘索引必需）；
2. **等待首次索引**：耗时取决于文件数量与文档内容。之后默认在打开应用时增量更新，也可手动更新；
3. **搜索**：输入关键词，在文件名、文档正文和目录名之间切换。点击看详情，长按可多选删除。

**可选：扫描 Android/data（应用数据目录）**

Android 11+ 把 `/sdcard/Android/data` 对普通应用隔离，需借助特权框架：

1. 安装并启动 [Shizuku](https://shizuku.rikka.app/download/) 或 [Stellar](https://github.com/roro2239/Stellar)（无线调试或 Root 启动均可）；
2. 进入应用「目录」页，打开列表里的「Android/data（应用数据目录）」条目（alpha26 起自设置页迁入，与添加目录同列）；首次开启会引导 Shizuku / Stellar 授权；
3. 授权成功后自动枚举并收录（仅文件名/目录名，不含全文；点击 Android/data 命中项会先导出副本再打开）。
4. **删除原文件（实验性）**：Android 8+ 可从详情或多选菜单点「删除」，核对目标后确认。仅限当前用户主存储 `Android/data/包名/` 下的普通文件，不删目录或链接。操作不可撤销，可能影响所属应用。设备不支持、权限失效或服务断开时，请先刷新确认，不要重复操作。

## 常见问题

**为什么要"所有文件访问"权限？**
全盘搜索必须读取每个文件的元数据与内容。所有数据 100% 保留在你的设备上：
索引/搜索/解析零网络请求，唯一用到网络的是**检查更新**（GitHub Releases API，
仅在你点击或开启自动检查时发生，可在 AndroidManifest.xml 与系统权限列表中验证）。
如果连这一点也不想要：Releases 页的 `_offline` 离线版连 INTERNET 权限都不声明，
应用在系统层面就不具备联网能力。系统云备份 / 设备迁移同样不会带走任何数据：
应用已声明 `allowBackup=false`，索引快照与全文索引只存在于本机私有目录。

**索引有条目数上限吗？**
每页 200 条不是索引上限。可收录的文件数量主要受设备内存和存储空间限制，
路径长度、文件名中重复的字符对和可解析文档数量都会影响实际占用。
通过系统文件提供器（SAF）遍历时，一次同步最多接收 8 万项。同步需要临时存储空间，超出上限或读取不完整的目录保留原索引，不用残缺清单覆盖。

**能搜索旧版 Office（.doc / .xls / .ppt）的内容吗？**
能。应用内置了旧版二进制格式的解析器（Kotlin 层实现，无需任何额外权限与组件），
.doc / .xls / .ppt / .wps 与新版 Office、PDF 一样参与全文搜索。
个别加密或损坏文档解析失败时，其文件名仍可正常搜索。

**哪些文件能搜"正文"？**
参与全文索引的格式：`.docx / .xlsx / .pptx / .pdf`（内置解析）+
`.doc / .xls / .ppt / .wps`（Kotlin 层兜底解析）。**纯文本类
（.txt / .md / 各类代码文件）、epub 等暂不参与全文索引** —— 这些文件
只能按文件名搜索。这是与原版 Anything 一致的定位（Office 文档全文），
如需覆盖更多格式可在 issue 提需求。

**会常驻后台耗电吗？**
不会常驻后台监听。开启「设置 → 自动更新本地索引」后，应用在前台最多监听 512 个本地目录，优先覆盖扫描根和浅层目录。写入、移动或删除事件会合并后更新。系统可能漏报，未覆盖的变化由下次进入应用时的增量检查校正（同范围成功扫描后冷却 1–5 分钟），也可手动更新。通过文件提供器收录的目录仍需手动同步。

**如何跳过缓存或备份目录？**
在「目录 → 排除目录」添加主存储子目录并保存。规则适用于本地路径及其子目录，不更改授权，不影响文件提供器或 Shizuku / Stellar 扩展条目。移除排除规则后，只补扫当前有权限且属于索引范围的部分。

**搜索语法怎么用？**
在搜索框中混用：`type:视频 家人` 只搜视频类文件、`dir:Download 合同`
只搜父目录路径含 Download 的文件。`年度 报告` 在文件名和目录名中匹配连续的「年度 报告」，
在正文中要求两个词都出现，顺序不限；正文加引号也不强制连续匹配。
完整速查见应用抽屉菜单的"搜索语法"。

**为什么正文搜索会显示「至少 N 项」？**
长词的倒排候选可能并不包含完整关键词。引擎会按排序顺序核验正文，找到下一页的第一条真实命中后就先返回，
不必为了显示总数读完所有候选。此时 N 是已经核验的命中数，翻页后会更新。文件名和目录名显示筛选后的精确总数。
在同一查询中继续翻页时，引擎会尽量复用已核验的结果。输入新关键词或切换搜索页签会取消旧的正文查询。

**搜索结果是最新的吗？**
外部文件变动不会实时出现。在设置中点「立即更新索引」可手动同步本地路径和已选范围内的虚拟目录。手动增量会复用未改动的正文；如果文件提供器没有正确更新文件时间，可点「重建索引」重新解析。个别授权目录失效时，其他目录仍可更新，失效目录的旧结果可能暂时无法打开。

**从 alpha19 及更早版本升级，索引会丢失吗？**
索引数据结构换成了 Rust 格式，首次启动会自动全量重建一次（耗时同首次安装建索引），
之后照常增量更新，无需手动操作。

## 更新历程

| 版本 | 主要变化 |
|---|---|
| [alpha32+sig](docs/releases/v1.0.0-alpha32+sig.md) | Mochi 麻薯、三套界面、液态玻璃兼容渲染；引擎 ABI 2 按页签检索、全局排序和分页；降低扫描与快照内存；Android/data 普通文件删除（实验性）。见[引擎实测](#引擎实测)和[界面设计](docs/ui-design.md) |
| [alpha31+sig](https://github.com/masgzy/AnythingMobile/releases/tag/v1.0.0-alpha31%2Bsig) | 2026-12-19，更换发布签名；CI 体验包可独立安装 |
| [alpha30](https://github.com/masgzy/AnythingMobile/releases/tag/v1.0.0-alpha30) | MD3 大标题与独立设置卡片，切风格保留所在页面；无变化的增量扫描跳过快照重写 |
| [alpha29](https://github.com/masgzy/AnythingMobile/releases/tag/v1.0.0-alpha29) | 修复 Material Symbols 图标空白，加入像素回归测试，区分 MD3 与 Miuix 取色 |

<details>
<summary>alpha28 及更早里程碑</summary>

- [x] M1 骨架：引擎 + Compose 外壳 + CI 自动构建
- [x] M2 增量重扫：进入应用自动更新索引 + "索引更新完成"提示；目录名搜索；多选/详情/删除；外观设置（对齐 ImageToolbox）
- [x] M2.5 旧版 Office：.doc / .xls / .ppt / .wps 正文解析下沉 Kotlin 层（alpha13）
- [x] M3 持久化全文索引 + PDF 文本抽取（alpha14）：正文落盘、按需读取，升级旧快照自动重建全文
- [x] M4 搜索语法 `type:` / `dir:` 过滤 + 全文命中相关性排序（alpha14）
- [x] M5 Rust FFI 迁移：引擎整体换用 Rust（tantivy + jieba），APK 体积与索引内存大幅下降（alpha20）
- [x] 应用内检查更新 + 关于页跳仓库（alpha24）；中文 PDF UniGB-UCS2 盲区修复（vendor 补丁，alpha24）；Material Symbols 图标迁移（alpha25）
- [x] 索引范围三模式（全盘+目录 / 仅目录 / 仅全盘）+ Android/data 目录条目化 + 离线版发行渠道（alpha26）
- [x] 安全审计加固：SAF 解析超时 + zip 解压字节上限、外部路径边界校验、Kotlin CFB 解析器防御、FileProvider 暴露收窄、更新跳转白名单（alpha27）
- [x] 双设计风格：MD3 / Miuix（HyperOS，miuix-ui）+ 液态玻璃底栏两风格通用（alpha28）

</details>

接下来优先验证真机兼容性、改进更新索引和全文检索，详见[路线图与 TODO](docs/ROADMAP.md)。

## 致谢

- [voidtools Everything](https://www.voidtools.com/) —— 灵感来源；
- **Anything**（SumStudio / SincereXIA 开发的闭源应用）—— 本仓库为致敬式开源重写，未使用其任何代码；
- [tantivy](https://github.com/quickwit-oss/tantivy)（MIT）与 [jieba-rs](https://github.com/messense/jieba-rs)（MIT）—— Rust 检索生态的中坚力量；
- [ImageToolbox](https://github.com/T8RIN/ImageToolbox) —— Material You 界面设计参考；
- [Miuix](https://github.com/compose-miuix-ui/miuix) —— HyperOS 风格的 Compose 组件；
- [Mochi Compose](https://github.com/feice11/mochi-compose)（Apache-2.0）—— 麻薯原生组件与玻璃引擎；
- [NPatch](https://github.com/7723mod/NPatch) —— 文件夹选择器（SAF 目录授权）设计与实现参考（GPL-3.0）；
- [vivo Sans](https://developers.vivo.com/) —— 启动图标 "Anything" 字标使用 vivo 官方免费商用字体 vivo Sans（Global Heavy）字形轮廓；本仓库不分发字体文件本身，仅嵌入由其创作的图标作品。

<details>
<summary><b>开发者入口（架构 / 构建 / 依赖许可）</b></summary>

- 架构设计与里程碑：[docs/architecture.md](docs/architecture.md)；Rust 引擎契约：[engine/README.md](engine/README.md)
- 本地构建（Rust stable + Android NDK + JDK 17）：

  ```bash
  ./engine/build-so.sh          # Rust 引擎 -> app/src/main/jniLibs/<abi>/libanything.so
                                # （cargo-ndk 三 ABI 交叉编译 + Android 15 16KB 页对齐）
  ./gradlew :app:assembleStandardDebug  # 离线版使用 :app:assembleOfflineDebug
  ```

- 引擎单测：`cd engine && cargo test --locked`（索引、搜索、解析、快照和并发契约）
- 核心依赖均为宽松许可证，与本项目 GPL-3.0 完全兼容：
  tantivy (MIT) · jieba-rs (MIT) · zip (MIT) · pdf-extract (MIT/Apache-2.0) · flate2 (MIT/Apache-2.0) · jni (MIT/Apache-2.0) · serde (MIT/Apache-2.0)
- 欢迎通过 Issue 与 PR 参与贡献；提交后 CI 自动完成引擎测试与全架构构建。

</details>

## 许可证

本项目基于 [GPL-3.0](LICENSE) 协议开源：任何人在协议范围内自由使用、修改、再分发，衍生作品须以同协议开源。

- 文件夹选择器（SAF 目录授权）的设计与实现参考了 [NPatch](https://github.com/7723mod/NPatch)（GPL-3.0），感谢其作者；
- 依赖组件（tantivy / jieba-rs / zip / pdf-extract 等）均为 MIT / Apache 宽松许可证，与 GPL-3.0 兼容；
