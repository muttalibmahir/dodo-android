package com.dodo.agent.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Concurrency and interruption guard inspired by `inside-skydive`'s `DesktopInput.InputGuard`.
 *
 * Separates four independent invalidation axes:
 *  1. `displayGeneration` - window, display, or rotation changed
 *  2. `steeringRevision`  - user redirected or added instructions mid-task
 *  3. `userListeningPause`- user started speaking (natural conversational barge-in)
 *  4. `hardStopRequested` - user explicitly said "Stop" or tapped Stop
 */
class InputGuard {
    private val displayGen = AtomicLong(1L)
    private val steeringRev = AtomicLong(0L)
    private val frameCounter = AtomicLong(0L)
    private val abortCounter = AtomicLong(0L)

    private val agentActing = AtomicBoolean(false)
    private val physicalInterruption = AtomicBoolean(false)
    private val freshPictureRequired = AtomicBoolean(false)
    private val hardStop = AtomicBoolean(false)
    private val pausedByUser = AtomicBoolean(false)
    private val listeningBargeIn = AtomicBoolean(false)

    private val _abortEpoch = MutableStateFlow(0L)
    val abortEpoch: StateFlow<Long> = _abortEpoch.asStateFlow()

    fun nextFrameId(): Long = frameCounter.incrementAndGet()
    fun currentDisplayGeneration(): Long = displayGen.get()
    fun currentSteeringRevision(): Long = steeringRev.get()

    fun bumpDisplayGeneration(): Long = displayGen.incrementAndGet()

    fun bumpSteeringRevision(): Long {
        val next = steeringRev.incrementAndGet()
        freshPictureRequired.set(true)
        triggerAbortEpoch()
        return next
    }

    /** Called when user begins speaking mid-task: pause speech/dispatch, keep task alive. */
    fun onVoiceBargeInStart() {
        listeningBargeIn.set(true)
        triggerAbortEpoch()
    }

    /** Called when user finishes speaking without saying "Stop": allow task to continue. */
    fun onVoiceBargeInEnd() {
        listeningBargeIn.set(false)
    }

    fun isVoiceBargeInActive(): Boolean = listeningBargeIn.get()

    fun onPhysicalUserTouch() {
        if (!agentActing.get()) {
            physicalInterruption.set(true)
            freshPictureRequired.set(true)
            bumpDisplayGeneration()
            triggerAbortEpoch()
        }
    }

    fun triggerHardStop() {
        hardStop.set(true)
        pausedByUser.set(false)
        listeningBargeIn.set(false)
        triggerAbortEpoch()
    }

    fun pauseByUser() {
        pausedByUser.set(true)
        triggerAbortEpoch()
    }

    fun resumeByUser() {
        pausedByUser.set(false)
        freshPictureRequired.set(true)
    }

    fun resetForNewTask() {
        hardStop.set(false)
        pausedByUser.set(false)
        listeningBargeIn.set(false)
        physicalInterruption.set(false)
        freshPictureRequired.set(false)
    }

    fun isHardStopped(): Boolean = hardStop.get()
    fun isPausedByUser(): Boolean = pausedByUser.get()
    fun consumePhysicalInterruption(): Boolean = physicalInterruption.getAndSet(false)
    fun consumeFreshObservationRequirement(): Boolean = freshPictureRequired.getAndSet(false)

    fun beginAgentAction(expectedDisplayGen: Long, expectedSteeringRev: Long): Boolean {
        if (hardStop.get() || pausedByUser.get() || listeningBargeIn.get()) return false
        if (physicalInterruption.get() || freshPictureRequired.get()) return false
        if (displayGen.get() != expectedDisplayGen) return false
        if (steeringRev.get() != expectedSteeringRev) return false
        return agentActing.compareAndSet(false, true)
    }

    fun endAgentAction() {
        agentActing.set(false)
    }

    fun isAgentActing(): Boolean = agentActing.get()

    fun isProposalCurrent(expectedDisplayGen: Long, expectedSteeringRev: Long): Boolean {
        return !hardStop.get() &&
            !pausedByUser.get() &&
            !listeningBargeIn.get() &&
            displayGen.get() == expectedDisplayGen &&
            steeringRev.get() == expectedSteeringRev
    }

    private fun triggerAbortEpoch() {
        _abortEpoch.value = abortCounter.incrementAndGet()
    }
}
