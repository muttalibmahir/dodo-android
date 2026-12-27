package com.dodo.agent.models

enum class ModelType(val badge: String) {
    ALL_IN_ONE_VLM("LiteRT-LM · Text + Vision + Audio"),
    FAST_LLM("LiteRT-LM · Fast UI Planner"),
    TINY_LLM("LiteRT-LM · Ultra-Light Planner"),
    BUILTIN_ROUTER("Built-in · Zero Download"),
}

enum class DeviceCompatibility {
    BEST_MATCH,
    COMPATIBLE,
    HEAVY_FOR_DEVICE,
}

data class OnDeviceModelSpec(
    val id: String,
    val displayName: String,
    val maker: String,
    val type: ModelType,
    val minRamGb: Int,
    val idealRamLabel: String,
    val downloadSizeLabel: String,
    val speedHeatLabel: String,
    val plainDescription: String,
    val whatItDoes: String,
    val huggingFaceRepo: String?,
    val browserUrl: String?,
    val preferredFileExtension: String,
    val preferredFileKeyword: String,
)

/**
 * Curated 100% open-weights `.litertlm` catalog from Hugging Face `litert-community`.
 * Every downloadable model here executes natively on Dodo's linked LiteRT-LM C++/GPU/CPU engine.
 */
object OnDeviceModelCatalog {

    val allModels: List<OnDeviceModelSpec> = listOf(
        OnDeviceModelSpec(
            id = "gemma4-e2b-q4",
            displayName = "Gemma 4 E2B (Multimodal)",
            maker = "Google · Apache 2.0",
            type = ModelType.ALL_IN_ONE_VLM,
            minRamGb = 8,
            idealRamLabel = "8 GB+ RAM phones",
            downloadSizeLabel = "~2.6 GB",
            speedHeatLabel = "Fast & Cool · GPU/CPU",
            plainDescription = "Best all-round on-device brain for most modern Android phones. Understands UI trees, screenshots, and voice inside one single .litertlm file.",
            whatItDoes = "Reads screens, sees icons and images natively, plans multi-step app tasks, and keeps phone heat low by mapping vision on demand.",
            huggingFaceRepo = "litert-community/gemma-4-E2B-it-litert-lm",
            browserUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm",
            preferredFileExtension = ".litertlm",
            preferredFileKeyword = "gemma-4-e2b-it.litertlm",
        ),
        OnDeviceModelSpec(
            id = "gemma4-e4b-q4",
            displayName = "Gemma 4 E4B (Multimodal Pro)",
            maker = "Google · Apache 2.0",
            type = ModelType.ALL_IN_ONE_VLM,
            minRamGb = 12,
            idealRamLabel = "12 GB+ RAM flagships",
            downloadSizeLabel = "~3.66 GB",
            speedHeatLabel = "Highest Accuracy · GPU",
            plainDescription = "Maximum multimodal intelligence for 12 GB+ flagship phones. Excels at long, complex cross-app workflows and visual screens.",
            whatItDoes = "Full native multimodal reasoning (text, screenshots, audio) for intricate 10+ step tasks with GPU acceleration.",
            huggingFaceRepo = "litert-community/gemma-4-E4B-it-litert-lm",
            browserUrl = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm",
            preferredFileExtension = ".litertlm",
            preferredFileKeyword = "gemma-4-e4b-it.litertlm",
        ),
        OnDeviceModelSpec(
            id = "qwen2.5-1.5b-q8",
            displayName = "Qwen 2.5 1.5B Instruct",
            maker = "Qwen · Apache 2.0",
            type = ModelType.FAST_LLM,
            minRamGb = 6,
            idealRamLabel = "6–8 GB RAM phones",
            downloadSizeLabel = "~1.6 GB",
            speedHeatLabel = "Balanced & Multilingual",
            plainDescription = "Great choice for 6 GB mid-range phones or multilingual voice/text control across dozens of languages.",
            whatItDoes = "Plans multi-step Android app actions directly from the Accessibility UI tree with low memory footprint.",
            huggingFaceRepo = "litert-community/Qwen2.5-1.5B-Instruct",
            browserUrl = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct",
            preferredFileExtension = ".litertlm",
            preferredFileKeyword = "ekv4096.litertlm",
        ),
        OnDeviceModelSpec(
            id = "gemma3-1b-q4",
            displayName = "Gemma 3 1B IT",
            maker = "Google · Open Weights",
            type = ModelType.TINY_LLM,
            minRamGb = 4,
            idealRamLabel = "4–6 GB RAM phones",
            downloadSizeLabel = "~650 MB",
            speedHeatLabel = "Snappy · Low Heat",
            plainDescription = "Compact everyday planner designed to stay cool and fast on 4–6 GB Android phones.",
            whatItDoes = "Handles everyday app launches, button navigation, search, and text input via the Accessibility UI tree.",
            huggingFaceRepo = "litert-community/Gemma3-1B-IT",
            browserUrl = "https://huggingface.co/litert-community/Gemma3-1B-IT",
            preferredFileExtension = ".litertlm",
            preferredFileKeyword = "int4",
        ),
        OnDeviceModelSpec(
            id = "qwen3-0.6b-q4",
            displayName = "Qwen 3 0.6B (Ultra-Light)",
            maker = "Qwen · Apache 2.0",
            type = ModelType.TINY_LLM,
            minRamGb = 4,
            idealRamLabel = "4 GB+ RAM · Ultra-Cool",
            downloadSizeLabel = "614 MB",
            speedHeatLabel = "Ultra-Fast · Minimal Battery",
            plainDescription = "Smallest neural model in the catalog—downloads quickly, runs smoothly on almost any Android phone, and barely warms up.",
            whatItDoes = "Fast offline UI-tree planning for quick daily phone commands with minimal RAM usage.",
            huggingFaceRepo = "litert-community/Qwen3-0.6B",
            browserUrl = "https://huggingface.co/litert-community/Qwen3-0.6B",
            preferredFileExtension = ".litertlm",
            preferredFileKeyword = "qwen3-0.6b.litertlm",
        ),
        OnDeviceModelSpec(
            id = "builtin-starter",
            displayName = "Dodo Instant Starter (Built-in)",
            maker = "Dodo · Included",
            type = ModelType.BUILTIN_ROUTER,
            minRamGb = 2,
            idealRamLabel = "Any Android phone",
            downloadSizeLabel = "0 MB (Ready now)",
            speedHeatLabel = "Instant (<50 ms)",
            plainDescription = "Already included inside Dodo. Lets you test voice, live overlay, and basic commands right away—upgrade to a neural .litertlm model anytime.",
            whatItDoes = "Matches simple commands directly against Android's Accessibility UI tree offline with zero extra download.",
            huggingFaceRepo = null,
            browserUrl = null,
            preferredFileExtension = "",
            preferredFileKeyword = "",
        ),
    )

    fun recommendedModelIdForRam(totalRamGb: Int): String = when {
        totalRamGb >= 12 -> "gemma4-e4b-q4"
        totalRamGb >= 8 -> "gemma4-e2b-q4"
        totalRamGb >= 6 -> "qwen2.5-1.5b-q8"
        else -> "qwen3-0.6b-q4"
    }

    fun compatibilityFor(model: OnDeviceModelSpec, totalRamGb: Int): DeviceCompatibility {
        if (model.id == recommendedModelIdForRam(totalRamGb)) return DeviceCompatibility.BEST_MATCH
        return if (totalRamGb >= model.minRamGb) {
            DeviceCompatibility.COMPATIBLE
        } else {
            DeviceCompatibility.HEAVY_FOR_DEVICE
        }
    }

    /** Returns models ordered with the device's Best Match pinned right at the top. */
    fun orderedForDevice(totalRamGb: Int): List<OnDeviceModelSpec> {
        val recId = recommendedModelIdForRam(totalRamGb)
        return allModels.sortedWith(
            compareBy<OnDeviceModelSpec> {
                when {
                    it.id == recId -> 0
                    it.id == "builtin-starter" -> 2
                    totalRamGb >= it.minRamGb -> 1
                    else -> 3
                }
            }.thenBy { it.minRamGb }
        )
    }

    fun findById(id: String): OnDeviceModelSpec? = allModels.firstOrNull { it.id == id }
}
