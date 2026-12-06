package com.cx330.toolbox.core.health

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import com.cx330.toolbox.data.ConfigStore
import com.cx330.toolbox.service.KeepAliveService
import com.cx330.toolbox.service.MyAccessibilityService
import com.cx330.toolbox.util.AccessibilityUtils

/**
 * 一键修复：先检查，再自动修能修的；不能自动修的（无障碍开关）返回给 UI 去系统设置。
 *
 * Android 不允许普通 App 直接开关无障碍服务，所以这里不做“全自动重启服务”，
 * 只做安全的自动修复 + 明确的引导，避免把用户踢进无法恢复的状态。
 */
object ServiceRepair {

    data class Report(
        val fixed: List<String>,
        val needsAction: List<String>,
        val openAccessibility: Boolean,
        val requestBattery: Boolean,
        val requestNotification: Boolean,
    ) {
        val ok: Boolean get() = needsAction.isEmpty()
        val headline: String get() = if (ok) "已修复" else "已自动处理部分问题，还需要你操作"
    }

    fun repair(context: Context): Report {
        val config = ConfigStore(context)
        val fixed = ArrayList<String>()
        val needs = ArrayList<String>()
        var openAccessibility = false
        var requestBattery = false
        var requestNotification = false

        if (!config.enabled) {
            config.enabled = true
            fixed += "已重新启用总开关"
        }
        if (!config.isModuleEnabled("skip_splash")) {
            config.setModuleEnabled("skip_splash", true)
            fixed += "已重新开启「跳过开屏广告」模块"
        }
        if (config.isPaused()) {
            config.resumeNow()
            fixed += "已取消「暂停 10 分钟」"
        }

        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (powerManager != null && !powerManager.isIgnoringBatteryOptimizations(context.packageName)) {
            needs += "省电策略不是「无限制」，HyperOS 可能冻结服务"
            requestBattery = true
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needs += "通知权限未开启（常驻通知可能不可见）"
            requestNotification = true
        }

        val keepAliveStarted = KeepAliveService.start(context)
        if (keepAliveStarted) fixed += "已启动前台保活服务" else needs += "前台保活服务启动失败"

        val connected = MyAccessibilityService.isConnected()
        val enabled = AccessibilityUtils.isServiceEnabled(context) || connected
        when {
            !enabled -> {
                needs += "无障碍服务未开启，需要去系统设置打开"
                openAccessibility = true
            }
            !connected -> {
                needs += "无障碍服务已开启但未连接（可能崩溃/被冻结），需要在系统设置里关闭再打开"
                openAccessibility = true
            }
            else -> {
                if (MyAccessibilityService.requestReload()) {
                    fixed += "已重新加载规则"
                } else {
                    needs += "规则加载失败，需在系统设置里关闭再打开无障碍服务"
                    openAccessibility = true
                }
            }
        }

        return Report(
            fixed = fixed,
            needsAction = needs,
            openAccessibility = openAccessibility,
            requestBattery = requestBattery,
            requestNotification = requestNotification,
        )
    }
}
