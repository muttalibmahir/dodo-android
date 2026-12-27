package com.dodo.agent.inference

/**
 * Deterministic offline UI-tree planner used by Dodo Instant Starter (zero download)
 * and as a resilient fallback when a native LiteRT-LM model is still downloading or warming up.
 *
 * Supports single-step and multi-step prompts separated by "and" / "then" (e.g.,
 * "Open Settings and tap Wi-Fi", "Open Chrome then type weather").
 */
object LocalTreeHeuristicPlanner {

    fun plan(goal: String, history: String, tree: String): String {
        val clauses = goal
            .split(Regex("""\s+(?:and\s+then|and|then)\s+|;\s*""", RegexOption.IGNORE_CASE))
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val completedCount = if (history == "NONE" || history.isBlank()) {
            0
        } else {
            history.lineSequence().count { it.contains("[OK]") }
        }

        if (clauses.isEmpty()) return """FINISH("Done")"""
        if (completedCount >= clauses.size) {
            return """FINISH("Completed: ${goal.replace("\"", "'")}")"""
        }

        val activeClause = clauses[completedCount.coerceAtMost(clauses.lastIndex)]
        return planSingleClause(activeClause, history, tree)
    }

    private fun planSingleClause(clause: String, history: String, tree: String): String {
        val lower = clause.trim().lowercase()

        // 1. App / system open
        Regex("""^(?:open|launch|start)\s+([a-z0-9 ._-]+)$""").find(lower)?.let { m ->
            val app = m.groupValues[1].trim()
            if (!history.contains("Open $app", ignoreCase = true)) {
                return """OPEN_APP("$app")"""
            }
        }

        // 2. Global navigation & swipes
        if (lower in setOf("go back", "back")) return "BACK()"
        if (lower in setOf("go home", "home", "home screen")) return "HOME()"
        if (lower in setOf("recents", "recent apps")) return "RECENTS()"
        if (lower.contains("scroll down") || lower.contains("swipe up")) return "SWIPE(UP)"
        if (lower.contains("scroll up") || lower.contains("swipe down")) return "SWIPE(DOWN)"
        if (lower.contains("swipe left")) return "SWIPE(LEFT)"
        if (lower.contains("swipe right")) return "SWIPE(RIGHT)"

        val lines = tree.lineSequence().drop(1).toList()

        // 3. Typing or searching into an editable input node
        Regex("""^(?:type|enter|write|search(?:\s+for)?)\s+["']?([^"']+)["']?$""").find(lower)?.let { m ->
            val text = m.groupValues[1].trim()
            val editableNode = lines.firstOrNull { it.contains("E") && it.startsWith("[#") }
                ?: lines.firstOrNull { it.lowercase().contains("search") && it.startsWith("[#") }
            if (editableNode != null) {
                val id = Regex("""\[#(\d+)""").find(editableNode)?.groupValues?.get(1)
                if (id != null) {
                    val escaped = text.replace("\"", "\\\"")
                    return if (editableNode.contains("E")) {
                        """TYPE($id, "$escaped")"""
                    } else {
                        // Tap the search bar first so it becomes editable on the next step
                        "TAP($id)"
                    }
                }
            }
        }

        // 4. Match a target node label in the pruned accessibility tree
        val keywords = lower
            .replace(Regex("""\b(tap|click|press|select|open|go|to|turn|the|on|in|please|button|icon)\b"""), " ")
            .split(Regex("""\s+"""))
            .filter { it.length >= 2 }

        var bestId: String? = null
        var bestScore = 0
        for (line in lines) {
            val id = Regex("""\[#(\d+)""").find(line)?.groupValues?.get(1) ?: continue
            val labelPart = line.substringAfter("] ", "").lowercase()
            if (labelPart.isBlank()) continue
            val exactBonus = if (keywords.isNotEmpty() && labelPart == keywords.joinToString(" ")) 5 else 0
            val score = exactBonus + keywords.count { kw -> labelPart.contains(kw) }
            if (score > bestScore && !history.contains("Tap \"$labelPart\"", ignoreCase = true)) {
                bestScore = score
                bestId = id
            }
        }

        if (bestId != null && bestScore > 0) {
            return "TAP($bestId)"
        }

        return """FINISH("Could not find '${clause.replace("\"", "'")}' on this screen")"""
    }
}
