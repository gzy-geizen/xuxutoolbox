package com.cx330.toolbox.core.pipeline

import org.junit.Assert.assertEquals
import org.junit.Test

class InAppScanPolicyTest {

    @Test
    fun `命中后使用基础间隔`() {
        assertEquals(500L, InAppScanPolicy.nextIntervalMs(0))
        assertEquals(500L, InAppScanPolicy.nextIntervalMs(-1))
    }

    @Test
    fun `连续未命中逐步退避`() {
        assertEquals(1_000L, InAppScanPolicy.nextIntervalMs(1))
        assertEquals(2_000L, InAppScanPolicy.nextIntervalMs(2))
        assertEquals(4_000L, InAppScanPolicy.nextIntervalMs(3))
        assertEquals(5_000L, InAppScanPolicy.nextIntervalMs(4))
        assertEquals(5_000L, InAppScanPolicy.nextIntervalMs(10))
    }
}
