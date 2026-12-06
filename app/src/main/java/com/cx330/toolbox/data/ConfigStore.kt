package com.cx330.toolbox.data

import android.content.Context
import android.content.SharedPreferences

data class ConfigSnapshot(
    val enabled: Boolean,
    val excludedPackages: Set<String>,
    val disabledPackages: Set<String>,
    val maxLaunchAgeMs: Long,
    val inAppAdsEnabled: Boolean = true,
    val inAppDisabledPackages: Set<String> = emptySet(),
    val enabledInAppCategories: Set<String> = ConfigStore.ALL_IN_APP_CATEGORIES,
    val pausedUntil: Long = 0L,
    val blockedRuleIds: Set<String> = emptySet(),
)

/**
 * 配置存储（SharedPreferences）。
 *
 * 默认值：
 * - enabled = true（服务已开启就工作）
 * - 金融/支付/输入法/系统设置默认排除（DEFAULT_EXCLUDED，用户可编辑）
 * - disabledPackages = 用户在「应用列表」里手动关掉的 App
 */
class ConfigStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    /** App 内广告（弹窗/悬浮/暂停广告）开关；默认开启。 */
    var inAppAdsEnabled: Boolean
        get() = prefs.getBoolean(KEY_IN_APP_ADS, true)
        set(value) = prefs.edit().putBoolean(KEY_IN_APP_ADS, value).apply()

    /** 只关内广、保留开屏的 App。 */
    var inAppDisabledPackages: Set<String>
        get() = prefs.getStringSet(KEY_IN_APP_DISABLED, emptySet()) ?: emptySet()
        set(value) = prefs.edit().putStringSet(KEY_IN_APP_DISABLED, value).apply()

    fun isInAppEnabledFor(packageName: String): Boolean =
        inAppAdsEnabled && packageName !in inAppDisabledPackages

    fun setInAppEnabledFor(packageName: String, enabled: Boolean) {
        val next = inAppDisabledPackages.toMutableSet()
        if (enabled) next.remove(packageName) else next.add(packageName)
        inAppDisabledPackages = next
    }

    /** 内广分类（局部/全屏/分段）；默认全开。 */
    var enabledInAppCategories: Set<String>
        get() = prefs.getStringSet(KEY_IN_APP_CATEGORIES, null) ?: ALL_IN_APP_CATEGORIES
        set(value) = prefs.edit().putStringSet(KEY_IN_APP_CATEGORIES, value).apply()

    fun setInAppCategoryEnabled(category: String, enabled: Boolean) {
        val next = enabledInAppCategories.toMutableSet()
        if (enabled) next.add(category) else next.remove(category)
        enabledInAppCategories = next
    }

    /** 全局暂停到这个时间点（毫秒）；0 表示不暂停。 */
    var pausedUntil: Long
        get() = prefs.getLong(KEY_PAUSED_UNTIL, 0L)
        set(value) = prefs.edit().putLong(KEY_PAUSED_UNTIL, value).apply()

    fun pauseFor(minutes: Int) {
        pausedUntil = System.currentTimeMillis() + minutes * 60_000L
    }

    fun resumeNow() {
        pausedUntil = 0L
    }

    fun isPaused(): Boolean = System.currentTimeMillis() < pausedUntil

    /** 用户手动屏蔽的规则 id（内置/导入规则）。 */
    var blockedRuleIds: Set<String>
        get() = prefs.getStringSet(KEY_BLOCKED_RULES, emptySet()) ?: emptySet()
        set(value) = prefs.edit().putStringSet(KEY_BLOCKED_RULES, value).apply()

    fun blockRule(ruleId: String) {
        blockedRuleIds = blockedRuleIds + ruleId
    }

    fun unblockRule(ruleId: String) {
        blockedRuleIds = blockedRuleIds - ruleId
    }

    /** 安全排除名单（默认含支付/输入法/系统设置；可在界面里增删）。 */
    fun excludedPackages(): Set<String> =
        prefs.getStringSet(KEY_EXCLUDED, null) ?: DEFAULT_EXCLUDED

    fun addExcluded(packageName: String) {
        val next = excludedPackages().toMutableSet()
        if (next.add(packageName)) {
            prefs.edit().putStringSet(KEY_EXCLUDED, next).apply()
        }
    }

    fun removeExcluded(packageName: String) {
        val next = excludedPackages().toMutableSet()
        if (next.remove(packageName)) {
            prefs.edit().putStringSet(KEY_EXCLUDED, next).apply()
        }
    }

    /** 用户在应用列表里关掉的 App（与安全排除名单分开，便于界面区分）。 */
    var disabledPackages: Set<String>
        get() = prefs.getStringSet(KEY_DISABLED, emptySet()) ?: emptySet()
        set(value) = prefs.edit().putStringSet(KEY_DISABLED, value).apply()

    fun isAppEnabled(packageName: String): Boolean =
        packageName !in excludedPackages() && packageName !in disabledPackages

    fun setAppEnabled(packageName: String, enabled: Boolean) {
        val next = disabledPackages.toMutableSet()
        if (enabled) next.remove(packageName) else next.add(packageName)
        disabledPackages = next
    }

    /** 用户关闭的功能模块（S12 模块化）。 */
    var disabledModules: Set<String>
        get() = prefs.getStringSet(KEY_DISABLED_MODULES, null) ?: emptySet()
        set(value) = prefs.edit().putStringSet(KEY_DISABLED_MODULES, value).apply()

    fun isModuleEnabled(moduleId: String): Boolean = moduleId !in disabledModules

    fun setModuleEnabled(moduleId: String, enabled: Boolean) {
        val next = disabledModules.toMutableSet()
        if (enabled) next.remove(moduleId) else next.add(moduleId)
        disabledModules = next
    }

    fun snapshot(): ConfigSnapshot = ConfigSnapshot(
        enabled = enabled,
        excludedPackages = excludedPackages(),
        disabledPackages = disabledPackages,
        maxLaunchAgeMs = MAX_LAUNCH_AGE_MS,
        inAppAdsEnabled = inAppAdsEnabled,
        inAppDisabledPackages = inAppDisabledPackages,
        enabledInAppCategories = enabledInAppCategories,
        pausedUntil = pausedUntil,
        blockedRuleIds = blockedRuleIds,
    )

    companion object {
        private const val PREFS_NAME = "cx330_config"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_IN_APP_ADS = "in_app_ads_enabled"
        private const val KEY_IN_APP_DISABLED = "in_app_disabled_packages"
        private const val KEY_IN_APP_CATEGORIES = "in_app_categories"
        private const val KEY_PAUSED_UNTIL = "paused_until"
        private const val KEY_BLOCKED_RULES = "blocked_rules"
        private const val KEY_EXCLUDED = "excluded_packages"
        private const val KEY_DISABLED = "disabled_packages"
        private const val KEY_DISABLED_MODULES = "disabled_modules"
        private const val MAX_LAUNCH_AGE_MS = 8_000L

        val ALL_IN_APP_CATEGORIES: Set<String> = setOf("局部广告", "全屏广告", "分段广告")

        /** 默认排除：支付/银行/输入法/系统设置与商店/密码类。 */
        val DEFAULT_EXCLUDED: Set<String> = setOf(
            "com.eg.android.AlipayGphone",
            "com.unionpay",
            "com.android.settings",
            "com.miui.securitycenter",
            "com.miui.packageinstaller",
            "com.android.packageinstaller",
            "com.android.vending",
            "com.xiaomi.market",
            "com.iflytek.inputmethod.miui",
            "com.sohu.inputmethod.sogou",
            "com.baidu.input",
            "com.google.android.inputmethod.latin",
        )
    }
}
