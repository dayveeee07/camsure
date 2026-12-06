package com.camsure.profiler.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.camsure.profiler.PreviewGeometry

enum class FramingGridMode(val id: String, val label: String) {
    OFF("off", "Off"),
    THIRDS("thirds", "Rule of thirds"),
    THIRDS_AND_SAFE("thirds_safe", "Thirds + lyrics safe area");

    companion object {
        fun fromId(id: String?): FramingGridMode = entries.firstOrNull { it.id == id } ?: OFF
    }
}

/**
 * Display-only framing guide aligned with the stream viewport.
 * Never consumes touch events or interacts with Camera2/MediaCodec.
 */
class FramingOverlayView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private var frame: PreviewGeometry.Frame? = null
    private var gridMode: FramingGridMode = FramingGridMode.OFF

    private val shadowLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(110, 0, 0, 0)
        strokeWidth = 2.5f * density
        style = Paint.Style.STROKE
    }
    private val gridLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(120, 255, 255, 255)
        strokeWidth = 1.1f * density
        style = Paint.Style.STROKE
    }
    private val safeLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(140, 255, 224, 130)
        strokeWidth = 1.2f * density
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 5f * density), 0f)
    }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun updateFrame(value: PreviewGeometry.Frame?) {
        if (frame == value) return
        frame = value
        invalidate()
    }

    fun updateGrid(mode: FramingGridMode) {
        if (gridMode == mode) return
        gridMode = mode
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0 || gridMode == FramingGridMode.OFF) return
        val rect = frame?.let {
            RectF(
                it.left.coerceIn(0f, width.toFloat()),
                it.top.coerceIn(0f, height.toFloat()),
                it.right.coerceIn(0f, width.toFloat()),
                it.bottom.coerceIn(0f, height.toFloat())
            )
        } ?: RectF(0f, 0f, width.toFloat(), height.toFloat())
        if (rect.width() <= 1f || rect.height() <= 1f) return
        drawGrid(canvas, rect)
    }

    private fun drawGrid(canvas: Canvas, r: RectF) {
        val x1 = r.left + r.width() / 3f
        val x2 = r.left + r.width() * 2f / 3f
        val y1 = r.top + r.height() / 3f
        val y2 = r.top + r.height() * 2f / 3f

        for (paint in arrayOf(shadowLinePaint, gridLinePaint)) {
            canvas.drawLine(x1, r.top, x1, r.bottom, paint)
            canvas.drawLine(x2, r.top, x2, r.bottom, paint)
            canvas.drawLine(r.left, y1, r.right, y1, paint)
            canvas.drawLine(r.left, y2, r.right, y2, paint)

            val cx = r.centerX()
            val cy = r.centerY()
            val arm = 10f * density
            canvas.drawLine(cx - arm, cy, cx + arm, cy, paint)
            canvas.drawLine(cx, cy - arm, cx, cy + arm, paint)
        }

        if (gridMode == FramingGridMode.THIRDS_AND_SAFE) {
            val insetX = r.width() * 0.05f
            val insetY = r.height() * 0.05f
            canvas.drawRect(r.left + insetX, r.top + insetY, r.right - insetX, r.bottom - insetY, safeLinePaint)
            val lowerThirdY = r.bottom - r.height() * 0.18f
            canvas.drawLine(r.left + insetX, lowerThirdY, r.right - insetX, lowerThirdY, safeLinePaint)
        }
    }
}

/**
 * Compact display-only live audio peak & clip pill for the bottom HUD bar.
 */
class AudioMeterPillView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private var audioLevel: Float? = null
    private var audioClipped = false

    private val meterBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = HudColors.GLASS
        style = Paint.Style.FILL
    }
    private val meterBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = HudColors.BORDER
        strokeWidth = 1f * density
        style = Paint.Style.STROKE
    }
    private val meterTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(70, 255, 255, 255)
        style = Paint.Style.FILL
    }
    private val meterFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val meterLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 10f * density
        isFakeBoldText = true
    }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun isActive(): Boolean = audioLevel != null

    fun updateAudioMeter(level: Float?, clipped: Boolean) {
        val normalized = level?.coerceIn(0f, 1f)
        if (audioLevel == normalized && audioClipped == clipped) return
        audioLevel = normalized
        audioClipped = clipped
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val level = audioLevel ?: return
        if (width <= 40f * density || height <= 12f * density) return

        val strokeHalf = meterBorderPaint.strokeWidth / 2f
        val rect = RectF(strokeHalf, strokeHalf, width - strokeHalf, height - strokeHalf)
        val corner = rect.height() / 2f
        canvas.drawRoundRect(rect, corner, corner, meterBgPaint)
        canvas.drawRoundRect(rect, corner, corner, meterBorderPaint)

        val fm = meterLabelPaint.fontMetrics
        val textBaseline = height / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText("MIC", 10f * density, textBaseline, meterLabelPaint)

        val barLeft = 34f * density
        val barRight = (width - 18f * density).coerceAtLeast(barLeft + 8f * density)
        val barHalfH = 3.5f * density
        val cy = height / 2f
        canvas.drawRoundRect(barLeft, cy - barHalfH, barRight, cy + barHalfH, barHalfH, barHalfH, meterTrackPaint)

        val fillWidth = (barRight - barLeft) * level
        if (fillWidth > 0.5f) {
            meterFillPaint.color = when {
                level >= 0.92f -> Color.rgb(255, 69, 58)
                level >= 0.70f -> Color.rgb(255, 214, 10)
                else -> Color.rgb(48, 209, 88)
            }
            canvas.drawRoundRect(barLeft, cy - barHalfH, barLeft + fillWidth, cy + barHalfH, barHalfH, barHalfH, meterFillPaint)
        }

        meterFillPaint.color = if (audioClipped) Color.rgb(255, 69, 58) else Color.argb(90, 255, 255, 255)
        canvas.drawCircle(width - 10f * density, cy, 3.5f * density, meterFillPaint)
    }
}
