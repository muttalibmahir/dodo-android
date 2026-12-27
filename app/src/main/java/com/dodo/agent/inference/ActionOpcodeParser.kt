package com.dodo.agent.inference

import com.dodo.agent.model.ActionKind
import com.dodo.agent.model.ActionProposal
import com.dodo.agent.model.ScreenObservation
import com.dodo.agent.model.SwipeDirection
import com.dodo.agent.model.UiRect

/**
 * Parses compact action opcodes emitted by Gemma 4 / LiteRT-LM or the offline starter planner.
 * Robustly extracts the first valid opcode even if the VLM adds markdown fences or brief labels.
 *
 * Supported opcodes:
 *   TAP(<nodeId>)
 *   TAP_PCT(<x_0_to_1000>, <y_0_to_1000>)  // Normalized screen coordinates for visual targets (stories, icons)
 *   TAP_XY(<x>, <y>)
 *   LONG_PRESS(<nodeId>)
 *   TYPE(<nodeId>, "<text>")
 *   OPEN_APP("<installedAppName>")
 *   SWIPE(UP|DOWN|LEFT|RIGHT)
 *   BACK() | HOME() | RECENTS() | WAIT()
 *   REQUEST_INSPECTION()
 *   FINISH("<summary>")
 */
object ActionOpcodeParser {

    private val tapRegex = Regex("""TAP\(\s*#?(\d+)\s*\)""", RegexOption.IGNORE_CASE)
    private val tapPctRegex = Regex("""TAP_PCT\(\s*(\d+(?:\.\d+)?)\s*,\s*(\d+(?:\.\d+)?)\s*\)""", RegexOption.IGNORE_CASE)
    private val tapXyRegex = Regex("""TAP_XY\(\s*(\d+(?:\.\d+)?)\s*,\s*(\d+(?:\.\d+)?)\s*\)""", RegexOption.IGNORE_CASE)
    private val longPressRegex = Regex("""LONG_PRESS\(\s*#?(\d+)\s*\)""", RegexOption.IGNORE_CASE)
    private val typeRegex = Regex("""TYPE\(\s*#?(\d+)\s*,\s*"([^"]*)"\s*\)""", RegexOption.IGNORE_CASE)
    private val openAppRegex = Regex("""OPEN_APP\(\s*"([^"]+)"\s*\)""", RegexOption.IGNORE_CASE)
    private val swipeRegex = Regex("""SWIPE\(\s*(UP|DOWN|LEFT|RIGHT)\s*\)""", RegexOption.IGNORE_CASE)
    private val finishRegex = Regex("""FINISH\(\s*"([^"]*)"\s*\)""", RegexOption.IGNORE_CASE)
    private val backRegex = Regex("""\bBACK\(\s*\)""", RegexOption.IGNORE_CASE)
    private val homeRegex = Regex("""\bHOME\(\s*\)""", RegexOption.IGNORE_CASE)
    private val recentsRegex = Regex("""\bRECENTS\(\s*\)""", RegexOption.IGNORE_CASE)
    private val inspectRegex = Regex("""\bREQUEST_INSPECTION\(\s*\)""", RegexOption.IGNORE_CASE)

    /** Extracts the first recognized opcode token anywhere inside an LLM/VLM response string. */
    fun extractOpcodeFromRaw(raw: String): String? {
        val cleaned = raw.replace("```", " ").trim()
        val matchers = listOf(
            typeRegex,
            tapPctRegex,
            tapXyRegex,
            tapRegex,
            longPressRegex,
            openAppRegex,
            swipeRegex,
            finishRegex,
            backRegex,
            homeRegex,
            recentsRegex,
            inspectRegex,
        )
        return matchers
            .mapNotNull { it.find(cleaned) }
            .minByOrNull { it.range.first }
            ?.value
    }

    fun parse(rawOpcode: String, obs: ScreenObservation): ActionProposal {
        val line = extractOpcodeFromRaw(rawOpcode) ?: rawOpcode.trim()

        tapRegex.find(line)?.let { m ->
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

        tapPctRegex.find(line)?.let { m ->
            val xNorm = m.groupValues[1].toFloat().coerceIn(0f, 1000f)
            val yNorm = m.groupValues[2].toFloat().coerceIn(0f, 1000f)
            val px = (xNorm / 1000f) * obs.screenWidthPx
            val py = (yNorm / 1000f) * obs.screenHeightPx
            val half = 48
            val rect = UiRect(
                left = (px - half).toInt().coerceAtLeast(0),
                top = (py - half).toInt().coerceAtLeast(0),
                right = (px + half).toInt().coerceAtMost(obs.screenWidthPx),
                bottom = (py + half).toInt().coerceAtMost(obs.screenHeightPx),
            )
            return ActionProposal(
                kind = ActionKind.TAP,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                targetPointX = px,
                targetPointY = py,
                targetBounds = rect,
                humanReadableSummary = "Tap visual target",
                spokenUpdate = "Tapping target.",
            )
        }

        tapXyRegex.find(line)?.let { m ->
            val x = m.groupValues[1].toFloat()
            val y = m.groupValues[2].toFloat()
            val half = 44
            return ActionProposal(
                kind = ActionKind.TAP,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                targetPointX = x,
                targetPointY = y,
                targetBounds = UiRect(
                    left = (x - half).toInt().coerceAtLeast(0),
                    top = (y - half).toInt().coerceAtLeast(0),
                    right = (x + half).toInt().coerceAtMost(obs.screenWidthPx),
                    bottom = (y + half).toInt().coerceAtMost(obs.screenHeightPx),
                ),
                humanReadableSummary = "Tap at (${x.toInt()}, ${y.toInt()})",
                spokenUpdate = "Tapping target.",
            )
        }

        longPressRegex.find(line)?.let { m ->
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

        typeRegex.find(line)?.let { m ->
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

        openAppRegex.find(line)?.let { m ->
            val app = m.groupValues[1].trim()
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

        swipeRegex.find(line)?.let { m ->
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

        finishRegex.find(line)?.let { m ->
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

        if (backRegex.containsMatchIn(line)) {
            return ActionProposal(
                kind = ActionKind.BACK,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                humanReadableSummary = "Go back",
                spokenUpdate = "Going back.",
            )
        }
        if (homeRegex.containsMatchIn(line)) {
            return ActionProposal(
                kind = ActionKind.HOME,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                humanReadableSummary = "Go to Home screen",
                spokenUpdate = "Going home.",
            )
        }
        if (recentsRegex.containsMatchIn(line)) {
            return ActionProposal(
                kind = ActionKind.RECENTS,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                humanReadableSummary = "Open recent apps",
            )
        }
        if (inspectRegex.containsMatchIn(line)) {
            return ActionProposal(
                kind = ActionKind.REQUEST_INSPECTION,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                humanReadableSummary = "Inspecting screen visually",
            )
        }

        return ActionProposal(
            kind = ActionKind.WAIT,
            sourceFrameId = obs.frameId,
            displayGeneration = obs.displayGeneration,
            steeringRevision = obs.steeringRevision,
            humanReadableSummary = "Waiting for screen update",
        )
    }
}
