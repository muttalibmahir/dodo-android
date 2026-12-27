package com.dodo.agent.voice

import org.junit.Assert.assertTrue
import org.junit.Test

class InterruptionIntentClassifierTest {

    @Test
    fun stopAlwaysTriggersHardStop() {
        assertTrue(
            InterruptionIntentClassifier.classify("Stop", isTaskActive = true, isAwaitingConfirmation = false)
                is InterruptionIntent.HardStop
        )
        assertTrue(
            InterruptionIntentClassifier.classify("Hey Dodo, stop now!", isTaskActive = true, isAwaitingConfirmation = true)
                is InterruptionIntent.HardStop
        )
    }

    @Test
    fun sideQuestionKeepsWorkRunning() {
        val intent = InterruptionIntentClassifier.classify(
            "What are you doing?",
            isTaskActive = true,
            isAwaitingConfirmation = false,
        )
        assertTrue(intent is InterruptionIntent.SideConversation)
    }

    @Test
    fun midTaskModificationClassifiesAsRedirectSteering() {
        val intent = InterruptionIntentClassifier.classify(
            "actually make the reminder for 6 pm instead",
            isTaskActive = true,
            isAwaitingConfirmation = false,
        )
        assertTrue(intent is InterruptionIntent.RedirectSteering)
    }

    @Test
    fun confirmationPromptUnderstandsYesAndNo() {
        assertTrue(
            InterruptionIntentClassifier.classify("yes go ahead", isTaskActive = true, isAwaitingConfirmation = true)
                is InterruptionIntent.ConfirmYes
        )
        assertTrue(
            InterruptionIntentClassifier.classify("no cancel", isTaskActive = true, isAwaitingConfirmation = true)
                is InterruptionIntent.ConfirmNo
        )
    }
}
