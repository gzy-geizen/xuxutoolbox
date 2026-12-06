package com.cx330.toolbox.core.pipeline

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SplashPipelineResultTest {

    @Test
    fun `只有真正执行的点击结果才算成功`() {
        assertTrue(SplashPipeline.isSuccessfulResult("clicked"))
        assertTrue(SplashPipeline.isSuccessfulResult("gesture"))
        assertTrue(SplashPipeline.isSuccessfulResult("tap_point"))
        assertTrue(SplashPipeline.isSuccessfulResult("back"))
    }

    @Test
    fun `失败结果不 commit 且允许 fallback`() {
        assertFalse(SplashPipeline.isSuccessfulResult("package_changed"))
        assertFalse(SplashPipeline.isSuccessfulResult("root_unavailable"))
        assertFalse(SplashPipeline.isSuccessfulResult("node_not_found"))
        assertFalse(SplashPipeline.isSuccessfulResult("click_failed"))
        assertFalse(SplashPipeline.isSuccessfulResult("gesture_unavailable"))
        assertFalse(SplashPipeline.isSuccessfulResult("gated"))
    }
}
