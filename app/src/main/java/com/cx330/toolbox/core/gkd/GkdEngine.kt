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
    /** 引擎内部状态键；[GkdEngine.commit] 据此累计次数，调用方不要修改。 */
    val stateKey: String = "",
)

/** 把 GKD 命中转换成项目统一的点击动作。 */
fun GkdHit.toGuard(maxPerWindow: Int = 1): Guard = Guard(
    cooldownMs = if (actionCd > 0) actionCd else Guard().cooldownMs,
    maxActionsPerWindow = maxPerWindow,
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
 *
 * 计数语义：查询候选（[matchCandidates]）不计数，动作真正执行成功后调用 [commit] 才计数。
 * 这样首个候选被安全闸门否决时可以继续尝试后面的候选（fallback）。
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
        /** 规则包里的分类（如「全屏广告」）；null 表示未分类，不参与分类开关过滤。 */
        val category: String?,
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

    /**
     * 兼容旧调用：返回第一条候选命中，但不计次。
     *
     * 动作执行成功后调用方必须调用 [commit]；需要 fallback 时改用 [matchCandidates]。
     */
    fun match(
        packageName: String,
        activityName: String?,
        root: NodeSnapshot,
        screenBounds: Bounds,
        nowMs: Long,
        appEpoch: Long = 0L,
    ): GkdHit? = matchCandidates(
        packageName = packageName,
        activityName = activityName,
        root = root,
        screenBounds = screenBounds,
        nowMs = nowMs,
        appEpoch = appEpoch,
        limit = 1,
    ).firstOrNull()

    /**
     * 返回当前界面上所有可执行的候选命中，按规则加载顺序排列，最多 [limit] 条。
     *
     * 本方法不计次：命中候选不会累加 actionMaximum，也不会刷新 actionCd 的 lastActionAt。
     * 动作真正执行成功后，调用方必须调用 [commit] 记一次；这样第一个候选被安全闸门
     * 否决时可以继续尝试下一个候选（fallback），而不会被误记次数。
     *
     * @param allowedCategories null 表示不按分类过滤；非 null 时只保留 category 在该集合内的
     *   分组。未分类（category == null）的分组不受分类开关影响。
     * @param blockedRuleIds 用户单条屏蔽的 ruleId 集合，匹配前直接跳过。
     */
    fun matchCandidates(
        packageName: String,
        activityName: String?,
        root: NodeSnapshot,
        screenBounds: Bounds,
        nowMs: Long,
        appEpoch: Long = 0L,
        allowedCategories: Set<String>? = null,
        blockedRuleIds: Set<String> = emptySet(),
        /** 允许在 activityName 未知时不过滤 activityIds（内广兜底；调用方需自行加安全校验）。 */
        allowUnknownActivity: Boolean = false,
        limit: Int = 5,
    ): List<GkdHit> {
        if (limit <= 0) return emptyList()
        if (states.size > 4096) states.clear()
        val groups = ArrayList<CompiledGroup>(4)
        apps[packageName]?.let { groups += it }
        for (g in globals) if (globalApplies(g, packageName)) groups += g

        val hits = ArrayList<GkdHit>(limit.coerceAtMost(8))
        val index by lazy(LazyThreadSafetyMode.NONE) { GkdSnapshotIndex(root) }

        for (group in groups) {
            if (allowedCategories != null && group.category != null && group.category !in allowedCategories) {
                continue
            }
            for (rule in group.rules) {
                if (hits.size >= limit) return hits
                if (rule.id in blockedRuleIds) continue
                if (!activityAllowed(rule, activityName, allowUnknownActivity)) continue

                val stateKey = packageName + "|" + rule.id
                val state = prepareState(stateKey, packageName, activityName, rule, appEpoch, nowMs)
                if (!withinLimits(rule, state, nowMs)) continue

                val target = matchRule(rule, index) ?: continue
                val action = mapAction(rule, target, screenBounds) ?: continue

                hits += GkdHit(
                    ruleId = rule.id,
                    groupName = group.name,
                    actionType = action.type,
                    node = target,
                    tapXRatio = action.xRatio,
                    tapYRatio = action.yRatio,
                    actionCd = rule.actionCd,
                    stateKey = stateKey,
                )
            }
        }
        return hits
    }

    /** 记录一次真正执行了的动作：count++ 并刷新 lastActionAt，供 actionMaximum / actionCd 使用。 */
    fun commit(hit: GkdHit, nowMs: Long) {
        if (states.size > 4096) states.clear()
        val state = states.getOrPut(hit.stateKey) { RuleState("", 0, 0L, nowMs) }
        state.count++
        state.lastActionAt = nowMs
    }

    /** 取出规则状态；session token 变化（切 App / 切 Activity / epoch 变化）时重置计数。 */
    private fun prepareState(
        stateKey: String,
        packageName: String,
        activityName: String?,
        rule: CompiledRule,
        appEpoch: Long,
        nowMs: Long,
    ): RuleState {
        val session = packageName + "#" + appEpoch
        val token = if (rule.resetMatch == "app") session else session + "|" + (activityName ?: "")
        val state = states.getOrPut(stateKey) { RuleState(token, 0, 0L, nowMs) }
        if (state.token != token) {
            state.token = token
            state.count = 0
            state.lastActionAt = 0L
            state.since = nowMs
        }
        return state
    }

    /** 按已 commit 的状态检查 matchTime / actionMaximum / actionCd。 */
    private fun withinLimits(rule: CompiledRule, state: RuleState, nowMs: Long): Boolean {
        rule.matchTime?.let { matchTime ->
            if (nowMs - state.since > matchTime) return false
        }
        val maximum = rule.actionMaximum ?: SAFETY_MAX_ACTIONS
        if (state.count >= maximum) return false
        if (rule.actionCd > 0 && state.lastActionAt > 0 && nowMs - state.lastActionAt < rule.actionCd) {
            return false
        }
        return true
    }

    private fun activityAllowed(rule: CompiledRule, activityName: String?, allowUnknown: Boolean): Boolean {
        if (activityName != null && rule.excludeActivityIds.any { activityMatches(activityName, it) }) {
            return false
        }
        if (activityName == null && allowUnknown && rule.excludeActivityIds.isNotEmpty()) {
            // activity 未知时无法证明“不在排除列表”，对带 exclude 的规则 fail-closed。
            return false
        }
        if (rule.activityIds.isEmpty()) return true
        if (activityName == null) return allowUnknown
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
        private const val SAFETY_MAX_ACTIONS = 10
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
                    category = group.category,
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
