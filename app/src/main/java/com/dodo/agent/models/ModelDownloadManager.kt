package com.dodo.agent.models

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

sealed class ModelInstallState {
    data object NotInstalled : ModelInstallState()
    data class Downloading(val progressFraction: Float, val downloadedMb: Int, val totalMb: Int) : ModelInstallState()
    data class Installed(val fileName: String, val sizeMb: Int) : ModelInstallState()
    data class Error(val message: String) : ModelInstallState()
}

/**
 * Friendly on-device model manager for non-technical users:
 *  - Detects device RAM cleanly in GB
 *  - One-tap direct download from Hugging Face (auto-resolves exact `.litertlm` / `Q4_K_M.gguf` file)
 *  - One-tap local file import via Android Storage Access Framework (`OpenDocument`)
 *  - Delete & storage accounting
 */
class ModelDownloadManager(private val context: Context) {

    private val appContext = context.applicationContext
    private val modelsDir = File(appContext.filesDir, "models").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()

    private val _installStates = MutableStateFlow<Map<String, ModelInstallState>>(emptyMap())
    val installStates: StateFlow<Map<String, ModelInstallState>> = _installStates.asStateFlow()

    init {
        refreshInstalledModels()
    }

    fun detectDeviceRamGb(): Int {
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        // Round up slightly so e.g. 7.4 GiB usable on an 8 GB phone reports as 8 GB
        val exactGb = info.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
        return when {
            exactGb >= 14.0 -> 16
            exactGb >= 10.5 -> 12
            exactGb >= 6.8 -> 8
            exactGb >= 5.0 -> 6
            else -> exactGb.roundToInt().coerceAtLeast(4)
        }
    }

    fun refreshInstalledModels() {
        val updated = mutableMapOf<String, ModelInstallState>()
        for (model in OnDeviceModelCatalog.allModels) {
            if (model.id == "builtin-starter") {
                updated[model.id] = ModelInstallState.Installed("Built-in", 0)
                continue
            }
            val existing = findInstalledFile(model.id)
            if (existing != null) {
                val mb = (existing.length() / (1024L * 1024L)).toInt().coerceAtLeast(1)
                updated[model.id] = ModelInstallState.Installed(existing.name, mb)
            } else if (activeJobs.containsKey(model.id)) {
                updated[model.id] = _installStates.value[model.id] ?: ModelInstallState.NotInstalled
            } else {
                updated[model.id] = ModelInstallState.NotInstalled
            }
        }
        _installStates.value = updated
    }

    fun startDownload(model: OnDeviceModelSpec, onInstalled: (String) -> Unit = {}) {
        val repo = model.huggingFaceRepo ?: return
        activeJobs[model.id]?.cancel()

        val job = scope.launch {
            updateModelState(model.id, ModelInstallState.Downloading(0f, 0, 0))
            val tempFile = File(modelsDir, "${model.id}.downloading")
            try {
                val remotePath = resolveDownloadPath(repo, model.preferredFileExtension, model.preferredFileKeyword)
                    ?: throw IllegalStateException("Tap 'Open Link' to download from Hugging Face, then tap 'Import File'.")

                val downloadUrl = "https://huggingface.co/$repo/resolve/main/$remotePath?download=true"
                val conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    setRequestProperty("User-Agent", "DodoAndroid/0.1")
                }

                if (conn.responseCode !in 200..299) {
                    conn.disconnect()
                    throw IllegalStateException("Download requires browser login or license acceptance (HTTP ${conn.responseCode}). Use 'Open Link' then 'Import File'.")
                }

                val totalBytes = conn.contentLengthLong
                val totalMb = if (totalBytes > 0) (totalBytes / (1024L * 1024L)).toInt() else 0
                var downloadedBytes = 0L
                var lastReportMs = 0L

                conn.inputStream.use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (isActive) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloadedBytes += read
                            val now = System.currentTimeMillis()
                            if (now - lastReportMs >= 250L) {
                                lastReportMs = now
                                val frac = if (totalBytes > 0) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
                                val mb = (downloadedBytes / (1024L * 1024L)).toInt()
                                updateModelState(model.id, ModelInstallState.Downloading(frac, mb, totalMb))
                            }
                        }
                    }
                }
                conn.disconnect()

                if (!isActive) {
                    tempFile.delete()
                    return@launch
                }

                val ext = if (remotePath.endsWith(".litertlm", ignoreCase = true)) {
                    ".litertlm"
                } else if (remotePath.endsWith(".task", ignoreCase = true)) {
                    ".task"
                } else {
                    ".gguf"
                }
                val finalFile = File(modelsDir, "${model.id}$ext")
                if (finalFile.exists()) finalFile.delete()
                tempFile.renameTo(finalFile)

                val finalMb = (finalFile.length() / (1024L * 1024L)).toInt().coerceAtLeast(1)
                updateModelState(model.id, ModelInstallState.Installed(finalFile.name, finalMb))
                withContext(Dispatchers.Main) { onInstalled(model.id) }
            } catch (_: CancellationException) {
                tempFile.delete()
                updateModelState(model.id, ModelInstallState.NotInstalled)
            } catch (t: Throwable) {
                tempFile.delete()
                updateModelState(
                    model.id,
                    ModelInstallState.Error(t.message ?: "Download failed. Try 'Open Link' + 'Import File'."),
                )
            } finally {
                activeJobs.remove(model.id)
            }
        }
        activeJobs[model.id] = job
    }

    fun cancelDownload(modelId: String) {
        activeJobs.remove(modelId)?.cancel()
        File(modelsDir, "$modelId.downloading").delete()
        updateModelState(modelId, ModelInstallState.NotInstalled)
    }

    fun importLocalFile(model: OnDeviceModelSpec, uri: Uri, onInstalled: (String) -> Unit = {}) {
        scope.launch {
            updateModelState(model.id, ModelInstallState.Downloading(0.25f, 0, 0))
            val ext = model.preferredFileExtension.ifBlank { ".gguf" }
            val dest = File(modelsDir, "${model.id}$ext")
            try {
                appContext.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(dest).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                } ?: throw IllegalStateException("Could not open selected file.")

                val mb = (dest.length() / (1024L * 1024L)).toInt().coerceAtLeast(1)
                updateModelState(model.id, ModelInstallState.Installed(dest.name, mb))
                withContext(Dispatchers.Main) { onInstalled(model.id) }
            } catch (t: Throwable) {
                dest.delete()
                updateModelState(model.id, ModelInstallState.Error(t.message ?: "Import failed."))
            }
        }
    }

    fun deleteModel(modelId: String) {
        activeJobs.remove(modelId)?.cancel()
        findInstalledFile(modelId)?.delete()
        File(modelsDir, "$modelId.downloading").delete()
        refreshInstalledModels()
    }

    fun totalStorageUsedMb(): Int {
        val bytes = modelsDir.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L
        return (bytes / (1024L * 1024L)).toInt()
    }

    private fun findInstalledFile(modelId: String): File? {
        return listOf(".litertlm", ".task", ".gguf")
            .map { File(modelsDir, "$modelId$it") }
            .firstOrNull { it.exists() && it.length() > 0L }
    }

    private fun resolveDownloadPath(repo: String, preferredExt: String, keyword: String): String? {
        val apiUrl = "https://huggingface.co/api/models/$repo/tree/main"
        val conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", "DodoAndroid/0.1")
        }
        return try {
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader().readText()
            val arr = JSONArray(body)
            val candidates = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                if (obj.optString("type") == "file") {
                    val path = obj.optString("path")
                    if (path.endsWith(preferredExt, ignoreCase = true) ||
                        path.endsWith(".litertlm", ignoreCase = true) ||
                        path.endsWith(".gguf", ignoreCase = true)
                    ) {
                        candidates.add(path)
                    }
                }
            }
            val universal = candidates.filterNot { path ->
                val lower = path.lowercase()
                lower.contains("mediatek") ||
                    lower.contains("qualcomm") ||
                    lower.contains("sm8") ||
                    lower.contains("tensor") ||
                    lower.contains("npu") ||
                    lower.contains("mmproj")
            }
            val pool = universal.ifEmpty { candidates }
            pool.firstOrNull { it.equals(keyword, ignoreCase = true) }
                ?: pool.firstOrNull { it.contains(keyword, ignoreCase = true) }
                ?: pool.firstOrNull { it.endsWith(".litertlm", ignoreCase = true) }
                ?: pool.firstOrNull()
        } finally {
            conn.disconnect()
        }
    }

    private fun updateModelState(modelId: String, state: ModelInstallState) {
        _installStates.update { it + (modelId to state) }
    }
}
