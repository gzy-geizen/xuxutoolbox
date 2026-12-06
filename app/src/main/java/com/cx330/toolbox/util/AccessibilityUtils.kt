package com.cx330.toolbox.util

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import com.cx330.toolbox.service.MyAccessibilityService

/**
 * 无障碍服务的状态查询与跳转工具。
 * 注意：Android 不允许 App 自行开关无障碍服务，只能引导用户去系统设置手动开启。
 *
 * 2026-11-04（S14）：去掉硬编码包名/类名，统一用 context.packageName +
 * MyAccessibilityService::class.java.name，避免改包名/改类名后静默失配。
 */
object AccessibilityUtils {

    /** 当前应用里无障碍服务的 ComponentName（包名取运行时值）。 */
    fun serviceComponent(context: Context): ComponentName =
        ComponentName(context.packageName, MyAccessibilityService::class.java.name)

    /** 服务是否已被用户在系统设置中开启并连接。 */
    fun isServiceEnabled(context: Context): Boolean {
        val expected = serviceComponent(context)
        val manager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        val fromManager = manager?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            ?.any { info ->
                val si = info.resolveInfo?.serviceInfo ?: return@any false
                si.packageName == expected.packageName && si.name == expected.className
            } == true
        if (fromManager) return true
        // MIUI/HyperOS 下 AccessibilityManager 偶尔返回旧缓存；用系统设置字符串兜底，
        // 否则服务实际已连接，界面仍显示“未开启”，一键修复也会误跳设置页。
        val raw = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false
        return raw.split(':').any { token ->
            val component = ComponentName.unflattenFromString(token) ?: return@any false
            component.packageName == expected.packageName && component.className == expected.className
        }
    }

    /** 跳转系统「无障碍」设置页，让用户手动开启服务。 */
    fun openAccessibilitySettings(context: Context) {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}
