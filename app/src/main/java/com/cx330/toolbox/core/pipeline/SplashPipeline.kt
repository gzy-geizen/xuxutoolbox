package com.cx330.toolbox.core.pipeline

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.cx330.toolbox.core.click.ClickExecutor
import com.cx330.toolbox.core.debug.Diagnostics
import com.cx330.toolbox.core.debug.Hit
import com.cx330.toolbox.core.debug.RecentHits
import com.cx330.toolbox.core.gate.DangerousNodePolicy
import com.cx330.toolbox.core.gkd.GkdEngine
import com.cx330.toolbox.core.gkd.toGuard
import com.cx330.toolbox.core.gkd.toRuleAction
import com.cx330.toolbox.core.gate.SafetyGate
import com.cx330.toolbox.core.module.CxEvent
import com.cx330.toolbox.core.module.ModuleDecision
import com.cx330.toolbox.core.module.ModuleManager
import com.cx330.toolbox.core.module.SkipSplashModule
import com.cx330.toolbox.core.rule.Candidate
import com.cx330.toolbox.core.rule.Guard
import com.cx330.toolbox.core.rule.WindowContext
import com.cx330.toolbox.core.snapshot.Bounds
import com.cx330.toolbox.core.snapshot.NodeSnapshot
import com.cx330.toolbox.core.snapshot.SnapshotCollector
import com.cx330.toolbox.data.ConfigSnapshot
import com.cx330.toolbox.data.ConfigStore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 事件 → 快照 → 模块决策 → 安全闸 →（dry-run 记录 / 真点击）。
 *
 * 事件回调本身只做轻量过滤并立刻返回；快照与匹配在协程里做，
 * 其中「模块决策」被切到 Dispatchers.Default，避免占用主线程。
 */
class SplashPipeline(
    private val service: AccessibilityService,
    private val moduleManagerProvider: () -> ModuleManager?,
    private val gkdInAppProvider: () -> GkdEngine? = { null },
) {

    // 注意：这里必须是 Dispatchers.Main（非 immediate）。
    // 用 immediate 会让协程体在 onAccessibilityEvent 内同步执行（含快照遍历），
    // 事件密集时会把主线程压住，系统会出现 "wait for adding window timeout" 并停止派发事件。
    private val collector = SnapshotCollector(maxNodes = 400, maxDepth = 20, budgetMs = 60L)
    /** 内广专用：给树尾/深层弹窗更大预算，避免 60ms 截断。 */
    private val inAppCollector = SnapshotCollector(maxNodes = 600, maxDepth = 30, budgetMs = 150L)
    /** 内广树被预算截断时的深度重试。 */
    private val inAppDeepCollector = SnapshotCollector(maxNodes = 1000, maxDepth = 40, budgetMs = 300L)
    private val gate = SafetyGate(perWindowMax = 5)
    private val executor = ClickExecutor()
    private val configStore = ConfigStore(service)
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, throwable ->
            // 任何未捕获异常（节点失效、手势失败等）只记日志，不能把进程打崩。
            Log.e(DEBUG_TAG, "pipeline coroutine failed", throwable)
        },
    )
    private val lastHandledAt = HashMap<Int, Long>()

    private val processing = AtomicBoolean(false)
    private val lastSnapshotAt = AtomicLong(0L)
    private val lastInAppScanAt = AtomicLong(0L)
    private val inAppTrailingPackages: MutableSet<String> =
        java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())

    private var lastPackage: String? = null
    private var lastPackageAt = 0L
    private var sessionEpoch = 0L
    private var inAppMissStreak = 0
    private var inAppScanIntervalMs = INAPP_SCAN_INTERVAL_MS
    private var lastScannedActivity: String? = null
    private var lastForegroundPackage: String? = null
    /** 最近一次 WINDOW_STATE_CHANGED 的 Activity 名；内容事件不携带时用它兜底。 */
    private var lastActivityName: String? = null

    /**
     * 桌面/启动器不处理（它们不是「App 开屏广告」）。
     * 注意：PackageManager 查询很慢（实测首次可达 500ms），绝不能放在事件处理路径上；
     * 这里先用常见桌面兜底，再在 IO 线程补全。
     */
    @Volatile
    private var launcherPackages: Set<String> = CommonLaunchers.PACKAGES

    init {
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                val queried = service.packageManager.queryIntentActivities(intent, 0)
                    .mapNotNull { it.activityInfo?.packageName }
                    .toSet()
                launcherPackages = queried + CommonLaunchers.PACKAGES
            }
        }
    }

    /** WSC 的 className 不一定是 Activity（可能是 FrameLayout/Fragment）；只接受像 Activity 的类名，避免污染规则过滤。 */
    internal fun isLikelyActivityName(name: String?): Boolean {
        if (name == null || !name.contains('.')) return false
        if (name.startsWith("android.") || name.startsWith("androidx.")) return false
        if (name.endsWith("Fragment")) return false
        return name.contains("Activity") || name.contains("Screen")
    }

    fun onEvent(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString() ?: return

        val now = SystemClock.uptimeMillis()
        if (event.eventType !in PROCESSABLE_EVENTS) return

        // 前台包变化（含桌面、状态栏、本工具箱自身）都算一次新会话：
        // A→桌面→A 也要重新计次；否则 app 重置类规则在 warm 回前台后不生效。
        var foregroundChanged = false
        if (pkg != lastForegroundPackage) {
            lastForegroundPackage = pkg
            lastActivityName = null
            sessionEpoch += 1
            foregroundChanged = true
        }
        if (pkg == service.packageName || pkg.startsWith("com.android.systemui")) return
        if (pkg in launcherPackages) return

        var newApp = false
        if (foregroundChanged || pkg != lastPackage) {
            lastPackage = pkg
            lastPackageAt = now
            newApp = true
        }
        val eventType = event.eventType
        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val rawActivity = event.className?.toString()
            if (isLikelyActivityName(rawActivity)) lastActivityName = rawActivity
        }
        val activityName = lastActivityName
        if (activityName != lastScannedActivity) {
            lastScannedActivity = activityName
            inAppMissStreak = 0
            inAppScanIntervalMs = INAPP_SCAN_INTERVAL_MS
        }

        val config = configStore.snapshot()
        if (!config.enabled) return
        if (config.pausedUntil > System.currentTimeMillis()) return
        // 安全排除名单（支付/输入法/系统设置）与用户在应用列表里手动关掉的 App
        if (pkg in config.excludedPackages || pkg in config.disabledPackages) return

        val launchAge = now - lastPackageAt
        val inAppEngine = gkdInAppProvider()
        val inAppConfigured = canScanInApp(pkg, config) &&
            inAppEngine != null &&
            inAppEngine.hasRuleFor(pkg)
        val inAppEligible = inAppConfigured && now - lastInAppScanAt.get() >= inAppScanIntervalMs
        if (launchAge > config.maxLaunchAgeMs && !inAppConfigured) return
        // 内广事件被节流丢掉时，安排一次尾沿扫描；静态暂停页只发一次事件，不补扫就永久漏。
        if (launchAge > config.maxLaunchAgeMs && !inAppEligible) {
            scheduleTrailingInApp(pkg, event.windowId)
            return
        }

        val windowId = event.windowId
        val last = lastHandledAt[windowId] ?: 0L
        if (now - last < WINDOW_THROTTLE_MS) {
            if (inAppConfigured) scheduleTrailingInApp(pkg, windowId)
            return
        }
        lastHandledAt[windowId] = now

        // 再加一道全局节流：同一时间只允许一个快照/匹配在跑。
        if (now - lastSnapshotAt.get() < GLOBAL_SNAPSHOT_INTERVAL_MS) {
            if (inAppConfigured) scheduleTrailingInApp(pkg, windowId)
            return
        }
        if (!processing.compareAndSet(false, true)) {
            if (inAppConfigured) scheduleTrailingInApp(pkg, windowId)
            return
        }
        lastSnapshotAt.set(now)
        val inSplashWindow = launchAge <= config.maxLaunchAgeMs
        if (!inSplashWindow) lastInAppScanAt.set(now)
        scope.launch {
            try {
                if (inSplashWindow) {
                    handle(pkg, windowId, launchAge, eventType, activityName, config, sessionEpoch)
                } else if (inAppEngine != null) {
                    updateInAppBackoff(
                        handleInApp(pkg, windowId, activityName, config, inAppEngine, sessionEpoch),
                    )
                }
            } finally {
                processing.set(false)
            }
        }
        if (!inSplashWindow) return

        // 新 App 进来后，广告可能在窗口切换后几百毫秒才绘制出来。
        // 只靠事件回调容易漏（首次窗口常指向转场窗口），所以在 8 秒窗口内做有限次探测。
        if (newApp) {
            val probeConfig = config
            val probeWindowId = windowId
            val probePkg = pkg
            scope.launch {
                repeat(PROBE_TIMES) { index ->
                    delay(PROBE_INTERVAL_MS)
                    val age = SystemClock.uptimeMillis() - lastPackageAt
                    if (age > probeConfig.maxLaunchAgeMs) return@launch
                    if (lastPackage != probePkg) return@launch
                    if (!processing.compareAndSet(false, true)) return@repeat
                    try {
                        // 关键字快搜只能看到 text/desc 里带「跳过/关闭」的节点；
                        // 12306、迅雷这类整屏图片广告的命中条件在 contentDescription/区域上，
                        // 因此每隔 3 次探测做一次完整快照（约 150ms 一次），保证广告一出现就能命中。
                        val deepProbe = index % 3 == 0
                        if (handle(probePkg, probeWindowId, age, eventType, lastActivityName, probeConfig, sessionEpoch, deep = deepProbe)) {
                            // 已经命中并处理过，不再继续探测，避免同一次启动反复扫描耗电。
                            return@launch
                        }
                    } finally {
                        processing.set(false)
                    }
                }
            }
        }
    }

    private fun nodeKeyOf(node: com.cx330.toolbox.core.snapshot.NodeSnapshot): String =
        node.viewId + "|" + node.text + "|" + node.bounds

    /** activity 未知时只允许“像广告关闭按钮”的目标，避免跨页面误点。 */
    private fun isAdCloseLike(node: com.cx330.toolbox.core.snapshot.NodeSnapshot): Boolean {
        val words = arrayOf("关闭", "跳过", "close", "×", "✕")
        val candidates = sequence {
            yield(node)
            yieldAll(node.children)
        }
        return candidates.any { item ->
            val fields = listOfNotNull(item.text, item.contentDescription, item.viewId)
            fields.any { field -> words.any { word -> field.contains(word, ignoreCase = true) } }
        }
    }

    /** 统一的安全闸 + 执行 + 日志 + 统计入口，开屏与内广共用。 */
    private suspend fun dispatchCandidate(
        pkg: String,
        windowId: Int,
        candidate: Candidate,
        moduleId: String,
        config: ConfigSnapshot,
        groupName: String? = null,
    ): Boolean {
        val node = candidate.node
        val nodeKey = nodeKeyOf(node)
        val gateDecision = gate.check(
            windowId = windowId,
            nodeKey = nodeKey,
            packageName = pkg,
            excludedPackages = config.excludedPackages,
            guard = candidate.guard,
        )
        Log.d(
            DEBUG_TAG,
            "candidate module=" + moduleId + " rule=" + candidate.ruleId + " pkg=" + pkg +
                " node='" + node.text + "' gated=" + gateDecision.reason,
        )
        if (!gateDecision.allowed) {
            Diagnostics.onGated(pkg, candidate.ruleId, gateDecision.reason)
            if (moduleId == "in_app") Diagnostics.onInAppGated(pkg, candidate.ruleId, gateDecision.reason)
            return false
        }
        val result = executor.execute(service, candidate, pkg)
        val groupPart = if (groupName != null) " group=" + groupName else ""
        Log.i(
            ACTION_TAG,
            "module=" + moduleId + " rule=" + candidate.ruleId + " pkg=" + pkg + groupPart +
                " node='" + node.text + "' viewId=" + node.viewId + " cls=" + node.className +
                " desc=" + node.contentDescription + " bounds=" + node.bounds +
                " action=" + candidate.action.type + " result=" + result,
        )
        Diagnostics.onAction(packageName = pkg, ruleId = candidate.ruleId, nodeText = node.text, result = result)
        val succeeded = isSuccessfulResult(result)
        if (succeeded) gate.record(windowId, nodeKey)
        RecentHits.add(
            Hit(
                timeMs = System.currentTimeMillis(),
                packageName = pkg,
                ruleId = candidate.ruleId,
                nodeText = node.text,
                bounds = node.bounds.toString(),
                action = candidate.action.type,
                result = result,
            ),
        )
        return succeeded
    }

    /** 内广是否允许扫描（正常路径/尾沿补扫/服务重连共用；模块关闭时一律不扫）。 */
    private fun canScanInApp(pkg: String, config: ConfigSnapshot): Boolean =
        config.enabled &&
            config.inAppAdsEnabled &&
            (moduleManagerProvider()?.isEnabled(SkipSplashModule.ID) ?: true) &&
            pkg !in config.inAppDisabledPackages &&
            config.enabledInAppCategories.isNotEmpty()

    private fun updateInAppBackoff(acted: Boolean) {
        if (acted) {
            inAppMissStreak = 0
            inAppScanIntervalMs = INAPP_SCAN_INTERVAL_MS
        } else {
            inAppMissStreak++
            inAppScanIntervalMs = InAppScanPolicy.nextIntervalMs(inAppMissStreak)
        }
    }

    /** 内广被 500ms 节流/并发挡掉时的尾沿补扫；静态暂停页只有一次事件，必须补。 */
    private fun scheduleTrailingInApp(pkg: String, fallbackWindowId: Int) {
        if (!inAppTrailingPackages.add(pkg)) return
        scope.launch {
            try {
                delay(INAPP_TRAILING_DELAY_MS)
                val root = service.rootInActiveWindow ?: return@launch
                if (root.packageName?.toString() != pkg) return@launch
                val config = configStore.snapshot()
                if (!canScanInApp(pkg, config)) return@launch
                if (config.pausedUntil > System.currentTimeMillis()) return@launch
                if (SystemClock.uptimeMillis() - lastPackageAt <= config.maxLaunchAgeMs) return@launch
                val engine = gkdInAppProvider() ?: return@launch
                if (!engine.hasRuleFor(pkg)) return@launch
                var acquired = false
                var attempt = 0
                while (attempt < 5 && !acquired) {
                    if (processing.compareAndSet(false, true)) {
                        acquired = true
                    } else {
                        delay(300L)
                        attempt++
                    }
                }
                if (!acquired) return@launch
                lastInAppScanAt.set(SystemClock.uptimeMillis())
                try {
                    updateInAppBackoff(
                        handleInApp(
                            pkg,
                            root.windowId.takeIf { it != 0 } ?: fallbackWindowId,
                            lastActivityName,
                            config,
                            engine,
                            sessionEpoch,
                        ),
                    )
                } finally {
                    processing.set(false)
                }
            } finally {
                inAppTrailingPackages.remove(pkg)
            }
        }
    }

    /** 服务重连后补扫一次：广告可能已经在屏上，不会再有新事件。 */
    fun scanCurrentAppSoon() {
        scope.launch {
            delay(400L)
            val root = service.rootInActiveWindow ?: return@launch
            val pkg = root.packageName?.toString() ?: return@launch
            scheduleTrailingInApp(pkg, root.windowId)
        }
    }

    /** App 内广告：事件驱动 + 500ms 节流地匹配 gkd-inapp 规则。 */
    private suspend fun handleInApp(
        pkg: String,
        windowId: Int,
        activityName: String?,
        config: ConfigSnapshot,
        engine: GkdEngine,
        sessionEpoch: Long,
    ): Boolean {
        val root = service.rootInActiveWindow ?: return false
        if (root.packageName?.toString() != pkg) return false
        var snapshot = inAppCollector.collect(root)
        if (snapshot.truncated) snapshot = inAppDeepCollector.collect(root)
        val tree = snapshot.root ?: return false
        Diagnostics.onInAppScan()
        Log.i(
            DEBUG_TAG,
            "inapp scan pkg=" + pkg + " act=" + activityName + " nodes=" + snapshot.nodeCount +
                " truncated=" + snapshot.truncated + " elapsed=" + snapshot.elapsedMs + "ms",
        )
        val hits = withContext(Dispatchers.Default) {
            engine.matchCandidates(
                packageName = pkg,
                activityName = activityName,
                root = tree,
                screenBounds = tree.bounds,
                nowMs = SystemClock.uptimeMillis(),
                appEpoch = sessionEpoch,
                allowedCategories = config.enabledInAppCategories,
                blockedRuleIds = config.blockedRuleIds,
                allowUnknownActivity = true,
            )
        }
        if (hits.isEmpty()) {
            Diagnostics.onInAppNoHit(pkg, snapshot.nodeCount)
            Log.i(
                DEBUG_TAG,
                "inapp no_hit pkg=" + pkg + " nodes=" + snapshot.nodeCount +
                    " truncated=" + snapshot.truncated + " elapsed=" + snapshot.elapsedMs + "ms",
            )
            return false
        }
        Log.i(DEBUG_TAG, "inapp hits pkg=" + pkg + " rules=" + hits.map { it.ruleId })
        for (hit in hits) {
            if (activityName == null && !isAdCloseLike(hit.node)) {
                Diagnostics.onInAppGated(pkg, hit.ruleId, "unknown_activity_unsafe")
                Log.i(
                    DEBUG_TAG,
                    "inapp unknown_activity_skip rule=" + hit.ruleId + " node='" + hit.node.text + "'",
                )
                continue
            }
            val unsafe = DangerousNodePolicy.reason(hit.node)
            if (unsafe != null) {
                Diagnostics.onGated(pkg, hit.ruleId, "unsafe_node")
                Diagnostics.onInAppGated(pkg, hit.ruleId, "unsafe_node")
                Log.w(
                    ACTION_TAG,
                    "inapp blocked unsafe rule=" + hit.ruleId + " word=" + unsafe +
                        " node='" + hit.node.text + "'",
                )
                continue
            }
            val action = hit.toRuleAction() ?: continue
            val candidate = Candidate(
                ruleId = hit.ruleId,
                priority = 300,
                node = hit.node,
                action = action,
                guard = hit.toGuard(maxPerWindow = 5),
            )
            if (dispatchCandidate(pkg, windowId, candidate, "in_app", config, hit.groupName)) {
                engine.commit(hit, SystemClock.uptimeMillis())
                Diagnostics.onInAppHit(pkg, hit.ruleId)
                return true
            }
        }
        return false
    }

    private suspend fun handle(
        pkg: String,
        windowId: Int,
        launchAge: Long,
        eventType: Int,
        activityName: String?,
        config: ConfigSnapshot,
        sessionEpoch: Long = 0L,
        deep: Boolean = true,
    ): Boolean {
        val manager = moduleManagerProvider() ?: return false
        val root = activeWindowRoot() ?: return false
        // 关键校验：当前活动窗口必须属于事件里的包名。
        // 转场/探测期间可能拿到别的 App 的窗口，若不校验会把 A 的按钮记到 B 头上。
        val rootPackage = root.packageName?.toString()
        if (rootPackage != pkg) return false
        val context = buildContext(pkg, launchAge, root, activityName)
        val event = CxEvent(eventType, windowId, pkg, launchAge, sessionEpoch, config.blockedRuleIds)

        // 快路径：按关键字定向搜节点。冷启动时目标 App 主线程很忙，
        // 全树遍历会被预算截断（nodes=1 truncated=true），定向搜索更可靠。
        var decisions = findDecisionsByKeyword(root, pkg, context, event, manager)
        // 快路径只看到带关键字文本的节点，看不到整屏图片广告的 desc/面积条件。
        // 若该包有 App 专属规则，而快路径只命中通用规则，就必须走完整快照，
        // 否则通用「跳过」会抢在专属规则之前误点（H6）。
        val appRuleExists = manager.hasAppRule(pkg)
        val fastPathSafe = FastPathPolicy.canUse(decisions, appRuleExists)
        if (!fastPathSafe) {
            if (!deep) return false
            decisions = emptyList()
            val snapshot = collector.collect(root)
            val tree = snapshot.root ?: return false
            decisions = withContext(Dispatchers.Default) { manager.decide(event, context, tree) }
            if (decisions.isEmpty()) {
                Diagnostics.onNoCandidate()
                val hints = tree.flatten().mapNotNull { it.text }
                    .filter { text -> text.contains("跳过") || text.contains("关闭") || text == "×" }
                    .take(3)
                    .toList()
                Log.d(
                    DEBUG_TAG,
                    "no_candidate pkg=$pkg nodes=${snapshot.nodeCount} truncated=${snapshot.truncated} " +
                        "full=${context.isFullscreen} ime=${context.imeVisible} age=$launchAge hints=$hints",
                )
            }
        }
        if (decisions.isEmpty()) return false

        for (decision in decisions) {
            if (DangerousNodePolicy.isDangerous(decision.node)) {
                Diagnostics.onGated(pkg, decision.ruleId, "unsafe_node")
                Log.w(
                    ACTION_TAG,
                    "blocked unsafe node rule=" + decision.ruleId + " pkg=" + pkg +
                        " text='" + decision.node.text + "' desc='" + decision.node.contentDescription +
                        "' viewId=" + decision.node.viewId,
                )
                continue
            }
            val candidate = Candidate(
                ruleId = decision.ruleId,
                priority = decision.priority,
                node = decision.node,
                action = decision.action,
                guard = decision.guard,
            )
            if (dispatchCandidate(pkg, windowId, candidate, decision.moduleId, config)) {
                decision.onExecuted?.invoke()
                return true
            }
        }
        return false
    }

    /** 按关键字定向搜索，构造合成树交给模块决策。 */
    private fun findDecisionsByKeyword(
        root: AccessibilityNodeInfo,
        pkg: String,
        context: WindowContext,
        event: CxEvent,
        manager: ModuleManager,
    ): List<ModuleDecision> {
        val nodes = ArrayList<NodeSnapshot>()
        for (keyword in KEYWORDS) {
            val found = root.findAccessibilityNodeInfosByText(keyword).orEmpty()
            for (node in found) {
                val snapshot = SnapshotCollector.snapshotOf(node)
                val duplicated = nodes.any {
                    it.viewId == snapshot.viewId &&
                        it.text == snapshot.text &&
                        it.bounds == snapshot.bounds
                }
                if (!duplicated) nodes += snapshot
            }
            if (nodes.size >= 20) break
        }
        if (nodes.isEmpty()) return emptyList()

        val metrics = service.resources.displayMetrics
        val syntheticRoot = NodeSnapshot(
            packageName = pkg,
            bounds = Bounds(0, 0, metrics.widthPixels, metrics.heightPixels),
            depth = 0,
            children = nodes,
        )
        return manager.decide(event, context, syntheticRoot)
    }

    /** 取当前活动的应用窗口根节点；rootInActiveWindow 在转场时可能指向系统窗口。 */
    private fun activeWindowRoot(): AccessibilityNodeInfo? {
        val windows = service.windows
        if (windows != null) {
            windows
                .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive }
                .maxByOrNull { it.layer }
                ?.root
                ?.let { return it }
        }
        return service.rootInActiveWindow
    }

    private fun buildContext(
        pkg: String,
        launchAge: Long,
        root: AccessibilityNodeInfo,
        activityName: String?,
    ): WindowContext {
        val metrics = service.resources.displayMetrics
        val rect = Rect().also { root.getBoundsInScreen(it) }
        val fullscreen = rect.width() >= metrics.widthPixels * 0.9 &&
            rect.height() >= metrics.heightPixels * 0.9
        val imeVisible = service.windows?.any {
            it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD
        } ?: false
        return WindowContext(
            packageName = pkg,
            activityName = activityName,
            isFullscreen = fullscreen,
            imeVisible = imeVisible,
            launchAgeMs = launchAge,
            densityDpi = metrics.densityDpi,
        )
    }

    /** 服务解绑/销毁时取消协程，避免断开后还有探测/点击在跑。 */
    fun close() {
        scope.cancel()
    }

    companion object {
        const val ACTION_TAG = "CX330_ACTION"
        const val DEBUG_TAG = "CX330_DEBUG"
        private const val WINDOW_THROTTLE_MS = 20L
        private const val GLOBAL_SNAPSHOT_INTERVAL_MS = 30L
        private const val PROBE_TIMES = 130
        internal fun isSuccessfulResult(result: String): Boolean =
            result == "clicked" || result == "gesture" || result == "tap_point" || result == "back"

        private const val INAPP_SCAN_INTERVAL_MS = InAppScanPolicy.BASE_INTERVAL_MS
        private const val INAPP_TRAILING_DELAY_MS = 600L
        private const val PROBE_INTERVAL_MS = 60L
        private val PROCESSABLE_EVENTS = setOf(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
        )
        private val KEYWORDS = listOf("跳过", "关闭", "skip", "×", "✕")
    }
}

/**
 * 「最近命中」写入策略（纯逻辑，不碰 Android，可在 JVM 单测里锁住）。
 *
 * 只有真正放行的动作才写入 [RecentHits]；
 * 被安全闸拦截的命中只进 `Diagnostics.onGated`，不写入这里。
 */
internal fun recentHitFor(gateAllowed: Boolean, build: () -> Hit): Hit? =
    if (gateAllowed) build() else null

private object CommonLaunchers {
    val PACKAGES: Set<String> = setOf(
        "com.miui.home",
        "com.android.launcher",
        "com.android.launcher2",
        "com.android.launcher3",
        "com.google.android.apps.nexuslauncher",
        "com.huawei.android.launcher",
        "com.oppo.launcher",
        "com.vivo.launcher",
        "com.bbk.launcher2",
    )
}