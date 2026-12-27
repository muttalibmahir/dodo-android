package com.dodo.agent.storage

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class LearnedPlaybook(
    val id: String = UUID.randomUUID().toString(),
    val goalPattern: String,
    val targetPackage: String,
    val stepHints: List<String>,
    val successCount: Int = 1,
    val lastUsedMs: Long = System.currentTimeMillis(),
)

data class DodoMemorySnapshot(
    val playbooks: List<LearnedPlaybook> = emptyList(),
    val aliases: Map<String, String> = emptyMap(),
)

/**
 * 100% On-Device Episodic Skill Playbooks & Personal Context Memory (v0.1.7).
 *
 * Stored strictly inside app-private storage (`filesDir/dodo_memory.json`, never synced to cloud):
 *  - **Learned Playbooks:** Whenever Dodo completes a multi-step task cleanly, it records the
 *    winning sequence of action summaries so repeat workflows run 2–4× faster with fewer retries.
 *  - **Personal Aliases:** User-taught shortcuts like `"home" -> "123 George St"`, `"mom" -> "Sarah"`,
 *    or `"music" -> "Spotify"`, teachable directly by voice/text ("remember that Mom is Sarah") or Settings.
 */
class DodoMemoryStore(context: Context) {

    private val storageFile = File(context.applicationContext.filesDir, "dodo_memory.json")
    private val lock = Any()

    private val _memory = MutableStateFlow(loadFromDisk())
    val memory: StateFlow<DodoMemorySnapshot> = _memory.asStateFlow()

    fun currentAliases(): Map<String, String> = _memory.value.aliases

    fun putAlias(rawKey: String, rawValue: String) {
        val key = rawKey.trim().lowercase()
        val value = rawValue.trim()
        if (key.isEmpty() || value.isEmpty()) return
        synchronized(lock) {
            val next = _memory.value.copy(
                aliases = _memory.value.aliases.toMutableMap().apply { put(key, value) },
            )
            saveToDisk(next)
            _memory.value = next
        }
    }

    fun removeAlias(key: String) {
        synchronized(lock) {
            val next = _memory.value.copy(
                aliases = _memory.value.aliases.toMutableMap().apply { remove(key.trim().lowercase()) },
            )
            saveToDisk(next)
            _memory.value = next
        }
    }

    fun recordSuccessfulPlaybook(
        goal: String,
        targetPackage: String,
        verifiedSteps: List<String>,
    ) {
        val normalizedGoal = normalizeGoal(goal)
        if (normalizedGoal.isBlank() || verifiedSteps.size < 2) return
        val cleanSteps = verifiedSteps.take(8)

        synchronized(lock) {
            val list = _memory.value.playbooks.toMutableList()
            val existingIdx = list.indexOfFirst { normalizeGoal(it.goalPattern) == normalizedGoal }
            if (existingIdx >= 0) {
                val old = list[existingIdx]
                list[existingIdx] = old.copy(
                    targetPackage = targetPackage.ifBlank { old.targetPackage },
                    stepHints = cleanSteps,
                    successCount = old.successCount + 1,
                    lastUsedMs = System.currentTimeMillis(),
                )
            } else {
                list.add(
                    LearnedPlaybook(
                        goalPattern = goal.trim(),
                        targetPackage = targetPackage,
                        stepHints = cleanSteps,
                    )
                )
            }
            val pruned = list
                .sortedByDescending { it.lastUsedMs }
                .take(MAX_PLAYBOOKS)
            val next = _memory.value.copy(playbooks = pruned)
            saveToDisk(next)
            _memory.value = next
        }
    }

    fun findBestPlaybookHint(goal: String): String? {
        val tokens = tokenize(goal)
        if (tokens.isEmpty()) return null
        val best = _memory.value.playbooks
            .map { pb -> pb to overlapScore(tokens, tokenize(pb.goalPattern)) }
            .filter { it.second >= 0.55f }
            .maxByOrNull { it.second * (1f + (it.first.successCount.coerceAtMost(5) * 0.05f)) }
            ?.first ?: return null

        return "PLAYBOOK_HINT (worked ${best.successCount}x before): " +
            best.stepHints.joinToString(" -> ")
    }

    fun deletePlaybook(id: String) {
        synchronized(lock) {
            val next = _memory.value.copy(
                playbooks = _memory.value.playbooks.filterNot { it.id == id },
            )
            saveToDisk(next)
            _memory.value = next
        }
    }

    fun clearPlaybooks() {
        synchronized(lock) {
            val next = _memory.value.copy(playbooks = emptyList())
            saveToDisk(next)
            _memory.value = next
        }
    }

    private fun loadFromDisk(): DodoMemorySnapshot {
        if (!storageFile.exists()) return DodoMemorySnapshot()
        return runCatching {
            val root = JSONObject(storageFile.readText())
            val aliasesObj = root.optJSONObject("aliases")
            val aliases = mutableMapOf<String, String>()
            if (aliasesObj != null) {
                val keys = aliasesObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    aliases[k] = aliasesObj.optString(k)
                }
            }
            val pbArr = root.optJSONArray("playbooks") ?: JSONArray()
            val playbooks = mutableListOf<LearnedPlaybook>()
            for (i in 0 until pbArr.length()) {
                val obj = pbArr.getJSONObject(i)
                val stepsArr = obj.optJSONArray("stepHints") ?: JSONArray()
                val steps = (0 until stepsArr.length()).map { stepsArr.getString(it) }
                playbooks.add(
                    LearnedPlaybook(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        goalPattern = obj.optString("goalPattern"),
                        targetPackage = obj.optString("targetPackage"),
                        stepHints = steps,
                        successCount = obj.optInt("successCount", 1),
                        lastUsedMs = obj.optLong("lastUsedMs", System.currentTimeMillis()),
                    )
                )
            }
            DodoMemorySnapshot(playbooks = playbooks, aliases = aliases)
        }.getOrDefault(DodoMemorySnapshot())
    }

    private fun saveToDisk(snapshot: DodoMemorySnapshot) {
        runCatching {
            val root = JSONObject()
            val aliasesObj = JSONObject()
            snapshot.aliases.forEach { (k, v) -> aliasesObj.put(k, v) }
            root.put("aliases", aliasesObj)

            val pbArr = JSONArray()
            snapshot.playbooks.forEach { pb ->
                pbArr.put(
                    JSONObject().apply {
                        put("id", pb.id)
                        put("goalPattern", pb.goalPattern)
                        put("targetPackage", pb.targetPackage)
                        put("stepHints", JSONArray(pb.stepHints))
                        put("successCount", pb.successCount)
                        put("lastUsedMs", pb.lastUsedMs)
                    }
                )
            }
            root.put("playbooks", pbArr)
            storageFile.writeText(root.toString())
        }
    }

    companion object {
        private const val MAX_PLAYBOOKS = 40

        private val rememberAliasRegex = Regex(
            """^(?:remember|save|note)\s+(?:that\s+)?(?:my\s+)?([a-z0-9 _'-]{1,28}?)\s+(?:is|means|equals|=)\s+(.+)$""",
            RegexOption.IGNORE_CASE,
        )

        /** Parses natural user teaching commands like "remember that my home is 123 George St". */
        fun parseRememberCommand(rawPrompt: String): Pair<String, String>? {
            val m = rememberAliasRegex.find(rawPrompt.trim()) ?: return null
            val key = m.groupValues[1].trim().lowercase()
            val value = m.groupValues[2].trim().trimEnd('.')
            if (key.isEmpty() || value.isEmpty()) return null
            return key to value
        }

        private fun normalizeGoal(text: String): String =
            text.lowercase().replace(Regex("""[^a-z0-9\s]"""), " ").replace(Regex("""\s+"""), " ").trim()

        private fun tokenize(text: String): Set<String> =
            normalizeGoal(text)
                .split(' ')
                .filter { it.length >= 2 && it !in setOf("the", "my", "to", "in", "on", "and", "then", "please", "for") }
                .toSet()

        private fun overlapScore(a: Set<String>, b: Set<String>): Float {
            if (a.isEmpty() || b.isEmpty()) return 0f
            val inter = a.intersect(b).size.toFloat()
            val union = a.union(b).size.toFloat()
            return if (union == 0f) 0f else inter / union
        }
    }
}
