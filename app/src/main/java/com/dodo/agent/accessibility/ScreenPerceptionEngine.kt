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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

/**
 * Crash-safe hybrid perception engine:
 *  - Fast path: pruned AccessibilityNodeInfo tree (sanitized & PII-redacted)
 *  - Visual escalation: rate-limited API 30+ AccessibilityService.takeScreenshot() processed off-main-thread
 */
class ScreenPerceptionEngine(
    private val service: AccessibilityService,
    private val inputGuard: InputGuard,
) {
    private val screenshotExecutor = Executors.newSingleThreadExecutor()
    private val lastScreenshotElapsedMs = AtomicLong(0L)

    private val cachedNodeBounds = ConcurrentHashMap<Int, UiRect>()
    private val cachedViewIds = ConcurrentHashMap<Int, String?>()
    private val cachedLabels = ConcurrentHashMap<Int, String>()

    suspend fun captureObservation(
        includeScreenshot: Boolean,
        maxVisualTiles: Int = 128,
        inspectCropRect: UiRect? = null,
        annotateSetOfMark: Boolean = true,
    ): ScreenObservation = withContext(Dispatchers.Default) {
        val frameId = inputGuard.nextFrameId()
        val displayGen = inputGuard.currentDisplayGeneration()
        val steeringRev = inputGuard.currentSteeringRevision()
        val nowMs = SystemClock.elapsedRealtime()
        val dm = service.resources.displayMetrics
        val screenW = dm.widthPixels.coerceAtLeast(1)
        val screenH = dm.heightPixels.coerceAtLeast(1)

        val root = runCatching { service.rootInActiveWindow }.getOrNull()
        val packageName = runCatching { root?.packageName?.toString().orEmpty() }.getOrDefault("")

        if (packageName.isNotBlank() && SafetyPolicyGate.isPackageBlocked(packageName)) {
            return@withContext ScreenObservation(
                frameId = frameId,
                displayGeneration = displayGen,
                steeringRevision = steeringRev,
                capturedAtElapsedMs = nowMs,
                packageName = packageName,
                nodes = emptyList(),
                focusedFieldText = null,
                isSecureOrBlocked = true,
                blockReason = "Protected app",
                screenWidthPx = screenW,
                screenHeightPx = screenH,
            )
        }

        val snapshots = mutableListOf<UiNodeSnapshot>()
        var focusedText: String? = null
        cachedNodeBounds.clear()
        cachedViewIds.clear()
        cachedLabels.clear()

        if (root != null) {
            val idCounter = intArrayOf(1)
            runCatching {
                traverseNode(root, snapshots, idCounter) { focused ->
                    focusedText = focused
                }
            }
        }

        // Only capture screenshots when explicitly requested (avoids rate-limit errors & main-thread jank)
        var tileMeta: FrameTileMetadata? = null
        var jpegBytes: ByteArray? = null
        var secureFlagDetected = false

        val canTakeScreenshot = includeScreenshot &&
            (inspectCropRect != null || nowMs - lastScreenshotElapsedMs.get() >= MIN_SCREENSHOT_INTERVAL_MS)

        if (canTakeScreenshot) {
            lastScreenshotElapsedMs.set(nowMs)
            val bmp = withTimeoutOrNull(1800L) { takeScreenshotApi30() }
            if (bmp == null) {
                secureFlagDetected = packageName.isNotBlank() && snapshots.isEmpty()
            } else {
                try {
                    if (isMostlyBlankBlackFrame(bmp)) {
                        secureFlagDetected = true
                    } else {
                        val regionBmp = if (inspectCropRect != null && !inspectCropRect.isEmpty) {
                            VisualSetOfMarkAnnotator.cropRegion(bmp, inspectCropRect, screenW, screenH)
                        } else {
                            bmp
                        }
                        val meta = TileBudgetScaler.computeScaledSize(
                            sourceWidth = regionBmp.width,
                            sourceHeight = regionBmp.height,
                            patchSize = 32,
                            maxTiles = maxVisualTiles,
                        )
                        if (meta != null) {
                            val scaled = Bitmap.createScaledBitmap(regionBmp, meta.scaledWidth, meta.scaledHeight, true)
                            val finalBmp = if (annotateSetOfMark && snapshots.isNotEmpty()) {
                                VisualSetOfMarkAnnotator.annotateBitmap(
                                    source = scaled,
                                    nodes = snapshots,
                                    screenWidthPx = screenW,
                                    screenHeightPx = screenH,
                                    cropRectInScreen = inspectCropRect,
                                )
                            } else {
                                scaled
                            }
                            val baos = ByteArrayOutputStream()
                            finalBmp.compress(Bitmap.CompressFormat.JPEG, 76, baos)
                            if (finalBmp !== scaled) finalBmp.recycle()
                            if (scaled !== regionBmp && scaled !== bmp) scaled.recycle()
                            tileMeta = meta
                            jpegBytes = baos.toByteArray()
                        }
                        if (regionBmp !== bmp) regionBmp.recycle()
                    }
                } catch (_: Throwable) {
                    // Never crash on malformed hardware buffer / OOM during screenshot processing
                } finally {
                    runCatching { bmp.recycle() }
                }
            }
        }

        ScreenObservation(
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
            screenWidthPx = screenW,
            screenHeightPx = screenH,
        )
    }

    fun findNodeForExecution(root: AccessibilityNodeInfo?, targetNodeId: Int): AccessibilityNodeInfo? {
        if (root == null) return null
        val expectedBounds = cachedNodeBounds[targetNodeId] ?: return null
        val expectedViewId = cachedViewIds[targetNodeId]
        val expectedLabel = cachedLabels[targetNodeId]
        return runCatching {
            searchMatchingNode(root, expectedBounds, expectedViewId, expectedLabel)
        }.getOrNull()
    }

    private fun traverseNode(
        node: AccessibilityNodeInfo,
        out: MutableList<UiNodeSnapshot>,
        idCounter: IntArray,
        onFocusedText: (String?) -> Unit,
    ) {
        if (out.size >= 120) return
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

        val count = node.childCount
        for (i in 0 until count) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            traverseNode(child, out, idCounter, onFocusedText)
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
        val boundsMatch = kotlin.math.abs(r.left - expectedBounds.left) <= 16 &&
            kotlin.math.abs(r.top - expectedBounds.top) <= 16 &&
            kotlin.math.abs(r.right - expectedBounds.right) <= 16 &&
            kotlin.math.abs(r.bottom - expectedBounds.bottom) <= 16

        if (boundsMatch) {
            val idMatch = expectedViewId == null || node.viewIdResourceName == expectedViewId
            val label = node.text?.toString() ?: node.contentDescription?.toString()
            val labelMatch = expectedLabel == null || label == null || label.contains(expectedLabel.take(16), ignoreCase = true)
            if (idMatch && labelMatch) {
                return node
            }
        }

        val count = node.childCount
        for (i in 0 until count) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            val hit = searchMatchingNode(child, expectedBounds, expectedViewId, expectedLabel)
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
                        val bitmap = runCatching {
                            val hwBuffer = result.hardwareBuffer
                            try {
                                Bitmap.wrapHardwareBuffer(hwBuffer, result.colorSpace)
                                    ?.copy(Bitmap.Config.ARGB_8888, false)
                            } finally {
                                hwBuffer.close()
                            }
                        }.getOrNull()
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

    companion object {
        private const val MIN_SCREENSHOT_INTERVAL_MS = 1200L
    }
}
