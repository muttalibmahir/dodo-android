package com.dodo.agent.model

import java.util.UUID

data class UiRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
    val isEmpty: Boolean get() = width <= 0 || height <= 0
}

data class UiNodeSnapshot(
    val nodeId: Int,
    val viewIdResourceName: String?,
    val className: String?,
    val text: String?,
    val contentDescription: String?,
    val bounds: UiRect,
    val isClickable: Boolean,
    val isEditable: Boolean,
    val isScrollable: Boolean,
    val isFocused: Boolean,
    val isPassword: Boolean,
) {
    fun displayLabel(): String {
        val raw = text?.takeIf { it.isNotBlank() }
            ?: contentDescription?.takeIf { it.isNotBlank() }
            ?: viewIdResourceName?.substringAfterLast('/')
            ?: className?.substringAfterLast('.')
            ?: "element"
        return if (isPassword) "[REDACTED_PASSWORD]" else raw.take(64)
    }
}

data class FrameTileMetadata(
    val sourceWidth: Int,
    val sourceHeight: Int,
    val scaledWidth: Int,
    val scaledHeight: Int,
    val patchSize: Int,
    val tileCount: Int,
)

data class ScreenObservation(
    val frameId: Long,
    val displayGeneration: Long,
    val steeringRevision: Long,
    val capturedAtElapsedMs: Long,
    val packageName: String,
    val nodes: List<UiNodeSnapshot>,
    val focusedFieldText: String?,
    val isSecureOrBlocked: Boolean = false,
    val blockReason: String? = null,
    val frameTileMeta: FrameTileMetadata? = null,
    val compressedJpegBytes: ByteArray? = null,
    val screenWidthPx: Int = 1080,
    val screenHeightPx: Int = 2400,
) {
    fun isSparseOrOpaque(): Boolean = nodes.count { it.isClickable || it.isEditable } < 2

    fun toCompactPromptText(maxNodes: Int = 65): String {
        if (isSecureOrBlocked) return "[PROTECTED_SCREEN: ${blockReason ?: "FLAG_SECURE"}]"
        val sb = StringBuilder()
        sb.appendLine("APP=$packageName SCREEN=${screenWidthPx}x${screenHeightPx} NODES=${nodes.size}")
        nodes.take(maxNodes).forEach { n ->
            val flags = buildString {
                if (n.isClickable) append("C")
                if (n.isEditable) append("E")
                if (n.isScrollable) append("S")
                if (n.isFocused) append("F")
            }
            sb.appendLine(
                "[#${n.nodeId} $flags (${n.bounds.left},${n.bounds.top},${n.bounds.right},${n.bounds.bottom})] ${n.displayLabel()}"
            )
        }
        return sb.toString()
    }
}

enum class ActionKind {
    TAP,
    LONG_PRESS,
    SWIPE,
    TYPE,
    TYPE_AND_SUBMIT,
    PRESS_ENTER,
    COPY_NODE,
    PASTE_INTO_NODE,
    OPEN_APP,
    BACK,
    HOME,
    RECENTS,
    OPEN_NOTIFICATIONS,
    OPEN_QUICK_SETTINGS,
    HIDE_KEYBOARD,
    WAIT,
    REQUEST_INSPECTION,
    ASK_USER,
    FINISH,
}

enum class SwipeDirection { UP, DOWN, LEFT, RIGHT }

enum class SensitivityCategory {
    SAFE,
    PAYMENT,
    SEND_MESSAGE,
    DELETE,
    AUTH_OR_PERMISSION,
}

data class ActionProposal(
    val proposalId: String = UUID.randomUUID().toString(),
    val kind: ActionKind,
    val sourceFrameId: Long,
    val displayGeneration: Long,
    val steeringRevision: Long,
    val targetNodeId: Int? = null,
    val targetPointX: Float? = null,
    val targetPointY: Float? = null,
    val targetBounds: UiRect? = null,
    val inspectCropBounds: UiRect? = null,
    val textToType: String? = null,
    val packageName: String? = null,
    val swipeDirection: SwipeDirection? = null,
    val questionForUser: String? = null,
    val sensitivity: SensitivityCategory = SensitivityCategory.SAFE,
    val humanReadableSummary: String,
    val spokenUpdate: String? = null,
)

enum class ThermalProfile {
    FULL,
    TREE_ONLY_ECO,
    DUTY_CYCLED,
    PAUSED,
}

enum class AcceleratorBackend {
    NPU,
    GPU,
    CPU,
}

data class ModelTierConfig(
    val modelId: String,
    val kvQuantization: String,
    val maxContextTokens: Int,
    val unifiedAudioVision: Boolean,
    val lazyVisionModelId: String?,
    val preferredBackend: AcceleratorBackend,
)

enum class AgentPhase {
    IDLE,
    USER_PROMPT,
    LISTENING,
    OBSERVING,
    PLANNING,
    AWAITING_CONFIRMATION,
    AWAITING_USER_ANSWER,
    ACTING,
    VERIFYING,
    SPEAKING,
    PAUSED_USER,
    PAUSED_THERMAL,
    COMPLETED,
    STOPPED,
    ERROR,
}

data class PendingConfirmation(
    val proposal: ActionProposal,
    val boundDisplayGeneration: Long,
    val boundSteeringRevision: Long,
    val reason: String,
)

data class PendingClarification(
    val clarificationId: String = UUID.randomUUID().toString(),
    val question: String,
    val createdAtMs: Long = System.currentTimeMillis(),
)

data class LiveStepEvent(
    val id: String = UUID.randomUUID().toString(),
    val timestampMs: Long = System.currentTimeMillis(),
    val stepIndex: Int,
    val phase: AgentPhase,
    val message: String,
    val targetBounds: UiRect? = null,
)

data class ActionTrailItem(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val succeeded: Boolean? = null, // null = in progress, true = done, false = failed
)

data class TaskTurn(
    val id: String = UUID.randomUUID().toString(),
    val userCommand: String,
    val liveDetail: String = "",
    val actions: List<ActionTrailItem> = emptyList(),
    val finalSummary: String? = null,
    val isError: Boolean = false,
    val isFinished: Boolean = false,
)

data class LiveAgentState(
    val phase: AgentPhase = AgentPhase.IDLE,
    val isAccessibilityEnabled: Boolean = false,
    val isWakeWordListening: Boolean = false,
    val isVoiceCapturing: Boolean = false,
    val activeTaskId: String? = null,
    val currentGoal: String = "",
    val liveStatusText: String = "Say \"Hey Dodo\" or type a command below",
    val liveTranscript: String = "",
    val activeHighlightBounds: UiRect? = null,
    val activeHighlightLabel: String? = null,
    val stepIndex: Int = 0,
    val steeringRevision: Long = 0L,
    val thermalProfile: ThermalProfile = ThermalProfile.FULL,
    val thermalHeadroom: Float = 0f,
    val activeModelId: String = "unloaded",
    val isModelLoading: Boolean = false,
    val pendingConfirmation: PendingConfirmation? = null,
    val pendingClarification: PendingClarification? = null,
    val recentEvents: List<LiveStepEvent> = emptyList(),
    val conversationTurns: List<TaskTurn> = emptyList(),
) {
    val isTaskActive: Boolean
        get() = phase in setOf(
            AgentPhase.OBSERVING,
            AgentPhase.PLANNING,
            AgentPhase.AWAITING_CONFIRMATION,
            AgentPhase.AWAITING_USER_ANSWER,
            AgentPhase.ACTING,
            AgentPhase.VERIFYING,
            AgentPhase.SPEAKING,
            AgentPhase.LISTENING,
            AgentPhase.PAUSED_USER,
        ) && activeTaskId != null
}

data class StepRecord(
    val stepIndex: Int,
    val actionSummary: String,
    val verified: Boolean,
    val timestampMs: Long = System.currentTimeMillis(),
)

data class TaskCheckpoint(
    val taskId: String,
    val originalGoal: String,
    val currentGoal: String,
    val stepIndex: Int,
    val steeringRevision: Long,
    val status: String,
    val lastProposalId: String?,
    val recentSteps: List<StepRecord>,
    val subGoals: List<String> = emptyList(),
    val currentSubGoalIndex: Int = 0,
    val userClarifications: List<String> = emptyList(),
    val updatedAtMs: Long = System.currentTimeMillis(),
) {
    fun toCompactHistory(limit: Int = 6): String {
        if (recentSteps.isEmpty()) return "NONE"
        return recentSteps.takeLast(limit).joinToString("\n") {
            "step ${it.stepIndex}: ${it.actionSummary} [${if (it.verified) "OK" else "FAILED"}]"
        }
    }
}
