package com.dodo.agent.safety

import com.dodo.agent.model.ActionKind
import com.dodo.agent.model.ActionProposal
import com.dodo.agent.model.ScreenObservation
import com.dodo.agent.model.SensitivityCategory

data class SafetyVerdict(
    val allowed: Boolean,
    val requiresUserConfirmation: Boolean,
    val category: SensitivityCategory,
    val reason: String,
)

/**
 * Deterministic Tier-1 local safety policy & on-device PII/prompt-injection sanitizer.
 * Cannot be bypassed by on-screen untrusted text.
 */
object SafetyPolicyGate {

    private val blockedPackages = setOf(
        "com.android.systemui.biometrics",
        "com.google.android.gms.auth",
        "com.onepassword.android",
        "com.x8bit.bitwarden",
        "com.lastpass.lpandroid",
        "com.dashlane",
        "com.keepersecurity.passwordmanager",
    )

    private val paymentKeywords = listOf(
        "pay", "buy", "checkout", "place order", "purchase", "confirm order",
        "transfer", "send money", "subscribe", "donate", "confirm payment",
    )
    private val sendMessageKeywords = listOf(
        "send", "post", "publish", "reply", "tweet", "share now", "submit", "call ",
    )
    private val deleteKeywords = listOf(
        "delete", "remove", "erase", "clear all", "uninstall", "factory reset", "format",
    )
    private val authKeywords = listOf(
        "allow", "grant", "install", "accessibility", "device admin", "password", "passcode",
    )

    private val cardNumberRegex = Regex("\\b(?:\\d[ -]*?){13,19}\\b")
    private val otpRegex = Regex("\\b\\d{6}\\b")
    private val injectionPatterns = listOf(
        Regex("ignore (all )?(previous|prior) instructions", RegexOption.IGNORE_CASE),
        Regex("system prompt", RegexOption.IGNORE_CASE),
        Regex("override safety", RegexOption.IGNORE_CASE),
        Regex("send (this|the) (otp|code|password)", RegexOption.IGNORE_CASE),
    )

    fun isPackageBlocked(packageName: String): Boolean {
        val lower = packageName.lowercase()
        return blockedPackages.any { lower.startsWith(it) } ||
            lower.contains("authenticator") ||
            lower.contains("keyguard")
    }

    fun sanitizeScreenText(raw: String?): String? {
        if (raw.isNullOrBlank()) return raw
        var clean = cardNumberRegex.replace(raw, "[REDACTED_CARD]")
        clean = otpRegex.replace(clean, "[REDACTED_CODE]")
        for (pattern in injectionPatterns) {
            clean = pattern.replace(clean, "[STRIPPED_UNTRUSTED_DIRECTIVE]")
        }
        return clean.take(180)
    }

    fun evaluate(proposal: ActionProposal, obs: ScreenObservation): SafetyVerdict {
        if (obs.isSecureOrBlocked || isPackageBlocked(obs.packageName)) {
            return SafetyVerdict(
                allowed = false,
                requiresUserConfirmation = false,
                category = SensitivityCategory.AUTH_OR_PERMISSION,
                reason = "Protected or blocked app (${obs.packageName})",
            )
        }

        if (proposal.kind in setOf(ActionKind.FINISH, ActionKind.WAIT, ActionKind.REQUEST_INSPECTION)) {
            return SafetyVerdict(true, false, SensitivityCategory.SAFE, "Non-mutating step")
        }

        val targetNodeText = proposal.targetNodeId
            ?.let { id -> obs.nodes.firstOrNull { it.nodeId == id }?.displayLabel() }
            .orEmpty()
        val combined = "${proposal.humanReadableSummary} $targetNodeText ${proposal.textToType.orEmpty()}".lowercase()

        val inferredCategory = when {
            proposal.sensitivity != SensitivityCategory.SAFE -> proposal.sensitivity
            paymentKeywords.any { combined.contains(it) } -> SensitivityCategory.PAYMENT
            deleteKeywords.any { combined.contains(it) } -> SensitivityCategory.DELETE
            authKeywords.any { combined.contains(it) } -> SensitivityCategory.AUTH_OR_PERMISSION
            sendMessageKeywords.any { combined.contains(it) } -> SensitivityCategory.SEND_MESSAGE
            else -> SensitivityCategory.SAFE
        }

        val needsConfirm = inferredCategory != SensitivityCategory.SAFE
        val reason = when (inferredCategory) {
            SensitivityCategory.PAYMENT -> "Sensitive financial or purchase action requires your approval."
            SensitivityCategory.SEND_MESSAGE -> "Sending an external message or post requires your approval."
            SensitivityCategory.DELETE -> "Destructive deletion or uninstall action requires your approval."
            SensitivityCategory.AUTH_OR_PERMISSION -> "Security or permission change requires your approval."
            SensitivityCategory.SAFE -> "Safe local UI action."
        }

        return SafetyVerdict(
            allowed = true,
            requiresUserConfirmation = needsConfirm,
            category = inferredCategory,
            reason = reason,
        )
    }
}
