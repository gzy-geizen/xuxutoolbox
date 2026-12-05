package com.cx330.toolbox.data

import android.content.Context
import android.content.SharedPreferences

data class ConfigSnapshot(
    val enabled: Boolean,
    val excludedPackages: Set<String>,
    val disabledPackages: Set<String>,
    val maxLaunchAgeMs: Long,
    val inAppAdsEnabled: Boolean = true,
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
    )

    companion object {
        private const val PREFS_NAME = "cx330_config"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_IN_APP_ADS = "in_app_ads_enabled"
        private const val KEY_EXCLUDED = "excluded_packages"
        private const val KEY_DISABLED = "disabled_packages"
        private const val KEY_DISABLED_MODULES = "disabled_modules"
        private const val MAX_LAUNCH_AGE_MS = 8_000L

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
