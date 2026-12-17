package com.reclaim.core.enforcement.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import com.reclaim.core.domain.engine.InterventionContext
import com.reclaim.core.domain.engine.InterventionReason
import com.reclaim.core.domain.engine.explain
import com.reclaim.core.enforcement.R

/**
 * The intervention wall, drawn through [WindowManager] rather than an activity.
 *
 * A transparent full-screen activity would work in the foreground and die in the background, which is
 * exactly when enforcement matters. An overlay survives that because the service owns the window — and
 * it is the mechanism Google Play permits for a self-controlled wellbeing app. The wall is deliberately
 * touchable and focusable: a `FLAG_NOT_TOUCHABLE` overlay would let taps fall straight through to the
 * app underneath, making the whole screen decorative.
 */
class InterventionOverlay(
    private val context: Context,
    private val windowManager: WindowManager,
    private val onEarn: () -> Unit,
    private val onGrace: () -> Unit,
) {

    private var root: View? = null

    val isShowing: Boolean get() = root != null

    @SuppressLint("InflateParams")
    fun show(intervention: InterventionContext) {
        if (root == null) {
            val view = LayoutInflater.from(context).inflate(R.layout.view_intervention, null)
            bind(view, intervention)
            windowManager.addView(view, layoutParams())
            root = view
        } else {
            root?.let { bind(it, intervention) }
        }
    }

    fun hide() {
        root?.let { runCatching { windowManager.removeViewImmediate(it) } }
        root = null
    }

    private fun bind(view: View, intervention: InterventionContext) {
        view.findViewById<TextView>(R.id.intervention_title).text = titleFor(intervention)
        view.findViewById<TextView>(R.id.intervention_body).text = bodyFor(intervention)
        view.findViewById<TextView>(R.id.intervention_detail).text = detailFor(intervention)

        val earn = view.findViewById<Button>(R.id.intervention_earn)
        if (intervention.canEarn) {
            earn.isEnabled = true
            earn.setTextColor(COLOR_ACTION_ON)
            earn.text = context.getString(R.string.intervention_earn)
            earn.setOnClickListener { onEarn() }
        } else {
            // A button that leads to a screen saying "you cannot earn right now" is a dead end with a
            // tap on it, so the wall says the reason where the offer would have been.
            earn.isEnabled = false
            earn.setTextColor(COLOR_ACTION_OFF)
            earn.text = when (intervention.reason) {
                InterventionReason.SCHEDULED_LOCKOUT -> "Scheduled time cannot be bought out"
                else -> "Nothing to earn right now"
            }
            earn.setOnClickListener(null)
        }
        val grace = view.findViewById<Button>(R.id.intervention_grace)
        if (intervention.graceMinutesAvailable > 0 && intervention.graceUsesRemaining > 0) {
            grace.isEnabled = true
            grace.setTextColor(COLOR_ACTION_ON)
            grace.text = "Use ${intervention.graceMinutesAvailable} min grace (${intervention.graceUsesRemaining} left)"
            grace.setOnClickListener { onGrace() }
        } else {
            grace.isEnabled = false
            // An explicit grey rather than alpha: the disabled state already dims the text, and stacking a
            // second fade on top leaves the *reason* — the only useful thing on this button — unreadable.
            grace.setTextColor(COLOR_ACTION_OFF)
            grace.text = if (intervention.graceUsesRemaining > 0) {
                "Grace is paused while the clock looks edited"
            } else {
                "No grace left today"
            }
            grace.setOnClickListener(null)
        }
        view.findViewById<Button>(R.id.intervention_home).setOnClickListener { goHome() }
    }

    private fun titleFor(intervention: InterventionContext): String = when (intervention.reason) {
        InterventionReason.SCHEDULED_LOCKOUT -> "${intervention.label} is paused"
        InterventionReason.ENTERTAINMENT_CAP_REACHED -> "Entertainment budget spent"
        InterventionReason.ALLOWANCE_SPENT -> "${intervention.label} is out of time"
    }

    private fun bodyFor(intervention: InterventionContext): String = when (intervention.reason) {
        InterventionReason.SCHEDULED_LOCKOUT ->
            "You set a ${intervention.lockoutLabel ?: "locked"} window. Managed apps stay closed inside it, " +
                "and no challenge can override your own schedule."

        InterventionReason.ENTERTAINMENT_CAP_REACHED ->
            "This app still had minutes of its own, but the day's total entertainment budget is gone. " +
                "That limit exists so five small allowances cannot add up to a lost evening."

        InterventionReason.ALLOWANCE_SPENT ->
            if (intervention.canEarn) {
                "${intervention.overrunMinutes} min past your allowance. A challenge buys the next block of minutes."
            } else {
                "${intervention.overrunMinutes} min past your allowance, and earning is capped for now."
            }
    }

    private fun detailFor(intervention: InterventionContext): String {
        val earn = when {
            intervention.reason == InterventionReason.SCHEDULED_LOCKOUT -> "Lockouts cannot be bought out."
            intervention.canEarn -> "You can still earn minutes with a challenge."
            else -> intervention.earnBlockedBy.explain()
        }
        return earn
    }

    /**
     * Sends the user to the launcher instead of merely hiding the wall.
     *
     * Hiding would drop them back into the app that just ran out of time, which is the one outcome the
     * screen exists to prevent. Going home is the same action the accessibility service would take, and
     * it works without any special permission.
     */
    private fun goHome() {
        val home = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        runCatching { context.startActivity(home) }.onFailure { hide() }
    }

    private fun layoutParams(): WindowManager.LayoutParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        // Focusable and touchable on purpose: the wall has to actually receive the taps.
        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
    }

    companion object {
        // Hard-coded because the overlay has no activity theme to inherit from; these match view_intervention.xml.
        private const val COLOR_ACTION_ON = 0xFF7FE3B0.toInt()
        private const val COLOR_ACTION_OFF = 0xFF8A968F.toInt()
    }
}
