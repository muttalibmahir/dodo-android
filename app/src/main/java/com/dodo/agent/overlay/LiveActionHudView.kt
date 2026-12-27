package com.dodo.agent.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.dodo.agent.model.AgentPhase
import com.dodo.agent.model.UiRect

/**
 * Full-screen non-touchable overlay that draws real-time visual feedback over the exact UI
 * target Dodo is interacting with (glowing box, center dot, and step action pill).
 */
class LiveActionHudView(context: Context) : View(context) {

    private var highlightRect: UiRect? = null
    private var label: String? = null
    private var phase: AgentPhase = AgentPhase.IDLE

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 7f
        color = Color.parseColor("#38BDF8") // Cyan active highlight
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#2638BDF8")
    }

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#38BDF8")
    }

    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#E60F172A")
    }

    private val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 34f
        isFakeBoldText = true
    }

    fun updateHighlight(bounds: UiRect?, actionLabel: String?, currentPhase: AgentPhase) {
        highlightRect = bounds
        label = actionLabel
        phase = currentPhase

        val accent = when (currentPhase) {
            AgentPhase.AWAITING_CONFIRMATION -> Color.parseColor("#F59E0B") // Amber for confirmation
            AgentPhase.ACTING -> Color.parseColor("#38BDF8")               // Cyan for live action
            AgentPhase.ERROR, AgentPhase.STOPPED -> Color.parseColor("#EF4444")
            else -> Color.parseColor("#22C55E")
        }
        strokePaint.color = accent
        dotPaint.color = accent
        fillPaint.color = (accent and 0x00FFFFFF) or 0x26000000
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val rect = highlightRect ?: return
        if (rect.isEmpty) return

        val box = RectF(
            rect.left.toFloat(),
            rect.top.toFloat(),
            rect.right.toFloat(),
            rect.bottom.toFloat(),
        )
        canvas.drawRoundRect(box, 18f, 18f, fillPaint)
        canvas.drawRoundRect(box, 18f, 18f, strokePaint)
        canvas.drawCircle(box.centerX(), box.centerY(), 14f, dotPaint)

        val text = label?.takeIf { it.isNotBlank() } ?: return
        val padH = 22f
        val padV = 12f
        val textW = pillTextPaint.measureText(text)
        val pillW = textW + padH * 2
        val pillH = 52f
        val pillLeft = box.left.coerceIn(16f, (width - pillW - 16f).coerceAtLeast(16f))
        val pillTop = if (box.top > pillH + 24f) box.top - pillH - 12f else box.bottom + 12f

        val pillRect = RectF(pillLeft, pillTop, pillLeft + pillW, pillTop + pillH)
        canvas.drawRoundRect(pillRect, 26f, 26f, pillBgPaint)
        canvas.drawText(text, pillLeft + padH, pillTop + pillH - padV - 4f, pillTextPaint)
    }
}
