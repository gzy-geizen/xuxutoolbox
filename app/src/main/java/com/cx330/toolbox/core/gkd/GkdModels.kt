package com.cx330.toolbox.core.gkd

import kotlinx.serialization.Serializable

/**
 * 内置的 GKD 兼容规则包（只含「开屏广告」类）。
 *
 * 数据由 tools/gkd/prune-gkd-subscription.mjs 从 GKD 订阅 json5 精简生成，
 * 字段名与 GKD 订阅保持一致，便于以后重新生成。
 */
@Serializable
data class GkdBundle(
    val format: String = "",
    val formatVersion: Int = 0,
    val source: GkdSource = GkdSource(),
    val generatedAt: String? = null,
    val globalGroups: List<GkdGlobalGroup> = emptyList(),
    val apps: List<GkdApp> = emptyList(),
)

@Serializable
data class GkdSource(val name: String = "", val version: Int = 0)

@Serializable
data class GkdGlobalGroup(
    val key: Int = 0,
    val name: String = "",
    val desc: String? = null,
    val actionMaximum: Int? = null,
    val matchTime: Long? = null,
    val resetMatch: String? = null,
    val disableIfAppGroupMatch: String? = null,
    val excludePackages: List<String> = emptyList(),
    val rules: List<GkdRule> = emptyList(),
)

@Serializable
data class GkdApp(
    val pkg: String = "",
    val name: String? = null,
    val groups: List<GkdGroup> = emptyList(),
)

@Serializable
data class GkdGroup(
    val key: Int = 0,
    val name: String = "",
    val category: String? = null,
    val actionDelay: Long? = null,
    val actionCd: Long? = null,
    val actionMaximum: Int? = null,
    val matchTime: Long? = null,
    val resetMatch: String? = null,
    val activityIds: List<String>? = null,
    val excludeActivityIds: List<String>? = null,
    val rules: List<GkdRule> = emptyList(),
)

@Serializable
data class GkdRule(
    val key: Int? = null,
    val name: String? = null,
    val matches: List<String> = emptyList(),
    val anyMatches: List<String> = emptyList(),
    val excludeMatches: List<String> = emptyList(),
    val excludeAllMatches: List<String> = emptyList(),
    val activityIds: List<String>? = null,
    val excludeActivityIds: List<String>? = null,
    val action: String? = null,
    val position: GkdPosition? = null,
    val actionDelay: Long? = null,
    val actionCd: Long? = null,
    val actionMaximum: Int? = null,
    val matchTime: Long? = null,
    val resetMatch: String? = null,
)

@Serializable
data class GkdPosition(
    val left: String? = null,
    val top: String? = null,
    val right: String? = null,
    val bottom: String? = null,
    val x: String? = null,
    val y: String? = null,
)