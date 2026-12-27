package com.dodo.agent.accessibility

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.dodo.agent.model.UiNodeSnapshot
import com.dodo.agent.model.UiRect

/**
 * Set-of-Mark (SoM) visual grounding annotator for on-device multimodal VLMs (Gemma 4 E4B).
 *
 * Draws compact, high-contrast numbered badges (`1`, `2`, `3`...) directly onto an off-screen
 * scaled screenshot over interactive UI elements so the VLM can visually read the exact
 * `TAP(nodeId)` badge sitting on top of stories, icons, and unlabeled buttons — dramatically
 * improving tap precision on custom Litho/React Native/Flutter screens.
 *
 * Also supports Skydive-style close-up `INSPECT` crop regions for inspecting tiny UI elements.
 */
object VisualSetOfMarkAnnotator {

    fun annotateBitmap(
        source: Bitmap,
        nodes: List<UiNodeSnapshot>,
        screenWidthPx: Int,
        screenHeightPx: Int,
        cropRectInScreen: UiRect? = null,
    ): Bitmap {
        val mutable = if (source.isMutable && source.config == Bitmap.Config.ARGB_8888) {
            source
        } else {
            source.copy(Bitmap.Config.ARGB_8888, true)
        }
        val canvas = Canvas(mutable)
        val bmpW = mutable.width.toFloat()
        val bmpH = mutable.height.toFloat()

        val originX = (cropRectInScreen?.left ?: 0).toFloat()
        val originY = (cropRectInScreen?.top ?: 0).toFloat()
        val regionW = (cropRectInScreen?.width ?: screenWidthPx).coerceAtLeast(1).toFloat()
        val regionH = (cropRectInScreen?.height ?: screenHeightPx).coerceAtLeast(1).toFloat()

        val scaleX = bmpW / regionW
        val scaleY = bmpH / regionH

        val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (bmpW / 320f).coerceIn(1.2f, 2.5f)
            color = Color.argb(170, 56, 189, 248) // soft cyan outline
        }

        val editableOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (bmpW / 280f).coerceIn(1.5f, 3f)
            color = Color.argb(200, 251, 191, 36) // amber outline for editable fields
        }

        val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(232, 9, 14, 26)
        }

        val badgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (bmpW / 380f).coerceIn(1f, 2f)
            color = Color.rgb(56, 189, 248)
        }

        val textSizePx = (bmpW / 34f).coerceIn(11f, 18f)
        val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = textSizePx
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }

        val interactiveNodes = nodes
            .filter { it.isClickable || it.isEditable }
            .filter { it.bounds.width >= 24 && it.bounds.height >= 24 }
            .filter {
                if (cropRectInScreen == null) {
                    true
                } else {
                    it.bounds.right > cropRectInScreen.left &&
                        it.bounds.left < cropRectInScreen.right &&
                        it.bounds.bottom > cropRectInScreen.top &&
                        it.bounds.top < cropRectInScreen.bottom
                }
            }
            .take(45)

        val placedBadges = mutableListOf<RectF>()
        val padH = textSizePx * 0.36f
        val badgeH = textSizePx * 1.28f

        for (node in interactiveNodes) {
            val l = ((node.bounds.left - originX) * scaleX).coerceIn(0f, bmpW - 1f)
            val t = ((node.bounds.top - originY) * scaleY).coerceIn(0f, bmpH - 1f)
            val r = ((node.bounds.right - originX) * scaleX).coerceIn(l + 2f, bmpW)
            val b = ((node.bounds.bottom - originY) * scaleY).coerceIn(t + 2f, bmpH)

            // Skip full-screen container frames so they don't clutter the image
            val coversWholeScreen = (r - l) > bmpW * 0.92f && (b - t) > bmpH * 0.85f
            if (coversWholeScreen) continue

            val boxRect = RectF(l, t, r, b)
            canvas.drawRoundRect(
                boxRect,
                4f,
                4f,
                if (node.isEditable) editableOutlinePaint else outlinePaint,
            )

            val label = node.nodeId.toString()
            val badgeW = (badgeTextPaint.measureText(label) + padH * 2f).coerceAtLeast(badgeH)
            var bx = l.coerceIn(1f, (bmpW - badgeW - 1f).coerceAtLeast(1f))
            var by = t.coerceIn(1f, (bmpH - badgeH - 1f).coerceAtLeast(1f))
            var badgeRect = RectF(bx, by, bx + badgeW, by + badgeH)

            // Nudge down slightly if overlapping an already-placed badge
            if (placedBadges.any { RectF.intersects(it, badgeRect) }) {
                by = (by + badgeH + 2f).coerceAtMost((bmpH - badgeH - 1f).coerceAtLeast(1f))
                badgeRect = RectF(bx, by, bx + badgeW, by + badgeH)
            }
            if (placedBadges.any { RectF.intersects(it, badgeRect) }) continue

            placedBadges.add(badgeRect)
            badgeBorderPaint.color = if (node.isEditable) Color.rgb(251, 191, 36) else Color.rgb(56, 189, 248)
            canvas.drawRoundRect(badgeRect, 4f, 4f, badgeBgPaint)
            canvas.drawRoundRect(badgeRect, 4f, 4f, badgeBorderPaint)

            val baseline = badgeRect.centerY() - ((badgeTextPaint.descent() + badgeTextPaint.ascent()) / 2f)
            canvas.drawText(label, badgeRect.centerX(), baseline, badgeTextPaint)
        }

        return mutable
    }

    /** Crops a high-res close-up region from the full screen bitmap for `INSPECT(...)`. */
    fun cropRegion(fullBitmap: Bitmap, cropRectInScreen: UiRect, screenWidthPx: Int, screenHeightPx: Int): Bitmap {
        val sx = fullBitmap.width.toFloat() / screenWidthPx.coerceAtLeast(1)
        val sy = fullBitmap.height.toFloat() / screenHeightPx.coerceAtLeast(1)
        val left = (cropRectInScreen.left * sx).toInt().coerceIn(0, (fullBitmap.width - 64).coerceAtLeast(0))
        val top = (cropRectInScreen.top * sy).toInt().coerceIn(0, (fullBitmap.height - 64).coerceAtLeast(0))
        val width = (cropRectInScreen.width * sx).toInt().coerceIn(64, fullBitmap.width - left)
        val height = (cropRectInScreen.height * sy).toInt().coerceIn(64, fullBitmap.height - top)
        return Bitmap.createBitmap(fullBitmap, left, top, width, height)
    }
}
