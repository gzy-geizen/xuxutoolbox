package com.cx330.toolbox.core.module

import android.os.SystemClock
import com.cx330.toolbox.core.gkd.GkdEngine
import com.cx330.toolbox.core.rule.Guard
import com.cx330.toolbox.core.rule.RuleAction
import com.cx330.toolbox.core.rule.RuleEngine
import com.cx330.toolbox.core.rule.WindowContext
import com.cx330.toolbox.core.snapshot.NodeSnapshot

/**
 * 开屏广告模块：优先使用内置的 GKD 兼容规则，其次使用项目自有规则引擎。
 *
 * GKD 规则来自 assets/rules/gkd-splash.json（精简后的开屏广告类规则），
 * 命中后同样交给流水线的安全闸与点击执行器，dry-run 语义保持不变。
 */
class SkipSplashModule(
    private val engineProvider: () -> RuleEngine?,
    private val gkdProvider: () -> GkdEngine? = { null },
) : Module {

    override val id: String = ID
    override val name: String = "跳过开屏广告"
    override val priority: Int = 10

    override fun hasAppRule(packageName: String): Boolean =
        gkdProvider()?.hasRuleFor(packageName) == true ||
            engineProvider()?.hasAppRuleFor(packageName) == true

    override fun evaluate(
        event: CxEvent,
        context: WindowContext,
        tree: NodeSnapshot?,
    ): List<ModuleDecision> {
        if (tree == null) return emptyList()

        val gkdHit = gkdProvider()?.match(
            packageName = context.packageName,
            activityName = context.activityName,
            launchAgeMs = context.launchAgeMs,
            root = tree,
            screenBounds = tree.bounds,
            nowMs = SystemClock.uptimeMillis(),
        )
        if (gkdHit != null) {
            return listOf(
                ModuleDecision(
                    moduleId = id,
                    ruleId = gkdHit.ruleId,
                    priority = GKD_PRIORITY,
                    node = gkdHit.node,
                    action = toAction(gkdHit),
                    guard = Guard(
                        cooldownMs = if (gkdHit.actionCd > 0) gkdHit.actionCd else Guard().cooldownMs,
                        maxActionsPerWindow = 1,
                    ),
                    source = "gkd",
                ),
            )
        }

        val engine = engineProvider() ?: return emptyList()
        val candidates = engine.match(tree, context)
        if (candidates.isEmpty()) return emptyList()
        return candidates.map { candidate ->
            ModuleDecision(
                moduleId = id,
                ruleId = candidate.ruleId,
                priority = candidate.priority,
                node = candidate.node,
                action = candidate.action,
                guard = candidate.guard,
            )
        }
    }

    private fun toAction(hit: com.cx330.toolbox.core.gkd.GkdHit): RuleAction = when (hit.actionType) {
        "click" -> RuleAction(type = "click", fallback = "gesture-center")
        "tap" -> RuleAction(
            type = "tap",
            fallback = "none",
            tapXRatio = hit.tapXRatio,
            tapYRatio = hit.tapYRatio,
            anchor = "screen",
        )
        "back" -> RuleAction(type = "back", fallback = "none")
        else -> RuleAction(type = "gesture-center", fallback = "none")
    }

    companion object {
        const val ID = "skip_splash"
        /** GKD 规则优先于自有规则（自有规则最大 priority 约 200）。 */
        const val GKD_PRIORITY = 500
    }
}
