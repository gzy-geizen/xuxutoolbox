package com.cx330.toolbox.core.gkd

import com.cx330.toolbox.core.snapshot.Bounds
import com.cx330.toolbox.core.snapshot.NodeSnapshot
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GkdEngineTest {

    private fun tree(): NodeSnapshot {
        val skip = NodeSnapshot(
            viewId = "com.test:id/skip",
            className = "android.widget.TextView",
            text = "跳过 5",
            clickable = true,
            visibleToUser = true,
            bounds = Bounds(900, 100, 1000, 160),
            depth = 2,
            indexInParent = 0,
            childCount = 0,
            packageName = "com.test",
        )
        val ad = NodeSnapshot(
            className = "android.widget.ImageView",
            contentDescription = "广告",
            visibleToUser = true,
            bounds = Bounds(0, 0, 1080, 2400),
            depth = 2,
            indexInParent = 1,
            childCount = 0,
            packageName = "com.test",
        )
        val frame = NodeSnapshot(
            className = "android.widget.FrameLayout",
            bounds = Bounds(0, 0, 1080, 2400),
            depth = 1,
            indexInParent = 0,
            childCount = 2,
            packageName = "com.test",
            children = listOf(skip, ad),
        )
        return NodeSnapshot(
            className = "android.widget.FrameLayout",
            bounds = Bounds(0, 0, 1080, 2400),
            depth = 0,
            indexInParent = 0,
            childCount = 1,
            packageName = "com.test",
            children = listOf(frame),
        )
    }

    @Test
    fun parsesRepresentativeSelectors() {
        val selectors = listOf(
            "[text*=\"跳过\"][text.length<10][width<500 && height<300][visibleToUser=true]",
            "@[name$=\"View\" || name$=\"LinearLayout\"][clickable=true][childCount<2] - [text=\"互动广告\"]",
            "@View[text=null][clickable=true][childCount=0][visibleToUser=true][width<200&&height<200] +(1,2) TextView[index=parent.childCount.minus(1)][childCount=0]",
            "FrameLayout > FrameLayout[childCount>2][text=null][desc=null] > @View[text=null][clickable=true]",
            "([text*=\"跳过\"][text.length<10]) || ([visibleToUser=true][text*=\"跳过\"])",
            "[text~=\"(?is).*skip.*\"][!(text=\"帮助\")][text!*=\"视频\"]",
        )
        for (source in selectors) {
            GkdSelectorParser.parse(source)
        }
    }

    @Test
    fun matchesSimpleAttributeSelector() {
        val index = GkdSnapshotIndex(tree())
        val selector = GkdSelectorParser.parse(
            "[text*=\"跳过\"][text.length<10][width<500 && height<300][visibleToUser=true]",
        )
        val hit = GkdSelectorMatcher.match(selector, index)
        assertNotNull(hit)
        assertEquals("跳过 5", hit!!.text)
    }

    @Test
    fun matchesRelationAndAtMarker() {
        val index = GkdSnapshotIndex(tree())
        val selector = GkdSelectorParser.parse("FrameLayout > @TextView[text*=\"跳过\"]")
        val hit = GkdSelectorMatcher.match(selector, index)
        assertNotNull(hit)
        assertEquals("android.widget.TextView", hit!!.className)
    }

    @Test
    fun rejectsBroadSelectorOnWrongTree() {
        val index = GkdSnapshotIndex(tree())
        val selector = GkdSelectorParser.parse("[text=\"确定\"]")
        assertNull(GkdSelectorMatcher.match(selector, index))
    }

    @Test
    fun positionEvaluator() {
        val nodeBounds = Bounds(0, 0, 100, 100)
        val screen = Bounds(0, 0, 1000, 2000)
        val position = GkdPosition(left = "width * 0.5", top = "width * 0.25")
        val ratios = GkdPositionEvaluator.ratios(position, nodeBounds, screen)
        assertNotNull(ratios)
        assertEquals(0.05f, ratios!!.first, 0.0001f)
        assertEquals(0.0125f, ratios.second, 0.0001f)
    }

    private fun findAsset(): File? {
        var dir = File(System.getProperty("user.dir"))
        repeat(6) {
            for (rel in listOf("app/src/main/assets/rules/gkd-splash.json", "src/main/assets/rules/gkd-splash.json")) {
                val candidate = File(dir, rel)
                if (candidate.exists()) return candidate
            }
            dir = dir.parentFile ?: return null
        }
        return null
    }

    @Test
    fun realAssetCompiles() {
        val file = findAsset()
        assertNotNull("asset missing from " + System.getProperty("user.dir"), file)
        val engine = GkdEngine.load(file!!.readText())
        assertNotNull(engine)
        assertEquals("dropped rules: " + engine!!.loadErrors, 0, engine.droppedRules)
        assertEquals(true, engine.loadedRules >= 230)
        assertEquals(true, engine.ruleAppCount() >= 150)
    }

    @Test
    fun engineMatchesRuleWithGuard() {
        val json = """
            {"format":"xuxutoolbox-gkd-splash","formatVersion":1,
             "source":{"name":"test","version":1},
             "globalGroups":[],
             "apps":[{"pkg":"com.test","name":"测试","groups":[
               {"key":0,"name":"开屏广告","actionMaximum":1,"matchTime":10000,"resetMatch":"app",
                "rules":[{"key":0,"matches":["[text*=\"跳过\"]"],"action":"clickNode"}]}
             ]}]}
        """.trimIndent()
        val engine = GkdEngine.load(json)
        assertNotNull(engine)
        val gkd = engine!!
        val root = tree()
        val first = gkd.match("com.test", null, root, root.bounds, 1_000L)
        assertNotNull(first)
        val firstHit = first!!
        assertEquals("gkd:开屏广告#0", firstHit.ruleId)
        // 只查询候选、不 commit：次数不增加，仍应返回
        assertEquals(1, gkd.matchCandidates("com.test", null, root, root.bounds, 1_100L).size)
        // actionMaximum=1：commit 之后，同一 App 内第二次不应再命中
        gkd.commit(firstHit, 1_200L)
        assertNull(gkd.match("com.test", null, root, root.bounds, 1_300L))
        // 前台会话 epoch 变化 = 重新进入 App，app 级次数必须重置
        val nextSession = gkd.matchCandidates("com.test", null, root, root.bounds, 1_400L, appEpoch = 2L)
        assertEquals(1, nextSession.size)
        // epoch 变化后再次 commit 才重新计数
        gkd.commit(nextSession.single(), 1_500L)
        assertNull(gkd.match("com.test", null, root, root.bounds, 1_600L, appEpoch = 2L))
    }

    @Test
    fun `无效或空规则包加载失败`() {
        assertNull(GkdEngine.load("not json"))
        assertNull(GkdEngine.load("{}"))
        assertNull(GkdEngine.load("""{"apps":[]}"""))
    }

    @Test
    fun `actionCd 会阻止冷却期内重复点击`() {
        val json = """
            {"apps":[{"pkg":"com.test","groups":[{
              "key":0,"name":"全屏广告-测试","resetMatch":"activity",
              "actionMaximum":9,"actionCd":500,
              "rules":[{"key":0,"matches":["[text*=\"跳过\"]"],"action":"clickNode"}]
            }]}]}
        """.trimIndent()
        val engine = GkdEngine.load(json)
        assertNotNull(engine)
        val gkd = engine!!
        val root = tree()
        val first = gkd.match("com.test", "com.test.MainActivity", root, root.bounds, 1_000L)
        assertNotNull(first)
        gkd.commit(first!!, 1_000L)
        assertNull(gkd.match("com.test", "com.test.MainActivity", root, root.bounds, 1_100L))
        val third = gkd.match("com.test", "com.test.MainActivity", root, root.bounds, 1_600L)
        assertNotNull(third)
        gkd.commit(third!!, 1_600L)
        assertNull(gkd.match("com.test", "com.test.MainActivity", root, root.bounds, 1_700L))
    }

    @Test
    fun `候选命中不计数，commit 后才计数`() {
        val json = """
            {"apps":[{"pkg":"com.test","groups":[{
              "key":0,"name":"开屏广告-测试","resetMatch":"app","actionMaximum":1,
              "rules":[{"key":0,"matches":["[text*=\"跳过\"]"],"action":"clickNode"}]
            }]}]}
        """.trimIndent()
        val engine = GkdEngine.load(json)
        assertNotNull(engine)
        val gkd = engine!!
        val root = tree()
        val first = gkd.matchCandidates("com.test", null, root, root.bounds, 1_000L)
        assertEquals(1, first.size)
        // 两次 matchCandidates 都不 commit：候选不计数，仍可返回
        val second = gkd.matchCandidates("com.test", null, root, root.bounds, 1_100L)
        assertEquals(1, second.size)
        // 真正执行动作后 commit，才计入 actionMaximum
        gkd.commit(first.single(), 1_200L)
        assertTrue(gkd.matchCandidates("com.test", null, root, root.bounds, 1_300L).isEmpty())
    }

    @Test
    fun `blockedRuleIds 会跳过指定规则`() {
        val json = """
            {"apps":[{"pkg":"com.test","groups":[{
              "key":0,"name":"全屏广告-测试","resetMatch":"activity",
              "rules":[
                {"key":0,"matches":["[text*=\"跳过\"]"],"action":"clickNode"},
                {"key":1,"matches":["[text*=\"跳过\"]"],"action":"clickNode"}
              ]
            }]}]}
        """.trimIndent()
        val engine = GkdEngine.load(json)
        assertNotNull(engine)
        val gkd = engine!!
        val root = tree()

        fun candidates(blocked: Set<String>): List<String> = gkd.matchCandidates(
            "com.test", "com.test.MainActivity", root, root.bounds, 1_000L,
            blockedRuleIds = blocked,
        ).map { it.ruleId }

        assertEquals(
            listOf("gkd:全屏广告-测试#0", "gkd:全屏广告-测试#1"),
            candidates(emptySet()),
        )
        assertEquals(listOf("gkd:全屏广告-测试#0"), candidates(setOf("gkd:全屏广告-测试#1")))
        assertEquals(listOf("gkd:全屏广告-测试#1"), candidates(setOf("gkd:全屏广告-测试#0")))
        assertTrue(candidates(setOf("gkd:全屏广告-测试#0", "gkd:全屏广告-测试#1")).isEmpty())
    }

    @Test
    fun `allowedCategories 只保留允许的分类`() {
        val json = """
            {"apps":[{"pkg":"com.test","groups":[
              {"key":0,"name":"开屏广告-测试","category":"开屏广告","resetMatch":"activity",
               "rules":[{"key":0,"matches":["[text*=\"跳过\"]"],"action":"clickNode"}]},
              {"key":1,"name":"全屏广告-测试","category":"全屏广告","resetMatch":"activity",
               "rules":[{"key":0,"matches":["[text*=\"跳过\"]"],"action":"clickNode"}]},
              {"key":2,"name":"未分类-测试","resetMatch":"activity",
               "rules":[{"key":0,"matches":["[text*=\"跳过\"]"],"action":"clickNode"}]}
            ]}]}
        """.trimIndent()
        val engine = GkdEngine.load(json)
        assertNotNull(engine)
        val gkd = engine!!
        val root = tree()

        fun groups(allowed: Set<String>?): List<String> = gkd.matchCandidates(
            "com.test", "com.test.MainActivity", root, root.bounds, 1_000L,
            allowedCategories = allowed,
        ).map { it.groupName }

        // null = 不过滤
        assertEquals(listOf("开屏广告-测试", "全屏广告-测试", "未分类-测试"), groups(null))
        assertEquals(listOf("开屏广告-测试", "未分类-测试"), groups(setOf("开屏广告")))
        assertEquals(listOf("全屏广告-测试", "未分类-测试"), groups(setOf("全屏广告", "分段广告")))
        // 未分类规则不参与分类开关过滤（始终保持启用）
        assertEquals(listOf("未分类-测试"), groups(emptySet()))
    }

    @Test
    fun `limit 限制候选数量`() {
        val json = """
            {"apps":[{"pkg":"com.test","groups":[{
              "key":0,"name":"全屏广告-测试","resetMatch":"activity",
              "rules":[
                {"key":0,"matches":["[text*=\"跳过\"]"],"action":"clickNode"},
                {"key":1,"matches":["[text*=\"跳过\"]"],"action":"clickNode"},
                {"key":2,"matches":["[text*=\"跳过\"]"],"action":"clickNode"}
              ]
            }]}]}
        """.trimIndent()
        val engine = GkdEngine.load(json)
        assertNotNull(engine)
        val gkd = engine!!
        val root = tree()

        fun count(limit: Int): Int = gkd.matchCandidates(
            "com.test", "com.test.MainActivity", root, root.bounds, 1_000L,
            limit = limit,
        ).size

        assertEquals(3, count(5))
        assertEquals(2, count(2))
        assertEquals(1, count(1))
        assertEquals(0, count(0))
        assertEquals(0, count(-1))
    }

    @Test
    fun `未知 activity 时排除列表规则必须 fail-closed`() {
        val json = """
            {"apps":[{"pkg":"com.test","groups":[{
              "key":0,"name":"全屏广告-测试","resetMatch":"activity",
              "rules":[{"key":0,"matches":["[text*=\"跳过\"]"],"excludeActivityIds":[".PayActivity"]}]
            }]}]}
        """.trimIndent()
        val engine = GkdEngine.load(json)
        assertNotNull(engine)
        val root = tree()
        assertTrue(
            engine!!.matchCandidates(
                "com.test", null, root, root.bounds, 1_000L,
                allowUnknownActivity = true,
            ).isEmpty(),
        )
        assertNotNull(
            engine.matchCandidates(
                "com.test", "com.test.MainActivity", root, root.bounds, 1_100L,
                allowUnknownActivity = true,
            ).firstOrNull(),
        )
    }
}
