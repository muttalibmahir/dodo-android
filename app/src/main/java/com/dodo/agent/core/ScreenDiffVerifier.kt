package com.dodo.agent.core

import com.dodo.agent.model.ScreenObservation

/**
 * Before/After Screen-Diff Verifier & Stuck Recovery Engine (v0.1.6):
 * Compares structural screen fingerprints before and after every action to immediately detect
 * no-op taps (e.g., missed custom view, keyboard occlusion, non-clickable wrapper) and produce
 * adaptive recovery advice for the next planning turn.
 */
object ScreenDiffVerifier {

    data class ScreenFingerprint(
        val packageName: String,
        val nodeCount: Int,
        val focusedText: String?,
        val topLabels: List<String>,
        val boundsChecksum: Long,
    )

    fun fingerprint(obs: ScreenObservation): ScreenFingerprint {
        var checksum = 17L
        val labels = ArrayList<String>(24)
        for (node in obs.nodes.take(32)) {
            val lbl = node.displayLabel()
            if (labels.size < 20 && lbl != "unlabeled") {
                labels.add(lbl.take(32))
            }
            checksum = checksum * 31L + (node.bounds.left / 16) + (node.bounds.top / 16)
        }
        return ScreenFingerprint(
            packageName = obs.packageName,
            nodeCount = obs.nodes.size,
            focusedText = obs.focusedFieldText,
            topLabels = labels,
            boundsChecksum = checksum,
        )
    }

    /** Returns true if the screen visibly changed after the action. */
    fun didScreenChange(before: ScreenFingerprint, after: ScreenFingerprint): Boolean {
        if (before.packageName != after.packageName) return true
        if (before.focusedText != after.focusedText) return true
        if (kotlin.math.abs(before.nodeCount - after.nodeCount) >= 3) return true
        if (before.topLabels != after.topLabels) return true
        return before.boundsChecksum != after.boundsChecksum
    }

    /** Builds concise recovery guidance when an action failed or caused no screen change. */
    fun buildRecoveryHint(stuckCount: Int, lastActionSummary: String): String {
        return when {
            stuckCount <= 0 -> ""
            stuckCount == 1 ->
                "RECOVERY: \"$lastActionSummary\" caused NO screen change. Do NOT repeat it — try TAP_PCT(x,y) on the visual target, HIDE_KEYBOARD() if keyboard covers it, or SWIPE(UP)."
            else ->
                "RECOVERY: $stuckCount consecutive steps had no effect. Use INSPECT(x1,y1,x2,y2) to zoom in, SWIPE(UP), BACK(), or ASK_USER(\"...\") if blocked."
        }
    }
}
