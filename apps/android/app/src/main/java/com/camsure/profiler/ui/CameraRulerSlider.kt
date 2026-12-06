package com.camsure.profiler.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.widget.SeekBar
import kotlin.math.abs
import kotlin.math.roundToInt

/** Native range/accessibility semantics with a transparent, moving ruler. */
class CameraRulerSlider(context: Context) : SeekBar(context) {
    var vertical: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var labelForProgress: (Int) -> String = { it.toString() }
        set(value) { field = value; invalidate() }
    var onUserProgress: (Int) -> Unit = {}
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        textSize = 11f * resources.displayMetrics.scaledDensity
        setShadowLayer(2f * density, 0f, density, Color.BLACK)
    }
    private val indicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = HudColors.AMBER
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
        style = Paint.Style.FILL_AND_STROKE
        setShadowLayer(2f * density, 0f, density, Color.BLACK)
    }
    private var downX = 0f
    private var downProgress = 0
    private var dragged = false
    private val spacing get() = if (vertical) maxOf(48f * density,
        (height - 32f * density).coerceAtLeast(1f) / (max.toFloat() / step).coerceAtLeast(1f)) else 48f * density
    private fun verticalCenter(): Float {
        val inset = minOf(16f * density, height / 2f)
        val bottom = height - inset
        val lower = bottom - progress.toFloat() / step * spacing
        val upper = inset + (max - progress).toFloat() / step * spacing
        return (height / 2f).coerceIn(minOf(lower, upper), maxOf(lower, upper))
    }
    private val step get() = (max / 12).coerceAtLeast(1)

    init {
        background = null
        thumb = null
        progressDrawable = null
        minimumHeight = (64 * density).roundToInt()
        setPadding(0, 0, 0, 0)
        setOnSeekBarChangeListener(object : OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                invalidate()
                if (fromUser) onUserProgress(progress)
            }
            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {}
        })
    }

    override fun onDraw(canvas: Canvas) {
        if (vertical) { drawVertical(canvas); return }
        val center = width / 2f
        val major = step
        val radius = (width / spacing / 2).toInt() + 2
        val current = progress / major
        for (index in (current - radius)..(current + radius)) {
            val value = index * major
            if (value !in 0..max) continue
            val x = center + (value - progress).toFloat() / major * spacing
            paint.alpha = (255 * (1f - abs(x - center) / (width / 2f + spacing))).toInt().coerceIn(50, 255)
            paint.strokeWidth = 1.5f * density
            canvas.drawText(labelForProgress(value), x, 16f * density, paint)
            canvas.drawLine(x, 26f * density, x, 42f * density, paint)
            for (minor in 1..3) {
                val minorValue = value + major * minor / 4f
                if (minorValue > max) continue
                val minorX = x + spacing * minor / 4f
                canvas.drawLine(minorX, 34f * density, minorX, 42f * density, paint)
            }
        }
        indicatorPaint.alpha = if (isEnabled) 255 else 100
        canvas.drawLine(center, 22f * density, center, 52f * density, indicatorPaint)
        canvas.drawPath(Path().apply {
            moveTo(center, 50f * density)
            lineTo(center - 4f * density, 58f * density)
            lineTo(center + 4f * density, 58f * density)
            close()
        }, indicatorPaint)
    }

    private fun drawVertical(canvas: Canvas) {
        val center = verticalCenter()
        val axis = 18f * density
        val major = step
        val radius = (height / spacing).toInt() + 2
        val current = progress / major
        for (index in (current - radius)..(current + radius)) {
            val value = index * major
            if (value !in 0..max) continue
            val y = center - (value - progress).toFloat() / major * spacing
            paint.alpha = (255 * (1f - abs(y - center) / (height / 2f + spacing))).toInt().coerceIn(50, 255)
            paint.strokeWidth = 1.5f * density
            paint.textAlign = Paint.Align.LEFT
            canvas.drawText(labelForProgress(value), axis + 24f * density, y - (paint.ascent() + paint.descent()) / 2f, paint)
            canvas.drawLine(axis, y, axis + 16f * density, y, paint)
            for (minor in 1..3) {
                val minorValue = value + major * minor / 4f
                if (minorValue > max) continue
                val minorY = y - spacing * minor / 4f
                canvas.drawLine(axis, minorY, axis + 8f * density, minorY, paint)
            }
        }
        paint.textAlign = Paint.Align.CENTER
        indicatorPaint.alpha = if (isEnabled) 255 else 100
        canvas.drawLine(axis - 4f * density, center, axis + 20f * density, center, indicatorPaint)
        canvas.drawPath(Path().apply {
            moveTo(axis - 2f * density, center)
            lineTo(axis - 10f * density, center - 5f * density)
            lineTo(axis - 10f * density, center + 5f * density)
            close()
        }, indicatorPaint)
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (vertical && isEnabled && keyCode in listOf(android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN)) {
            select(progress + if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP) keyProgressIncrement else -keyProgressIncrement)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun select(value: Int) {
        val next = value.coerceIn(0, max)
        if (next == progress) return
        progress = next
        onUserProgress(next)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = if (vertical) event.y else event.x; downProgress = progress; dragged = false
                isPressed = true
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs((if (vertical) event.y else event.x) - downX) > android.view.ViewConfiguration.get(context).scaledTouchSlop) dragged = true
                if (dragged) select((downProgress + (downX - (if (vertical) event.y else event.x)) / spacing * step).roundToInt())
            }
            MotionEvent.ACTION_UP -> {
                if (!dragged) select((progress + (if (vertical) verticalCenter() - event.y else event.x - width / 2f) / spacing * step).roundToInt())
                isPressed = false
                parent?.requestDisallowInterceptTouchEvent(false)
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> {
                isPressed = false
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()
}
