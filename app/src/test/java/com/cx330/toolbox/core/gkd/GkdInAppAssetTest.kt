package com.cx330.toolbox.core.gkd

import com.cx330.toolbox.core.snapshot.Bounds
import com.cx330.toolbox.core.snapshot.NodeSnapshot
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        assertEquals(1920, engine.loadedRules)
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

    /** 爱奇艺播放页暂停广告：可点击容器 > 文案「关闭广告，放大暂停画面」。 */
    private fun iQiyiPauseTree(): NodeSnapshot {
        val closeText = NodeSnapshot(
            text = "关闭广告，放大暂停画面",
            className = "android.widget.TextView",
            clickable = false,
            visibleToUser = true,
            bounds = Bounds(1987, 51, 2482, 112),
            childCount = 0,
            packageName = "com.qiyi.video",
        )
        val closeContainer = NodeSnapshot(
            className = "android.widget.RelativeLayout",
            clickable = true,
            visibleToUser = true,
            bounds = Bounds(1948, 33, 2580, 131),
            childCount = 1,
            packageName = "com.qiyi.video",
            children = listOf(closeText),
        )
        return NodeSnapshot(
            className = "android.widget.FrameLayout",
            bounds = Bounds(0, 0, 2772, 1280),
            childCount = 1,
            packageName = "com.qiyi.video",
            children = listOf(closeContainer),
        )
    }

    @Test
    fun `iQiyi 暂停广告的关闭广告节点应命中规则`() {
        val file = findAsset()
        assertNotNull(file)
        val engine = GkdEngine.load(file!!.readText())
        assertNotNull(engine)
        val gkd = engine!!
        val root = iQiyiPauseTree()
        val hit = gkd.match(
            "com.qiyi.video",
            "org.iqiyi.video.activity.PlayerActivity",
            root,
            root.bounds,
            60_000L,
            appEpoch = 1L,
        )
        assertNotNull("关闭广告节点应命中 iQiyi 播放页规则", hit)
        assertEquals("gkd:全屏广告-播放页-插入广告#1", hit!!.ruleId)
    }

    @Test
    fun `iQiyi 暂停广告规则支持分类过滤与单条屏蔽`() {
        val file = findAsset()
        assertNotNull(file)
        val engine = GkdEngine.load(file!!.readText())
        assertNotNull(engine)
        val gkd = engine!!
        val root = iQiyiPauseTree()
        val pkg = "com.qiyi.video"
        val activity = "org.iqiyi.video.activity.PlayerActivity"

        val base = gkd.matchCandidates(pkg, activity, root, root.bounds, 60_000L, appEpoch = 1L)
        assertEquals(listOf("gkd:全屏广告-播放页-插入广告#1"), base.map { it.ruleId })

        val localOnly = gkd.matchCandidates(
            pkg, activity, root, root.bounds, 60_000L, appEpoch = 1L,
            allowedCategories = setOf("局部广告"),
        )
        assertTrue("只允许局部广告时不应命中播放页全屏广告", localOnly.isEmpty())

        val fullScreenOnly = gkd.matchCandidates(
            pkg, activity, root, root.bounds, 60_000L, appEpoch = 1L,
            allowedCategories = setOf("全屏广告"),
        )
        assertEquals(1, fullScreenOnly.size)

        val blocked = gkd.matchCandidates(
            pkg, activity, root, root.bounds, 60_000L, appEpoch = 1L,
            blockedRuleIds = setOf("gkd:全屏广告-播放页-插入广告#1"),
        )
        assertTrue("屏蔽单条规则后不应返回该候选", blocked.isEmpty())
    }

    @Test
    fun `activity 未知时允许内广按下关闭广告兜底`() {
        val root = iQiyiPauseTree()
        val file = findAsset()
        assertNotNull(file)
        val engine = GkdEngine.load(file!!.readText())
        assertNotNull(engine)
        engine!!
        assertNull(engine.matchCandidates("com.qiyi.video", null, root, root.bounds, 60_000L, appEpoch = 1L).firstOrNull())
        val hit = engine.matchCandidates(
            "com.qiyi.video",
            null,
            root,
            root.bounds,
            60_000L,
            appEpoch = 1L,
            allowUnknownActivity = true,
        ).firstOrNull()
        assertNotNull("activity 未知时应有兜底候选", hit)
    }

    @Test
    fun `腾讯视频暂停广告的容器关闭文案应命中兜底规则`() {
        val root = NodeSnapshot(
            className = "android.widget.FrameLayout",
            bounds = Bounds(0, 0, 1280, 2772),
            childCount = 1,
            packageName = "com.tencent.qqlive",
            children = listOf(
                NodeSnapshot(
                    className = "android.widget.FrameLayout",
                    clickable = true,
                    visibleToUser = true,
                    bounds = Bounds(0, 0, 1280, 2772),
                    childCount = 1,
                    packageName = "com.tencent.qqlive",
                    children = listOf(
                        NodeSnapshot(
                            text = "关闭广告",
                            className = "android.widget.TextView",
                            clickable = false,
                            visibleToUser = true,
                            bounds = Bounds(1100, 80, 1220, 140),
                            childCount = 0,
                            packageName = "com.tencent.qqlive",
                        ),
                    ),
                ),
            ),
        )
        val file = findAsset()
        assertNotNull(file)
        val engine = GkdEngine.load(file!!.readText())
        assertNotNull(engine)
        val hits = engine!!.matchCandidates(
            "com.tencent.qqlive",
            "com.tencent.qqlive.kmm.VideoDetailKmmActivityBk",
            root,
            root.bounds,
            60_000L,
            appEpoch = 1L,
            allowedCategories = setOf("全屏广告"),
        )
        assertEquals("gkd:全屏广告-视频播放时的广告#20", hits.firstOrNull()?.ruleId)
    }
}
