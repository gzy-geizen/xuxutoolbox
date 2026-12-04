package com.cx330.toolbox.core.gkd

import com.cx330.toolbox.core.snapshot.Bounds
import com.cx330.toolbox.core.snapshot.NodeSnapshot
import kotlinx.serialization.json.Json

/** 命中的一条 GKD 规则。 */
data class GkdHit(
    val ruleId: String,
    val groupName: String,
    val ruleName: String?,
    /** click / tap / gesture-center / back */
    val actionType: String,
    val node: NodeSnapshot,
    val tapXRatio: Float? = null,
    val tapYRatio: Float? = null,
    val actionCd: Long = 0L,
    val actionMaximum: Int = 1,
    val source: String = "gkd",
)

/**
 * 内置 GKD 兼容规则引擎（只处理开屏广告类）。
 *
 * 数据来自 assets/rules/gkd-splash.json，由 tools/gkd/prune-gkd-subscription.mjs 生成。
 * 每次前台 App 切换时清空动作计数；动作次数/冷却与 GKD 的 actionMaximum/actionCd 语义一致。
 */
class GkdEngine private constructor(
    private val apps: Map<String, List<CompiledGroup>>,
    private val globals: List<CompiledGroup>,
    val loadedRules: Int,
    val droppedRules: Int,
    val loadErrors: List<String>,
) {

    data class CompiledGroup(
        val name: String,
        val matchTime: Long,
        val actionMaximum: Int,
        val resetMatch: String?,
        val activityIds: List<String>,
        val excludeActivityIds: List<String>,
        val rules: List<CompiledRule>,
        val isGlobal: Boolean,
        val disableIfAppGroupMatch: String?,
        val excludePackages: Set<String>,
    )

    data class CompiledRule(
        val id: String,
        val name: String?,
        val action: String,
        val position: GkdPosition?,
        val matchTime: Long,
        val actionMaximum: Int,
        val resetMatch: String?,
        val actionCd: Long,
        val activityIds: List<String>,
        val excludeActivityIds: List<String>,
        val matches: List<GkdSelector>,
        val anyMatches: List<GkdSelector>,
        val excludes: List<GkdSelector>,
    )

    private var lastPackage: String? = null
    private val actionCounts = HashMap<String, Int>()
    private val lastActionAt = HashMap<String, Long>()

    fun ruleAppCount(): Int = apps.size

    fun hasRuleFor(packageName: String): Boolean {
        if (apps[packageName]?.isNotEmpty() == true) return true
        return globals.any { globalApplies(it, packageName) }
    }

    private fun globalApplies(group: CompiledGroup, packageName: String): Boolean {
        if (packageName in group.excludePackages) return false
        val prefix = group.disableIfAppGroupMatch
        if (prefix != null) {
            val appGroups = apps[packageName]
            if (appGroups != null && appGroups.any { it.name.startsWith(prefix) }) return false
        }
        return true
    }

    fun match(
        packageName: String,
        activityName: String?,
        launchAgeMs: Long,
        root: NodeSnapshot,
        screenBounds: Bounds,
        nowMs: Long,
    ): GkdHit? {
        if (packageName != lastPackage) {
            lastPackage = packageName
            actionCounts.clear()
            lastActionAt.clear()
        }

        val groups = ArrayList<CompiledGroup>(4)
        apps[packageName]?.let { groups += it }
        for (g in globals) if (globalApplies(g, packageName)) groups += g

        val index by lazy(LazyThreadSafetyMode.NONE) { GkdSnapshotIndex(root) }

        for (group in groups) {
            for (rule in group.rules) {
                if (launchAgeMs > rule.matchTime) continue
                if (!activityAllowed(rule, activityName)) continue
                val key = actionKey(packageName, rule)
                val max = rule.actionMaximum
                if ((actionCounts[key] ?: 0) >= max) continue
                if (rule.actionCd > 0) {
                    val last = lastActionAt[key] ?: 0L
                    if (nowMs - last < rule.actionCd) continue
                }

                val target = matchRule(rule, index) ?: continue
                val action = mapAction(rule, target, screenBounds) ?: continue

                actionCounts[key] = (actionCounts[key] ?: 0) + 1
                lastActionAt[key] = nowMs
                return GkdHit(
                    ruleId = rule.id,
                    groupName = group.name,
                    ruleName = rule.name,
                    actionType = action.type,
                    node = target,
                    tapXRatio = action.xRatio,
                    tapYRatio = action.yRatio,
                    actionCd = rule.actionCd,
                    actionMaximum = max,
                )
            }
        }
        return null
    }

    private fun actionKey(packageName: String, rule: CompiledRule): String =
        if (rule.resetMatch == "activity") "$packageName#$rule.id" else "$packageName@$rule.id"

    private fun activityAllowed(rule: CompiledRule, activityName: String?): Boolean {
        if (activityName != null && rule.excludeActivityIds.any { activityName.startsWith(it) }) {
            return false
        }
        if (rule.activityIds.isEmpty()) return true
        if (activityName == null) return false
        return rule.activityIds.any { activityName.startsWith(it) }
    }

    private fun matchRule(rule: CompiledRule, index: GkdSnapshotIndex): NodeSnapshot? {
        var target: NodeSnapshot? = null
        for (selector in rule.anyMatches) {
            val hit = GkdSelectorMatcher.match(selector, index)
            if (hit != null) { target = hit; break }
        }
        if (rule.anyMatches.isNotEmpty() && target == null) return null
        for (selector in rule.matches) {
            val hit = GkdSelectorMatcher.match(selector, index) ?: return null
            target = hit
        }
        for (selector in rule.excludes) {
            if (GkdSelectorMatcher.match(selector, index) != null) return null
        }
        return target
    }

    private data class MappedAction(val type: String, val xRatio: Float?, val yRatio: Float?)

    private fun mapAction(rule: CompiledRule, node: NodeSnapshot, screen: Bounds): MappedAction? {
        return when (rule.action) {
            "clickNode", "click" -> MappedAction("click", null, null)
            "clickCenter" -> {
                if (rule.position == null) return MappedAction("gesture-center", null, null)
                val ratios = GkdPositionEvaluator.ratios(rule.position, node.bounds, screen)
                    ?: return null
                MappedAction("tap", ratios.first, ratios.second)
            }
            "back" -> MappedAction("back", null, null)
            else -> null
        }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private const val DEFAULT_MATCH_TIME = 10_000L

        fun load(jsonText: String): GkdEngine? {
            return try {
                val bundle = json.decodeFromString(GkdBundle.serializer(), jsonText)
                compile(bundle)
            } catch (e: Exception) {
                null
            }
        }

        private fun compile(bundle: GkdBundle): GkdEngine {
            val errors = ArrayList<String>()
            var loaded = 0
            var dropped = 0

            fun compileGroup(
                group: GkdGroup,
                isGlobal: Boolean,
                disableIf: String? = null,
                excludes: List<String> = emptyList(),
            ): CompiledGroup? {
                val groupMatchTime = group.matchTime ?: DEFAULT_MATCH_TIME
                val groupMax = group.actionMaximum ?: 1
                val rules = ArrayList<CompiledRule>()
                for ((indexInGroup, rule) in group.rules.withIndex()) {
                    try {
                        val compiled = compileRule(
                            rule = rule,
                            groupName = group.name,
                            indexInGroup = indexInGroup,
                            groupMatchTime = groupMatchTime,
                            groupMax = groupMax,
                            groupActionCd = group.actionCd ?: 0L,
                            groupReset = group.resetMatch,
                            groupActivities = group.activityIds ?: emptyList(),
                            groupExcludeActivities = group.excludeActivityIds ?: emptyList(),
                        )
                        rules += compiled
                        loaded++
                    } catch (e: Exception) {
                        dropped++
                        if (errors.size < 5) errors += group.name + "/" + rule.key + ": " + e.message
                    }
                }
                if (rules.isEmpty()) return null
                return CompiledGroup(
                    name = group.name,
                    matchTime = groupMatchTime,
                    actionMaximum = groupMax,
                    resetMatch = group.resetMatch,
                    activityIds = group.activityIds ?: emptyList(),
                    excludeActivityIds = group.excludeActivityIds ?: emptyList(),
                    rules = rules,
                    isGlobal = isGlobal,
                    disableIfAppGroupMatch = disableIf,
                    excludePackages = excludes.toSet(),
                )
            }

            val globals = ArrayList<CompiledGroup>()
            for (g in bundle.globalGroups) {
                val asGroup = GkdGroup(
                    key = g.key,
                    name = g.name,
                    actionMaximum = g.actionMaximum,
                    matchTime = g.matchTime,
                    resetMatch = g.resetMatch,
                    rules = g.rules,
                )
                compileGroup(asGroup, true, g.disableIfAppGroupMatch, g.excludePackages)?.let { globals += it }
            }

            val apps = HashMap<String, MutableList<CompiledGroup>>()
            for (app in bundle.apps) {
                val list = ArrayList<CompiledGroup>()
                for (g in app.groups) {
                    compileGroup(g, false)?.let { list += it }
                }
                if (list.isNotEmpty()) apps[app.pkg] = list
            }
            return GkdEngine(apps, globals, loaded, dropped, errors)
        }

        private fun compileRule(
            rule: GkdRule,
            groupName: String,
            indexInGroup: Int,
            groupMatchTime: Long,
            groupMax: Int,
            groupActionCd: Long,
            groupReset: String?,
            groupActivities: List<String>,
            groupExcludeActivities: List<String>,
        ): CompiledRule {
            fun compileAll(strings: List<String>): List<GkdSelector> =
                strings.filter { it.isNotBlank() }.map { GkdSelectorParser.parse(it) }

            val matches = compileAll(rule.matches)
            val anyMatches = compileAll(rule.anyMatches)
            val excludes = compileAll(rule.excludeMatches + rule.excludeAllMatches)
            if (matches.isEmpty() && anyMatches.isEmpty()) {
                throw GkdSelectorException("no selector")
            }
            val key = rule.key ?: indexInGroup
            return CompiledRule(
                id = "gkd:" + groupName + "#" + key,
                name = rule.name,
                action = rule.action ?: "clickNode",
                position = rule.position,
                matchTime = rule.matchTime ?: groupMatchTime,
                actionMaximum = rule.actionMaximum ?: groupMax,
                resetMatch = rule.resetMatch ?: groupReset,
                actionCd = rule.actionCd ?: groupActionCd,
                activityIds = rule.activityIds ?: groupActivities,
                excludeActivityIds = rule.excludeActivityIds ?: groupExcludeActivities,
                matches = matches,
                anyMatches = anyMatches,
                excludes = excludes,
            )
        }
    }
}

/** 解析并计算 GKD 的 position 表达式（width * 0.9 这类）。 */
object GkdPositionEvaluator {

    fun ratios(position: GkdPosition, nodeBounds: Bounds, screen: Bounds): Pair<Float, Float>? {
        if (screen.width <= 0 || screen.height <= 0) return null
        val vars = mapOf(
            "left" to nodeBounds.left.toDouble(),
            "top" to nodeBounds.top.toDouble(),
            "right" to nodeBounds.right.toDouble(),
            "bottom" to nodeBounds.bottom.toDouble(),
            "width" to nodeBounds.width.toDouble(),
            "height" to nodeBounds.height.toDouble(),
            "screenWidth" to screen.width.toDouble(),
            "screenHeight" to screen.height.toDouble(),
        )
        val x = when {
            position.left != null -> nodeBounds.left + eval(position.left, vars)
            position.right != null -> nodeBounds.right - eval(position.right, vars)
            position.x != null -> eval(position.x, vars)
            else -> return null
        }
        val y = when {
            position.top != null -> nodeBounds.top + eval(position.top, vars)
            position.bottom != null -> nodeBounds.bottom - eval(position.bottom, vars)
            position.y != null -> eval(position.y, vars)
            else -> return null
        }
        if (!x.isFinite() || !y.isFinite()) return null
        val xr = (x / screen.width).toFloat()
        val yr = (y / screen.height).toFloat()
        if (xr !in 0f..1f || yr !in 0f..1f) return null
        return xr to yr
    }

    fun eval(source: String, vars: Map<String, Double>): Double {
        return ExpressionParser(source, vars).parse()
    }

    private class ExpressionParser(val src: String, val vars: Map<String, Double>) {
        var pos = 0

        fun parse(): Double {
            val value = sum()
            skipWs()
            if (pos != src.length) throw GkdSelectorException("bad position expression")
            return value
        }

        private fun sum(): Double {
            var value = product()
            while (true) {
                skipWs()
                when {
                    peek('+') -> { pos++; value += product() }
                    peek('-') -> { pos++; value -= product() }
                    else -> return value
                }
            }
        }

        private fun product(): Double {
            var value = unary()
            while (true) {
                skipWs()
                when {
                    peek('*') -> { pos++; value *= unary() }
                    peek('/') -> { pos++; value /= unary() }
                    peek('%') -> { pos++; value %= unary() }
                    else -> return value
                }
            }
        }

        private fun unary(): Double {
            skipWs()
            if (peek('-')) { pos++; return -unary() }
            if (peek('+')) { pos++; return unary() }
            return primary()
        }

        private fun primary(): Double {
            skipWs()
            if (peek('(')) {
                pos++
                val v = sum()
                skipWs()
                if (!peek(')')) throw GkdSelectorException("expect )")
                pos++
                return v
            }
            if (pos < src.length && (src[pos].isDigit() || src[pos] == '.')) {
                val start = pos
                while (pos < src.length && (src[pos].isDigit() || src[pos] == '.')) pos++
                return src.substring(start, pos).toDouble()
            }
            if (pos < src.length && (src[pos].isLetter() || src[pos] == '_')) {
                val start = pos
                while (pos < src.length && (src[pos].isLetterOrDigit() || src[pos] == '_')) pos++
                val name = src.substring(start, pos)
                skipWs()
                if (peek('(')) throw GkdSelectorException("function call not supported")
                return vars[name] ?: throw GkdSelectorException("unknown variable " + name)
            }
            throw GkdSelectorException("bad expression")
        }

        private fun skipWs() { while (pos < src.length && src[pos].isWhitespace()) pos++ }

        private fun peek(c: Char): Boolean = pos < src.length && src[pos] == c
    }
}