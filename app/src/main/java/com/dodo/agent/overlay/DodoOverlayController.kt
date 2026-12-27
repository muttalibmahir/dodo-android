package com.dodo.agent.overlay

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.dodo.agent.R
import com.dodo.agent.core.DodoStateBus
import com.dodo.agent.core.UserCommandEvent
import com.dodo.agent.model.AgentPhase
import com.dodo.agent.model.LiveAgentState
import com.dodo.agent.model.PendingConfirmation
import com.dodo.agent.model.ThermalProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Unobtrusive `TYPE_ACCESSIBILITY_OVERLAY` controller for Dodo:
 *
 * 1. **Full-screen pass-through `LiveActionHudView`**: draws live bounding boxes over targets.
 * 2. **Draggable Floating Action Button (FAB)**: shown ONLY while Dodo is actively working
 *    (or awaiting confirmation). Drag anywhere on screen; drop into the bottom `×` zone to
 *    dismiss cleanly. Tap to open a compact floating menu with:
 *      - Live action ticker
 *      - **Text instructions** (opens the on-demand floating prompt box)
 *      - **Mic** (voice barge-in)
 *      - **Stop** (immediate halt)
 * 3. **On-Demand Draggable Prompt Text Box**: completely hidden until the user taps
 *    "Text instructions" in the floating menu. Can be dragged onto the bottom `×` zone or
 *    closed with `×` at any moment, and auto-hides after sending so the screen stays clear.
 */
class DodoOverlayController(private val service: AccessibilityService) {

    private val windowManager = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val imm = service.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

    private var hudView: LiveActionHudView? = null

    // Bottom drag-to-close circular drop zone ("×") shown only while dragging
    private var dismissZoneRoot: FrameLayout? = null
    private var dismissCircle: TextView? = null
    private var isHoveringDismissZone = false

    // Compact draggable floating button + expandable quick menu
    private var fabContainer: LinearLayout? = null
    private var fabParams: WindowManager.LayoutParams? = null
    private var fabOrbView: FrameLayout? = null
    private var fabBadgeDot: View? = null
    private var quickMenuCard: LinearLayout? = null
    private var menuStatusView: TextView? = null
    private var menuThermalView: TextView? = null
    private var menuMicBtn: Button? = null

    // On-demand draggable floating text prompt box (hidden by default)
    private var promptContainer: LinearLayout? = null
    private var promptParams: WindowManager.LayoutParams? = null
    private var promptStatusView: TextView? = null
    private var promptTranscriptView: TextView? = null
    private var promptInput: EditText? = null
    private var promptMicBtn: Button? = null

    // Sensitive-action confirmation banner (only shown when confirmation is needed)
    private var confirmContainer: LinearLayout? = null
    private var confirmTitleView: TextView? = null
    private var confirmReasonView: TextView? = null
    private var activeConfirmationId: String? = null

    private var collectJob: Job? = null
    private var lastActiveTaskId: String? = null
    private var dismissedByUserForCurrentTask = false
    private var isMenuExpanded = false
    private var isPromptBoxOpen = false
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

        // 2. Bottom drag-and-drop "×" dismiss target (non-touchable, hidden until dragging)
        val dismissRoot = buildDismissDropZone()
        val dismissParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(28)
        }
        dismissRoot.visibility = View.GONE
        runCatching { windowManager.addView(dismissRoot, dismissParams) }
        dismissZoneRoot = dismissRoot

        // 3. Draggable floating button + quick menu (hidden until Dodo is working)
        val fab = buildFloatingButtonAndMenu()
        val dm = service.resources.displayMetrics
        val fParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dm.widthPixels - dp(72)
            y = (dm.heightPixels * 0.56f).toInt()
        }
        fab.visibility = View.GONE
        runCatching { windowManager.addView(fab, fParams) }
        fabContainer = fab
        fabParams = fParams

        // 4. On-demand draggable floating text prompt box (hidden until user chooses Text instructions)
        val prompt = buildDraggablePromptBox()
        val pParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = (dm.heightPixels * 0.72f).toInt()
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        prompt.visibility = View.GONE
        runCatching { windowManager.addView(prompt, pParams) }
        promptContainer = prompt
        promptParams = pParams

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
        dismissZoneRoot?.let { runCatching { windowManager.removeView(it) } }
        fabContainer?.let { runCatching { windowManager.removeView(it) } }
        promptContainer?.let { runCatching { windowManager.removeView(it) } }
        hudView = null
        dismissZoneRoot = null
        fabContainer = null
        promptContainer = null
    }

    private fun renderState(state: LiveAgentState) {
        // Re-arm floating button automatically whenever a brand-new task begins
        if (state.activeTaskId != null && state.activeTaskId != lastActiveTaskId) {
            lastActiveTaskId = state.activeTaskId
            dismissedByUserForCurrentTask = false
            isMenuExpanded = false
            closePromptBox()
        }
        if (state.activeTaskId == null && state.pendingConfirmation == null) {
            lastActiveTaskId = null
        }

        val shouldShowFloatingUi =
            (state.isTaskActive || state.pendingConfirmation != null || state.pendingClarification != null || state.isVoiceCapturing) &&
                !dismissedByUserForCurrentTask

        hudView?.updateHighlight(
            bounds = if (shouldShowFloatingUi) state.activeHighlightBounds else null,
            actionLabel = if (shouldShowFloatingUi) state.activeHighlightLabel else null,
            currentPhase = state.phase,
        )

        if (!shouldShowFloatingUi) {
            fabContainer?.visibility = View.GONE
            closePromptBox()
            isMenuExpanded = false
            quickMenuCard?.visibility = View.GONE
            return
        }

        // Auto-open floating prompt box when Dodo asks a clarification question over another app
        if (state.pendingClarification != null && !isPromptBoxOpen) {
            openPromptBox()
        }

        // Show floating button when prompt box is closed; hide bubble while prompt box is open
        fabContainer?.visibility = if (isPromptBoxOpen) View.GONE else View.VISIBLE

        // Update status dot color on the floating orb
        val phaseColor = when (state.phase) {
            AgentPhase.AWAITING_CONFIRMATION, AgentPhase.AWAITING_USER_ANSWER -> Color.parseColor("#F59E0B")
            AgentPhase.ACTING, AgentPhase.OBSERVING, AgentPhase.PLANNING -> Color.parseColor("#38BDF8")
            AgentPhase.COMPLETED -> Color.parseColor("#34D399")
            AgentPhase.ERROR, AgentPhase.STOPPED, AgentPhase.PAUSED_THERMAL -> Color.parseColor("#EF4444")
            else -> Color.parseColor("#34D399")
        }
        (fabBadgeDot?.background as? GradientDrawable)?.setColor(phaseColor)

        val phaseTag = when (state.phase) {
            AgentPhase.OBSERVING -> "SEEING"
            AgentPhase.PLANNING -> "THINKING"
            AgentPhase.ACTING -> "ACTING"
            AgentPhase.VERIFYING -> "VERIFYING"
            AgentPhase.AWAITING_CONFIRMATION -> "CONFIRM"
            AgentPhase.AWAITING_USER_ANSWER -> "ASK"
            AgentPhase.LISTENING -> "LISTENING"
            AgentPhase.PAUSED_USER -> "PAUSED"
            AgentPhase.PAUSED_THERMAL -> "COOLING"
            else -> "LIVE"
        }
        val statusLine = state.pendingClarification?.let { "[ASK] ${it.question}" }
            ?: "[$phaseTag] ${state.liveStatusText}"
        menuStatusView?.text = statusLine
        promptStatusView?.text = statusLine

        menuThermalView?.apply {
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

        val micLabel = if (state.isVoiceCapturing) "● Listening" else "Voice"
        menuMicBtn?.text = micLabel
        promptMicBtn?.text = if (state.isVoiceCapturing) "● Mic" else "Mic"

        promptTranscriptView?.apply {
            if (state.liveTranscript.isNotBlank()) {
                visibility = View.VISIBLE
                text = "Heard: \"${state.liveTranscript}\""
            } else {
                visibility = View.GONE
            }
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
        // Automatically expand quick menu so the confirmation buttons are visible right away
        isMenuExpanded = true
        quickMenuCard?.visibility = View.VISIBLE
    }

    private fun buildDismissDropZone(): FrameLayout {
        val container = FrameLayout(service).apply {
            setPadding(0, dp(8), 0, dp(8))
        }
        val circle = TextView(service).apply {
            text = "×"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#CC1E293B"))
                setStroke(dp(2), Color.parseColor("#EF4444"))
            }
            layoutParams = FrameLayout.LayoutParams(dp(60), dp(60), Gravity.CENTER)
        }
        val hint = TextView(service).apply {
            text = "Drag here to close"
            setTextColor(Color.parseColor("#FCA5A5"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM,
            ).apply { topMargin = dp(66) }
        }
        dismissCircle = circle
        container.addView(circle)
        container.addView(hint)
        return container
    }

    private fun updateDismissZoneVisual(hovering: Boolean) {
        if (hovering == isHoveringDismissZone) return
        isHoveringDismissZone = hovering
        dismissCircle?.apply {
            val size = if (hovering) dp(70) else dp(60)
            layoutParams = FrameLayout.LayoutParams(size, size, Gravity.CENTER)
            (background as? GradientDrawable)?.setColor(
                if (hovering) Color.parseColor("#EBDC2626") else Color.parseColor("#CC1E293B")
            )
            if (hovering) {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
        }
    }

    private fun isPointInDismissZone(rawX: Float, rawY: Float): Boolean {
        val dm = service.resources.displayMetrics
        val zoneCenterX = dm.widthPixels / 2f
        val zoneCenterY = dm.heightPixels - dp(72).toFloat()
        return hypot((rawX - zoneCenterX).toDouble(), (rawY - zoneCenterY).toDouble()) <= dp(78)
    }

    private fun buildFloatingButtonAndMenu(): LinearLayout {
        val root = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            setOnTouchListener { _, ev ->
                if (ev.action == MotionEvent.ACTION_OUTSIDE && isMenuExpanded && activeConfirmationId == null) {
                    isMenuExpanded = false
                    quickMenuCard?.visibility = View.GONE
                }
                false
            }
        }

        // Compact expandable quick menu (hidden until user taps the floating button)
        val menu = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(10), dp(12), dp(10))
            val lp = LinearLayout.LayoutParams(dp(250), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
            layoutParams = lp
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F20F172A"))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.parseColor("#334155"))
            }
        }

        // Menu live status header
        val statusRow = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val statusTv = TextView(service).apply {
            text = "[LIVE] Working…"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 2
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val thermalTv = TextView(service).apply {
            text = "LOCAL · COOL"
            setTextColor(Color.parseColor("#34D399"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setPadding(dp(6), 0, 0, 0)
        }
        menuStatusView = statusTv
        menuThermalView = thermalTv
        statusRow.addView(statusTv)
        statusRow.addView(thermalTv)
        menu.addView(statusRow)

        // Sensitive action confirmation card (only visible during confirmation)
        val confirmBox = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#33F59E0B"))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.parseColor("#F59E0B"))
            }
        }
        val cTitle = TextView(service).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        }
        val cReason = TextView(service).apply {
            setTextColor(Color.parseColor("#FDE68A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        }
        val cButtons = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(6), 0, 0)
        }
        cButtons.addView(
            makePillButton("Cancel", "#334155") {
                activeConfirmationId?.let { id ->
                    DodoStateBus.emitCommand(UserCommandEvent.ConfirmationDecision(id, approved = false))
                }
            }
        )
        cButtons.addView(
            makePillButton("Approve", "#0EA5E9") {
                activeConfirmationId?.let { id ->
                    DodoStateBus.emitCommand(UserCommandEvent.ConfirmationDecision(id, approved = true))
                }
            }
        )
        confirmBox.addView(cTitle)
        confirmBox.addView(cReason)
        confirmBox.addView(cButtons)
        confirmContainer = confirmBox
        confirmTitleView = cTitle
        confirmReasonView = cReason
        menu.addView(confirmBox)

        // Primary menu actions: Text Instructions + Voice + Immediate Stop
        val actionsRow = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        }

        val textBtn = makePillButton("Text prompt", "#0284C7") {
            openPromptBox()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.2f)
        }

        val micBtn = makePillButton("Voice", "#1E293B") {
            DodoStateBus.emitCommand(UserCommandEvent.ToggleVoiceMic)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.85f).apply {
                marginStart = dp(6)
            }
        }
        menuMicBtn = micBtn

        val stopBtn = makePillButton("Stop", "#DC2626") {
            isMenuExpanded = false
            quickMenuCard?.visibility = View.GONE
            DodoStateBus.emitCommand(UserCommandEvent.RequestHardStop)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.85f).apply {
                marginStart = dp(6)
            }
        }

        actionsRow.addView(textBtn)
        actionsRow.addView(micBtn)
        actionsRow.addView(stopBtn)
        menu.addView(actionsRow)

        val dragHint = TextView(service).apply {
            text = "Drag button to × below to hide"
            setTextColor(Color.parseColor("#64748B"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        menu.addView(dragHint)

        quickMenuCard = menu
        root.addView(menu)

        // Compact 54dp circular draggable floating button with Dodo emblem + live status dot
        val orb = FrameLayout(service).apply {
            layoutParams = LinearLayout.LayoutParams(dp(54), dp(54))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#EE0B1220"))
                setStroke(dp(2), Color.parseColor("#38BDF8"))
            }
            elevation = dp(8).toFloat()
        }

        val logo = ImageView(service).apply {
            setImageResource(R.drawable.ic_launcher_foreground)
            layoutParams = FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER)
        }
        val dot = View(service).apply {
            layoutParams = FrameLayout.LayoutParams(dp(11), dp(11), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(4)
                marginEnd = dp(4)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#38BDF8"))
                setStroke(dp(1), Color.parseColor("#0B1220"))
            }
        }
        fabBadgeDot = dot
        orb.addView(logo)
        orb.addView(dot)
        attachFabDragAndTapHandler(orb)
        fabOrbView = orb
        root.addView(orb)

        return root
    }

    private fun attachFabDragAndTapHandler(orb: View) {
        var initialX = 0
        var initialY = 0
        var touchDownX = 0f
        var touchDownY = 0f
        var dragging = false
        val dragSlop = dp(8)

        orb.setOnTouchListener { _, event ->
            val params = fabParams ?: return@setOnTouchListener false
            val root = fabContainer ?: return@setOnTouchListener false

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchDownX = event.rawX
                    touchDownY = event.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchDownX).toInt()
                    val dy = (event.rawY - touchDownY).toInt()
                    if (!dragging && (abs(dx) > dragSlop || abs(dy) > dragSlop)) {
                        dragging = true
                        isMenuExpanded = false
                        quickMenuCard?.visibility = View.GONE
                        dismissZoneRoot?.visibility = View.VISIBLE
                    }
                    if (dragging) {
                        params.x = initialX + dx
                        params.y = initialY + dy
                        runCatching { windowManager.updateViewLayout(root, params) }
                        updateDismissZoneVisual(isPointInDismissZone(event.rawX, event.rawY))
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        val shouldDismiss = isPointInDismissZone(event.rawX, event.rawY)
                        dismissZoneRoot?.visibility = View.GONE
                        updateDismissZoneVisual(false)
                        if (shouldDismiss) {
                            dismissedByUserForCurrentTask = true
                            fabContainer?.visibility = View.GONE
                            isMenuExpanded = false
                            quickMenuCard?.visibility = View.GONE
                        } else {
                            // Snap smoothly to nearest left or right screen edge so center stays unobstructed
                            val dm = service.resources.displayMetrics
                            val targetX = if (event.rawX < dm.widthPixels / 2f) {
                                dp(12)
                            } else {
                                dm.widthPixels - dp(66)
                            }
                            params.x = targetX
                            params.y = params.y.coerceIn(dp(48), dm.heightPixels - dp(120))
                            runCatching { windowManager.updateViewLayout(root, params) }
                        }
                    } else {
                        // Tap -> toggle compact floating quick menu
                        isMenuExpanded = !isMenuExpanded
                        quickMenuCard?.visibility = if (isMenuExpanded) View.VISIBLE else View.GONE
                    }
                    dragging = false
                    true
                }
                else -> false
            }
        }
    }

    private fun buildDraggablePromptBox(): LinearLayout {
        val outer = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_OUTSIDE && isPromptFocused) {
                    setPromptFocusable(false)
                }
                false
            }
        }

        val card = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F50F172A"))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.parseColor("#38BDF8"))
            }
        }

        // Top drag handle bar + quick "×" close button (drag card onto bottom "×" OR tap "×")
        val dragHeader = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(6))
        }

        val handleSpacer = View(service).apply {
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(1))
        }

        val dragPillWrap = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val handlePill = View(service).apply {
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#475569"))
                cornerRadius = dp(4).toFloat()
            }
        }
        val dragCaption = TextView(service).apply {
            text = "Drag down to × to close"
            setTextColor(Color.parseColor("#64748B"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setPadding(0, dp(3), 0, 0)
        }
        dragPillWrap.addView(handlePill)
        dragPillWrap.addView(dragCaption)

        val closeBtn = TextView(service).apply {
            text = "×"
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#CBD5E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#1E293B"))
            }
            setOnClickListener { closePromptBox() }
        }

        dragHeader.addView(handleSpacer)
        dragHeader.addView(dragPillWrap)
        dragHeader.addView(closeBtn)
        attachPromptBoxDragHandler(dragHeader)
        card.addView(dragHeader)

        // Status line inside prompt box
        val statusTv = TextView(service).apply {
            text = "[LIVE] Ready for text instructions"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 2
        }
        promptStatusView = statusTv
        card.addView(statusTv)

        val transcriptTv = TextView(service).apply {
            setTextColor(Color.parseColor("#7DD3FC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(0, dp(3), 0, 0)
            visibility = View.GONE
        }
        promptTranscriptView = transcriptTv
        card.addView(transcriptTv)

        // Prompt input row
        val inputRow = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }

        val mic = makePillButton("Mic", "#1E293B") {
            DodoStateBus.emitCommand(UserCommandEvent.ToggleVoiceMic)
        }
        promptMicBtn = mic

        val edit = EditText(service).apply {
            hint = "Type instruction, redirect, or \"stop\"…"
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
                    setPromptFocusable(true)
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
            closePromptBox()
            DodoStateBus.emitCommand(UserCommandEvent.RequestHardStop)
        }

        inputRow.addView(mic)
        inputRow.addView(edit)
        inputRow.addView(send)
        inputRow.addView(stop)
        card.addView(inputRow)

        outer.addView(card)
        return outer
    }

    private fun attachPromptBoxDragHandler(handle: View) {
        var initialY = 0
        var touchDownY = 0f
        var dragging = false
        val dragSlop = dp(8)

        handle.setOnTouchListener { _, event ->
            val params = promptParams ?: return@setOnTouchListener false
            val root = promptContainer ?: return@setOnTouchListener false

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialY = params.y
                    touchDownY = event.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = (event.rawY - touchDownY).toInt()
                    if (!dragging && abs(dy) > dragSlop) {
                        dragging = true
                        setPromptFocusable(false)
                        dismissZoneRoot?.visibility = View.VISIBLE
                    }
                    if (dragging) {
                        val dm = service.resources.displayMetrics
                        params.y = (initialY + dy).coerceIn(dp(40), dm.heightPixels - dp(90))
                        runCatching { windowManager.updateViewLayout(root, params) }
                        updateDismissZoneVisual(isPointInDismissZone(event.rawX, event.rawY))
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        val shouldDismiss = isPointInDismissZone(event.rawX, event.rawY)
                        dismissZoneRoot?.visibility = View.GONE
                        updateDismissZoneVisual(false)
                        if (shouldDismiss) {
                            closePromptBox()
                        }
                    }
                    dragging = false
                    true
                }
                else -> false
            }
        }
    }

    private fun openPromptBox() {
        isMenuExpanded = false
        quickMenuCard?.visibility = View.GONE
        isPromptBoxOpen = true
        fabContainer?.visibility = View.GONE

        val dm = service.resources.displayMetrics
        promptParams?.let { p ->
            p.y = (dm.heightPixels * 0.68f).toInt()
            promptContainer?.let { root -> runCatching { windowManager.updateViewLayout(root, p) } }
        }
        promptContainer?.visibility = View.VISIBLE
        setPromptFocusable(true)
        promptInput?.apply {
            requestFocus()
            post { imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT) }
        }
    }

    private fun closePromptBox() {
        if (!isPromptBoxOpen) return
        isPromptBoxOpen = false
        setPromptFocusable(false)
        promptContainer?.visibility = View.GONE
        val state = DodoStateBus.state.value
        val showFab = (state.isTaskActive || state.pendingConfirmation != null || state.isVoiceCapturing) &&
            !dismissedByUserForCurrentTask
        fabContainer?.visibility = if (showFab) View.VISIBLE else View.GONE
    }

    private fun submitFloatingText() {
        val text = promptInput?.text?.toString()?.trim().orEmpty()
        if (text.isNotEmpty()) {
            promptInput?.setText("")
            val pendingAsk = DodoStateBus.state.value.pendingClarification
            if (pendingAsk != null) {
                DodoStateBus.emitCommand(UserCommandEvent.ClarificationAnswer(pendingAsk.clarificationId, text))
            } else {
                if (!DodoStateBus.state.value.isTaskActive) {
                    DodoStateBus.beginConversationTurn(text)
                }
                DodoStateBus.pushLiveEvent(AgentPhase.USER_PROMPT, text)
                DodoStateBus.emitCommand(UserCommandEvent.SubmitPrompt(text = text, fromVoice = false))
            }
        }
        // Auto-collapse back to the unobtrusive floating button after submitting
        closePromptBox()
    }

    private fun setPromptFocusable(focusable: Boolean) {
        val root = promptContainer ?: return
        val params = promptParams ?: return
        isPromptFocused = focusable
        params.flags = if (focusable) {
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        }
        runCatching { windowManager.updateViewLayout(root, params) }
        if (!focusable) {
            promptInput?.clearFocus()
            imm.hideSoftInputFromWindow(root.windowToken, 0)
        }
    }

    private fun makePillButton(label: String, hexColor: String, onClick: () -> Unit): Button {
        return Button(service).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(34)
            minimumHeight = dp(34)
            setPadding(dp(10), dp(4), dp(10), dp(4))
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
