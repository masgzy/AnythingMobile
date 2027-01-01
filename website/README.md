# Anything 官网

VitePress 1.6.x + Vue 3。首页为原创组件，使用指南为 Markdown；参考 EasyTier 的“产品展示 + 文档”组织方式，不复制它的品牌素材、统计代码或部署密钥。没有后台、广告、访问统计、外部字体或图床。

规划地址为 **`https://anything.996855.xyz`**，`996855.xyz` 留给个人主页。本目录只存网站，Android / Rust 构建方式不变。仓库根目录的 `website-preview.html` 是早期单文件视觉稿，不参与站点构建和部署。

## 本地开发

需要 Node.js 22.12+（建议 Node.js 24）及 npm：

```sh
cd website
npm ci
npm run dev
```

开发地址：`http://127.0.0.1:5174`。如果端口被占用，先停止原有站点进程或显式传入其他端口，不会偷偷切换端口。

```sh
npm run check              # Vue/TS 类型、单测、生产构建、站内链接/资源检查
npx playwright install chromium
npm run test:e2e           # 桌面/手机浏览器、主题、导航、搜索、模拟下载API
npm run preview            # 在 http://127.0.0.1:4173 查看生产构建
```

Linux 上浏览器依赖不足时，可使用 `npx playwright install --with-deps chromium`。浏览器测试自行启动独立的本地生产预览；运行前先停止占用 4173 的手动预览，测试不复用旧服务，避免重建后资源映射过期。GitHub API 与镜像请求全部 Mock，不依赖真实发布状态或互联网速度。截图和失败追踪保存在被 Git 忽略的测试目录，不把截图当作 Android 应用截图。生产预览运行期间重新构建后，也需要重启预览服务。

### 构建与路径

产物位于 `.vitepress/dist/`，需要通过 HTTP 静态服务访问，**不能像单文件视觉稿一样用 `file://` 双击打开**。构建会复制 `public/CNAME`、生成 sitemap，并预渲染正文供搜索引擎读取。

默认 `base: '/'` 用于自定义域名。如果临时只在 GitHub 项目地址下检查路径，可运行：

```sh
SITE_BASE=/AnythingMobile/ npm run build
SITE_BASE=/AnythingMobile/ node scripts/check-built.mjs
```

这只是前缀兼容检查。正式域名的 canonical、robots 与 CNAME 按 `anything.996855.xyz` 配置；准备发布时重新执行默认的 `npm run check`，不要把前缀测试产物发布到根域名。

## 维护内容

- `index.md` → `HomePage.vue`：首页；`SearchDemo.vue` 只演示少量虚构样例，明确标为概念示意，不读设备文件、不宣传速度。
- `download.md` + `DownloadPicker.vue`：安装与升级说明、标准/离线类型和架构选择。默认 `arm64-v8a`（ARM64），不是设备自动识别；不确定仍可选通用版。用户点击才请求公开 GitHub Releases API，10 秒超时、响应 1 MiB 上限，失败始终保留人工下载入口。
- `.vitepress/lib/releases.ts`：只识别本仓库规范发布包与官方 URL，包含 Alpha 预发布，排除草稿/CI；某发布缺所选包时不偷偷回退旧版本。
- 下载默认 GitHub 官方直连，用户自行选镜像；镜像 URL 必须是固定前缀 + 通过官方地址规则校验的完整 APK URL。`https://v4.gh-proxy.org/` 标注 Cloudflare IPv4、`https://v6.gh-proxy.org/` 标注 Cloudflare IPv4/IPv6、`https://github.cnxiaobai.com/` 标注 US 节点；这些是用户提供、未独立核实的描述，不据此承诺路由、安全或可用性。
- `.vitepress/lib/mirrors.ts`：「检测连接延迟」无需版本查询，仅在点击后从用户浏览器并行 `HEAD` 各镜像前缀 + `https://raw.githubusercontent.com/masgzy/AnythingMobile/main/LICENSE`（固定小型公开许可证文件）：`mode: cors`、`credentials: omit`、`cache: no-store`、`redirect: error`、`referrerPolicy: no-referrer`，每项 5 秒超时，仅取响应头、不读正文、不跟随重定向，不下载 APK。不自动检测或选最快，不上传或持久化结果；文案必须称响应耗时，而非 ICMP RTT／下载速度。HTTP 错误显示状态码；不验证 APK 完整性，探测响应不保证 APK 下载成功，失败也不代表站点不可用，CORS／重定向／网络策略可能影响结果。不要改成 `no-cors` 搭配 `redirect: error`，浏览器会在发出请求前拒绝该组合。
- `guide/`、`faq.md`、`privacy.md`：使用文档。**已发布功能与 main 未发布功能要区分**，不要仅依 README 的总表推断发布日期。
- `changelog.md`：简要版本记录，完整发布信息仍以 GitHub Releases 为准。
- `public/icon.png`：复用 Android 源码内的应用图标；`logo.svg` 为同风格放大镜标记。页面示意不是实际设备截图，后续可替换为经确认的截图。
- `.vitepress/config.ts`：导航、站内本地搜索、SEO、目标域名；`theme/style.css`：浅色/深色与响应式样式。

网站不会自动查询 GitHub、检测镜像或收集设备信息。站内搜索在浏览器中搜索构建出的文档索引；主动查询版本、检测连接延迟、点击镜像时才发起相应第三方请求。保留第三方信任与安装前自行校验 APK 签名的提醒，不宣称网站已验证签名。访问 Pages、点外链和下载仍有普通网络请求，详见隐私页。

## 构建与发布流程

`.github/workflows/website.yml` 仅在网站或自身工作流变动时运行，执行检查并上传静态预览归档。独立的浏览器检查失败时上传诊断。应用 CI 已排除纯网站变动；修改 Android / Rust 等文件仍照常运行应用流水线。若仓库设置了必须运行的分支保护检查，请同步考虑路径过滤导致的跳过状态，不要让纯站点 PR 被不相关检查挂住。

**推送不会自动发布官网。** 只有维护者在 `main` 的 **Website → Run workflow** 中明确勾选 `publish`，且全部检查通过后，才会执行 Pages 发布。默认值为 `false`；PR 或其他分支不能发布。工作流只使用受限 `GITHUB_TOKEN`，不需要个人 PAT，也不修改 DNS。

第一次正式发布前，需由域名/仓库所有者确认：

1. 在 AnythingMobile 仓库 **Settings → Pages** 选择 **GitHub Actions** 作为构建来源。
2. 在 Pages 的自定义域名中填写 `anything.996855.xyz`。`public/CNAME` 只是发布产物里的域名声明，**不会替代仓库设置，也不会修改 DNS**。
3. 在 DNS 服务商添加 `anything` 的 CNAME，目标是 **`masgzy.github.io`**（不是带仓库路径的 URL）。个人主页的根域名记录独立配置，不在这里修改。
4. 按 GitHub 的域名验证提示操作，避免悬空子域名；等待域名检查与 HTTPS 证书就绪后启用强制 HTTPS。
5. 手动运行 Website，勾选 `publish`。如启用了 `github-pages` 环境审批，还需所有者批准。

GitHub Pages / DNS / HTTPS 的最终状态需要在线验证。本地构建通过、代码提交或推送均不代表已经上线；远端设置与手动发布需由所有者另行确认。

## 许可证

网站随 AnythingMobile 仓库遵循 GPL-3.0；VitePress、Vue 及构建依赖按各自许可证分发。品牌和文案使用本项目自身内容；本目录不包含 EasyTier 的赞助二维码、第三方广告或百度统计。
