package com.dodo.agent.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InputGuardTest {

    @Test
    fun staleDisplayGenerationRejectsAction() {
        val guard = InputGuard()
        val gen = guard.currentDisplayGeneration()
        val rev = guard.currentSteeringRevision()

        assertTrue(guard.isProposalCurrent(gen, rev))
        guard.bumpDisplayGeneration()
        assertFalse(guard.isProposalCurrent(gen, rev))
        assertFalse(guard.beginAgentAction(gen, rev))
    }

    @Test
    fun voiceBargeInPausesDispatchWithoutHardStopAndResumesCleanly() {
        val guard = InputGuard()
        val gen = guard.currentDisplayGeneration()
        val rev = guard.currentSteeringRevision()

        guard.onVoiceBargeInStart()
        assertTrue(guard.isVoiceBargeInActive())
        assertFalse(guard.isHardStopped())
        assertFalse(guard.beginAgentAction(gen, rev))

        guard.onVoiceBargeInEnd()
        assertFalse(guard.isVoiceBargeInActive())
        assertTrue(guard.beginAgentAction(gen, rev))
        guard.endAgentAction()
    }

    @Test
    fun hardStopPreventsFurtherExecutionUntilReset() {
        val guard = InputGuard()
        val gen = guard.currentDisplayGeneration()
        val rev = guard.currentSteeringRevision()

        guard.triggerHardStop()
        assertTrue(guard.isHardStopped())
        assertFalse(guard.beginAgentAction(gen, rev))

        guard.resetForNewTask()
        assertFalse(guard.isHardStopped())
        assertTrue(guard.beginAgentAction(gen, rev))
        guard.endAgentAction()
    }
}
