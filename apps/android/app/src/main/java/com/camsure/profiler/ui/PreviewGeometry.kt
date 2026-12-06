package com.camsure.profiler

import kotlin.math.roundToInt

/** Display-only correction for TextureView's already sensor-oriented camera buffer. */
object PreviewGeometry {
    data class Point(val x: Float, val y: Float)
    data class Frame(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        fun contains(x: Float, y: Float) = x >= left && x < right && y >= top && y < bottom
    }
    data class Transform(val scaleX: Float, val scaleY: Float, val rotationDegrees: Float, val frame: Frame)
    data class FocusRegion(val left: Int, val top: Int, val width: Int, val height: Int)

    fun forViewport(
        viewWidth: Int, viewHeight: Int, bufferWidth: Int, bufferHeight: Int,
        sensorDegrees: Int, displayDegrees: Int, fitToStream: Boolean = false
    ): Transform {
        require(viewWidth > 0 && viewHeight > 0 && bufferWidth > 0 && bufferHeight > 0)
        // The camera producer has already applied sensor orientation to this texture.
        val sensorSwapsAxes = sensorDegrees % 180 != 0
        val naturalWidth = (if (sensorSwapsAxes) bufferHeight else bufferWidth).toFloat()
        val naturalHeight = (if (sensorSwapsAxes) bufferWidth else bufferHeight).toFloat()
        val displaySwapsAxes = displayDegrees % 180 != 0
        val uprightWidth = if (displaySwapsAxes) naturalHeight else naturalWidth
        val uprightHeight = if (displaySwapsAxes) naturalWidth else naturalHeight
        val streamAspect = if (sensorSwapsAxes != displaySwapsAxes) 9f / 16f else 16f / 9f
        val frameWidth = if (fitToStream) minOf(viewWidth.toFloat(), viewHeight * streamAspect) else viewWidth.toFloat()
        val frameHeight = if (fitToStream) minOf(viewHeight.toFloat(), viewWidth / streamAspect) else viewHeight.toFloat()
        val left = (viewWidth - frameWidth) / 2f
        val top = (viewHeight - frameHeight) / 2f
        val fill = maxOf(frameWidth / uprightWidth, frameHeight / uprightHeight)
        // Undo TextureView's nonuniform stretch, then apply one uniform fill scale.
        // Camera-producer front mirroring is retained; do not add another flip.
        return Transform(
            naturalWidth / viewWidth * fill,
            naturalHeight / viewHeight * fill,
            -displayDegrees.toFloat(),
            Frame(left, top, left + frameWidth, top + frameHeight)
        )
    }

    fun cameraPoint(x: Float, y: Float, viewWidth: Int, viewHeight: Int,
                    transform: Transform, sensorDegrees: Int, frontFacing: Boolean): Point? {
        if (!transform.frame.contains(x, y)) return null
        val natural = rotate(Point(x - viewWidth / 2f, y - viewHeight / 2f), -transform.rotationDegrees.toInt())
        val rotated = Point(natural.x / (viewWidth * transform.scaleX), natural.y / (viewHeight * transform.scaleY))
        // Camera2 mirrors the front buffer before its opposite sensor rotation.
        val sensor = rotate(rotated, if (frontFacing) sensorDegrees else -sensorDegrees)
        return Point((0.5f + if (frontFacing) -sensor.x else sensor.x).coerceIn(0f, 1f),
            (0.5f + sensor.y).coerceIn(0f, 1f))
    }

    private fun rotate(point: Point, degrees: Int): Point = when (Math.floorMod(degrees, 360)) {
        90 -> Point(-point.y, point.x)
        180 -> Point(-point.x, -point.y)
        270 -> Point(point.y, -point.x)
        else -> point
    }

    /** Camera2 centers each output's extra aspect crop within the reported crop region. */
    fun focusRegion(point: Point, left: Int, top: Int, width: Int, height: Int,
                    previewWidth: Int, previewHeight: Int): FocusRegion {
        require(width > 0 && height > 0 && previewWidth > 0 && previewHeight > 0)
        val aspect = previewWidth.toFloat() / previewHeight
        val visibleWidth = minOf(width, (height * aspect).roundToInt().coerceAtLeast(1))
        val visibleHeight = minOf(height, (width / aspect).roundToInt().coerceAtLeast(1))
        val visibleLeft = left + (width - visibleWidth) / 2
        val visibleTop = top + (height - visibleHeight) / 2
        val box = (minOf(visibleWidth, visibleHeight) / 10).coerceAtLeast(1)
        val x = (point.x * visibleWidth).roundToInt() - box / 2
        val y = (point.y * visibleHeight).roundToInt() - box / 2
        return FocusRegion(visibleLeft + x.coerceIn(0, visibleWidth - box),
            visibleTop + y.coerceIn(0, visibleHeight - box), box, box)
    }
}
