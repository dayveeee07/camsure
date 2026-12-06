package com.camsure.profiler.phase3

import kotlin.math.roundToInt

/**
 * Live MediaCodec bitrate adaptation driven by receiver loss/NACK feedback and local socket stalls.
 * Steps down quickly during Wi-Fi congestion and recovers conservatively after clean intervals.
 */
internal class AdaptiveBitrateController(
    ceilingBpsInput: Int,
    private val minSupportedBps: Int,
    private val maxSupportedBps: Int
) {
    val ceilingBps: Int = ceilingBpsInput.coerceIn(minSupportedBps, maxSupportedBps)
    val floorBps: Int = minOf(
        ceilingBps,
        maxOf(minSupportedBps, maxOf(1_500_000, ceilingBps / 4))
    )
    var currentBps: Int = ceilingBps
        private set

    private var cooldownTicks = 0
    private var cleanTicks = 0

    fun onMetricsTick(
        lossPermille: Int,
        nackDelta: Long,
        kfDelta: Long,
        slowSendDelta: Long,
        queueDropDelta: Long
    ): Int? {
        val heavy = lossPermille >= 50 || slowSendDelta >= 3L || queueDropDelta > 0L
        val moderate = !heavy && (lossPermille in 15..49 || nackDelta >= 4L || kfDelta >= 2L)
        if (heavy || moderate) {
            cleanTicks = 0
            if (cooldownTicks > 0) {
                cooldownTicks--
                return null
            }
            val factor = if (heavy) 0.75 else 0.88
            val target = (currentBps * factor).roundToInt().coerceIn(floorBps, ceilingBps)
            cooldownTicks = 2
            return commitIfSignificant(target)
        }

        if (cooldownTicks > 0) cooldownTicks--
        val clean = lossPermille <= 2 && nackDelta <= 1L && slowSendDelta == 0L && kfDelta == 0L && queueDropDelta == 0L
        if (!clean) {
            cleanTicks = 0
            return null
        }

        if (currentBps >= ceilingBps) {
            cleanTicks = 0
            return null
        }

        cleanTicks++
        if (cleanTicks < 4) return null
        cleanTicks = 0
        val stepUp = maxOf(currentBps + 350_000, (currentBps * 1.10).roundToInt()).coerceIn(floorBps, ceilingBps)
        return commitIfSignificant(stepUp)
    }

    private fun commitIfSignificant(target: Int): Int? {
        if (target == currentBps) return null
        val diff = kotlin.math.abs(target - currentBps)
        if (diff < 100_000 && target != floorBps && target != ceilingBps) return null
        currentBps = target
        return target
    }
}
