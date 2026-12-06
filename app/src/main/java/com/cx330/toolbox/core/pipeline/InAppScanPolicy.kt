package com.cx330.toolbox.core.pipeline

/**
 * App 内广告扫描节奏：命中后回到 500ms；连续未命中逐步退避到 5s，降低耗电。
 *
 * 纯逻辑，便于 JVM 单测；当前只按连续未命中退避，屏幕熄灭/锁屏判断尚未接入。
 */
object InAppScanPolicy {

    const val BASE_INTERVAL_MS = 500L
    const val MAX_INTERVAL_MS = 5_000L

    /** 连续未命中次数 -> 下一次扫描间隔。0 次=500ms，1次=1s，2次=2s，3次=4s，4次及以上=5s。 */
    fun nextIntervalMs(consecutiveMisses: Int): Long {
        if (consecutiveMisses <= 0) return BASE_INTERVAL_MS
        var interval = BASE_INTERVAL_MS
        repeat(consecutiveMisses.coerceAtMost(4)) {
            interval = (interval * 2).coerceAtMost(MAX_INTERVAL_MS)
        }
        return interval
    }
}
