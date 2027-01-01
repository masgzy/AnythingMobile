# CI 触发与缓存

## 不为官网生成 APK

- 仅修改 `website/`、官网 workflow、视觉稿或文档：不触发 Android 两条工作流。
- 仅修改 `.github/` 下应用 CI 规则/助手：运行轻量判定与 Python 测试，跳过 APK 和模拟器。
- 修改 `app/`、`engine/`、Gradle/Cargo 有效输入：正常测试和打包。
- 手动运行 Android 工作流会强制完整执行；找不到比较基线时也保守构建，避免漏测。
- 应用输入包括 `engine/build-so.sh` 和 `gradle.properties`；修改缓存配置的首次提交因此仍会构建，并填充新缓存。不会额外手动触发预热构建。

## Rust Android 库

CI、模拟器和 Release 共用 `rust-libs` action，只精确恢复同一构建指纹的三个 ABI 库。
指纹包含引擎完整源码/文件名/构建脚本、Cargo 配置与锁文件、实际 Rust 工具链、
固定 cargo-ndk 版本、选定 NDK 版本、runner 和编译环境。仅改 Kotlin 或官网不会改变 Rust 指纹。

命中后仍逐一检查三个 ABI 的 ELF 类型、架构、16KB LOAD 对齐及 manifest 文件哈希；
通过后跳过 Rust 库编译，也不安装 cargo-ndk 或 Android Rust targets。
未命中、库不全或校验失败会重建全部 ABI；不能用旧版本库兜底。
缓存只允许可信 main 分支写入，PR 和 Release 标签只读。缓存不包含 APK、签名或口令。
损坏的不可变缓存条目不会被覆盖；修复时需删除对应 GitHub Actions cache 或更新缓存 schema。
首次使用、缓存淘汰、Rust/NDK/runner 镜像更新会产生冷构建；并行工作流首次也可能同时冷构建。

主机端 fmt/clippy/test 始终执行，单独复用编译器兼容的 Cargo 依赖与 target 缓存；
源码更新会保存新 key，不再永远停留在同一个 Cargo.lock 缓存。

## Kotlin / Gradle

启用 `org.gradle.caching=true`，统一用官方 `gradle/actions/setup-gradle@v6`
恢复依赖和 Gradle User Home 内的任务输出缓存；只有 main 写入，PR/标签只读。
不再并用手写的整个 `~/.gradle` 缓存，也不缓存项目 `app/build`、签名目录或 APK。
configuration cache 明确关闭，不发布 Build Scan 或依赖图。
官方 action 的缓存读写、configuration-cache 和上传选项见
[setup-gradle v6 输入定义](https://github.com/gradle/actions/blob/v6/setup-gradle/action.yml)。

Gradle 会依完整输入决定 `UP-TO-DATE` / `FROM-CACHE`，不是只比较 `.kt`：
依赖、编译器、BuildConfig、生成代码、编译参数变化仍可能重新编译。
资源、Manifest、CI 流水号/版本信息、签名变化仍须正确处理和打包。
不同 flavor/build type 的任务不保证共享输出；不可缓存任务照常执行。
具体命中率需看真实 Actions/Gradle 日志，不能把启用缓存当作已经命中。

## 本地轻量验证

```sh
python3 -m unittest discover -s .github/scripts/tests -v
bash -n engine/build-so.sh
actionlint
git diff --check
```

这些验证不需要 NDK，但不能替代真实 Android 编译和模拟器测试。
