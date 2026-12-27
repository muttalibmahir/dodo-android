package com.dodo.agent.core

/**
 * Lightweight deterministic Sub-Goal Decomposer (v0.1.6):
 * Splits multi-step spoken/typed commands into clean ordered milestones so Gemma 4 and the
 * fallback planner stay anchored across long flows without drifting or skipping Step 2+.
 */
object SubGoalPlanner {

    private val clauseSplitter = Regex(
        """\s*(?:,?\s+\band\s+then\b|,?\s+\bthen\b|,?\s+\band\b|\s*;\s*|\s*->\s*)\s*""",
        RegexOption.IGNORE_CASE,
    )

    fun decompose(goal: String): List<String> {
        val clean = goal.trim()
        if (clean.isEmpty()) return emptyList()

        val rawParts = clean.split(clauseSplitter)
            .map { it.trim().trimEnd('.', ',') }
            .filter { it.length >= 2 }

        if (rawParts.size <= 1) return listOf(clean)

        // Merge tiny non-action fragments (e.g. "bread and butter") back into previous clause
        val merged = mutableListOf<String>()
        val actionVerbs = setOf(
            "open", "launch", "start", "tap", "click", "press", "select", "choose", "play",
            "search", "find", "type", "enter", "write", "send", "reply", "copy", "paste",
            "scroll", "swipe", "go", "back", "home", "turn", "enable", "disable", "toggle",
            "set", "call", "text", "message", "share", "save", "like", "follow", "check",
            "read", "summarize", "close", "dismiss", "navigate", "watch", "view", "show",
        )
        for (part in rawParts) {
            val firstWord = part.substringBefore(' ').lowercase()
            if (merged.isNotEmpty() && firstWord !in actionVerbs && part.split(' ').size <= 2) {
                merged[merged.lastIndex] = "${merged.last()} and $part"
            } else {
                merged.add(part)
            }
        }
        return merged.ifEmpty { listOf(clean) }
    }

    fun formatForPrompt(subGoals: List<String>, activeIndex: Int): String {
        if (subGoals.size <= 1) return ""
        return buildString {
            appendLine("SUB-GOALS:")
            subGoals.forEachIndexed { idx, step ->
                val marker = when {
                    idx < activeIndex -> "[DONE]"
                    idx == activeIndex -> "[CURRENT]"
                    else -> "[NEXT]"
                }
                appendLine("  ${idx + 1}. $marker $step")
            }
        }.trimEnd()
    }
}
