package com.dodo.agent.inference

import com.dodo.agent.model.ActionKind
import com.dodo.agent.model.ActionProposal
import com.dodo.agent.model.ScreenObservation
import com.dodo.agent.model.SwipeDirection

/**
 * Parses compact grammar-constrained opcodes emitted by the on-device planner.
 * Short 5–15 token opcodes dramatically reduce mobile decode latency and thermal output.
 *
 * Supported grammar:
 *   TAP(<nodeId>)
 *   TAP_XY(<x>, <y>)
 *   LONG_PRESS(<nodeId>)
 *   TYPE(<nodeId>, "<text>")
 *   OPEN_APP("<appNameOrPackage>")
 *   SWIPE(UP|DOWN|LEFT|RIGHT)
 *   BACK() | HOME() | RECENTS() | WAIT()
 *   REQUEST_INSPECTION()
 *   FINISH("<summary>")
 */
object ActionOpcodeParser {

    private val tapRegex = Regex("""^TAP\((\d+)\)$""", RegexOption.IGNORE_CASE)
    private val tapXyRegex = Regex("""^TAP_XY\((\d+(?:\.\d+)?)\s*,\s*(\d+(?:\.\d+)?)\)$""", RegexOption.IGNORE_CASE)
    private val longPressRegex = Regex("""^LONG_PRESS\((\d+)\)$""", RegexOption.IGNORE_CASE)
    private val typeRegex = Regex("""^TYPE\((\d+)\s*,\s*"(.*)"\)$""", RegexOption.IGNORE_CASE)
    private val openAppRegex = Regex("""^OPEN_APP\("(.*)"\)$""", RegexOption.IGNORE_CASE)
    private val swipeRegex = Regex("""^SWIPE\((UP|DOWN|LEFT|RIGHT)\)$""", RegexOption.IGNORE_CASE)
    private val finishRegex = Regex("""^FINISH\("(.*)"\)$""", RegexOption.IGNORE_CASE)

    fun parse(rawOpcode: String, obs: ScreenObservation): ActionProposal {
        val line = rawOpcode.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()

        tapRegex.matchEntire(line)?.let { m ->
            val nodeId = m.groupValues[1].toInt()
            val node = obs.nodes.firstOrNull { it.nodeId == nodeId }
            val label = node?.displayLabel() ?: "#$nodeId"
            return ActionProposal(
                kind = ActionKind.TAP,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                targetNodeId = nodeId,
                targetBounds = node?.bounds,
                humanReadableSummary = "Tap \"$label\"",
                spokenUpdate = "Tapping $label.",
            )
        }

        tapXyRegex.matchEntire(line)?.let { m ->
            val x = m.groupValues[1].toFloat()
            val y = m.groupValues[2].toFloat()
            return ActionProposal(
                kind = ActionKind.TAP,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                targetPointX = x,
                targetPointY = y,
                humanReadableSummary = "Tap at (${x.toInt()}, ${y.toInt()})",
                spokenUpdate = "Tapping target.",
            )
        }

        longPressRegex.matchEntire(line)?.let { m ->
            val nodeId = m.groupValues[1].toInt()
            val node = obs.nodes.firstOrNull { it.nodeId == nodeId }
            val label = node?.displayLabel() ?: "#$nodeId"
            return ActionProposal(
                kind = ActionKind.LONG_PRESS,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                targetNodeId = nodeId,
                targetBounds = node?.bounds,
                humanReadableSummary = "Long press \"$label\"",
                spokenUpdate = "Holding $label.",
            )
        }

        typeRegex.matchEntire(line)?.let { m ->
            val nodeId = m.groupValues[1].toInt()
            val text = m.groupValues[2].replace("\\\"", "\"")
            val node = obs.nodes.firstOrNull { it.nodeId == nodeId }
            return ActionProposal(
                kind = ActionKind.TYPE,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                targetNodeId = nodeId,
                targetBounds = node?.bounds,
                textToType = text,
                humanReadableSummary = "Type \"$text\"",
                spokenUpdate = "Typing that in.",
            )
        }

        openAppRegex.matchEntire(line)?.let { m ->
            val app = m.groupValues[1]
            return ActionProposal(
                kind = ActionKind.OPEN_APP,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                packageName = app,
                humanReadableSummary = "Open $app",
                spokenUpdate = "Opening $app.",
            )
        }

        swipeRegex.matchEntire(line)?.let { m ->
            val dir = SwipeDirection.valueOf(m.groupValues[1].uppercase())
            return ActionProposal(
                kind = ActionKind.SWIPE,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                swipeDirection = dir,
                humanReadableSummary = "Swipe ${dir.name.lowercase()}",
                spokenUpdate = "Scrolling ${dir.name.lowercase()}.",
            )
        }

        finishRegex.matchEntire(line)?.let { m ->
            val summary = m.groupValues[1]
            return ActionProposal(
                kind = ActionKind.FINISH,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                humanReadableSummary = summary,
                spokenUpdate = summary,
            )
        }

        return when (line.uppercase()) {
            "BACK()" -> ActionProposal(
                kind = ActionKind.BACK,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                humanReadableSummary = "Go back",
                spokenUpdate = "Going back.",
            )
            "HOME()" -> ActionProposal(
                kind = ActionKind.HOME,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                humanReadableSummary = "Go to Home screen",
                spokenUpdate = "Going home.",
            )
            "RECENTS()" -> ActionProposal(
                kind = ActionKind.RECENTS,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                humanReadableSummary = "Open recent apps",
            )
            "REQUEST_INSPECTION()" -> ActionProposal(
                kind = ActionKind.REQUEST_INSPECTION,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                humanReadableSummary = "Inspecting screen visually",
            )
            else -> ActionProposal(
                kind = ActionKind.WAIT,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                humanReadableSummary = "Waiting for screen update",
            )
        }
    }
}
