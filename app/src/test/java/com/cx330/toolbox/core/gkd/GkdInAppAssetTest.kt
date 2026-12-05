package com.cx330.toolbox.core.gkd

import com.cx330.toolbox.core.snapshot.Bounds
import com.cx330.toolbox.core.snapshot.NodeSnapshot
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class GkdInAppAssetTest {

    private fun findAsset(): File? {
        var dir = File(System.getProperty("user.dir"))
        repeat(6) {
            for (rel in listOf("app/src/main/assets/rules/gkd-inapp.json", "src/main/assets/rules/gkd-inapp.json")) {
                val candidate = File(dir, rel)
                if (candidate.exists()) return candidate
            }
            dir = dir.parentFile ?: return null
        }
        return null
    }

    @Test
    fun `内广规则包可以完整编译`() {
        val file = findAsset()
        assertNotNull("asset missing from " + System.getProperty("user.dir"), file)
        val engine = GkdEngine.load(file!!.readText())
        assertNotNull(engine)
        assertEquals("dropped: " + engine!!.loadErrors, 0, engine.droppedRules)
        assertEquals(1918, engine.loadedRules)
        assertEquals(692, engine.ruleAppCount())
    }

    @Test
    fun `B站搜索清除按钮不会命中内广规则`() {
        val file = findAsset() ?: return
        val engine = GkdEngine.load(file.readText())
        assertNotNull(engine)
        engine!!
        val close = NodeSnapshot(
            viewId = "tv.danmaku.bili:id/search_close_btn",
            className = "android.widget.ImageView",
            contentDescription = "清除查询",
            clickable = true,
            visibleToUser = true,
            bounds = Bounds(954, 184, 1072, 282),
            indexInParent = 0,
            childCount = 0,
            packageName = "tv.danmaku.bili",
        )
        val root = NodeSnapshot(
            className = "android.widget.FrameLayout",
            bounds = Bounds(0, 0, 1280, 2772),
            childCount = 1,
            packageName = "tv.danmaku.bili",
            children = listOf(close),
        )
        val hit = engine.match("tv.danmaku.bili", null, root, root.bounds, 10_000L)
        assertNull("搜索清除按钮不应命中内广规则: " + hit?.ruleId, hit)
    }

    @Test
    fun `matchTime 为空表示不限制时间`() {
        val json = """
            {"apps":[{"pkg":"com.test","groups":[{
              "key":0,"name":"全屏广告-测试","resetMatch":"activity",
              "rules":[{"key":0,"matches":["[text=\"跳过\"]"],"action":"clickNode"}]
            }]}]}
        """.trimIndent()
        val engine = GkdEngine.load(json)
        assertNotNull(engine)
        engine!!
        val skip = NodeSnapshot(
            text = "跳过",
            className = "android.widget.TextView",
            clickable = true,
            visibleToUser = true,
            bounds = Bounds(900, 100, 1000, 160),
            childCount = 0,
            packageName = "com.test",
        )
        val root = NodeSnapshot(
            className = "android.widget.FrameLayout",
            bounds = Bounds(0, 0, 1280, 2772),
            childCount = 1,
            packageName = "com.test",
            children = listOf(skip),
        )
        assertNotNull(engine.match("com.test", "com.test.MainActivity", root, root.bounds, 60_000L))
    }

    @Test
    fun `短 Activity 名会自动补包名`() {
        val json = """
            {"apps":[{"pkg":"com.test","groups":[{
              "key":0,"name":"全屏广告-测试","resetMatch":"activity",
              "rules":[{"key":0,"activityIds":[".MainActivity"],"matches":["[text=\"跳过\"]"]}]
            }]}]}
        """.trimIndent()
        val engine = GkdEngine.load(json) ?: return
        val skip = NodeSnapshot(
            text = "跳过",
            className = "android.widget.TextView",
            clickable = true,
            visibleToUser = true,
            bounds = Bounds(900, 100, 1000, 160),
            childCount = 0,
            packageName = "com.test",
        )
        val root = NodeSnapshot(
            className = "android.widget.FrameLayout",
            bounds = Bounds(0, 0, 1280, 2772),
            childCount = 1,
            packageName = "com.test",
            children = listOf(skip),
        )
        assertNotNull(engine.match("com.test", "com.test.MainActivity", root, root.bounds, 1_000L))
        assertNull(engine.match("com.test", "com.test.OtherActivity", root, root.bounds, 1_100L))
    }
}
