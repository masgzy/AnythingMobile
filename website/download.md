---
title: 下载 Anything
description: 选择 Anything 标准版或离线版，查看 Android 安装包、设备架构与升级签名说明。
outline: [2, 3]
---

# 下载 Anything

**Android 7.0（API 24）及以上。** 项目目前处于 Alpha 阶段，功能仍在快速迭代。日常使用优先选择 GitHub Releases 中的发布版。

## 选择安装包

<DownloadPicker />

::: tip 不想查询版本？
直接打开 [GitHub Releases](https://github.com/masgzy/AnythingMobile/releases)，按下方规则选择 APK。查询失败时，这个入口始终可用。
:::

### 标准版与离线版

| 类型 | 文件名 | 区别 |
| --- | --- | --- |
| 标准版 | `AnythingMobile-版本-架构.apk` | 本地搜索；支持通过 GitHub 检查更新，无遥测 |
| 离线版 | `AnythingMobile-版本-架构_offline.apk` | 同样的本地检索能力，但不声明 `INTERNET` 权限，不检查更新 |

标准版与离线版使用相同包名。**只有签名相同且版本号允许时才能覆盖安装**；满足条件时保留原有设置和索引。离线版更新需自行下载新包。

### 设备架构怎么选

选择器默认使用 **`arm64-v8a`（ARM64）**，推荐大多数现代 Android 手机使用；这只是默认选项，**不是自动识别设备架构**。不确定时仍可手动选择 `universal` 通用版。

| 架构 | 适合设备 |
| --- | --- |
| `universal` | 不确定架构时选它，包含三种架构的引擎，包稍大 |
| `arm64-v8a` | ARM64，大多数现代 Android 手机推荐，选择器默认项 |
| `armeabi-v7a` | 较早的 32 位设备 |
| `x86_64` | 对应架构的模拟器 / ChromeOS 设备 |

下载 APK 后，根据系统提示允许浏览器或文件管理器安装此来源的应用，再打开安装包。优先从本仓库发布页下载，并核对仓库所有者为 `masgzy`、项目为 `AnythingMobile`。

### 下载线路与连接延迟

默认使用 **GitHub 官方直连**，不会自动切换线路。需要时可自行选择第三方镜像：

| 镜像前缀 | 节点描述 |
| --- | --- |
| `https://v4.gh-proxy.org/` | Cloudflare IPv4 |
| `https://v6.gh-proxy.org/` | Cloudflare IPv4/IPv6 |
| `https://github.cnxiaobai.com/` | US 节点 |

节点描述由用户提供，本站未独立核实，不保证实际路由、可用性或速度。镜像下载地址由“镜像前缀 + 完整的官方 APK URL”组成；选择器只为通过本仓库官方地址规则校验的 APK 链接生成镜像入口，**这不等于验证文件内容或签名**。

点击 **「检测连接延迟」** 后，浏览器才会并行向各镜像前缀下的固定小型公开许可证文件发送 `HEAD` 请求：目标为镜像前缀 + `https://raw.githubusercontent.com/masgzy/AnythingMobile/main/LICENSE`。请求仅取响应头、不读正文，不需要先查询版本，也不会下载 APK。请求使用 `mode: cors`、`credentials: omit`、`cache: no-store`、`redirect: error`、`referrerPolicy: no-referrer`，每项 5 秒超时，不跟随重定向。

结果只是当前浏览器观察到的**响应耗时，不是 ICMP RTT 或下载速度**；HTTP 错误会同时显示状态码，但不验证 APK 完整性或签名。许可证探测有响应不代表 APK 能下载；检测失败也不代表站点不可用，服务不允许 CORS、重定向或浏览器网络策略都可能影响结果。不会自动测速、自动选择最快线路、上传或持久化检测结果。

::: warning 第三方信任与签名
使用镜像会将相应连接信息及下载请求交给第三方服务；只有在信任该服务时才使用。本站不提供 APK 签名验证功能，安装前应自行核对 APK 签名与可信官方发布是否一致，尤其不要为解决覆盖安装失败而忽略签名差异。官网的联网时机与隐私边界见[隐私说明](/privacy)。
:::

## 从旧版本升级 {#upgrade}

::: warning 先核对签名，再升级
`+sig` 是发布签名标记，不是独立版本类型，也不表示每一版都更换签名。

- **alpha31+sig → alpha32+sig**：沿用同一发布签名，可直接覆盖。旧版可能漏报带 `+sig` 的更新，请手动到 Releases 下载。
- **alpha30 及更早版本**：使用旧签名，Android 不允许跨签名覆盖。请先保存重要配置或记录需要重设的选项，按发布说明卸载旧版，再装新签名版本。卸载会清除应用设置与索引，重新安装后需要重新授权、建立索引。
- 项目目前没有承诺可用的设置导入导出流程，不要把“先备份”理解为已有一键迁移功能。
:::

旧共享签名密钥存在泄露风险，目前没有已知泄露事件。具体变更请阅读 [alpha31+sig 发布说明](https://github.com/masgzy/AnythingMobile/releases/tag/v1.0.0-alpha31%2Bsig) 与目标版本的发布说明。

## 体验主分支 CI 版

CI 版用于提前验证主分支改动，**可能不稳定**，不等于新的正式发布。

1. 打开 [Android CI 工作流](https://github.com/masgzy/AnythingMobile/actions/workflows/ci.yml)，选择一次成功的主分支 `main` 运行；PR 检查不提供安装包。
2. 已登录 GitHub 时，可在该轮 **Artifacts** 下载裸 APK。
3. 不登录 GitHub 时，可将该轮运行地址的 `github.com` 换为 `nightly.link`，其他路径不变。选择**不带 `.apk` 后缀**的 ZIP 归档条目，解压后安装 APK。裸 `.apk` 条目不受 nightly.link 支持；过期或只有裸 APK 的旧运行不能用此方式下载。

CI 的 `standard` 是标准版，`offline` 是离线版；现代手机选 `arm64-v8a`，不确定就选 `universal`。

::: info CI 与发布版相互独立
CI 使用独立 `.ci` 包名，可与发布版并存，**不能相互覆盖，设置与索引不互通**。切换渠道不等于原地升级，也不会迁移数据。nightly.link 是第三方构建产物下载服务，不是额外的构建渠道。
:::

**主分支新增，尚未包含在 alpha32+sig 中：** 设置里的“更新渠道”可在发布版与 CI 版之间选择，手动与启动自动检查遵循同一个选择。离线版不提供联网检查入口。详情见 [更新记录](/changelog)。

安装后从 [快速上手](/guide/) 开始，或者先看 [权限与索引](/guide/indexing)。
