package com.masgzy.anything.data

/** 更新来源与安装包类型独立；仅首次使用时沿用已安装包的渠道。 */
enum class UpdateChannel(val label: String) {
    RELEASE("正式版"),
    CI("CI 体验版");

    companion object {
        fun forBuildType(buildType: String): UpdateChannel = if (buildType == "ci") CI else RELEASE

        /** 未选择或无效的旧配置回退到已安装包；保存后的选择不再随构建类型改变。 */
        fun fromPreference(name: String?, buildType: String): UpdateChannel =
            entries.firstOrNull { it.name == name } ?: forBuildType(buildType)
    }
}
