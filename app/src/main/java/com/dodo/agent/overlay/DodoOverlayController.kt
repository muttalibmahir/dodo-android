package com.dodo.agent.overlay

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.dodo.agent.core.DodoStateBus
import com.dodo.agent.core.UserCommandEvent
import com.dodo.agent.model.AgentPhase
import com.dodo.agent.model.LiveAgentState
import com.dodo.agent.model.PendingConfirmation
import com.dodo.agent.model.ThermalProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Manages two `TYPE_ACCESSIBILITY_OVERLAY` windows (no extra `SYSTEM_ALERT_WINDOW` needed):
 *  1. Full-screen pass-through `LiveActionHudView` highlighting targets in real time.
 *  2. Docked **Floating Bottom Prompt Bar** so the user sees live progress and can interrupt,
 *     redirect, type a new prompt, toggle voice, or hit Stop from ANY screen.
 *
 * Focus-safe design (inspired by Skydive's `KeyboardFocus`): keeps `FLAG_NOT_FOCUSABLE` during
 * automation so target apps keep IME focus, and temporarily acquires focus ONLY when the user
 * taps the floating prompt input box.
 */
class DodoOverlayController(private val service: AccessibilityService) {

    private val windowManager = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val imm = service.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

    private var hudView: LiveActionHudView? = null
    private var dockRoot: LinearLayout? = null
    private var dockParams: WindowManager.LayoutParams? = null

    private var statusTextView: TextView? = null
    private var thermalBadgeView: TextView? = null
    private var transcriptTextView: TextView? = null
    private var confirmContainer: LinearLayout? = null
    private var confirmTitleView: TextView? = null
    private var confirmReasonView: TextView? = null
    private var approveBtn: Button? = null
    private var declineBtn: Button? = null
    private var promptInput: EditText? = null
    private var micButton: Button? = null
    private var stopButton: Button? = null

    private var activeConfirmationId: String? = null
    private var collectJob: Job? = null
    private var isPromptFocused = false

    fun attach(scope: CoroutineScope) {
        if (hudView != null) return

        // 1. Full-screen pass-through visual highlight HUD
        val hud = LiveActionHudView(service)
        val hudParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )
        runCatching { windowManager.addView(hud, hudParams) }
        hudView = hud

        // 2. Floating bottom prompt bar + live status ticker + confirmation card
        val dock = buildBottomFloatingDock()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(12)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        runCatching { windowManager.addView(dock, params) }
        dockRoot = dock
        dockParams = params

        collectJob = scope.launch {
            DodoStateBus.state.collect { state ->
                renderState(state)
            }
        }
    }

    fun detach() {
        collectJob?.cancel()
        collectJob = null
        hudView?.let { runCatching { windowManager.removeView(it) } }
        dockRoot?.let { runCatching { windowManager.removeView(it) } }
        hudView = null
        dockRoot = null
        dockParams = null
    }

    private fun renderState(state: LiveAgentState) {
        hudView?.updateHighlight(
            bounds = state.activeHighlightBounds,
            actionLabel = state.activeHighlightLabel,
            currentPhase = state.phase,
        )

        val phaseTag = when (state.phase) {
            AgentPhase.IDLE -> "READY"
            AgentPhase.LISTENING -> "LISTENING"
            AgentPhase.OBSERVING -> "SEEING"
            AgentPhase.PLANNING -> "THINKING"
            AgentPhase.AWAITING_CONFIRMATION -> "CONFIRM"
            AgentPhase.ACTING -> "ACTING"
            AgentPhase.VERIFYING -> "VERIFYING"
            AgentPhase.SPEAKING -> "SPEAKING"
            AgentPhase.PAUSED_USER -> "PAUSED"
            AgentPhase.PAUSED_THERMAL -> "COOLING"
            AgentPhase.COMPLETED -> "DONE"
            AgentPhase.STOPPED -> "STOPPED"
            AgentPhase.ERROR -> "HELP"
        }
        statusTextView?.text = "[$phaseTag] ${state.liveStatusText}"

        thermalBadgeView?.apply {
            text = when (state.thermalProfile) {
                ThermalProfile.FULL -> "LOCAL · COOL"
                ThermalProfile.TREE_ONLY_ECO -> "LOCAL · ECO"
                ThermalProfile.DUTY_CYCLED -> "LOCAL · WARM"
                ThermalProfile.PAUSED -> "LOCAL · HOT"
            }
            setTextColor(
                when (state.thermalProfile) {
                    ThermalProfile.FULL -> Color.parseColor("#34D399")
                    ThermalProfile.TREE_ONLY_ECO -> Color.parseColor("#38BDF8")
                    ThermalProfile.DUTY_CYCLED -> Color.parseColor("#FBBF24")
                    ThermalProfile.PAUSED -> Color.parseColor("#F87171")
                }
            )
        }

        transcriptTextView?.apply {
            if (state.liveTranscript.isNotBlank()) {
                visibility = View.VISIBLE
                text = "Heard: \"${state.liveTranscript}\""
            } else {
                visibility = View.GONE
            }
        }

        micButton?.text = if (state.isVoiceCapturing) "● Mic" else "Mic"
        stopButton?.visibility = if (state.isTaskActive || state.pendingConfirmation != null) {
            View.VISIBLE
        } else {
            View.GONE
        }

        renderConfirmation(state.pendingConfirmation)
    }

    private fun renderConfirmation(pending: PendingConfirmation?) {
        val box = confirmContainer ?: return
        if (pending == null) {
            activeConfirmationId = null
            box.visibility = View.GONE
            return
        }
        activeConfirmationId = pending.proposal.proposalId
        confirmTitleView?.text = "Confirm: ${pending.proposal.humanReadableSummary}"
        confirmReasonView?.text = pending.reason
        box.visibility = View.VISIBLE
    }

    private fun buildBottomFloatingDock(): LinearLayout {
        val outer = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_OUTSIDE && isPromptFocused) {
                    setDockFocusable(false)
                }
                false
            }
        }

        val card = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F00F172A"))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.parseColor("#475569"))
            }
        }

        // Top live-status header row
        val headerRow = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val statusTv = TextView(service).apply {
            text = "[READY] Say \"Hey Dodo\" or type a command below"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            maxLines = 2
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        statusTextView = statusTv

        val badgeTv = TextView(service).apply {
            text = "LOCAL · COOL"
            setTextColor(Color.parseColor("#34D399"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setPadding(dp(8), 0, 0, 0)
        }
        thermalBadgeView = badgeTv
        headerRow.addView(statusTv)
        headerRow.addView(badgeTv)
        card.addView(headerRow)

        // Live voice transcript row (visible while user is speaking)
        val transcriptTv = TextView(service).apply {
            setTextColor(Color.parseColor("#7DD3FC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(4), 0, dp(2))
            visibility = View.GONE
        }
        transcriptTextView = transcriptTv
        card.addView(transcriptTv)

        // Sensitive action confirmation banner (hidden until needed)
        val confirmBox = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(10), dp(8), dp(10), dp(8))
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
            layoutParams = lp
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#33F59E0B"))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.parseColor("#F59E0B"))
            }
        }
        val cTitle = TextView(service).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }
        val cReason = TextView(service).apply {
            setTextColor(Color.parseColor("#FDE68A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        }
        val cButtons = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(6), 0, 0)
        }
        val decline = makePillButton("Cancel", "#334155") {
            activeConfirmationId?.let { id ->
                DodoStateBus.emitCommand(UserCommandEvent.ConfirmationDecision(id, approved = false))
            }
        }
        val approve = makePillButton("Approve", "#0EA5E9") {
            activeConfirmationId?.let { id ->
                DodoStateBus.emitCommand(UserCommandEvent.ConfirmationDecision(id, approved = true))
            }
        }
        cButtons.addView(decline)
        cButtons.addView(approve)
        confirmBox.addView(cTitle)
        confirmBox.addView(cReason)
        confirmBox.addView(cButtons)
        confirmContainer = confirmBox
        confirmTitleView = cTitle
        confirmReasonView = cReason
        declineBtn = decline
        approveBtn = approve
        card.addView(confirmBox)

        // Floating prompt input row (always available below screen for live interruption / new prompt)
        val inputRow = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
            layoutParams = lp
        }

        val mic = makePillButton("Mic", "#1E293B") {
            DodoStateBus.emitCommand(UserCommandEvent.ToggleVoiceMic)
        }
        micButton = mic

        val edit = EditText(service).apply {
            hint = "Ask Dodo, redirect, or type \"stop\"…"
            setHintTextColor(Color.parseColor("#94A3B8"))
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            maxLines = 2
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E293B"))
                cornerRadius = dp(14).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(6)
                marginEnd = dp(6)
            }
            setOnTouchListener { _, ev ->
                if (ev.action == MotionEvent.ACTION_UP && !isPromptFocused) {
                    setDockFocusable(true)
                    requestFocus()
                    post { imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT) }
                }
                false
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    submitFloatingText()
                    true
                } else {
                    false
                }
            }
        }
        promptInput = edit

        val send = makePillButton("Send", "#0284C7") {
            submitFloatingText()
        }

        val stop = makePillButton("Stop", "#DC2626") {
            setDockFocusable(false)
            DodoStateBus.emitCommand(UserCommandEvent.RequestHardStop)
        }.apply {
            visibility = View.GONE
        }
        stopButton = stop

        inputRow.addView(mic)
        inputRow.addView(edit)
        inputRow.addView(send)
        inputRow.addView(stop)
        card.addView(inputRow)

        outer.addView(card)
        return outer
    }

    private fun submitFloatingText() {
        val text = promptInput?.text?.toString()?.trim().orEmpty()
        if (text.isNotEmpty()) {
            promptInput?.setText("")
            DodoStateBus.emitCommand(UserCommandEvent.SubmitPrompt(text = text, fromVoice = false))
        }
        setDockFocusable(false)
    }

    private fun setDockFocusable(focusable: Boolean) {
        val dock = dockRoot ?: return
        val params = dockParams ?: return
        isPromptFocused = focusable
        params.flags = if (focusable) {
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        }
        runCatching { windowManager.updateViewLayout(dock, params) }
        if (!focusable) {
            promptInput?.clearFocus()
            imm.hideSoftInputFromWindow(dock.windowToken, 0)
        }
    }

    private fun makePillButton(label: String, hexColor: String, onClick: () -> Unit): Button {
        return Button(service).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(36)
            minimumHeight = dp(36)
            setPadding(dp(11), dp(4), dp(11), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(hexColor))
                cornerRadius = dp(12).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = dp(4)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            service.resources.displayMetrics,
        ).toInt()
}
