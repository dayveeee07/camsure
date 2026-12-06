package com.camsure.profiler.control

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

data class SmoothZoomCommand(
    val targetZoom: Float,
    val durationMs: Int
)

fun parseSmoothZoomCommand(raw: String): SmoothZoomCommand? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val sep = trimmed.indexOf('|')
    val ratioToken = if (sep >= 0) trimmed.substring(0, sep).trim() else trimmed
    val durationToken = if (sep >= 0) trimmed.substring(sep + 1).trim() else null
    val targetZoom = ratioToken.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f } ?: return null
    val durationMs = if (durationToken.isNullOrEmpty()) {
        0
    } else {
        durationToken.toIntOrNull()?.coerceIn(0, 10_000) ?: return null
    }
    return SmoothZoomCommand(targetZoom, durationMs)
}

/**
 * Computes smoothstep-eased logarithmic zoom ratios so optical/digital push-ins and pull-outs
 * change at a visually steady pace on the Camera2 handler without flooding Wi-Fi/TCP control.
 */
class SmoothZoomController {
    private var startZoom = 1f
    private var targetZoom = 1f
    private var startNs = 0L
    private var durationNs = 0L

    @Volatile
    var isActive: Boolean = false
        private set

    @Synchronized
    fun start(fromZoom: Float, targetZoom: Float, startNs: Long, durationMs: Int) {
        val safeFrom = if (fromZoom.isFinite() && fromZoom > 0f) fromZoom else 1f
        val safeTarget = if (targetZoom.isFinite() && targetZoom > 0f) targetZoom else safeFrom
        this.startZoom = safeFrom
        this.targetZoom = safeTarget
        this.startNs = startNs
        this.durationNs = durationMs.coerceIn(0, 10_000).toLong() * 1_000_000L
        this.isActive = this.durationNs > 0L && abs(safeTarget - safeFrom) >= 0.0005f
    }

    @Synchronized
    fun cancel() {
        isActive = false
    }

    @Synchronized
    fun sample(nowNs: Long): Pair<Float, Boolean> {
        if (!isActive || durationNs <= 0L || abs(targetZoom - startZoom) < 0.0005f) {
            isActive = false
            return targetZoom to true
        }
        val elapsedNs = (nowNs - startNs).coerceAtLeast(0L)
        if (elapsedNs >= durationNs) {
            isActive = false
            return targetZoom to true
        }
        val t = elapsedNs.toDouble() / durationNs.toDouble()
        val u = t * t * (3.0 - 2.0 * t)
        val logRatio = ln(startZoom.toDouble()) + u * (ln(targetZoom.toDouble()) - ln(startZoom.toDouble()))
        val ratio = exp(logRatio).toFloat()
        return ratio to false
    }
}
