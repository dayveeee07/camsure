package com.camsure.profiler.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.View

object HudColors {
    const val GLASS = 0xB80D1016.toInt()
    const val GLASS_ELEVATED = 0xCC0D1016.toInt()
    const val BORDER = 0x33FFFFFF
    const val AMBER = 0xFFF5B731.toInt()
    const val AMBER_FILL = 0x2BF5B731
    const val AMBER_BORDER = 0xCCF5B731.toInt()
    const val LIVE_RED = 0xFFFF3B30.toInt()
    const val LIVE_GREEN = 0xFF34C759.toInt()
    const val MUTED_LABEL = 0xFFA6B3C4.toInt()
    const val SUBTLE_GRAY = 0xFF8E99A8.toInt()
}

fun hudPill(
    density: Float,
    fill: Int = HudColors.GLASS,
    stroke: Int = HudColors.BORDER,
    radiusDp: Float = 16f
): GradientDrawable = GradientDrawable().apply {
    setColor(fill)
    setStroke((1f * density).toInt().coerceAtLeast(1), stroke)
    cornerRadius = radiusDp * density
}

fun hudIconBackground(density: Float, active: Boolean = false): GradientDrawable = hudPill(
    density = density,
    fill = if (active) HudColors.AMBER_FILL else HudColors.GLASS,
    stroke = if (active) HudColors.AMBER_BORDER else HudColors.BORDER,
    radiusDp = 24f
)

fun hudToolChipBackground(density: Float, active: Boolean): GradientDrawable = hudPill(
    density = density,
    fill = if (active) HudColors.AMBER_FILL else 0x1AFFFFFF,
    stroke = if (active) HudColors.AMBER_BORDER else 0x26FFFFFF,
    radiusDp = 10f
)

fun hudParamPillBackground(density: Float, active: Boolean): GradientDrawable = hudPill(
    density = density,
    fill = if (active) 0xCC241C0A.toInt() else HudColors.GLASS,
    stroke = if (active) HudColors.AMBER_BORDER else HudColors.BORDER,
    radiusDp = 12f
)

fun statusDotDrawable(density: Float, color: Int): GradientDrawable = GradientDrawable().apply {
    shape = GradientDrawable.OVAL
    setColor(color)
    val size = (7f * density).toInt().coerceAtLeast(5)
    setSize(size, size)
}

/**
 * Circular cinema broadcast shutter/stop button.
 */
class BroadcastShutterButton(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    var streaming: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = HudColors.LIVE_RED
        style = Paint.Style.FILL
    }
    private val backdropPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x7A000000
        style = Paint.Style.FILL
    }
    private val squareRect = RectF()

    init {
        isClickable = true
        isFocusable = true
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else 0.45f
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> animate().scaleX(0.92f).scaleY(0.92f).setDuration(80L).start()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> animate().scaleX(1f).scaleY(1f).setDuration(100L).start()
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val cx = width / 2f
        val cy = height / 2f
        val outerR = minOf(cx, cy) - 3f * density
        if (outerR <= 4f * density) return

        canvas.drawCircle(cx, cy, outerR, backdropPaint)
        canvas.drawCircle(cx, cy, outerR, ringPaint)

        val innerR = (outerR - 5.5f * density).coerceAtLeast(4f * density)
        if (streaming) {
            val half = innerR * 0.62f
            squareRect.set(cx - half, cy - half, cx + half, cy + half)
            canvas.drawRoundRect(squareRect, 4f * density, 4f * density, fillPaint)
        } else {
            canvas.drawCircle(cx, cy, innerR, fillPaint)
        }
    }
}
