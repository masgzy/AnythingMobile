# 关于 Anything

Anything 是面向 Android 的开源本地文件搜索工具，以 Rust 检索引擎搭配 Kotlin / Jetpack Compose 界面，提供文件名、受支持文档正文和目录名搜索。

希望你能少翻几层文件夹，更直接地找到设备上的文件。项目仍在 alpha 阶段，功能与索引格式可能继续调整，欢迎提供可复现的问题和改进建议。

## 开源与许可

项目采用 **GPL-3.0** 许可证，在协议范围内可使用、修改与再分发；分发修改版本时请履行相应开源和许可义务。完整条款以仓库的[许可证](https://github.com/masgzy/AnythingMobile/blob/main/LICENSE)为准，第三方组件保留各自许可。

[源代码](https://github.com/masgzy/AnythingMobile) · [下载应用](/download) · [更新日志](/changelog) · [隐私说明](/privacy)

## 灵感与致谢

- [voidtools Everything](https://www.voidtools.com/)：文件快速检索的灵感来源。
- SumStudio / SincereXIA 的原版 Anything：本项目为致敬式开源重写，未使用其代码，不是该闭源应用的官方版本。
- [Tantivy](https://github.com/quickwit-oss/tantivy) 与 [jieba-rs](https://github.com/messense/jieba-rs)：全文检索与中文分词。
- [ImageToolbox](https://github.com/T8RIN/ImageToolbox)：界面与配色设计参考。
- [Miuix](https://github.com/compose-miuix-ui/miuix) 与 [Mochi Compose](https://github.com/feice11/mochi-compose)：界面组件与相关视觉效果。
- [NPatch](https://github.com/7723mod/NPatch)：SAF 文件夹选择器的设计与实现参考。
- vivo Sans：应用图标字标使用其字形轮廓创作；仓库不分发字体文件。官网本身使用系统字体。

感谢贡献代码、测试、问题反馈与文档修正的参与者，以及其他上游开源组件的维护者。

## 反馈与参与

先看看[常见问题](/faq)。仍有疑问或发现问题，请到 [GitHub Issues](https://github.com/masgzy/AnythingMobile/issues)反馈；代码与文档改进可通过 [Pull Request](https://github.com/masgzy/AnythingMobile/pulls)参与。

反馈建议包含：

1. 应用完整版本、标准版或离线版、正式发布包或 CI 包。
2. 手机型号、Android 版本及复现步骤。
3. 搜索问题注明页签、文件格式和来源；外观问题注明设计风格及玻璃开关状态。
4. 必要时附脱敏日志或测试报告，不要公开私人文档、完整敏感路径或凭据。

日志不会自动上传。请自行检查后再决定是否分享；性能问题的记录方法见[性能与测试](/guide/performance)。
