package com.cx330.toolbox.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigSnapshotTest {

    private fun snapshot() = ConfigSnapshot(
        enabled = true,
        excludedPackages = emptySet(),
        disabledPackages = emptySet(),
        maxLaunchAgeMs = 8_000,
    )

    @Test
    fun `默认快照是启用状态`() {
        assertTrue(snapshot().enabled)
    }

    @Test
    fun `默认内广分类全开且没有单 App 关闭`() {
        val config = snapshot()
        assertTrue(config.inAppAdsEnabled)
        assertTrue(config.inAppDisabledPackages.isEmpty())
        assertTrue(config.enabledInAppCategories == ConfigStore.ALL_IN_APP_CATEGORIES)
        assertTrue(config.pausedUntil == 0L)
        assertTrue(config.blockedRuleIds.isEmpty())
    }

    @Test
    fun `内广单 App 与分类配置可独立保存`() {
        val config = ConfigSnapshot(
            enabled = true,
            excludedPackages = emptySet(),
            disabledPackages = emptySet(),
            maxLaunchAgeMs = 8_000,
            inAppDisabledPackages = setOf("com.example.video"),
            enabledInAppCategories = setOf("局部广告"),
            pausedUntil = 123L,
            blockedRuleIds = setOf("gkd:x#1"),
        )
        assertTrue("com.example.video" in config.inAppDisabledPackages)
        assertTrue(config.enabledInAppCategories == setOf("局部广告"))
        assertTrue(config.pausedUntil == 123L)
        assertTrue("gkd:x#1" in config.blockedRuleIds)
    }

    @Test
    fun `排除名单与手动关闭互不干扰`() {
        val config = ConfigSnapshot(
            enabled = true,
            excludedPackages = setOf("com.example.pay"),
            disabledPackages = setOf("com.example.game"),
            maxLaunchAgeMs = 8_000,
        )
        assertTrue("com.example.pay" in config.excludedPackages)
        assertTrue("com.example.game" in config.disabledPackages)
        assertTrue("com.example.game" !in config.excludedPackages)
    }
}
