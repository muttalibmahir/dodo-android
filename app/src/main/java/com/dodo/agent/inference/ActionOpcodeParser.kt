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
 *   TAP(<nodeId>) | TAP_PCT(<x_0_to_1000>, <y_0_to_1000>) | TAP_XY(<x>, <y>)
 *   LONG_PRESS(<nodeId>) | LONG_PRESS_PCT(<x_0_to_1000>, <y_0_to_1000>)
 *   TYPE(<nodeId>, "<text>") | TYPE_SUBMIT(<nodeId>, "<text>") | ENTER()
 *   COPY(<nodeId>) | PASTE(<nodeId>)
 *   OPEN_APP("<installedAppName>")
 *   SWIPE(UP|DOWN|LEFT|RIGHT)
 *   BACK() | HOME() | RECENTS() | NOTIFICATIONS() | QUICK_SETTINGS() | HIDE_KEYBOARD() | WAIT()
 *   INSPECT(<x1>, <y1>, <x2>, <y2>) | REQUEST_INSPECTION()
 *   ASK_USER("<short question>")
 *   FINISH("<summary>")
 */
object ActionOpcodeParser {

    private val tapRegex = Regex("""\bTAP\(\s*#?(\d+)\s*\)""", RegexOption.IGNORE_CASE)
    private val tapPctRegex = Regex("""\bTAP_PCT\(\s*(\d+(?:\.\d+)?)\s*,\s*(\d+(?:\.\d+)?)\s*\)""", RegexOption.IGNORE_CASE)
    private val tapXyRegex = Regex("""\bTAP_XY\(\s*(\d+(?:\.\d+)?)\s*,\s*(\d+(?:\.\d+)?)\s*\)""", RegexOption.IGNORE_CASE)
    private val longPressRegex = Regex("""\bLONG_PRESS\(\s*#?(\d+)\s*\)""", RegexOption.IGNORE_CASE)
    private val longPressPctRegex = Regex("""\bLONG_PRESS_PCT\(\s*(\d+(?:\.\d+)?)\s*,\s*(\d+(?:\.\d+)?)\s*\)""", RegexOption.IGNORE_CASE)
    private val typeSubmitRegex = Regex("""\bTYPE_SUBMIT\(\s*#?(\d+)\s*,\s*"([^"]*)"\s*\)""", RegexOption.IGNORE_CASE)
    private val typeRegex = Regex("""\bTYPE\(\s*#?(\d+)\s*,\s*"([^"]*)"\s*\)""", RegexOption.IGNORE_CASE)
    private val copyRegex = Regex("""\bCOPY\(\s*#?(\d+)\s*\)""", RegexOption.IGNORE_CASE)
    private val pasteRegex = Regex("""\bPASTE\(\s*#?(\d+)\s*\)""", RegexOption.IGNORE_CASE)
    private val openAppRegex = Regex("""\bOPEN_APP\(\s*"([^"]+)"\s*\)""", RegexOption.IGNORE_CASE)
    private val swipeRegex = Regex("""\bSWIPE\(\s*(UP|DOWN|LEFT|RIGHT)\s*\)""", RegexOption.IGNORE_CASE)
    private val askUserRegex = Regex("""\bASK_USER\(\s*"([^"]+)"\s*\)""", RegexOption.IGNORE_CASE)
    private val finishRegex = Regex("""\bFINISH\(\s*"([^"]*)"\s*\)""", RegexOption.IGNORE_CASE)
    private val inspectCropRegex = Regex(
        """\bINSPECT\(\s*(\d+(?:\.\d+)?)\s*,\s*(\d+(?:\.\d+)?)\s*,\s*(\d+(?:\.\d+)?)\s*,\s*(\d+(?:\.\d+)?)\s*\)""",
        RegexOption.IGNORE_CASE,
    )
    private val enterRegex = Regex("""\bENTER\(\s*\)""", RegexOption.IGNORE_CASE)
    private val notificationsRegex = Regex("""\bNOTIFICATIONS\(\s*\)""", RegexOption.IGNORE_CASE)
    private val quickSettingsRegex = Regex("""\bQUICK_SETTINGS\(\s*\)""", RegexOption.IGNORE_CASE)
    private val hideKeyboardRegex = Regex("""\bHIDE_KEYBOARD\(\s*\)""", RegexOption.IGNORE_CASE)
    private val backRegex = Regex("""\bBACK\(\s*\)""", RegexOption.IGNORE_CASE)
    private val homeRegex = Regex("""\bHOME\(\s*\)""", RegexOption.IGNORE_CASE)
    private val recentsRegex = Regex("""\bRECENTS\(\s*\)""", RegexOption.IGNORE_CASE)
    private val inspectRegex = Regex("""\bREQUEST_INSPECTION\(\s*\)""", RegexOption.IGNORE_CASE)

    /** Extracts the first recognized opcode token anywhere inside an LLM/VLM response string. */
    fun extractOpcodeFromRaw(raw: String): String? {
        val cleaned = raw.replace("```", " ").trim()
        val matchers = listOf(
            typeSubmitRegex,
            typeRegex,
            longPressPctRegex,
            longPressRegex,
            tapPctRegex,
            tapXyRegex,
            tapRegex,
            copyRegex,
            pasteRegex,
            openAppRegex,
            swipeRegex,
            askUserRegex,
            finishRegex,
            inspectCropRegex,
            enterRegex,
            notificationsRegex,
            quickSettingsRegex,
            hideKeyboardRegex,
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

        typeSubmitRegex.find(line)?.let { m ->
            val nodeId = m.groupValues[1].toInt()
            val text = m.groupValues[2].replace("\\\"", "\"")
            val node = obs.nodes.firstOrNull { it.nodeId == nodeId }
            return ActionProposal(
                kind = ActionKind.TYPE_AND_SUBMIT,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                targetNodeId = nodeId,
                targetBounds = node?.bounds,
                textToType = text,
                humanReadableSummary = "Type & search \"$text\"",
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
            )
        }

        longPressPctRegex.find(line)?.let { m ->
            val xNorm = m.groupValues[1].toFloat().coerceIn(0f, 1000f)
            val yNorm = m.groupValues[2].toFloat().coerceIn(0f, 1000f)
            val px = (xNorm / 1000f) * obs.screenWidthPx
            val py = (yNorm / 1000f) * obs.screenHeightPx
            val half = 48
            return ActionProposal(
                kind = ActionKind.LONG_PRESS,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                targetPointX = px,
                targetPointY = py,
                targetBounds = UiRect(
                    left = (px - half).toInt().coerceAtLeast(0),
                    top = (py - half).toInt().coerceAtLeast(0),
                    right = (px + half).toInt().coerceAtMost(obs.screenWidthPx),
                    bottom = (py + half).toInt().coerceAtMost(obs.screenHeightPx),
                ),
                humanReadableSummary = "Long press target",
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
            )
        }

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
            )
        }

        copyRegex.find(line)?.let { m ->
            val nodeId = m.groupValues[1].toInt()
            val node = obs.nodes.firstOrNull { it.nodeId == nodeId }
            val label = node?.displayLabel() ?: "#$nodeId"
            return ActionProposal(
                kind = ActionKind.COPY_NODE,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                targetNodeId = nodeId,
                targetBounds = node?.bounds,
                humanReadableSummary = "Copy \"$label\"",
            )
        }

        pasteRegex.find(line)?.let { m ->
            val nodeId = m.groupValues[1].toInt()
            val node = obs.nodes.firstOrNull { it.nodeId == nodeId }
            return ActionProposal(
                kind = ActionKind.PASTE_INTO_NODE,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                targetNodeId = nodeId,
                targetBounds = node?.bounds,
                humanReadableSummary = "Paste clipboard text",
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
            )
        }

        askUserRegex.find(line)?.let { m ->
            val question = m.groupValues[1].trim()
            return ActionProposal(
                kind = ActionKind.ASK_USER,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                questionForUser = question,
                humanReadableSummary = "Ask: $question",
                spokenUpdate = question,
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

        inspectCropRegex.find(line)?.let { m ->
            val x1 = ((m.groupValues[1].toFloat().coerceIn(0f, 1000f) / 1000f) * obs.screenWidthPx).toInt()
            val y1 = ((m.groupValues[2].toFloat().coerceIn(0f, 1000f) / 1000f) * obs.screenHeightPx).toInt()
            val x2 = ((m.groupValues[3].toFloat().coerceIn(0f, 1000f) / 1000f) * obs.screenWidthPx).toInt()
            val y2 = ((m.groupValues[4].toFloat().coerceIn(0f, 1000f) / 1000f) * obs.screenHeightPx).toInt()
            val crop = UiRect(
                left = minOf(x1, x2),
                top = minOf(y1, y2),
                right = maxOf(x1, x2).coerceAtLeast(minOf(x1, x2) + 80),
                bottom = maxOf(y1, y2).coerceAtLeast(minOf(y1, y2) + 80),
            )
            return ActionProposal(
                kind = ActionKind.REQUEST_INSPECTION,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                inspectCropBounds = crop,
                humanReadableSummary = "Zooming in to inspect screen",
            )
        }

        if (enterRegex.containsMatchIn(line)) {
            return ActionProposal(
                kind = ActionKind.PRESS_ENTER,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                humanReadableSummary = "Press Enter / Search",
            )
        }
        if (notificationsRegex.containsMatchIn(line)) {
            return ActionProposal(
                kind = ActionKind.OPEN_NOTIFICATIONS,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                humanReadableSummary = "Open notifications",
            )
        }
        if (quickSettingsRegex.containsMatchIn(line)) {
            return ActionProposal(
                kind = ActionKind.OPEN_QUICK_SETTINGS,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                humanReadableSummary = "Open Quick Settings",
            )
        }
        if (hideKeyboardRegex.containsMatchIn(line)) {
            return ActionProposal(
                kind = ActionKind.HIDE_KEYBOARD,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                humanReadableSummary = "Hide keyboard",
            )
        }
        if (backRegex.containsMatchIn(line)) {
            return ActionProposal(
                kind = ActionKind.BACK,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                humanReadableSummary = "Go back",
            )
        }
        if (homeRegex.containsMatchIn(line)) {
            return ActionProposal(
                kind = ActionKind.HOME,
                sourceFrameId = obs.frameId,
                displayGeneration = obs.displayGeneration,
                steeringRevision = obs.steeringRevision,
                humanReadableSummary = "Go to Home screen",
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
