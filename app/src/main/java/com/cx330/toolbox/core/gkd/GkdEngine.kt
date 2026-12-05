package com.cx330.toolbox.core.gkd

import com.cx330.toolbox.core.rule.Guard
import com.cx330.toolbox.core.rule.RuleAction
import com.cx330.toolbox.core.snapshot.Bounds
import com.cx330.toolbox.core.snapshot.NodeSnapshot
import kotlinx.serialization.json.Json

/** 命中的一条 GKD 规则。 */
data class GkdHit(
    val ruleId: String,
    val groupName: String,
    /** click / tap / gesture-center / back */
    val actionType: String,
    val node: NodeSnapshot,
    val tapXRatio: Float? = null,
    val tapYRatio: Float? = null,
    val actionCd: Long = 0L,
)

/** 把 GKD 命中转换成项目统一的点击动作。 */
fun GkdHit.toGuard(): Guard = Guard(
    cooldownMs = if (actionCd > 0) actionCd else Guard().cooldownMs,
    maxActionsPerWindow = 1,
)

fun GkdHit.toRuleAction(): RuleAction? = when (actionType) {
    "click" -> RuleAction(type = "click", fallback = "gesture-center")
    "gesture-center" -> RuleAction(type = "gesture-center", fallback = "none")
    "tap" -> {
        val x = tapXRatio
        val y = tapYRatio
        if (x == null || y == null) null
        else RuleAction(type = "tap", fallback = "none", tapXRatio = x, tapYRatio = y, anchor = "screen")
    }
    "back" -> RuleAction(type = "back", fallback = "none")
    else -> null
}

/**
 * 内置 GKD 兼容规则引擎。
 *
 * 同一份代码同时服务：
 * - 开屏广告：assets/rules/gkd-splash.json（按 App 启动窗口匹配）
 * - App 内广告：assets/rules/gkd-inapp.json（前台常驻匹配）
 *
 * 时间/次数语义对齐 GKD：
 * - matchTime == null：不限制；
 * - resetMatch == "app"：切 App 重置；否则默认按 Activity 切换重置；
 * - actionMaximum == null：不限制，但本地安全上限为 5 次；
 * - actionCd 默认 1000ms。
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
        val rules: List<CompiledRule>,
        val disableIfAppGroupMatch: String?,
        val excludePackages: Set<String>,
    )

    data class CompiledRule(
        val id: String,
        val name: String?,
        val action: String,
        val position: GkdPosition?,
        val matchTime: Long?,
        val actionMaximum: Int?,
        val resetMatch: String,
        val actionCd: Long,
        val activityIds: List<String>,
        val excludeActivityIds: List<String>,
        val matches: List<GkdSelector>,
        val anyMatches: List<GkdSelector>,
        val excludes: List<GkdSelector>,
    )

    private data class RuleState(
        var token: String,
        var count: Int,
        var lastActionAt: Long,
        var since: Long,
    )

    private val states = HashMap<String, RuleState>()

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
        root: NodeSnapshot,
        screenBounds: Bounds,
        nowMs: Long,
        appEpoch: Long = 0L,
    ): GkdHit? {
        if (states.size > 4096) states.clear()
        val groups = ArrayList<CompiledGroup>(4)
        apps[packageName]?.let { groups += it }
        for (g in globals) if (globalApplies(g, packageName)) groups += g

        val index by lazy(LazyThreadSafetyMode.NONE) { GkdSnapshotIndex(root) }

        for (group in groups) {
            for (rule in group.rules) {
                if (!activityAllowed(rule, activityName)) continue

                val session = packageName + "#" + appEpoch
                val token = if (rule.resetMatch == "app") session else session + "|" + (activityName ?: "")
                val stateKey = packageName + "|" + rule.id
                val state = states.getOrPut(stateKey) { RuleState(token, 0, 0L, nowMs) }
                if (state.token != token) {
                    state.token = token
                    state.count = 0
                    state.lastActionAt = 0L
                    state.since = nowMs
                }
                rule.matchTime?.let { limit ->
                    if (nowMs - state.since > limit) continue
                }
                val maximum = rule.actionMaximum ?: SAFETY_MAX_ACTIONS
                if (state.count >= maximum) continue
                if (rule.actionCd > 0 && state.lastActionAt > 0 && nowMs - state.lastActionAt < rule.actionCd) {
                    continue
                }

                val target = matchRule(rule, index) ?: continue
                val action = mapAction(rule, target, screenBounds) ?: continue

                state.count++
                state.lastActionAt = nowMs
                return GkdHit(
                    ruleId = rule.id,
                    groupName = group.name,
                    actionType = action.type,
                    node = target,
                    tapXRatio = action.xRatio,
                    tapYRatio = action.yRatio,
                    actionCd = rule.actionCd,
                )
            }
        }
        return null
    }

    private fun activityAllowed(rule: CompiledRule, activityName: String?): Boolean {
        if (activityName != null && rule.excludeActivityIds.any { activityMatches(activityName, it) }) {
            return false
        }
        if (rule.activityIds.isEmpty()) return true
        if (activityName == null) return false
        return rule.activityIds.any { activityMatches(activityName, it) }
    }

    private fun activityMatches(actual: String, expected: String): Boolean =
        actual == expected || actual.endsWith(expected)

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
                val ratios = GkdPositionEvaluator.ratios(rule.position, node.bounds, screen) ?: return null
                MappedAction("tap", ratios.first, ratios.second)
            }
            "back" -> MappedAction("back", null, null)
            else -> null
        }
    }

    companion object {
        private const val DEFAULT_ACTION_CD = 1_000L
        private const val SAFETY_MAX_ACTIONS = 5
        private val json = Json { ignoreUnknownKeys = true }

        data class LoadResult(val engine: GkdEngine?, val error: String?)

        fun load(jsonText: String): GkdEngine? = loadWithError(jsonText).engine

        fun loadWithError(jsonText: String): LoadResult {
            return try {
                val bundle = json.decodeFromString(GkdBundle.serializer(), jsonText)
                require(bundle.apps.isNotEmpty() || bundle.globalGroups.isNotEmpty()) {
                    "empty rule bundle"
                }
                val engine = compile(bundle)
                require(engine.loadedRules > 0) { "no valid rules" }
                LoadResult(engine, null)
            } catch (e: Exception) {
                LoadResult(null, e.message ?: e.javaClass.simpleName)
            }
        }

        private fun compile(bundle: GkdBundle): GkdEngine {
            val errors = ArrayList<String>()
            var loaded = 0
            var dropped = 0

            fun compileGroup(
                group: GkdGroup,
                pkg: String,
                isGlobal: Boolean,
                disableIf: String? = null,
                excludes: List<String> = emptyList(),
            ): CompiledGroup? {
                val groupMatchTime = group.matchTime
                val groupMax = group.actionMaximum
                val groupReset = group.resetMatch ?: "activity"
                val groupCd = group.actionCd ?: DEFAULT_ACTION_CD
                val rules = ArrayList<CompiledRule>()
                for ((indexInGroup, rule) in group.rules.withIndex()) {
                    try {
                        rules += compileRule(
                            rule = rule,
                            pkg = pkg,
                            groupName = group.name,
                            indexInGroup = indexInGroup,
                            groupMatchTime = groupMatchTime,
                            groupMax = groupMax,
                            groupActionCd = groupCd,
                            groupReset = groupReset,
                            groupActivities = group.activityIds ?: emptyList(),
                            groupExcludeActivities = group.excludeActivityIds ?: emptyList(),
                        )
                        loaded++
                    } catch (e: Exception) {
                        dropped++
                        if (errors.size < 5) errors += group.name + "/" + rule.key + ": " + e.message
                    }
                }
                if (rules.isEmpty()) return null
                return CompiledGroup(
                    name = group.name,
                    rules = rules,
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
                compileGroup(asGroup, "", true, g.disableIfAppGroupMatch, g.excludePackages)?.let { globals += it }
            }

            val apps = HashMap<String, MutableList<CompiledGroup>>()
            for (app in bundle.apps) {
                val list = ArrayList<CompiledGroup>()
                for (g in app.groups) {
                    compileGroup(g, app.pkg, false)?.let { list += it }
                }
                if (list.isNotEmpty()) apps[app.pkg] = list
            }
            return GkdEngine(apps, globals, loaded, dropped, errors)
        }

        private fun compileRule(
            rule: GkdRule,
            pkg: String,
            groupName: String,
            indexInGroup: Int,
            groupMatchTime: Long?,
            groupMax: Int?,
            groupActionCd: Long,
            groupReset: String,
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
                activityIds = (rule.activityIds ?: groupActivities).map { normalizeActivity(pkg, it) },
                excludeActivityIds = (rule.excludeActivityIds ?: groupExcludeActivities).map { normalizeActivity(pkg, it) },
                matches = matches,
                anyMatches = anyMatches,
                excludes = excludes,
            )
        }

        private fun normalizeActivity(pkg: String, id: String): String = when {
            id.startsWith(".") -> pkg + id
            id.contains(".") -> id
            pkg.isEmpty() -> id
            else -> pkg + "." + id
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
