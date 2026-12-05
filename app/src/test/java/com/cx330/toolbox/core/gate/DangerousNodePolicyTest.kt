package com.cx330.toolbox.core.gate

import com.cx330.toolbox.core.snapshot.Bounds
import com.cx330.toolbox.core.snapshot.NodeSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DangerousNodePolicyTest {

    private fun node(
        text: String? = null,
        desc: String? = null,
        viewId: String? = null,
    ) = NodeSnapshot(
        text = text,
        contentDescription = desc,
        viewId = viewId,
        bounds = Bounds(0, 100, 200, 200),
    )

    @Test
    fun `B站搜索清除按钮被否决`() {
        val bili = node(desc = "清除查询", viewId = "tv.danmaku.bili:id/search_close_btn")
        assertTrue(DangerousNodePolicy.isDangerous(bili))
        assertEquals("清除", DangerousNodePolicy.reason(bili))
    }

    @Test
    fun `正常的跳过按钮不被否决`() {
        assertFalse(DangerousNodePolicy.isDangerous(node(text = "跳过 5")))
        assertFalse(DangerousNodePolicy.isDangerous(node(desc = "跳过广告")))
        assertFalse(DangerousNodePolicy.isDangerous(node(desc = "关闭广告")))
        assertFalse(
            DangerousNodePolicy.isDangerous(
                node(viewId = "com.bytedance.sdk.openadsdk:id/tt_splash_skip_btn"),
            ),
        )
    }

    @Test
    fun `同意与退出类节点被否决`() {
        assertTrue(DangerousNodePolicy.isDangerous(node(text = "同意并继续")))
        assertTrue(DangerousNodePolicy.isDangerous(node(text = "允许")))
        assertTrue(DangerousNodePolicy.isDangerous(node(text = "退出应用")))
        assertTrue(DangerousNodePolicy.isDangerous(node(text = "不同意")))
    }
}
