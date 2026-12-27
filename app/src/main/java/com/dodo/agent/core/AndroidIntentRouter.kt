package com.dodo.agent.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock
import android.provider.Settings
import java.net.URLEncoder

data class IntentShortcutMatch(
    val intent: Intent,
    val summary: String,
    val spokenReply: String,
    val completesWholeTask: Boolean,
)

/**
 * Android Power-User Intent & Deep-Link Router (v0.1.5):
 * Resolves common everyday phone requests (alarms, timers, Maps directions, YouTube/web search,
 * system settings, SMS/dialer drafts) directly via native Android Intents in <100 ms so Dodo
 * jumps 80–100% of the way to the goal without hunting through menus.
 *
 * Security: NEVER auto-calls or auto-sends SMS/emails without user action (uses ACTION_DIAL /
 * ACTION_SENDTO so the user sees the draft or dialer cleanly).
 */
object AndroidIntentRouter {

    private val alarmRegex = Regex(
        """^(?:set|create|add)\s+(?:an?\s+)?alarm\s+(?:for|at)\s+(\d{1,2})(?::(\d{2}))?\s*(am|pm)?(?:\s+(?:called|labeled|named|for)\s+(.+))?$""",
        RegexOption.IGNORE_CASE,
    )

    private val timerRegex = Regex(
        """^(?:set|start)\s+(?:a\s+)?timer\s+(?:for\s+)?(\d+)\s*(second|seconds|sec|secs|minute|minutes|min|mins|hour|hours|hr|hrs)(?:\s+(?:called|named|for)\s+(.+))?$""",
        RegexOption.IGNORE_CASE,
    )

    private val youtubeSearchRegex = Regex(
        """^(?:search\s+youtube\s+for|youtube\s+search|play\s+on\s+youtube|find\s+on\s+youtube)\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )

    private val mapsNavigateRegex = Regex(
        """^(?:navigate\s+to|directions\s+to|take\s+me\s+to|route\s+to|open\s+maps\s+(?:for|to))\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )

    private val googleSearchRegex = Regex(
        """^(?:search\s+(?:google|the\s+web)\s+for|google\s+search|google)\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )

    private val openUrlRegex = Regex(
        """^(?:open|go\s+to|visit)\s+(https?://\S+|www\.\S+)$""",
        RegexOption.IGNORE_CASE,
    )

    private val dialPhoneRegex = Regex(
        """^(?:call|dial)\s+([+\d][\d\s\-()]{4,})$""",
        RegexOption.IGNORE_CASE,
    )

    private val smsDraftRegex = Regex(
        """^(?:text|sms|message)\s+([+\d][\d\s\-()]{4,})\s+(?:saying|that|:)?\s*(.+)$""",
        RegexOption.IGNORE_CASE,
    )

    fun resolveDirectShortcut(
        rawGoal: String,
        aliases: Map<String, String> = emptyMap(),
    ): IntentShortcutMatch? {
        val goal = applyAliases(rawGoal.trim(), aliases)
        val lower = goal.lowercase()

        // Multi-step goals containing " and " / " then " shouldn't terminate after a single intent
        val hasFollowUp = lower.contains(" and ") || lower.contains(" then ")

        // 1. Alarm
        alarmRegex.find(goal)?.let { m ->
            var hour = m.groupValues[1].toIntOrNull() ?: return@let
            val minute = m.groupValues[2].toIntOrNull() ?: 0
            val ampm = m.groupValues[3].lowercase()
            val label = m.groupValues[4].trim()
            if (ampm == "pm" && hour in 1..11) hour += 12
            if (ampm == "am" && hour == 12) hour = 0
            if (hour in 0..23 && minute in 0..59) {
                val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_HOUR, hour)
                    putExtra(AlarmClock.EXTRA_MINUTES, minute)
                    if (label.isNotEmpty()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
                    putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val formatted = "%d:%02d".format(hour, minute)
                return IntentShortcutMatch(
                    intent = intent,
                    summary = "Set alarm for $formatted",
                    spokenReply = "Alarm set for $formatted.",
                    completesWholeTask = !hasFollowUp,
                )
            }
        }

        // 2. Timer
        timerRegex.find(goal)?.let { m ->
            val value = m.groupValues[1].toIntOrNull() ?: return@let
            val unit = m.groupValues[2].lowercase()
            val label = m.groupValues[3].trim()
            val seconds = when {
                unit.startsWith("hour") || unit.startsWith("hr") -> value * 3600
                unit.startsWith("min") -> value * 60
                else -> value
            }
            if (seconds > 0) {
                val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                    putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                    if (label.isNotEmpty()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
                    putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                return IntentShortcutMatch(
                    intent = intent,
                    summary = "Started $value $unit timer",
                    spokenReply = "Timer set for $value $unit.",
                    completesWholeTask = !hasFollowUp,
                )
            }
        }

        // 3. YouTube Search (can still continue if goal has "then play first video")
        val ytPrimaryClause = goal.split(Regex("""\s+(?:and|then)\s+""", RegexOption.IGNORE_CASE)).first().trim()
        youtubeSearchRegex.find(ytPrimaryClause)?.let { m ->
            val query = m.groupValues[1].trim()
            val encoded = URLEncoder.encode(query, "UTF-8")
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$encoded")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return IntentShortcutMatch(
                intent = intent,
                summary = "Searched YouTube for \"$query\"",
                spokenReply = "Searching YouTube for $query.",
                completesWholeTask = !hasFollowUp,
            )
        }

        // 4. Google Maps Navigation / Directions
        mapsNavigateRegex.find(ytPrimaryClause)?.let { m ->
            val destination = m.groupValues[1].trim()
            val encoded = URLEncoder.encode(destination, "UTF-8")
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$encoded")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return IntentShortcutMatch(
                intent = intent,
                summary = "Opened navigation to $destination",
                spokenReply = "Opening directions to $destination.",
                completesWholeTask = !hasFollowUp,
            )
        }

        // 5. Web / Google Search
        googleSearchRegex.find(ytPrimaryClause)?.let { m ->
            val query = m.groupValues[1].trim()
            val encoded = URLEncoder.encode(query, "UTF-8")
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$encoded")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return IntentShortcutMatch(
                intent = intent,
                summary = "Searched Google for \"$query\"",
                spokenReply = "Searching for $query.",
                completesWholeTask = !hasFollowUp,
            )
        }

        // 6. Direct URL open
        openUrlRegex.find(ytPrimaryClause)?.let { m ->
            val rawUrl = m.groupValues[1].trim()
            val url = if (rawUrl.startsWith("http", ignoreCase = true)) rawUrl else "https://$rawUrl"
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return IntentShortcutMatch(
                intent = intent,
                summary = "Opened $url",
                spokenReply = "Opening link.",
                completesWholeTask = !hasFollowUp,
            )
        }

        // 7. Dialer draft (opens dialer safely, user taps call)
        dialPhoneRegex.find(goal)?.let { m ->
            val phone = m.groupValues[1].trim()
            val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return IntentShortcutMatch(
                intent = intent,
                summary = "Opened dialer for $phone",
                spokenReply = "Dialer ready for $phone.",
                completesWholeTask = true,
            )
        }

        // 8. SMS draft (pre-fills message safely, never sends without user confirmation)
        smsDraftRegex.find(goal)?.let { m ->
            val phone = m.groupValues[1].trim()
            val body = m.groupValues[2].trim()
            val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$phone")).apply {
                putExtra("sms_body", body)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return IntentShortcutMatch(
                intent = intent,
                summary = "Prepared SMS draft to $phone",
                spokenReply = "Message draft is ready for you to review.",
                completesWholeTask = true,
            )
        }

        // 9. Extended Android System Settings panels
        if (!hasFollowUp) {
            val settingsAction = when (lower) {
                "open battery", "battery settings", "check battery" -> Settings.ACTION_BATTERY_SAVER_SETTINGS to "Battery settings"
                "open location", "location settings" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS to "Location settings"
                "open storage", "storage settings" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS to "Storage settings"
                "open apps", "app settings", "manage apps" -> Settings.ACTION_APPLICATION_SETTINGS to "App settings"
                "open airplane mode", "airplane mode settings" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS to "Airplane mode settings"
                "open hotspot", "tethering settings" -> Settings.ACTION_WIRELESS_SETTINGS to "Network settings"
                "open notification settings", "app notifications" -> Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS to "Notification settings"
                else -> null
            }
            if (settingsAction != null) {
                val intent = Intent(settingsAction.first).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                return IntentShortcutMatch(
                    intent = intent,
                    summary = "Opened ${settingsAction.second}",
                    spokenReply = "Opened ${settingsAction.second}.",
                    completesWholeTask = true,
                )
            }
        }

        return null
    }

    fun launchShortcut(context: Context, match: IntentShortcutMatch): Boolean {
        val primaryOk = runCatching { context.startActivity(match.intent); true }.getOrDefault(false)
        if (primaryOk) return true

        // Graceful fallback for google.navigation: if Google Maps isn't installed, open geo: URI
        val data = match.intent.dataString.orEmpty()
        if (data.startsWith("google.navigation:q=")) {
            val query = data.removePrefix("google.navigation:q=")
            val fallback = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$query")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return runCatching { context.startActivity(fallback); true }.getOrDefault(false)
        }
        return false
    }

    /** Substitutes user-taught personal aliases (e.g. "home" -> "123 Main St") cleanly on word boundaries. */
    fun applyAliases(text: String, aliases: Map<String, String>): String {
        if (aliases.isEmpty()) return text
        var result = text
        for ((key, value) in aliases) {
            val cleanKey = key.trim()
            val cleanVal = value.trim()
            if (cleanKey.isEmpty() || cleanVal.isEmpty()) continue
            val pattern = Regex("""\b${Regex.escape(cleanKey)}\b""", RegexOption.IGNORE_CASE)
            result = pattern.replace(result, Regex.escapeReplacement(cleanVal))
        }
        return result
    }
}
