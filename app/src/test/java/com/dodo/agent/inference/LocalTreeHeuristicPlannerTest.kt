package com.dodo.agent.inference

import org.junit.Assert.assertEquals
import org.junit.Test

class LocalTreeHeuristicPlannerTest {

    @Test
    fun multiStepOpenThenTapPlansEachStepInOrder() {
        val settingsTree = """
            APP=com.android.settings NODES=2
            [#1 C (0,200,1080,340)] Network & internet
            [#2 C (0,350,1080,490)] Wi-Fi
        """.trimIndent()

        val step1 = LocalTreeHeuristicPlanner.plan(
            goal = "Open Settings and tap Wi-Fi",
            history = "NONE",
            tree = "APP=com.dodo.agent NODES=0",
        )
        assertEquals("""OPEN_APP("settings")""", step1)

        val step2 = LocalTreeHeuristicPlanner.plan(
            goal = "Open Settings and tap Wi-Fi",
            history = "step 1: Open settings [OK]",
            tree = settingsTree,
        )
        assertEquals("TAP(2)", step2)

        val step3 = LocalTreeHeuristicPlanner.plan(
            goal = "Open Settings and tap Wi-Fi",
            history = "step 1: Open settings [OK]\nstep 2: Tap \"Wi-Fi\" [OK]",
            tree = settingsTree,
        )
        assertEquals("""FINISH("Completed: Open Settings and tap Wi-Fi")""", step3)
    }

    @Test
    fun typingIntoEditableFieldEmitsTypeOpcode() {
        val searchTree = """
            APP=com.android.chrome NODES=1
            [#5 CE (40,120,980,220)] Search or type URL
        """.trimIndent()

        val opcode = LocalTreeHeuristicPlanner.plan(
            goal = "type weather tomorrow",
            history = "NONE",
            tree = searchTree,
        )
        assertEquals("""TYPE(5, "weather tomorrow")""", opcode)
    }
}
