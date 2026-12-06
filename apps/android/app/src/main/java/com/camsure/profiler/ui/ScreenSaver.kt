package com.camsure.profiler.ui

import android.app.Activity
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout

/** Display-only saving: never hides, removes or reconfigures the camera surface. */
@Suppress("DEPRECATION")
class ScreenSaver(
    private val activity: Activity,
    parent: FrameLayout,
    private val onStateChanged: (Boolean) -> Unit = {}
) {
    private val handler = Handler(Looper.getMainLooper())
    private var eligible = false
    private var mode = 0
    private var delayMillis = 0L
    private var savedBrightness = -1f
    private var savedUi = 0
    private var savedVisibleBars = 0
    private var savedBarsBehavior = 0
    var active = false
        private set
    var activeMode = 0
        private set
    private val overlay = View(activity).apply {
        visibility = View.GONE
        isClickable = true
        contentDescription = "Screen saving. Double tap or press Back to restore controls."
    }
    private val detector = GestureDetector(activity, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent) = true
        override fun onDoubleTap(event: MotionEvent): Boolean { restore(); return true }
    })
    private val idle = Runnable { if (eligible) activate() }

    init {
        parent.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        overlay.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            if (event.action == MotionEvent.ACTION_UP) overlay.performClick()
            true
        }
        // Accessibility services can activate this click action without a touch gesture.
        overlay.setOnClickListener {
            if (activity.getSystemService(android.view.accessibility.AccessibilityManager::class.java).isTouchExplorationEnabled) restore()
        }
    }

    fun configure(selectedMode: Int, idleMillis: Long) {
        restore()
        mode = selectedMode.coerceIn(0, 2)
        delayMillis = idleMillis
        schedule()
    }

    fun setEligible(value: Boolean) {
        if (eligible == value) return
        eligible = value
        if (!value) restore() else schedule()
    }

    fun interaction() { if (!active) schedule() }

    fun activate(selectedMode: Int = mode) {
        if (!eligible || selectedMode !in 1..2) return
        if (active && activeMode == selectedMode) return
        handler.removeCallbacks(idle)
        if (!active) {
            savedBrightness = activity.window.attributes.screenBrightness
            savedUi = activity.window.decorView.systemUiVisibility
        }
        active = true
        activeMode = selectedMode
        activity.window.attributes = activity.window.attributes.apply { screenBrightness = if (selectedMode == 2) 0f else 0.05f }
        overlay.setBackgroundColor(if (selectedMode == 2) Color.BLACK else Color.TRANSPARENT)
        overlay.visibility = View.VISIBLE
        overlay.bringToFront()
        onStateChanged(true)
        if (Build.VERSION.SDK_INT >= 30) {
            if (savedVisibleBars == 0) {
                val insets = activity.window.decorView.rootWindowInsets
                for (type in listOf(android.view.WindowInsets.Type.statusBars(), android.view.WindowInsets.Type.navigationBars())) {
                    if (insets == null || insets.isVisible(type)) savedVisibleBars = savedVisibleBars or type
                }
            }
            activity.window.insetsController?.let {
                savedBarsBehavior = it.systemBarsBehavior
                it.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                it.hide(android.view.WindowInsets.Type.systemBars())
            }
        } else activity.window.decorView.systemUiVisibility = savedUi or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }

    fun restore() {
        handler.removeCallbacks(idle)
        if (active) {
            active = false
            activeMode = 0
            onStateChanged(false)
            overlay.visibility = View.GONE
            activity.window.attributes = activity.window.attributes.apply { screenBrightness = savedBrightness }
            if (Build.VERSION.SDK_INT >= 30) activity.window.insetsController?.let {
                it.systemBarsBehavior = savedBarsBehavior
                if (savedVisibleBars != 0) it.show(savedVisibleBars)
                val hidden = android.view.WindowInsets.Type.systemBars() and savedVisibleBars.inv()
                if (hidden != 0) it.hide(hidden)
            } else activity.window.decorView.systemUiVisibility = savedUi
        }
        schedule()
    }

    fun dispose() { eligible = false; restore() }

    private fun schedule() {
        handler.removeCallbacks(idle)
        if (eligible && !active && mode != 0 && delayMillis > 0) handler.postDelayed(idle, delayMillis)
    }
}
