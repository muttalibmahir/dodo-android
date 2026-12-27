package com.dodo.agent.voice

sealed class InterruptionIntent {
    data object HardStop : InterruptionIntent()
    data object Pause : InterruptionIntent()
    data object Resume : InterruptionIntent()
    data object ConfirmYes : InterruptionIntent()
    data object ConfirmNo : InterruptionIntent()
    data class SideConversation(val utterance: String) : InterruptionIntent()
    data class RedirectSteering(val instruction: String) : InterruptionIntent()
    data class NewTask(val goal: String) : InterruptionIntent()
}

/**
 * Classifies mid-task voice or floating-text-box utterances so Dodo behaves like a natural
 * conversational assistant:
 *  - Stops immediately on "stop" / "cancel" / "abort"
 *  - Answers casual side questions and automatically continues the ongoing work
 *  - Merges steering corrections into the active task without losing progress
 */
object InterruptionIntentClassifier {

    private val stopRegex = Regex(
        """^(?:hey\s+dodo[\s,]*)?(?:stop|stop\s+it|stop\s+now|stop\s+everything|cancel|cancel\s+that|abort|quit|freeze|never\s*mind)[\s.!]*$""",
        RegexOption.IGNORE_CASE,
    )
    private val pauseRegex = Regex(
        """^(?:hey\s+dodo[\s,]*)?(?:wait|pause|hold\s+on|one\s+second|hang\s+on)[\s.!]*$""",
        RegexOption.IGNORE_CASE,
    )
    private val resumeRegex = Regex(
        """^(?:hey\s+dodo[\s,]*)?(?:continue|resume|keep\s+going|go\s+ahead|carry\s+on)[\s.!]*$""",
        RegexOption.IGNORE_CASE,
    )
    private val yesRegex = Regex(
        """^(?:(?:yes|yeah|yep|sure|ok|okay|approve|confirm|go\s+ahead|do\s+it)[\s,!.]*)+$""",
        RegexOption.IGNORE_CASE,
    )
    private val noRegex = Regex(
        """^(?:(?:no|nope|don't|do\s+not|cancel|stop|decline|reject)[\s,!.]*)+$""",
        RegexOption.IGNORE_CASE,
    )
    private val sideTalkRegex = Regex(
        """^(?:what\s+are\s+you\s+doing|what\s+step|status|thanks|thank\s+you|okay|ok|nice|cool|good\s+job|got\s+it|uh\s*huh|hello|hi)[\s.?!]*$""",
        RegexOption.IGNORE_CASE,
    )

    fun classify(
        rawUtterance: String,
        isTaskActive: Boolean,
        isAwaitingConfirmation: Boolean,
    ): InterruptionIntent {
        val cleaned = stripWakeWord(rawUtterance).trim()
        if (cleaned.isEmpty()) return InterruptionIntent.SideConversation("")

        // Always honor hard stop immediately — highest priority in every state
        if (stopRegex.matches(cleaned)) {
            return InterruptionIntent.HardStop
        }

        if (isAwaitingConfirmation) {
            if (yesRegex.matches(cleaned)) return InterruptionIntent.ConfirmYes
            if (noRegex.matches(cleaned)) return InterruptionIntent.ConfirmNo
        }

        if (!isTaskActive) {
            return InterruptionIntent.NewTask(cleaned)
        }

        return when {
            pauseRegex.matches(cleaned) -> InterruptionIntent.Pause
            resumeRegex.matches(cleaned) -> InterruptionIntent.Resume
            sideTalkRegex.matches(cleaned) || cleaned.endsWith("?") ->
                InterruptionIntent.SideConversation(cleaned)
            else -> InterruptionIntent.RedirectSteering(cleaned)
        }
    }

    fun stripWakeWord(raw: String): String {
        return raw.replace(Regex("""^\s*hey\s+dodo[\s,]*""", RegexOption.IGNORE_CASE), "").trim()
    }
}
