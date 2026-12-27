# 双风格 UI

参考 [SukiSU-Nova 管理器](https://github.com/SukiSU-Nova/SukiSU-Nova/tree/main/manager) 的分层方式：状态、业务和回调共用，在视图层区分 Material 3 和 Miuix。不要通过给一套控件换色来模拟另一套。

- Material 3 使用 Compose Material 3 的导航栏、搜索栏、列表项、筛选 Chip 和弹窗。
- Miuix 使用官方的导航栏、输入框、标签页、卡片、Preference 系列，以及窗口弹层。`miuix-ui`、`miuix-preference` 与 `miuix-blur` 保持同版本。
- `AppChrome`、`AppControls` 只放简单的框架派发。复杂控件保留各自的结构，不强行统一布局与交互；`uiPalette()` 用于文件类型徽章等共享内容。液态玻璃是保留的可选特效，不作为常规导航默认样式。

## 真机检查清单

分别在两种设计风格下，用浅色和深色检查：

1. 跳过/完成引导，在设置页切换风格后仍停留在设置页。
2. 键盘输入搜索词，切换三个结果页签，检查类别过滤、排序、详情、长按多选和删除确认。
3. 添加和移除授权目录，切换搜索范围，查看索引进度和取消操作。
4. 打开配色、语法帮助、更新和日志，检查底部内容不会被导航遮挡。
5. 验证悬浮及贴底导航；在 Android 13 及以上另外检查液态玻璃和系统手势区域。
