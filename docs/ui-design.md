# 三种设计风格与玻璃底栏

参考 [SukiSU-Nova 管理器](https://github.com/SukiSU-Nova/SukiSU-Nova/tree/main/manager) 的分层方式：状态、业务和回调共用，在视图层区分 Material 3、Miuix 和 Mochi。不要通过给一套控件换色来模拟另一套。

对照 [HyperSchedule](https://github.com/Jursin/HyperSchedule/tree/e01680b) 的 Miuix 用法：自定义主色通过 `ThemeController` 的 `Monet` 模式生成色板，悬浮导航独立采样背景。它使用较新的 Miuix `0.9.5-rc06` 玻璃组件；本项目保留 `0.9.4`，不引入候选版依赖。

- Material 3 使用 Compose Material 3 的单行顶栏、搜索栏、列表项、筛选 Chip、菜单和弹窗。
- Miuix 使用官方的单行顶栏、输入框、标签页、卡片、Preference 系列，以及窗口弹层。`miuix-ui`、`miuix-preference` 与 `miuix-blur` 保持同版本。Miuix 根据主色和调色板风格生成配色。
- [Mochi 0.8.1](https://github.com/feice11/mochi-compose/releases/tag/v0.8.1) 使用原生标题栏、搜索框、标签、分组、弹层、调色器和按钮。`mochi-material3` 仅转换已插值的颜色角色，保留六角色、对比度、反色和 AMOLED，不套用 Material Look。卡片背景与画布用 Mochi 分组层次，混排富文本保留 Compose 字符样式。
- `AppChrome`、`AppControls` 只放简单的框架派发。复杂控件保留各自的结构，不强行统一布局与交互；`uiPalette()` 用于文件类型徽章等共享内容。
- 排序面板把依据和方向分开。三页签和设置共享偏好，只对本次已返回且通过筛选的结果排序；引擎原序不应用升降序。

## 底栏渲染选择

贴底时不采样。悬浮但关闭玻璃时，Mochi 使用实色弹性标签栏；MD3 / Miuix 在 Android 13+ 使用高斯模糊，旧版用实色。开启液态玻璃后，只在主 Pager 上挂一个背景源，底栏作为兄弟节点消费它：

| 系统 | MD3 / Miuix | Mochi |
| --- | --- | --- |
| Android 7–9 | Compose 兼容 | Compose 兼容 |
| Android 10–12L | Compose 兼容 | 硬件加速且支持 ES 3 时使用 Mochi GLSL，否则 Compose 兼容 |
| Android 13+ | miuix-blur AGSL | Mochi 原生玻璃；无硬件加速时用 Compose 兼容 |
| Android 13+ 勾选「不使用AGSL」 | Compose 兼容 | Compose 兼容 |

- [Mochi 的兼容规则](https://github.com/feice11/mochi-compose/blob/v0.8.1/docs/zh_CN/guide/compatibility.md)：Android 10–12L 默认只有磨砂。应用在需要时启用进程级 `legacyFullLiquidGlass`，允许底片折射。它依赖逐帧采样，实际成本需在真机滚动时测量。未开启全局玻璃材质或强制最高刷新率。
- [MochiGlassTabBar 的按压镜片](https://github.com/feice11/mochi-compose/blob/v0.8.1/mochi-compose/src/commonMain/kotlin/ui/feice/mochi/basic/MochiGlassTabBar.kt#L1304-L1348) 另调用 [Kyant backdrop 1.0.6](https://repo.maven.apache.org/maven2/io/github/kyant0/backdrop/1.0.6/) 的 `lens()`。它在 API 33 以下直接返回，不具备新版同款的镜片色散；在 33+ 使用 `RuntimeShader`，不受 `forceGlsl` 控制。因此不用该开关冒充禁用 AGSL。
- 兼容底栏用 Compose 分层录制、降采样和分区缩放模拟折射，移动镜片单独合成底片和标签，不创建 AGSL 采样源或触控着色器。设置范围是**底栏**，不承诺关闭第三方库其他控件内部的着色器（例如 Mochi 按压高光）。

## 真机检查清单

分别在三种设计风格下，用浅色和深色检查：

1. 跳过/完成引导，在设置页切换风格后仍停留在设置页。
2. 键盘输入搜索词，切换三个结果页签，检查类别过滤、排序菜单（当前选项、两个方向和持久化）、详情、长按多选和删除确认。
3. 添加和移除授权目录，切换搜索范围，查看索引进度和取消操作。
4. 在配色面板切换主色、预设、调色板，确认即时更新；打开语法帮助、更新和日志，检查内容不会被导航遮挡。
5. 点击及拖动悬浮导航切页，验证贴底导航和系统手势区域。开启液态玻璃并滚动结果，确认背景跟随列表更新；Android 13+ 切换「不使用AGSL」对照效果，旧版确认该项自动勾选。关闭液态玻璃时子选项应消失。
