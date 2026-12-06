package com.camsure.profiler.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import com.camsure.profiler.R
import com.camsure.profiler.control.CameraReply
import com.camsure.profiler.control.ControlProtocolV2
import com.camsure.profiler.control.CrewSnapshot
import com.camsure.profiler.control.CueTiming

/** Local tally, shot cues and replies displayed over the camera preview. */
class TallyOverlayView(
    context: Context,
    private val wakeControls: () -> Unit,
    private val sendReply: (CrewSnapshot, CameraReply) -> Boolean
) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private var tallyState = ControlProtocolV2.TALLY_UNKNOWN
    private var streaming = false
    private var dimmed = false
    private var rightInsetPx = 0
    private var crew = CrewSnapshot()
    private var replies: PopupMenu? = null

    private val badge = overlayText(11.5f).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(14), 0, dp(14), 0)
        minHeight = dp(32)
    }
    private val cueText = overlayText(12f).apply {
        maxWidth = dp(280)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(6), dp(12), dp(6))
        background = hudPill(density, HudColors.GLASS_ELEVATED, HudColors.AMBER_BORDER, 12f)
        visibility = View.GONE
    }
    private val replyButton = ImageButton(context).apply {
        setImageResource(R.drawable.ic_crew_message)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(7), dp(7), dp(7), dp(7))
        elevation = dp(3).toFloat()
        tooltipText = "Reply to OBS"
        setOnClickListener { showReplies() }
    }
    private val controls = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(badge, LinearLayout.LayoutParams(-2, dp(32)))
        addView(replyButton, LinearLayout.LayoutParams(dp(36), dp(32)).apply { marginStart = dp(6) })
    }
    private val chrome = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        addView(cueText, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(6) })
        addView(controls, LinearLayout.LayoutParams(-2, -2))
    }
    private val identifyCard = overlayText(20f).apply {
        maxWidth = dp(300)
        setPadding(dp(20), dp(14), dp(20), dp(14))
        background = roundedColor(Color.rgb(18, 32, 49)).apply { setStroke(dp(2), Color.rgb(89, 185, 255)) }
        visibility = View.GONE
    }
    private val clearIdentify = Runnable { identifyCard.visibility = View.GONE }

    init {
        addView(chrome, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(12)
        })
        addView(identifyCard, LayoutParams(-2, -2, Gravity.CENTER))
        renderTally()
        renderCrew()
    }

    fun isShowingTally(): Boolean = streaming

    fun setRightInset(px: Int) {
        if (rightInsetPx == px) return
        rightInsetPx = px
        requestLayout()
    }

    private fun dp(value: Int): Int = (value * density + 0.5f).toInt()

    private fun overlayText(size: Float) = TextView(context).apply {
        textSize = size
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setTypeface(typeface, Typeface.BOLD)
        setPadding(dp(8), dp(4), dp(8), dp(4))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }

    private fun roundedColor(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(16).toFloat()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val totalWidth = View.MeasureSpec.getSize(widthMeasureSpec) - paddingStart - paddingEnd - rightInsetPx
        val reservedSides = dp(224)
        val available = (totalWidth - reservedSides).coerceAtLeast(dp(100))
        val badgeWidth = (available - if (replyButton.visibility == View.VISIBLE) dp(42) else 0).coerceAtLeast(dp(64))
        if (badge.maxWidth != badgeWidth) badge.maxWidth = badgeWidth
        val cueWidth = (totalWidth - dp(48)).coerceIn(dp(140), dp(320))
        if (cueText.maxWidth != cueWidth) cueText.maxWidth = cueWidth
        val params = chrome.layoutParams as LayoutParams
        if (params.marginEnd != rightInsetPx) params.marginEnd = rightInsetPx
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun start() {
        streaming = true
        renderTally()
    }

    fun updateTally(state: Int) {
        if (!streaming || tallyState == state) return
        tallyState = state
        renderTally()
        renderCrew()
    }

    fun updateCrew(value: CrewSnapshot) {
        if (!streaming) return
        if (crew.session != value.session || crew.cue != value.cue) replies?.dismiss()
        crew = value
        renderCrew()
    }

    fun setDimmed(value: Boolean) {
        if (dimmed == value) return
        dimmed = value
        renderCrew()
    }

    private fun showReplies() {
        val expected = crew
        if (expected.session == 0L) return
        wakeControls()
        val menu = PopupMenu(context, replyButton, Gravity.START)
        for (choice in CameraReply.entries) {
            if (choice == CameraReply.CANT_GET_SHOT && expected.cue == null) continue
            menu.menu.add(choice.label).setOnMenuItemClickListener {
                if (!sendReply(expected, choice)) {
                    Toast.makeText(context, "Cue changed or OBS is unavailable", Toast.LENGTH_SHORT).show()
                }
                true
            }
        }
        replies = menu
        menu.setOnDismissListener { if (replies === it) replies = null }
        menu.show()
    }

    private fun renderTally() {
        val (label, color) = when (tallyState) {
            ControlProtocolV2.TALLY_PROGRAM -> "ON AIR" to Color.rgb(178, 37, 37)
            ControlProtocolV2.TALLY_PREVIEW -> "PREVIEW" to Color.rgb(36, 104, 47)
            ControlProtocolV2.TALLY_IDLE -> "OFF AIR" to Color.rgb(54, 60, 70)
            else -> "OBS STATUS" to Color.rgb(129, 81, 16)
        }
        badge.text = label
        badge.background = roundedColor(color).apply { setStroke(dp(1), 0x44FFFFFF) }
        badge.elevation = dp(3).toFloat()
        badge.visibility = if (streaming) View.VISIBLE else View.GONE
    }

    private fun renderCrew() {
        val cue = crew.cue
        cueText.visibility = if (streaming && cue != null) View.VISIBLE else View.GONE
        if (cue != null) {
            val timing = when (cue.timing) {
                CueTiming.MOVE_NOW -> "MOVE NOW"
                CueTiming.INSTRUCTION -> "CREW CUE"
                CueTiming.NEXT_SHOT -> if (tallyState == ControlProtocolV2.TALLY_PROGRAM) {
                    "WAIT UNTIL OFF AIR"
                } else "NEXT SHOT"
            }
            cueText.text = "$timing · ${cue.text}"
        }
        replyButton.visibility = if (streaming && crew.session != 0L && (!dimmed || cue != null)) View.VISIBLE else View.GONE
        replyButton.contentDescription = crew.reply?.let { "Reply to OBS. Last reply: ${it.label}" } ?: "Reply to OBS"
        val waitingCue = cue != null && crew.reply == null
        val pillBg = hudPill(
            density = density,
            fill = if (waitingCue) Color.rgb(41, 84, 123) else HudColors.GLASS,
            stroke = if (waitingCue) HudColors.AMBER_BORDER else HudColors.BORDER,
            radiusDp = 16f
        )
        replyButton.background = RippleDrawable(ColorStateList.valueOf(0x30FFFFFF), pillBg, null)
    }

    fun showIdentify(label: String, durationMs: Long = 3000L) {
        if (!streaming) return
        handler.removeCallbacks(clearIdentify)
        identifyCard.text = "IDENTIFY CAMERA\n" + label.ifBlank { "CamSure" }
        identifyCard.visibility = View.VISIBLE
        handler.postDelayed(clearIdentify, durationMs)
    }

    fun clear() {
        handler.removeCallbacks(clearIdentify)
        replies?.dismiss()
        streaming = false
        tallyState = ControlProtocolV2.TALLY_UNKNOWN
        crew = CrewSnapshot()
        identifyCard.visibility = View.GONE
        renderTally()
        renderCrew()
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(clearIdentify)
        replies?.dismiss()
        super.onDetachedFromWindow()
    }
}
