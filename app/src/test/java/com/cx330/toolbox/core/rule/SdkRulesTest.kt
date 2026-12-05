package com.cx330.toolbox.core.rule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SdkRulesTest {

    private fun mergedEngine(): RuleEngine {
        val merged = RuleLoader.merge(
            listOf(readRuleAsset("builtin.json"), readRuleAsset("sdk.json")),
        )
        assertTrue("规则不应有错误: ${merged.errors}", merged.errors.isEmpty())
        return RuleEngine(merged.ruleSet)
    }

    @Test
    fun `通用与 SDK 规则合并后 id 唯一`() {
        val merged = RuleLoader.merge(
            listOf(readRuleAsset("builtin.json"), readRuleAsset("sdk.json")),
        )
        val ids = merged.ruleSet.rules.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(ids.size >= 9)
    }

    @Test
    fun `穿山甲跳过按钮 viewId 命中`() {
        val target = node(
            text = null,
            viewId = "com.bytedance.sdk.openadsdk:id/tt_splash_skip_btn",
            clickable = true,
        )
        val candidates = mergedEngine().match(target, context())
        assertEquals("sdk.csj.splash.skip", candidates.first().ruleId)
    }

    @Test
    fun `B站搜索清除按钮不会被任何内置规则命中`() {
        val target = node(
            text = null,
            viewId = "tv.danmaku.bili:id/search_close_btn",
            clickable = true,
            bounds = com.cx330.toolbox.core.snapshot.Bounds(954, 184, 1072, 282),
        )
        val hits = mergedEngine().match(target, context())
        assertTrue("清除查询按钮不应命中任何规则: ${hits.map { it.ruleId }}", hits.isEmpty())
    }

    @Test
    fun `不再包含通用 close 与 skip id 规则`() {
        val merged = RuleLoader.merge(
            listOf(readRuleAsset("builtin.json"), readRuleAsset("sdk.json")),
        )
        val ids = merged.ruleSet.rules.map { it.id }
        assertTrue(ids.none { it.startsWith("sdk.generic.") })
        assertTrue(ids.none { it == "generic.splash.close" || it == "generic.splash.id" })
    }

    @Test
    fun `SDK 规则优先级高于通用规则`() {
        val target = node(
            text = "跳过",
            viewId = "com.bytedance.sdk.openadsdk:id/tt_splash_skip_btn",
            clickable = true,
        )
        val candidates = mergedEngine().match(target, context())
        assertEquals("sdk.csj.splash.skip", candidates.first().ruleId)
    }

    @Test
    fun `重复 id 会被丢弃并记录`() {
        val raw = """{"rules":[{"id":"dup","match":{"any":[{"text":"a"}]}},{"id":"dup","match":{"any":[{"text":"b"}]}}]}"""
        val merged = RuleLoader.merge(listOf(raw))
        assertEquals(1, merged.ruleSet.rules.size)
        assertTrue(merged.errors.any { it.contains("dup") })
    }
}
