package com.masgzy.anything.ui

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.masgzy.anything.AppViewModel
import com.masgzy.anything.BuildConfig
import com.masgzy.anything.R
import com.masgzy.anything.data.DesignStyle
import com.masgzy.anything.data.PalettePreset
import com.masgzy.anything.data.RoleColors
import com.masgzy.anything.data.ScanPhase
import com.masgzy.anything.data.ShizukuAccess
import com.masgzy.anything.data.ThemeMode
import com.masgzy.anything.data.UpdateChannel
import com.masgzy.anything.log.AppLogger
import com.masgzy.anything.ui.theme.ColorTupleDefaults
import com.masgzy.anything.ui.theme.LocalUiMode
import com.masgzy.anything.ui.theme.PaletteStyle
import com.masgzy.anything.ui.theme.uiPalette
import kotlinx.collections.immutable.persistentListOf
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.Icon as MiuixIcon
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.basic.MochiActivityIndicator
import ui.feice.mochi.basic.MochiChip
import ui.feice.mochi.basic.MochiDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiDialogScrollContent
import ui.feice.mochi.basic.MochiSurface
import ui.feice.mochi.basic.MochiSwitch
import ui.feice.mochi.list.MochiListDefaults
import ui.feice.mochi.list.MochiListIconTile
import ui.feice.mochi.list.MochiListLeadingStyle
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection
import ui.feice.mochi.list.MochiListSectionHeader
import ui.feice.mochi.list.MochiListSliderRow
import ui.feice.mochi.theme.LocalContentColor as MochiContentColor
import ui.feice.mochi.theme.MochiTheme

private fun DesignStyle.label(): String = when (this) {
    DesignStyle.MATERIAL -> "Material Design 3"
    DesignStyle.MIUIX -> "Miuix · HyperOS 风格"
    DesignStyle.MOCHI -> "Mochi · 麻薯"
}

internal enum class AppearanceDialog { DESIGN, THEME }

/** 三种风格共用设置状态和回调，分组、条目与弹层分别使用各自的控件。 */
@Composable
internal fun SettingsScreen(
    viewModel: AppViewModel,
    onShowWelcome: () -> Unit,
    onOpenSyntaxHelp: () -> Unit,
    onOpenLog: () -> Unit,
    onAppearance: (AppearanceDialog) -> Unit,
    onEngineBenchmark: (() -> Unit)?,
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val repoState by viewModel.repo.state.collectAsStateWithLifecycle()
    val scanning = repoState.phase != ScanPhase.IDLE
    val monetAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val miuix = LocalUiMode.current == DesignStyle.MIUIX
    val mochi = LocalUiMode.current == DesignStyle.MOCHI
    val shizukuState by viewModel.shizukuState.collectAsStateWithLifecycle()
    val externalCount by viewModel.externalCount.collectAsStateWithLifecycle()
    val privCacheBytes by viewModel.privCacheBytes.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()

    // 进入设置页时统计一次特权导出缓存占用
    if (!viewModel.usesLegacyAndroidDataAccess) {
        LaunchedEffect(Unit) { viewModel.refreshPrivCacheStats() }
    }

    var showPaletteSheet by remember { mutableStateOf(false) }
    var showStyleDialog by remember { mutableStateOf(false) }
    var showSortDialog by remember { mutableStateOf(false) }
    var showFilterLabelDialog by remember { mutableStateOf(false) }
    var showLogLevelDialog by remember { mutableStateOf(false) }

    val modeLabel = when (settings.themeMode) {
        ThemeMode.SYSTEM -> "跟随系统"
        ThemeMode.LIGHT -> "浅色"
        ThemeMode.DARK -> "深色"
    }
    val designStyleLabel = settings.designStyle.label()
    val sortLabel = settings.searchSort.label()

    AppScaffold(
        topBar = { AppTopBar("设置") },
        drawBehindBottomNavigation = true,
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                // MD3 / Mochi = 16dp；Miuix = 12dp（NPatch 卡边距）
                .padding(
                    horizontal = if (miuix) 12.dp else 16.dp,
                )
                .padding(top = 4.dp, bottom = 24.dp)
                // 悬浮底栏实测占位（NPatch LocalFloatingBottomBarPadding 同款）：
                // 尾部内容滚动到底时不被底栏遮挡
                .padding(bottom = LocalFloatingBarPadding.current),
            verticalArrangement = Arrangement.spacedBy(if (mochi) MochiListDefaults.SectionSpacing else 14.dp),
        ) {
            // ---- 外观 ----
            GroupCard("外观") {
                PreferenceItem(
                    icon = painterResource(R.drawable.ic_design_style),
                    title = "设计风格",
                    subtitle = designStyleLabel + " · 切换后全应用即时生效",
                    onClick = { onAppearance(AppearanceDialog.DESIGN) },
                )
                PreferenceItem(
                    icon = painterResource(R.drawable.ic_brightness_6),
                    title = "主题模式",
                    subtitle = modeLabel,
                    onClick = { onAppearance(AppearanceDialog.THEME) },
                )
                if (monetAvailable) {
                    SwitchItem(
                        icon = painterResource(R.drawable.ic_wallpaper),
                        title = "动态取色",
                        subtitle = "如果启用，应用颜色将更改为壁纸颜色",
                        checked = settings.dynamicColor,
                        onCheckedChange = {
                            viewModel.updateSettings { s -> s.copy(dynamicColor = it) }
                        },
                    )
                }
                PreferenceItem(
                    icon = painterResource(R.drawable.ic_palette),
                    title = "配色方案",
                    subtitle = paletteSubtitle(settings, monetAvailable, miuix),
                    onClick = { showPaletteSheet = true },
                    leading = {
                        // 当前主色预览圆点
                        Box(
                            Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(uiPalette().primary)
                                .border(
                                    width = 2.dp,
                                    color = uiPalette().outlineVariant,
                                    shape = CircleShape,
                                ),
                        )
                    },
                )
                if (!miuix) {
                    SwitchItem(
                        icon = painterResource(R.drawable.ic_tonality),
                        title = "AMOLED 模式",
                        subtitle = "深色主题下使用纯黑背景",
                        checked = settings.amoled,
                        onCheckedChange = { viewModel.updateSettings { s -> s.copy(amoled = it) } },
                    )
                }
                SwitchItem(
                    icon = painterResource(R.drawable.ic_space_dashboard),
                    title = "悬浮导航栏",
                    subtitle = "在搜索、目录和设置之间切换；关闭后使用贴底导航栏",
                    checked = settings.showPaginator,
                    onCheckedChange = { viewModel.setShowPaginator(it) },
                )
                SwitchItem(
                    icon = painterResource(R.drawable.ic_lens_blur),
                    title = "液态玻璃底栏",
                    subtitle = if (settings.showPaginator) "模糊底栏后的内容，加入折射和高光" else "请先开启悬浮导航栏",
                    enabled = settings.showPaginator,
                    checked = settings.liquidGlass,
                    onCheckedChange = { viewModel.setLiquidGlass(it) },
                )
                AnimatedVisibility(visible = settings.showPaginator && settings.liquidGlass) {
                    val required = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                    SwitchItem(
                        icon = painterResource(R.drawable.ic_contrast),
                        title = "不使用 AGSL",
                        subtitle = when {
                            required && mochi && Build.VERSION.SDK_INT >= 29 -> "底栏优先使用 OpenGL ES 3，不支持时使用兼容渲染"
                            required -> "Android 13 以下底栏自动使用兼容渲染"
                            else -> "仅对底栏生效，使用兼容渲染模拟折射和高光"
                        },
                        enabled = !required,
                        checked = required || settings.disableAgsl,
                        onCheckedChange = viewModel::setDisableAgsl,
                    )
                }
            }

            // ---- 索引 ----
            GroupCard("索引") {
                SwitchItem(
                    icon = painterResource(R.drawable.ic_sync),
                    title = "自动更新本地索引",
                    subtitle = "进入应用时检查，前台监听最多 512 个目录。未覆盖的变更可手动更新",
                    checked = settings.autoScanOnEnter,
                    onCheckedChange = {
                        viewModel.updateSettings { s -> s.copy(autoScanOnEnter = it) }
                    },
                )
                PreferenceItem(
                    icon = painterResource(R.drawable.ic_sync),
                    title = "立即更新索引",
                    subtitle = if (scanning) repoState.statusText else "检查本地文件和授权目录，尽量复用未改动的文档正文",
                    enabled = !scanning && repoState.ready,
                    onClick = { viewModel.startScan(incremental = true) },
                )
                PreferenceItem(
                    icon = painterResource(R.drawable.ic_restart_alt),
                    title = "重建索引",
                    subtitle = if (scanning) repoState.statusText
                    else "按当前范围重新建立索引，不会删除原文件",
                    enabled = !scanning && repoState.ready,
                    onClick = { viewModel.startScan(incremental = false) },
                )
                // 索引范围（全盘+目录/仅目录/仅全盘）与 Android/data 收录
                // alpha26 起归入「目录」页管理（与目录清单同处一个页面）
            }

            // ---- 扩展扫描（Shizuku / Stellar）：开关已迁入「目录」页条目 ----
            if (!viewModel.usesLegacyAndroidDataAccess) GroupCard("特权通道") {
                PreferenceItem(
                    icon = painterResource(R.drawable.ic_key),
                    title = "Shizuku / Stellar 授权",
                    subtitle = when (shizukuState.status) {
                        ShizukuAccess.Status.NOT_RUNNING ->
                            "未检测到服务 —— 请先安装并启动 Shizuku 或 Stellar，点击前往下载"
                        ShizukuAccess.Status.NEED_PERMISSION ->
                            "服务已就绪 · 点击发起授权请求"
                        ShizukuAccess.Status.GRANTED ->
                            "已授权 · 已收录 $externalCount 项 Android/data 条目"
                    },
                    onClick = {
                        when (shizukuState.status) {
                            ShizukuAccess.Status.NOT_RUNNING -> viewModel.openShizukuDownload()
                            else -> viewModel.requestShizukuPermission()
                        }
                    },
                )
                PreferenceItem(
                    icon = painterResource(R.drawable.ic_delete_sweep),
                    title = "清理特权导出缓存",
                    subtitle = when {
                        privCacheBytes < 0 -> "打开 Android/data 文件时产生的临时副本"
                        privCacheBytes == 0L -> "暂无占用 · 打开 Android/data 文件时会产生临时副本"
                        else -> "当前占用 " + formatBytes(privCacheBytes) + " · 点击释放"
                    },
                    enabled = privCacheBytes > 0,
                    onClick = { viewModel.clearPrivilegedCache() },
                )
            }

            // ---- 结果 ----
            GroupCard("结果") {
                PreferenceItem(
                    icon = painterResource(R.drawable.ic_sort_by_alpha),
                    title = stringResource(R.string.search_sort_title),
                    subtitle = sortLabel,
                    onClick = { showSortDialog = true },
                )
                PreferenceItem(
                    icon = painterResource(R.drawable.ic_label),
                    title = "筛选文字显示时长",
                    subtitle = "点击「所有」后类别文字的停留时间 · " + filterLabelLabel(settings.filterLabelSeconds),
                    onClick = { showFilterLabelDialog = true },
                )
            }

            // ---- 其他 ----
            GroupCard("其他") {
                PreferenceItem(
                    icon = painterResource(R.drawable.ic_bug_report),
                    title = "Android 引擎性能测试",
                    subtitle = "独立临时样本：建索引、DOCX 解析、增量更新与搜索，不改现有索引",
                    enabled = onEngineBenchmark != null,
                    onClick = onEngineBenchmark,
                )
                PreferenceItem(
                    icon = painterResource(R.drawable.ic_help),
                    title = "搜索语法教程",
                    subtitle = "文件类别、目录筛选与多词匹配规则",
                    onClick = onOpenSyntaxHelp,
                )
                PreferenceItem(
                    icon = painterResource(R.drawable.ic_bug_report),
                    title = "日志等级",
                    subtitle = "记录 ${AppLogger.levelName(settings.logLevel)} 及以上级别的日志",
                    onClick = { showLogLevelDialog = true },
                )
                PreferenceItem(
                    icon = painterResource(R.drawable.ic_terminal),
                    title = "查看与分享日志",
                    subtitle = "查看运行日志，可导出分享用于问题反馈",
                    onClick = onOpenLog,
                )
                PreferenceItem(
                    icon = painterResource(R.drawable.ic_wb_twilight),
                    title = "重新查看欢迎页",
                    subtitle = "了解 Anything 的核心功能",
                    onClick = {
                        viewModel.markWelcomeSeen()
                        onShowWelcome()
                    },
                )
                if (BuildConfig.UPDATE_CHECK) {
                    val ci = settings.updateChannel == UpdateChannel.CI
                    val crossChannel = settings.updateChannel != UpdateChannel.forBuildType(BuildConfig.BUILD_TYPE)
                    var showUpdateChannelDialog by remember { mutableStateOf(false) }
                    PreferenceItem(
                        icon = painterResource(R.drawable.ic_system_update_alt),
                        title = "更新渠道",
                        subtitle = settings.updateChannel.label + " · 手动与启动检查均使用此渠道" +
                            if (crossChannel) "；与当前应用不同包，不能覆盖安装，数据独立" else "",
                        onClick = { showUpdateChannelDialog = true },
                    )
                    if (showUpdateChannelDialog) {
                        OptionsDialog(
                            title = "更新渠道（正式版与 CI 不同包，数据独立）",
                            options = UpdateChannel.entries.map { it to it.label },
                            selected = settings.updateChannel,
                            onSelect = { channel -> viewModel.updateSettings { it.copy(updateChannel = channel) } },
                            onDismiss = { showUpdateChannelDialog = false },
                        )
                    }
                    PreferenceItem(
                        icon = painterResource(R.drawable.ic_info),
                        title = "检查${settings.updateChannel.label}更新",
                        subtitle = when (val us = updateState) {
                            is AppViewModel.UpdateState.Checking -> "正在检查更新…"
                            is AppViewModel.UpdateState.UpToDate ->
                                "${BuildConfig.VERSION_NAME} · " + when {
                                    crossChannel -> "所选渠道暂无可下载版本"
                                    ci -> "未发现可下载的 CI 新版"
                                    else -> "未发现更新"
                                }
                            is AppViewModel.UpdateState.Failed ->
                                "检查失败：${us.message} · 点击重试"
                            else -> "当前 ${BuildConfig.VERSION_NAME} · 点击检查${settings.updateChannel.label}"
                        },
                        onClick = { viewModel.checkForUpdates(manual = true) },
                        trailing = {
                            when (updateState) {
                                is AppViewModel.UpdateState.Checking ->
                                    SettingsProgressIndicator()
                                is AppViewModel.UpdateState.Available -> PulseDot()
                                else -> Unit
                            }
                        },
                    )
                    SwitchItem(
                        icon = painterResource(R.drawable.ic_system_update_alt),
                        title = "启动时检查更新",
                        subtitle = "进入应用几秒后检查${settings.updateChannel.label}" +
                            if (crossChannel) "的可下载版本（不同包）；关闭后仍可手动检查"
                            else "更新；关闭后仍可手动检查",
                        checked = settings.autoCheckUpdates,
                        onCheckedChange = { v ->
                            viewModel.updateSettings { s -> s.copy(autoCheckUpdates = v) }
                        },
                    )
                } else {
                    // offline 渠道：不检查更新（INTERNET 权限已随 Manifest 移除）
                    PreferenceItem(
                        icon = painterResource(R.drawable.ic_info),
                        title = "版本",
                        subtitle = "${BuildConfig.VERSION_NAME} · 离线版 · 不联网检查更新",
                    )
                }
            }

            // ---- 关于 ----
            Column(verticalArrangement = Arrangement.spacedBy(if (mochi) 0.dp else 14.dp)) {
                SectionHeader("关于")
                AboutContent()
            }
        }
    }

    // ---- 日志等级选择 ----
    if (showLogLevelDialog) {
        OptionsDialog(
            title = "日志等级",
            options = listOf(
                AppLogger.ERROR to "Error（仅错误）",
                AppLogger.WARN to "Warn（警告及以上）",
                AppLogger.INFO to "Info（常规运行，默认）",
                AppLogger.DEBUG to "Debug（详细，排查问题用）",
                AppLogger.VERBOSE to "Verbose（最详细）",
            ),
            selected = settings.logLevel,
            onSelect = { lv ->
                viewModel.updateSettings { s -> s.copy(logLevel = lv) }
            },
            onDismiss = { showLogLevelDialog = false },
        )
    }

    // ---- 配色方案（ImageToolbox 式角色化调色板） ----
    if (showPaletteSheet) {
        PaletteSheet(
            current = settings.roleColors,
            style = settings.paletteStyle,
            contrast = settings.themeContrast,
            invertColors = settings.invertColors,
            dynamicColorOn = settings.dynamicColor && monetAvailable,
            onSelectPreset = { preset ->
                viewModel.updateSettings { s ->
                    s.copy(
                        roleColors = preset.roles,
                        dynamicColor = false,
                    )
                }
            },
            onEditRole = { roles ->
                viewModel.updateSettings { s ->
                    s.copy(roleColors = roles, dynamicColor = false)
                }
            },
            onOpenStylePicker = { showStyleDialog = true },
            onContrastChange = { value ->
                viewModel.updateSettings { s ->
                    s.copy(themeContrast = value, dynamicColor = false)
                }
            },
            onInvertColorsChange = { enabled ->
                viewModel.updateSettings { s ->
                    s.copy(invertColors = enabled, dynamicColor = false)
                }
            },
            onReset = {
                viewModel.updateSettings { s ->
                    s.copy(
                        roleColors = if (miuix) s.roleColors.copy(primary = ColorTupleDefaults.defaultRoles.primary)
                        else ColorTupleDefaults.defaultRoles,
                        paletteStyle = PaletteStyle.TonalSpot,
                        themeContrast = if (miuix) s.themeContrast else 0f,
                        invertColors = miuix && s.invertColors,
                        dynamicColor = false,
                    )
                }
            },
            onDismiss = { showPaletteSheet = false },
        )
    }

    // ---- 调色板风格选择 ----
    if (showStyleDialog) {
        OptionsDialog(
            title = "调色板风格",
            options = listOf(
                PaletteStyle.TonalSpot to "色调斑点 · 默认",
                PaletteStyle.Neutral to "中性",
                PaletteStyle.Vibrant to "鲜艳",
                PaletteStyle.Expressive to "表现力",
                PaletteStyle.Rainbow to "彩虹",
                PaletteStyle.FruitSalad to "水果沙拉",
                PaletteStyle.Monochrome to "单色",
                PaletteStyle.Fidelity to "保真",
                PaletteStyle.Content to "内容",
            ),
            selected = settings.paletteStyle,
            onSelect = { style ->
                viewModel.updateSettings { s ->
                    s.copy(paletteStyle = style, dynamicColor = false)
                }
            },
            onDismiss = { showStyleDialog = false },
        )
    }

    // ---- 排序方式 ----
    if (showSortDialog) {
        SearchSortSheet(
            current = settings.searchSort,
            onSelect = { sort ->
                viewModel.updateSettings { s -> s.copy(searchSort = sort) }
            },
            onDismiss = { showSortDialog = false },
        )
    }

    // ---- 筛选文字显示时长 ----
    if (showFilterLabelDialog) {
        OptionsDialog(
            title = "筛选文字显示时长",
            options = FILTER_LABEL_OPTIONS,
            selected = settings.filterLabelSeconds,
            onSelect = { seconds ->
                viewModel.updateSettings { s -> s.copy(filterLabelSeconds = seconds) }
            },
            onDismiss = { showFilterLabelDialog = false },
        )
    }
}

/** 筛选文字时长选项：0=不自动显示，-1=常驻，>0=自动隐藏秒数。 */
private val FILTER_LABEL_OPTIONS = listOf(
    0 to "不自动显示",
    3 to "3 秒",
    5 to "5 秒（默认）",
    10 to "10 秒",
    -1 to "常驻显示",
)

private fun filterLabelLabel(seconds: Int): String =
    FILTER_LABEL_OPTIONS.firstOrNull { it.first == seconds }?.second ?: "$seconds 秒"

/** 配色方案卡片的副标题：说明当前外观来源（动态取色/预设/自定义）。 */
private fun paletteSubtitle(settings: com.masgzy.anything.data.AppSettings, monet: Boolean, miuix: Boolean): String {
    val presetName = ColorTupleDefaults.presets
        .firstOrNull { if (miuix) it.second.primary == settings.roleColors.primary else it.second == settings.roleColors }?.first
    return when {
        settings.dynamicColor && monet -> "当前使用壁纸颜色"
        else -> "${presetName ?: if (miuix) "自定义主色" else "自定义角色配色"} · ${styleLabel(settings.paletteStyle)}"
    }
}

private fun styleLabel(style: PaletteStyle): String = when (style) {
    PaletteStyle.TonalSpot -> "色调斑点"
    PaletteStyle.Neutral -> "中性"
    PaletteStyle.Vibrant -> "鲜艳"
    PaletteStyle.Expressive -> "表现力"
    PaletteStyle.Rainbow -> "彩虹"
    PaletteStyle.FruitSalad -> "水果沙拉"
    PaletteStyle.Monochrome -> "单色"
    PaletteStyle.Fidelity -> "保真"
    PaletteStyle.Content -> "内容"
}

@Composable
private fun SectionHeader(text: String) {
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        MochiListSectionHeader(text)
        return
    }
    if (LocalUiMode.current == DesignStyle.MIUIX) {
        top.yukonga.miuix.kmp.basic.SmallTitle(text = text)
        return
    }
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 16.dp, top = 2.dp),
    )
}

@Composable
private fun GroupCard(header: String? = null, content: @Composable () -> Unit) {
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        MochiListSection(header = header, animateHeight = false, content = content)
        return
    }
    if (header != null) SectionHeader(header)
    if (LocalUiMode.current == DesignStyle.MIUIX) {
        MiuixCard(
            modifier = Modifier.fillMaxWidth(),
            insideMargin = PaddingValues(0.dp),
        ) { content() }
    } else {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) { content() }
    }
}

@Composable
private fun PreferenceItem(
    icon: Painter?,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        val start: (@Composable () -> Unit)? = when {
            leading != null -> leading
            icon != null -> ({ MochiPreferenceIcon(icon) })
            else -> null
        }
        MochiListRow(
            title = title, subtitle = subtitle, modifier = modifier, enabled = enabled,
            leading = start, leadingStyle = MochiListLeadingStyle.Tile, trailing = trailing,
            chevron = onClick != null, onClick = onClick,
        )
    } else if (LocalUiMode.current == DesignStyle.MIUIX) {
        val start: (@Composable () -> Unit)? = when {
            leading != null -> leading
            icon != null -> ({ MiuixPreferenceIcon(icon, enabled) })
            else -> null
        }
        if (onClick != null) {
            ArrowPreference(
                title = title, summary = subtitle, modifier = modifier.fillMaxWidth(),
                startAction = start, endActions = { trailing?.invoke() },
                enabled = enabled, onClick = onClick,
            )
        } else {
            BasicComponent(
                title = title, summary = subtitle, modifier = modifier.fillMaxWidth(),
                startAction = start, endActions = { trailing?.invoke() },
                enabled = enabled,
            )
        }
    } else {
        MaterialPreferenceItem(
            icon = icon, title = title, subtitle = subtitle, enabled = enabled,
            modifier = modifier.then(
                onClick?.let { Modifier.clickable(enabled = enabled, onClick = it) } ?: Modifier,
            ), leading = leading, trailing = trailing,
        )
    }
}

@Composable
private fun MaterialPreferenceItem(
    icon: Painter?,
    title: String,
    subtitle: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val opacity = if (enabled) 1f else 0.38f
    val start: (@Composable () -> Unit)? = when {
        leading != null -> ({ Box(Modifier.alpha(opacity)) { leading() } })
        icon != null -> ({ Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp).alpha(opacity)) })
        else -> null
    }
    ListItem(
        headlineContent = { Text(title, modifier = Modifier.alpha(opacity)) },
        supportingContent = { Text(subtitle, modifier = Modifier.alpha(opacity)) },
        leadingContent = start,
        trailingContent = trailing,
        modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).then(modifier),
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    )
}

@Composable
private fun SwitchItem(
    icon: Painter,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        MochiListRow(
            title = title, subtitle = subtitle, enabled = enabled,
            leading = { MochiPreferenceIcon(icon) }, leadingStyle = MochiListLeadingStyle.Tile,
            role = Role.Switch, toggleableState = ToggleableState(checked),
            onClick = { onCheckedChange(!checked) },
            trailing = { MochiSwitch(checked = checked, onCheckedChange = null, enabled = enabled) },
        )
    } else if (LocalUiMode.current == DesignStyle.MIUIX) {
        SwitchPreference(
            title = title, summary = subtitle, checked = checked, enabled = enabled,
            onCheckedChange = onCheckedChange, startAction = { MiuixPreferenceIcon(icon, enabled) },
        )
    } else {
        MaterialPreferenceItem(
            icon = icon, title = title, subtitle = subtitle, enabled = enabled,
            modifier = Modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange),
            trailing = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
        )
    }
}

@Composable
private fun MochiPreferenceIcon(icon: Painter) {
    val palette = uiPalette()
    MochiListIconTile(containerColor = palette.primary, contentColor = palette.onPrimary) {
        Image(
            icon, contentDescription = null, modifier = Modifier.size(18.dp),
            colorFilter = ColorFilter.tint(MochiContentColor.current),
        )
    }
}

@Composable
private fun MiuixPreferenceIcon(icon: Painter, enabled: Boolean) {
    val palette = uiPalette()
    Box(
        Modifier.size(34.dp).alpha(if (enabled) 1f else 0.38f)
            .background(palette.primaryContainer, RoundedCornerShape(10.dp)),
        contentAlignment = Alignment.Center,
    ) {
        MiuixIcon(icon, contentDescription = null, tint = palette.onPrimaryContainer, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun SettingsProgressIndicator() {
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        MochiActivityIndicator(size = 18.dp)
    } else if (LocalUiMode.current == DesignStyle.MIUIX) {
        top.yukonga.miuix.kmp.basic.CircularProgressIndicator(size = 18.dp, strokeWidth = 2.dp)
    } else {
        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
    }
}

/**
 * 脉动圆点（ImageToolbox CurrentVersionCodeSettingItem 的 pulsate 同款语言）：
 * 有新版本时缀在「版本」行尾部，呼吸闪烁提醒用户点入检查。
 */
@Composable
private fun PulseDot() {
    val transition = rememberInfiniteTransition(label = "updatePulse")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
        label = "updatePulseAlpha",
    )
    Box(
        Modifier
            .size(10.dp)
            .clip(CircleShape)
            .background(uiPalette().primary.copy(alpha = alpha)),
    )
}

@Composable
internal fun AppearanceOptions(dialog: AppearanceDialog, viewModel: AppViewModel, onDismiss: () -> Unit) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    when (dialog) {
        AppearanceDialog.DESIGN -> OptionsDialog(
            title = "设计风格",
            options = DesignStyle.entries.map { it to it.label() },
            selected = settings.designStyle,
            onSelect = viewModel::setDesignStyle,
            onDismiss = onDismiss,
        )
        AppearanceDialog.THEME -> OptionsDialog(
            title = "主题模式",
            options = listOf(ThemeMode.SYSTEM to "跟随系统", ThemeMode.LIGHT to "浅色", ThemeMode.DARK to "深色"),
            selected = settings.themeMode,
            onSelect = { mode -> viewModel.updateSettings { it.copy(themeMode = mode) } },
            onDismiss = onDismiss,
        )
    }
}

/** 主题模式、设计风格、调色板等共用；点击条目立即应用，取消或返回不更改。 */
@Composable
private fun <T> OptionsDialog(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        val rows: @Composable () -> Unit = {
            options.forEach { (value, label) ->
                MochiListRow(
                    title = label, checked = selected == value, selected = selected == value,
                    role = Role.RadioButton,
                    onClick = {
                        onDismiss()
                        onSelect(value)
                    },
                )
            }
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            // Android 7–9：不要在 Activity 的 DecorView 上临时插入同窗浮层。
            // 让独立窗口处理焦点、外部点击和返回；内容仍是麻薯原生控件。
            Dialog(onDismissRequest = onDismiss) {
                MochiSurface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        AppText(title, Modifier.padding(vertical = 10.dp), style = MochiTheme.textStyles.navTitle)
                        Column(Modifier.weight(1f, fill = false).selectableGroup().verticalScroll(rememberScrollState())) {
                            rows()
                        }
                        AppTextButton(onDismiss, Modifier.fillMaxWidth()) { AppText("取消") }
                    }
                }
            }
            return
        }
        MochiDialog(
            visible = true, title = title, onDismissRequest = onDismiss, dismissOnOutsideTap = true,
            actions = persistentListOf(MochiDialogAction("取消", MochiDialogActionRole.Cancel)),
        ) {
            MochiDialogScrollContent(Modifier.selectableGroup()) { rows() }
        }
        return
    }
    if (LocalUiMode.current == DesignStyle.MIUIX) {
        MiuixOptionsDialog(title, options, selected, onSelect, onDismiss)
        return
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
                options.forEach { (value, label) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.medium)
                            .selectable(selected = selected == value, role = Role.RadioButton) {
                                onDismiss()
                                onSelect(value)
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = selected == value,
                            onClick = null,
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(vertical = 12.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

// ---- 配色方案（ImageToolbox 式调色板） ----

/** 一个可编辑的颜色角色定义。 */
private data class RoleDef(
    val key: String,
    val label: String,
    val get: (RoleColors) -> Int,
    val set: (RoleColors, Int) -> RoleColors,
)

/** 六个可编辑角色：主色/辅助色/第三色/表面/中性变体/错误（对齐 ImageToolbox）。 */
private val roleDefs = listOf(
    RoleDef("primary", "主色", { it.primary }, { r, c -> r.copy(primary = c) }),
    RoleDef("secondary", "辅助色", { it.secondary }, { r, c -> r.copy(secondary = c) }),
    RoleDef("tertiary", "第三色", { it.tertiary }, { r, c -> r.copy(tertiary = c) }),
    RoleDef("surface", "表面", { it.surface }, { r, c -> r.copy(surface = c) }),
    RoleDef("surfaceVariant", "中性变体", { it.surfaceVariant }, { r, c -> r.copy(surfaceVariant = c) }),
    RoleDef("error", "错误", { it.error }, { r, c -> r.copy(error = c) }),
)

/**
 * 预设和角色色即时预览；关闭弹层不会取消更改。
 */
@Composable
private fun PaletteSheet(
    current: RoleColors,
    style: PaletteStyle,
    contrast: Float,
    invertColors: Boolean,
    dynamicColorOn: Boolean,
    onSelectPreset: (PalettePreset) -> Unit,
    onEditRole: (RoleColors) -> Unit,
    onContrastChange: (Float) -> Unit,
    onInvertColorsChange: (Boolean) -> Unit,
    onOpenStylePicker: () -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    // 本地草稿：每次编辑即时回调（实时预览），关闭即保存
    var roles by remember { mutableStateOf(current) }
    var expandedRole by remember { mutableStateOf<String?>(null) }
    val miuix = LocalUiMode.current == DesignStyle.MIUIX
    val mochi = LocalUiMode.current == DesignStyle.MOCHI
    val palette = uiPalette()
    val selectedPresetName = if (dynamicColorOn) null else ColorTupleDefaults.presets
        .firstOrNull { if (miuix) it.second.primary == roles.primary else it.second == roles }?.first

    AppSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = if (miuix || mochi) 20.dp else 0.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AppText(
                "配色方案",
                style = when {
                    mochi -> MochiTheme.textStyles.navTitle
                    miuix -> MiuixTheme.textStyles.title3
                    else -> MaterialTheme.typography.headlineSmall
                },
                modifier = Modifier.padding(horizontal = 8.dp),
            )

            if (dynamicColorOn) {
                AppText(
                    "当前使用壁纸颜色。选择预设或编辑颜色会关闭动态取色。",
                    color = palette.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }

            GroupCard {
                PreferenceItem(
                    icon = painterResource(R.drawable.ic_colorize),
                    title = "调色板风格", subtitle = styleLabel(style),
                    enabled = !dynamicColorOn, onClick = onOpenStylePicker,
                )
                if (!miuix) {
                    SwitchItem(
                        icon = painterResource(R.drawable.ic_invert_colors),
                        title = "反转颜色",
                        subtitle = if (mochi) "反转当前主题的配色" else "反转 Material Design 3 的配色",
                        checked = invertColors, enabled = !dynamicColorOn,
                        onCheckedChange = onInvertColorsChange,
                    )
                    ContrastPreference(
                        value = contrast, enabled = !dynamicColorOn,
                        onValueChangeFinished = onContrastChange,
                    )
                }
            }

            // 简单变体
            SectionHeader("配色预设")
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 4.dp)) {
                items(ColorTupleDefaults.presets, key = { it.first }) { (name, presetRoles) ->
                    PresetChip(
                        name = name,
                        roles = presetRoles,
                        selected = selectedPresetName == name,
                        onClick = {
                            roles = if (miuix) roles.copy(primary = presetRoles.primary) else presetRoles
                            expandedRole = null
                            onSelectPreset(PalettePreset(name, roles))
                        },
                    )
                }
            }

            SectionHeader("自定义颜色")
            if (miuix) {
                AppText(
                    "Miuix 根据主色和调色板风格生成整套配色。",
                    color = palette.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
            GroupCard {
                (if (miuix) roleDefs.take(1) else roleDefs).forEach { def ->
                    androidx.compose.runtime.key(def.key) {
                        RoleSection(
                            def = def,
                            roles = roles,
                            expanded = expandedRole == def.key,
                            onToggle = { expandedRole = if (expandedRole == def.key) null else def.key },
                            onColorChange = { argb ->
                                val next = def.set(roles, argb)
                                if (next != roles) {
                                    roles = next
                                    onEditRole(next)
                                }
                            },
                        )
                    }
                }
            }

            Spacer(Modifier.height(4.dp))

            // 底部操作行
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                AppTextButton(onClick = {
                    roles = if (miuix) roles.copy(primary = ColorTupleDefaults.defaultRoles.primary)
                    else ColorTupleDefaults.defaultRoles
                    expandedRole = null
                    onReset()
                }) {
                    AppText("恢复默认")
                }
                Spacer(Modifier.weight(1f))
                AppButton(onClick = onDismiss) {
                    AppText("完成")
                }
            }
        }
    }
}

@Composable
private fun ContrastPreference(
    value: Float,
    enabled: Boolean,
    onValueChangeFinished: (Float) -> Unit,
) {
    var draft by remember(value) { mutableStateOf(value) }
    val displayValue = "%.2f".format(draft)
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        MochiListSliderRow(
            title = "对比度", valueText = displayValue, enabled = enabled,
            value = draft, onValueChange = { draft = it }, valueRange = -1f..1f, steps = 199,
            origin = 0f, onValueChangeFinished = { onValueChangeFinished(draft) },
        )
        return
    }
    val icon = painterResource(R.drawable.ic_contrast)
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column {
            ListItem(
                headlineContent = { Text("对比度") },
                leadingContent = { Icon(icon, contentDescription = null) },
                trailingContent = { Text(displayValue) },
                modifier = Modifier.alpha(if (enabled) 1f else 0.38f),
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            )
            Slider(
                value = draft,
                onValueChange = { draft = it },
                valueRange = -1f..1f,
                steps = 199,
                enabled = enabled,
                onValueChangeFinished = { onValueChangeFinished(draft) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
        }
    }
}

@Composable
private fun PresetChip(
    name: String,
    roles: RoleColors,
    selected: Boolean,
    onClick: () -> Unit,
) {
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        MochiChip(
            label = name, selected = selected, onClick = onClick,
            leadingIcon = { PaletteSwatch(roles) },
        )
    } else if (LocalUiMode.current == DesignStyle.MIUIX) {
        MiuixCard(
            modifier = Modifier.semantics { this.selected = selected },
            cornerRadius = 14.dp, insideMargin = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            showIndication = true, onClick = onClick,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(20.dp).background(Color(roles.primary), CircleShape)
                    .border(1.dp, uiPalette().outlineVariant, CircleShape))
                AppText(name, color = if (selected) MiuixTheme.colorScheme.primary else Color.Unspecified)
                if (selected) MiuixIcon(painterResource(R.drawable.ic_check), contentDescription = null, modifier = Modifier.size(16.dp))
            }
        }
    } else {
        FilterChip(
            selected = selected, onClick = onClick, label = { Text(name) },
            leadingIcon = { PaletteSwatch(roles) },
        )
    }
}

/** Only the color preview is drawn; selection, touch targets and labels are native controls. */
@Composable
private fun PaletteSwatch(roles: RoleColors) {
    Canvas(Modifier.size(20.dp).clip(CircleShape).border(1.dp, uiPalette().outlineVariant, CircleShape)) {
        drawArc(Color(roles.primary), startAngle = -90f, sweepAngle = 180f, useCenter = true)
        drawArc(Color(roles.secondary), startAngle = 90f, sweepAngle = 90f, useCenter = true)
        drawArc(Color(roles.tertiary), startAngle = 180f, sweepAngle = 90f, useCenter = true)
    }
}

@Composable
private fun RoleSection(
    def: RoleDef,
    roles: RoleColors,
    expanded: Boolean,
    onToggle: () -> Unit,
    onColorChange: (Int) -> Unit,
) {
    val argb = def.get(roles)
    val miuix = LocalUiMode.current == DesignStyle.MIUIX
    val title = def.label
    val subtitle = hexOf(argb)
    val swatch: @Composable () -> Unit = {
        Box(Modifier.size(28.dp).background(Color(argb), CircleShape).border(1.dp, uiPalette().outlineVariant, CircleShape))
    }
    if (LocalUiMode.current == DesignStyle.MOCHI) {
        MochiRoleColorRow(title, argb, onColorChange, swatch)
        return
    }
    val expandIcon = painterResource(if (expanded) R.drawable.ic_expand_less else R.drawable.ic_expand_more)
    val state = Modifier.semantics { stateDescription = if (expanded) "已展开" else "已收起" }
    val editor: @Composable () -> Unit = {
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(160)) + expandVertically(tween(200)),
            exit = fadeOut(tween(140)) + shrinkVertically(tween(200)),
        ) {
            RoleColorEditor(argb, onColorChange, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp))
        }
    }
    if (miuix) {
        BasicComponent(
            title = title, summary = subtitle, modifier = state.fillMaxWidth(), startAction = swatch,
            endActions = { MiuixIcon(expandIcon, contentDescription = null) }, onClick = onToggle,
        )
        editor()
    } else {
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column {
                ListItem(
                    headlineContent = { Text(title) }, supportingContent = { Text(subtitle) },
                    leadingContent = swatch, trailingContent = { Icon(expandIcon, contentDescription = null) },
                    modifier = state.clickable(onClick = onToggle),
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )
                editor()
            }
        }
    }
}

/** 缓存占用的简短人类可读表示（设置页特权缓存行）。 */
internal fun formatBytes(bytes: Long): String = when {
    bytes >= 1 shl 20 -> "%.1f MB".format(bytes / 1048576.0)
    bytes >= 1 shl 10 -> "%.1f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}
