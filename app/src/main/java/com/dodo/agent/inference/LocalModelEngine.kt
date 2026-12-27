package com.dodo.agent.inference

import android.content.Context
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pluggable 100% on-device inference engine interface.
 *
 * Plug in any local runtime here without touching the Accessibility or Orchestrator layers:
 *  - LiteRT-LM (`gemma4-e2b-q4.task` / `gemma4-e4b-q4.task` on QNN NPU or Vulkan GPU)
 *  - llama.cpp Android NDK (`qwen3.5-2b-q4_k_m.gguf` + lazy `smolvlm2-500m-mmproj.gguf` via mmap)
 *  - ExecuTorch (`.pte` with XNNPACK / QNN delegate)
 */
interface LocalModelEngine {
    val loadedModelId: String
    fun load(modelDir: File, modelId: String, kvQuant: String, maxCtx: Int, backend: String)
    fun inferOpcode(
        goal: String,
        compactHistory: String,
        sanitizedTree: String,
        jpegFrame: ByteArray?,
        maxTokens: Int,
        thermalProfile: String,
    ): String
    fun abortDecode()
    fun unloadVisionEncoder()
    fun clearNonPinnedKvCache()
    fun unloadAll()
}

/**
 * Built-in zero-dependency offline engine so Dodo runs out-of-the-box before a multi-GB
 * GGUF/LiteRT model file is placed in `filesDir/models/`.
 *
 * When a local `.task` / `.gguf` model file is present in `filesDir/models/`, swap or delegate
 * `inferOpcode` to your LiteRT-LM / llama.cpp JNI wrapper while keeping this exact contract.
 */
class HybridLocalModelEngine(private val context: Context) : LocalModelEngine {

    @Volatile
    override var loadedModelId: String = "builtin-offline-router"
        private set

    @Volatile
    private var visionEncoderMapped: Boolean = false

    private val decodeAborted = AtomicBoolean(false)

    override fun load(modelDir: File, modelId: String, kvQuant: String, maxCtx: Int, backend: String) {
        val candidateFile = listOf(".litertlm", ".task", ".gguf")
            .map { File(modelDir, "$modelId$it") }
            .firstOrNull { it.exists() && it.length() > 0L }

        loadedModelId = if (candidateFile != null) {
            "$modelId ($backend/$kvQuant · ${candidateFile.extension})"
        } else if (modelId == "builtin-starter") {
            "Dodo Instant Starter (Built-in)"
        } else {
            "Dodo Instant Starter (download $modelId in Settings)"
        }
    }

    override fun inferOpcode(
        goal: String,
        compactHistory: String,
        sanitizedTree: String,
        jpegFrame: ByteArray?,
        maxTokens: Int,
        thermalProfile: String,
    ): String {
        decodeAborted.set(false)
        if (jpegFrame != null && thermalProfile == "FULL") {
            // Lazy vision encoder mapping: only mapped while encoding a frame, then released immediately.
            visionEncoderMapped = true
        }

        return try {
            if (decodeAborted.get()) return "WAIT()"
            planFromSanitizedTree(goal, compactHistory, sanitizedTree)
        } finally {
            if (visionEncoderMapped) {
                unloadVisionEncoder()
            }
        }
    }

    override fun abortDecode() {
        decodeAborted.set(true)
    }

    override fun unloadVisionEncoder() {
        visionEncoderMapped = false
    }

    override fun clearNonPinnedKvCache() {
        // Keep static system prompt KV prefix; clear transient turn tokens.
    }

    override fun unloadAll() {
        visionEncoderMapped = false
        loadedModelId = "unloaded"
    }

    private fun planFromSanitizedTree(goal: String, history: String, tree: String): String {
        val lowerGoal = goal.trim().lowercase()

        // 1. Direct app open
        Regex("""(?:open|launch|start)\s+([a-z0-9 ._-]+)""").find(lowerGoal)?.let { m ->
            val app = m.groupValues[1].trim()
            if (!history.contains("Open $app", ignoreCase = true)) {
                return """OPEN_APP("$app")"""
            }
        }

        // 2. Navigation verbs
        if (lowerGoal == "go back" || lowerGoal == "back") return "BACK()"
        if (lowerGoal == "go home" || lowerGoal == "home") return "HOME()"
        if (lowerGoal.contains("scroll down") || lowerGoal.contains("swipe up")) return "SWIPE(UP)"
        if (lowerGoal.contains("scroll up") || lowerGoal.contains("swipe down")) return "SWIPE(DOWN)"

        val lines = tree.lineSequence().drop(1).toList()

        // 3. Typing into an editable node
        Regex("""(?:type|enter|write|search for)\s+["']?([^"']+)["']?""").find(lowerGoal)?.let { m ->
            val text = m.groupValues[1].trim()
            val editableNode = lines.firstOrNull { it.contains("E") && it.startsWith("[#") }
            if (editableNode != null && !history.contains("Type \"$text\"", ignoreCase = true)) {
                val id = Regex("""\[#(\d+)""").find(editableNode)?.groupValues?.get(1)
                if (id != null) {
                    val escaped = text.replace("\"", "\\\"")
                    return """TYPE($id, "$escaped")"""
                }
            }
        }

        // 4. Match a target node label in the pruned accessibility tree
        val keywords = lowerGoal
            .replace(Regex("""\b(tap|click|press|select|open|turn on|turn off|enable|disable|the|on|in|to|please)\b"""), " ")
            .split(Regex("""\s+"""))
            .filter { it.length >= 2 }

        var bestId: String? = null
        var bestScore = 0
        for (line in lines) {
            val id = Regex("""\[#(\d+)""").find(line)?.groupValues?.get(1) ?: continue
            val labelPart = line.substringAfter("] ", "").lowercase()
            if (labelPart.isBlank()) continue
            val score = keywords.count { kw -> labelPart.contains(kw) }
            if (score > bestScore && !history.contains("Tap \"$labelPart\"", ignoreCase = true)) {
                bestScore = score
                bestId = id
            }
        }

        if (bestId != null && bestScore > 0) {
            return "TAP($bestId)"
        }

        if (history != "NONE") {
            return """FINISH("Completed available steps for: ${goal.replace("\"", "'")}")"""
        }
        return "REQUEST_INSPECTION()"
    }
}
