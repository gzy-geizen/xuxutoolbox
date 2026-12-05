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
