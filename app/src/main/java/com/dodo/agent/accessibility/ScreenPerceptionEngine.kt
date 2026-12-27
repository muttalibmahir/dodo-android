package com.dodo.agent.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import com.dodo.agent.core.InputGuard
import com.dodo.agent.core.TileBudgetScaler
import com.dodo.agent.model.FrameTileMetadata
import com.dodo.agent.model.ScreenObservation
import com.dodo.agent.model.UiNodeSnapshot
import com.dodo.agent.model.UiRect
import com.dodo.agent.safety.SafetyPolicyGate
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/**
 * Hybrid perception engine:
 *  - Fast path: pruned AccessibilityNodeInfo tree (sanitized & PII-redacted)
 *  - Visual escalation: API 30+ AccessibilityService.takeScreenshot() downscaled via TileBudgetScaler
 */
class ScreenPerceptionEngine(
    private val service: AccessibilityService,
    private val inputGuard: InputGuard,
) {
    private val screenshotExecutor = Executors.newSingleThreadExecutor()

    // Node lookup table scoped to the latest observation's displayGeneration
    private val cachedNodeBounds = ConcurrentHashMap<Int, UiRect>()
    private val cachedViewIds = ConcurrentHashMap<Int, String?>()
    private val cachedLabels = ConcurrentHashMap<Int, String>()

    suspend fun captureObservation(
        includeScreenshot: Boolean,
        maxVisualTiles: Int = 128,
    ): ScreenObservation {
        val frameId = inputGuard.nextFrameId()
        val displayGen = inputGuard.currentDisplayGeneration()
        val steeringRev = inputGuard.currentSteeringRevision()
        val nowMs = SystemClock.elapsedRealtime()

        val root = service.rootInActiveWindow
        val packageName = root?.packageName?.toString().orEmpty()

        if (packageName.isNotBlank() && SafetyPolicyGate.isPackageBlocked(packageName)) {
            root?.recycle()
            return ScreenObservation(
                frameId = frameId,
                displayGeneration = displayGen,
                steeringRevision = steeringRev,
                capturedAtElapsedMs = nowMs,
                packageName = packageName,
                nodes = emptyList(),
                focusedFieldText = null,
                isSecureOrBlocked = true,
                blockReason = "Protected app",
            )
        }

        val snapshots = mutableListOf<UiNodeSnapshot>()
        var focusedText: String? = null
        cachedNodeBounds.clear()
        cachedViewIds.clear()
        cachedLabels.clear()

        if (root != null) {
            val idCounter = intArrayOf(1)
            traverseNode(root, snapshots, idCounter) { focused ->
                focusedText = focused
            }
            root.recycle()
        }

        val shouldCapturePixels = includeScreenshot || snapshots.count { it.isClickable || it.isEditable } < 2
        var tileMeta: FrameTileMetadata? = null
        var jpegBytes: ByteArray? = null
        var secureFlagDetected = false

        if (shouldCapturePixels) {
            val bmp = takeScreenshotApi30()
            if (bmp == null) {
                // On Android, FLAG_SECURE or rapid rate-limiting can return null/error
                secureFlagDetected = packageName.isNotBlank() && snapshots.isEmpty()
            } else {
                try {
                    if (isMostlyBlankBlackFrame(bmp)) {
                        secureFlagDetected = true
                    } else {
                        val meta = TileBudgetScaler.computeScaledSize(
                            sourceWidth = bmp.width,
                            sourceHeight = bmp.height,
                            patchSize = 32,
                            maxTiles = maxVisualTiles,
                        )
                        if (meta != null) {
                            val scaled = Bitmap.createScaledBitmap(bmp, meta.scaledWidth, meta.scaledHeight, true)
                            val baos = ByteArrayOutputStream()
                            scaled.compress(Bitmap.CompressFormat.JPEG, 72, baos)
                            if (scaled !== bmp) scaled.recycle()
                            tileMeta = meta
                            jpegBytes = baos.toByteArray()
                        }
                    }
                } finally {
                    bmp.recycle()
                }
            }
        }

        return ScreenObservation(
            frameId = frameId,
            displayGeneration = displayGen,
            steeringRevision = steeringRev,
            capturedAtElapsedMs = nowMs,
            packageName = packageName,
            nodes = snapshots,
            focusedFieldText = focusedText,
            isSecureOrBlocked = secureFlagDetected,
            blockReason = if (secureFlagDetected) "FLAG_SECURE screen detected" else null,
            frameTileMeta = tileMeta,
            compressedJpegBytes = jpegBytes,
        )
    }

    fun findNodeForExecution(root: AccessibilityNodeInfo?, targetNodeId: Int): AccessibilityNodeInfo? {
        if (root == null) return null
        val expectedBounds = cachedNodeBounds[targetNodeId] ?: return null
        val expectedViewId = cachedViewIds[targetNodeId]
        val expectedLabel = cachedLabels[targetNodeId]

        return searchMatchingNode(root, expectedBounds, expectedViewId, expectedLabel)
    }

    private fun traverseNode(
        node: AccessibilityNodeInfo,
        out: MutableList<UiNodeSnapshot>,
        idCounter: IntArray,
        onFocusedText: (String?) -> Unit,
    ) {
        if (out.size >= 80) return
        if (!node.isVisibleToUser) return

        val rect = Rect()
        node.getBoundsInScreen(rect)
        val uiRect = UiRect(rect.left, rect.top, rect.right, rect.bottom)

        val isPassword = node.isPassword
        val cleanText = if (isPassword) null else SafetyPolicyGate.sanitizeScreenText(node.text?.toString())
        val cleanDesc = if (isPassword) null else SafetyPolicyGate.sanitizeScreenText(node.contentDescription?.toString())

        if (node.isFocused && node.isEditable) {
            onFocusedText(if (isPassword) "[REDACTED_PASSWORD]" else cleanText)
        }

        val meaningful = !uiRect.isEmpty && (
            node.isClickable ||
                node.isEditable ||
                node.isScrollable ||
                !cleanText.isNullOrBlank() ||
                !cleanDesc.isNullOrBlank()
            )

        if (meaningful) {
            val id = idCounter[0]++
            val snapshot = UiNodeSnapshot(
                nodeId = id,
                viewIdResourceName = node.viewIdResourceName,
                className = node.className?.toString(),
                text = cleanText,
                contentDescription = cleanDesc,
                bounds = uiRect,
                isClickable = node.isClickable,
                isEditable = node.isEditable,
                isScrollable = node.isScrollable,
                isFocused = node.isFocused,
                isPassword = isPassword,
            )
            out.add(snapshot)
            cachedNodeBounds[id] = uiRect
            cachedViewIds[id] = snapshot.viewIdResourceName
            cachedLabels[id] = snapshot.displayLabel()
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            traverseNode(child, out, idCounter, onFocusedText)
            child.recycle()
        }
    }

    private fun searchMatchingNode(
        node: AccessibilityNodeInfo,
        expectedBounds: UiRect,
        expectedViewId: String?,
        expectedLabel: String?,
    ): AccessibilityNodeInfo? {
        val r = Rect()
        node.getBoundsInScreen(r)
        val boundsMatch = kotlin.math.abs(r.left - expectedBounds.left) <= 12 &&
            kotlin.math.abs(r.top - expectedBounds.top) <= 12 &&
            kotlin.math.abs(r.right - expectedBounds.right) <= 12 &&
            kotlin.math.abs(r.bottom - expectedBounds.bottom) <= 12

        if (boundsMatch) {
            val idMatch = expectedViewId == null || node.viewIdResourceName == expectedViewId
            val label = node.text?.toString() ?: node.contentDescription?.toString()
            val labelMatch = expectedLabel == null || label == null || label.contains(expectedLabel.take(16), ignoreCase = true)
            if (idMatch && labelMatch) {
                return AccessibilityNodeInfo.obtain(node)
            }
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val hit = searchMatchingNode(child, expectedBounds, expectedViewId, expectedLabel)
            child.recycle()
            if (hit != null) return hit
        }
        return null
    }

    private suspend fun takeScreenshotApi30(): Bitmap? = suspendCancellableCoroutine { cont ->
        try {
            service.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                screenshotExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        val hwBuffer = result.hardwareBuffer
                        val bitmap = try {
                            Bitmap.wrapHardwareBuffer(hwBuffer, result.colorSpace)
                                ?.copy(Bitmap.Config.ARGB_8888, false)
                        } finally {
                            hwBuffer.close()
                        }
                        if (cont.isActive) cont.resume(bitmap)
                    }

                    override fun onFailure(errorCode: Int) {
                        if (cont.isActive) cont.resume(null)
                    }
                },
            )
        } catch (_: Throwable) {
            if (cont.isActive) cont.resume(null)
        }
    }

    private fun isMostlyBlankBlackFrame(bmp: Bitmap): Boolean {
        val stepX = (bmp.width / 8).coerceAtLeast(1)
        val stepY = (bmp.height / 8).coerceAtLeast(1)
        var nonBlack = 0
        var total = 0
        var y = stepY / 2
        while (y < bmp.height) {
            var x = stepX / 2
            while (x < bmp.width) {
                val px = bmp.getPixel(x, y)
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                if (r > 6 || g > 6 || b > 6) nonBlack++
                total++
                x += stepX
            }
            y += stepY
        }
        return total > 0 && nonBlack == 0
    }
}
