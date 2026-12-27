package com.dodo.agent.core

import com.dodo.agent.model.ActionKind
import com.dodo.agent.model.ActionProposal
import com.dodo.agent.model.ScreenObservation

/**
 * Fast, zero-LLM Obstacle Reflex Layer (v0.1.5):
 * Automatically recognizes and dismisses harmless blocking modals/overlays (ad skip buttons,
 * "Not now" / "Maybe later" rating or update nags, cookie consent banners) in <5 ms so Dodo
 * never gets sidetracked during multi-step tasks.
 *
 * STRICT SAFETY RULE: Never auto-taps OS permissions ("Allow"), payments ("Buy"/"Pay"),
 * destructive actions ("Delete"/"Remove"), or sign-in/account consent dialogs.
 */
object ObstacleReflexEngine {

    private val safeDismissLabels = listOf(
        "skip ad",
        "skip ads",
        "not now",
        "maybe later",
        "no thanks",
        "no, thanks",
        "dismiss",
        "remind me later",
        "continue without",
        "close ad",
    )

    private val cookieContextSignals = listOf("cookie", "cookies", "privacy choices", "consent")
    private val cookieDismissLabels = listOf("reject all", "accept all", "got it", "i agree", "ok, got it")

    private val forbiddenDialogSignals = listOf(
        "allow ",
        "permission",
        "delete",
        "remove",
        "uninstall",
        "purchase",
        "subscribe",
        "payment",
        "pay ",
        "sign in",
        "log in",
        "password",
        "verify",
    )

    fun detectSafeObstacleDismissal(
        obs: ScreenObservation,
        goal: String,
    ): ActionProposal? {
        if (obs.nodes.isEmpty()) return null

        // Do not auto-dismiss if the user's actual goal mentions dismissing/skipping/cookies
        val goalLower = goal.lowercase()
        if (goalLower.contains("permission") || goalLower.contains("delete") || goalLower.contains("pay")) {
            return null
        }

        // Abort reflex immediately if the screen contains sensitive permission/payment/delete cues
        val fullScreenText = obs.nodes.joinToString(" ") { it.displayLabel().lowercase() }
        if (forbiddenDialogSignals.any { fullScreenText.contains(it) }) {
            return null
        }

        val clickableNodes = obs.nodes.filter { it.isClickable }

        // 1. Direct ad-skip / rating-nag / "Not now" modal dismissal
        for (phrase in safeDismissLabels) {
            val hit = clickableNodes.firstOrNull { node ->
                val label = node.displayLabel().trim().lowercase()
                label == phrase || (phrase.length >= 7 && label.startsWith(phrase) && label.length <= 24)
            }
            if (hit != null) {
                val label = hit.displayLabel()
                return ActionProposal(
                    kind = ActionKind.TAP,
                    sourceFrameId = obs.frameId,
                    displayGeneration = obs.displayGeneration,
                    steeringRevision = obs.steeringRevision,
                    targetNodeId = hit.nodeId,
                    targetBounds = hit.bounds,
                    humanReadableSummary = "Dismissed popup (\"$label\")",
                )
            }
        }

        // 2. Cookie banner dismissal (only when cookie context text is actually on screen)
        if (cookieContextSignals.any { fullScreenText.contains(it) }) {
            for (phrase in cookieDismissLabels) {
                val hit = clickableNodes.firstOrNull { node ->
                    node.displayLabel().trim().lowercase() == phrase
                }
                if (hit != null) {
                    val label = hit.displayLabel()
                    return ActionProposal(
                        kind = ActionKind.TAP,
                        sourceFrameId = obs.frameId,
                        displayGeneration = obs.displayGeneration,
                        steeringRevision = obs.steeringRevision,
                        targetNodeId = hit.nodeId,
                        targetBounds = hit.bounds,
                        humanReadableSummary = "Cleared cookie banner (\"$label\")",
                    )
                }
            }
        }

        return null
    }
}
