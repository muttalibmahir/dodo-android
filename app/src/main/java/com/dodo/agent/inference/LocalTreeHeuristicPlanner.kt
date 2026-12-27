package com.dodo.agent.inference

/**
 * Smart offline UI-tree planner used by Dodo Instant Starter and as a resilient fallback.
 *
 * Distinguishes app launches ("open facebook") from in-app UI targets ("open first story",
 * "open notifications", "tap Wi-Fi") and never repeats a previously failed action.
 */
object LocalTreeHeuristicPlanner {

    private val inAppUiKeywords = setOf(
        "story", "stories", "reel", "reels", "video", "videos", "post", "posts",
        "photo", "image", "message", "messages", "chat", "chats", "profile",
        "notification", "notifications", "menu", "tab", "first", "second", "third",
        "top", "latest", "button", "link", "search", "comment", "comments", "friend",
        "friends", "feed", "inbox", "draft", "cart", "item", "result", "article",
    )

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
        return planSingleClause(activeClause, clauseIndex = completedCount, history = history, tree = tree)
    }

    private fun planSingleClause(clause: String, clauseIndex: Int, history: String, tree: String): String {
        val lower = clause.trim().lowercase()

        // 1. App launch ONLY when clause clearly targets an app (not an in-app UI item like "first story")
        Regex("""^(?:open|launch|start)\s+([a-z0-9 ._-]+)$""").find(lower)?.let { m ->
            val target = m.groupValues[1].trim()
            val words = target.split(Regex("""\s+"""))
            val looksLikeInAppTarget = clauseIndex > 0 && words.any { it in inAppUiKeywords } ||
                words.any { it in setOf("first", "second", "third", "story", "reel", "video", "post", "menu", "profile", "chat", "result") }
            val alreadyFailedOpen = history.contains("Open $target", ignoreCase = true) &&
                history.contains("FAILED", ignoreCase = true)

            if (!looksLikeInAppTarget && !alreadyFailedOpen && !history.contains("Open $target [OK]", ignoreCase = true)) {
                return """OPEN_APP("$target")"""
            }
        }

        // 2. Global navigation, shades, keyboard & swipes
        if (lower in setOf("go back", "back")) return "BACK()"
        if (lower in setOf("go home", "home", "home screen")) return "HOME()"
        if (lower in setOf("recents", "recent apps")) return "RECENTS()"
        if (lower in setOf("open notifications", "notifications", "show notifications", "notification shade")) return "NOTIFICATIONS()"
        if (lower in setOf("open quick settings", "quick settings", "control center")) return "QUICK_SETTINGS()"
        if (lower in setOf("hide keyboard", "close keyboard", "dismiss keyboard")) return "HIDE_KEYBOARD()"
        if (lower.contains("scroll down") || lower.contains("swipe up")) return "SWIPE(UP)"
        if (lower.contains("scroll up") || lower.contains("swipe down")) return "SWIPE(DOWN)"
        if (lower.contains("swipe left")) return "SWIPE(LEFT)"
        if (lower.contains("swipe right")) return "SWIPE(RIGHT)"

        val lines = tree.lineSequence().drop(1).toList()

        // 3. Typing or searching into an editable input node (auto-submit for "search ...")
        Regex("""^(type|enter|write|search(?:\s+for)?)\s+["']?([^"']+)["']?$""").find(lower)?.let { m ->
            val verb = m.groupValues[1].trim()
            val text = m.groupValues[2].trim()
            val editableNode = lines.firstOrNull { it.contains("E") && it.startsWith("[#") }
                ?: lines.firstOrNull { it.lowercase().contains("search") && it.startsWith("[#") }
            if (editableNode != null) {
                val id = Regex("""\[#(\d+)""").find(editableNode)?.groupValues?.get(1)
                if (id != null) {
                    val escaped = text.replace("\"", "\\\"")
                    return when {
                        editableNode.contains("E") && verb.startsWith("search") -> """TYPE_SUBMIT($id, "$escaped")"""
                        editableNode.contains("E") -> """TYPE($id, "$escaped")"""
                        else -> "TAP($id)"
                    }
                }
            }
        }

        // 4. Ordinal UI matching (e.g., "open first story", "tap second video", "open first post")
        val ordinalIndex = when {
            lower.contains("third") || lower.contains("3rd") -> 2
            lower.contains("second") || lower.contains("2nd") -> 1
            lower.contains("first") || lower.contains("1st") || lower.contains("top") -> 0
            else -> null
        }

        val keywords = lower
            .replace(
                Regex("""\b(tap|click|press|select|open|watch|view|play|go|to|turn|the|a|an|on|in|please|button|icon|first|1st|second|2nd|third|3rd|top)\b"""),
                " ",
            )
            .split(Regex("""\s+"""))
            .filter { it.length >= 2 }

        if (ordinalIndex != null && keywords.isNotEmpty()) {
            val matchingCandidates = lines.mapNotNull { line ->
                val id = Regex("""\[#(\d+)""").find(line)?.groupValues?.get(1) ?: return@mapNotNull null
                val label = line.substringAfter("] ", "").lowercase()
                if (label.isBlank()) return@mapNotNull null
                // Skip "Create story" / "Add to story" when user asks for the first story to watch
                if (keywords.contains("story") && (label.contains("create story") || label.contains("add to story"))) {
                    return@mapNotNull null
                }
                if (keywords.any { kw -> label.contains(kw) }) id else null
            }
            if (matchingCandidates.isNotEmpty()) {
                val chosenId = matchingCandidates[ordinalIndex.coerceAtMost(matchingCandidates.lastIndex)]
                return "TAP($chosenId)"
            }
        }

        // 5. Best keyword match across visible UI nodes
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
