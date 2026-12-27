# 双风格 UI

参考 [SukiSU-Nova 管理器](https://github.com/SukiSU-Nova/SukiSU-Nova/tree/main/manager) 的分层方式：状态、业务和回调共用，在视图层区分 Material 3 和 Miuix。不要通过给一套控件换色来模拟另一套。

对照 [HyperSchedule](https://github.com/Jursin/HyperSchedule/tree/e01680b) 的 Miuix 用法：自定义主色通过 `ThemeController` 的 `Monet` 模式生成色板，悬浮导航独立采样背景。它使用较新的 Miuix `0.9.5-rc06` 玻璃组件；本项目保留 `0.9.4`，不引入候选版依赖。

- Material 3 使用 Compose Material 3 的单行顶栏、搜索栏、列表项、筛选 Chip、菜单和弹窗。
- Miuix 使用官方的单行顶栏、输入框、标签页、卡片、Preference 系列，以及窗口弹层。`miuix-ui`、`miuix-preference` 与 `miuix-blur` 保持同版本。Miuix 根据主色和调色板风格生成配色；其余角色色、对比度及反色仅在 Material 3 下提供。
- `AppChrome`、`AppControls` 只放简单的框架派发。复杂控件保留各自的结构，不强行统一布局与交互；`uiPalette()` 用于文件类型徽章等共享内容。
- 悬浮导航共用同一个可拖动切页的胶囊，Android 13+ 默认使用背景高斯模糊，液态玻璃仅增加折射和高光；较早版本使用实色胶囊。关闭悬浮导航则使用各风格的贴底导航栏。

## 真机检查清单

分别在两种设计风格下，用浅色和深色检查：

1. 跳过/完成引导，在设置页切换风格后仍停留在设置页。
2. 键盘输入搜索词，切换三个结果页签，检查类别过滤、排序菜单（当前选项、两个方向和持久化）、详情、长按多选和删除确认。
3. 添加和移除授权目录，切换搜索范围，查看索引进度和取消操作。
4. 在配色面板切换主色、预设、调色板，确认即时更新；打开语法帮助、更新和日志，检查内容不会被导航遮挡。
5. 点击及拖动悬浮导航切页，验证贴底导航；在 Android 13 及以上滚动结果，比较默认磨砂与液态玻璃，并检查系统手势区域。
