package com.dodo.agent.core

import com.dodo.agent.inference.ActionOpcodeParser
import com.dodo.agent.model.ActionKind
import com.dodo.agent.model.ScreenObservation
import com.dodo.agent.model.UiNodeSnapshot
import com.dodo.agent.model.UiRect
import com.dodo.agent.storage.DodoMemoryStore
import com.dodo.agent.voice.WakePhraseMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProAgentEnginesTest {

    private fun makeObs(pkg: String, labels: List<Pair<Int, String>>): ScreenObservation =
        ScreenObservation(
            frameId = 1L,
            displayGeneration = 1L,
            steeringRevision = 0L,
            capturedAtElapsedMs = 100L,
            packageName = pkg,
            nodes = labels.mapIndexed { idx, (id, lbl) ->
                UiNodeSnapshot(
                    nodeId = id,
                    viewIdResourceName = "view_$id",
                    className = "android.widget.Button",
                    text = lbl,
                    contentDescription = null,
                    bounds = UiRect(20, 100 + idx * 120, 400, 200 + idx * 120),
                    isClickable = true,
                    isEditable = false,
                    isScrollable = false,
                    isFocused = false,
                    isPassword = false,
                )
            },
            focusedFieldText = null,
            screenWidthPx = 1080,
            screenHeightPx = 2400,
        )

    @Test
    fun obstacleReflexDismissesSafeAdSkipButNeverTouchesPermissionsOrPayments() {
        val adObs = makeObs("com.google.android.youtube", listOf(1 to "Video title", 2 to "Skip Ad"))
        val adAction = ObstacleReflexEngine.detectSafeObstacleDismissal(adObs, "play chill jazz")
        assertNotNull(adAction)
        assertEquals(ActionKind.TAP, adAction!!.kind)
        assertEquals(2, adAction.targetNodeId)

        val permObs = makeObs("com.android.permissioncontroller", listOf(1 to "Allow Camera permission?", 2 to "Not now"))
        val permAction = ObstacleReflexEngine.detectSafeObstacleDismissal(permObs, "open camera")
        assertNull(permAction)

        val payObs = makeObs("com.example.app", listOf(1 to "Confirm purchase $9.99", 2 to "Not now"))
        val payAction = ObstacleReflexEngine.detectSafeObstacleDismissal(payObs, "open shop")
        assertNull(payAction)
    }

    @Test
    fun subGoalPlannerSplitsMultiStepGoalsCleanly() {
        val goals = SubGoalPlanner.decompose("Open Facebook and open first story then like it")
        assertEquals(listOf("Open Facebook", "open first story", "like it"), goals)

        val formatted = SubGoalPlanner.formatForPrompt(goals, activeIndex = 1)
        assertTrue(formatted.contains("[DONE] Open Facebook"))
        assertTrue(formatted.contains("[CURRENT] open first story"))
        assertTrue(formatted.contains("[NEXT] like it"))
    }

    @Test
    fun screenDiffVerifierDetectsNoChangeAndBuildsRecoveryHint() {
        val before = makeObs("com.facebook.katana", listOf(1 to "Create story", 2 to "Alex's story"))
        val sameAfter = makeObs("com.facebook.katana", listOf(1 to "Create story", 2 to "Alex's story"))
        val changedAfter = makeObs("com.facebook.katana", listOf(1 to "Alex's story full view", 2 to "Reply"))

        assertFalse(ScreenDiffVerifier.didScreenChange(ScreenDiffVerifier.fingerprint(before), ScreenDiffVerifier.fingerprint(sameAfter)))
        assertTrue(ScreenDiffVerifier.didScreenChange(ScreenDiffVerifier.fingerprint(before), ScreenDiffVerifier.fingerprint(changedAfter)))

        val hint = ScreenDiffVerifier.buildRecoveryHint(1, "Tap \"Alex's story\"")
        assertTrue(hint.contains("NO screen change"))
    }

    @Test
    fun aliasSubstitutionAndRememberCommandWorkPrivately() {
        val parsed = DodoMemoryStore.parseRememberCommand("Remember that my home is 123 George St")
        assertEquals("home" to "123 George St", parsed)

        val expanded = AndroidIntentRouter.applyAliases(
            "navigate to home",
            mapOf("home" to "123 George St"),
        )
        assertEquals("navigate to 123 George St", expanded)
    }

    @Test
    fun wakePhraseMatcherExtractsWakeOnlyAndInlineCommands() {
        assertEquals("", WakePhraseMatcher.extractCommandAfterWakePhrase("Hey Dodo"))
        assertEquals("open YouTube", WakePhraseMatcher.extractCommandAfterWakePhrase("Hey Dodo, open YouTube"))
        assertEquals("set timer for 5 minutes", WakePhraseMatcher.extractCommandAfterWakePhrase("ok dodo set timer for 5 minutes"))
        assertNull(WakePhraseMatcher.extractCommandAfterWakePhrase("hello world"))
    }

    @Test
    fun actionOpcodeParserHandlesNewProOpcodes() {
        val obs = makeObs("com.google.android.youtube", listOf(5 to "Search"))

        val typeSubmit = ActionOpcodeParser.parse("""TYPE_SUBMIT(5, "lofi beats")""", obs)
        assertEquals(ActionKind.TYPE_AND_SUBMIT, typeSubmit.kind)
        assertEquals("lofi beats", typeSubmit.textToType)

        val inspectCrop = ActionOpcodeParser.parse("INSPECT(100, 200, 600, 500)", obs)
        assertEquals(ActionKind.REQUEST_INSPECTION, inspectCrop.kind)
        val crop = inspectCrop.inspectCropBounds
        assertNotNull(crop)
        assertEquals(108, crop!!.left)
        assertEquals(480, crop.top)

        val ask = ActionOpcodeParser.parse("""ASK_USER("John Smith or John Lee?")""", obs)
        assertEquals(ActionKind.ASK_USER, ask.kind)
        assertEquals("John Smith or John Lee?", ask.questionForUser)

        assertEquals(ActionKind.OPEN_NOTIFICATIONS, ActionOpcodeParser.parse("NOTIFICATIONS()", obs).kind)
        assertEquals(ActionKind.OPEN_QUICK_SETTINGS, ActionOpcodeParser.parse("QUICK_SETTINGS()", obs).kind)
        assertEquals(ActionKind.HIDE_KEYBOARD, ActionOpcodeParser.parse("HIDE_KEYBOARD()", obs).kind)
        assertEquals(ActionKind.COPY_NODE, ActionOpcodeParser.parse("COPY(5)", obs).kind)
        assertEquals(ActionKind.PASTE_INTO_NODE, ActionOpcodeParser.parse("PASTE(5)", obs).kind)
    }
}
