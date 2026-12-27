package com.dodo.agent.models

enum class ModelType(val badge: String) {
    ALL_IN_ONE_VLM("VLM · Text + Vision + Audio"),
    VISION_LANGUAGE("VLM · Text + Vision"),
    COMPACT_VISION("Compact Vision Helper"),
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
 * Curated 100% open-weights on-device catalog designed so non-technical users can
 * understand what each model does, which phone RAM tier it fits, and set it up in one tap.
 */
object OnDeviceModelCatalog {

    val allModels: List<OnDeviceModelSpec> = listOf(
        OnDeviceModelSpec(
            id = "gemma4-e2b-q4",
            displayName = "Gemma 4 E2B (LiteRT-LM)",
            maker = "Google · Apache 2.0",
            type = ModelType.ALL_IN_ONE_VLM,
            minRamGb = 8,
            idealRamLabel = "8 GB+ RAM phones",
            downloadSizeLabel = "~2.3 GB",
            speedHeatLabel = "Fast & Cool",
            plainDescription = "Best all-round brain for most modern Android phones. Understands your screen, photos, and voice inside a single compact file.",
            whatItDoes = "Reads screens, sees icons/images, plans multi-step app tasks, and keeps phone temperature low by loading vision only when needed.",
            huggingFaceRepo = "litert-community/gemma-4-E2B-it-litert-lm",
            browserUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm",
            preferredFileExtension = ".litertlm",
            preferredFileKeyword = "gemma-4-e2b",
        ),
        OnDeviceModelSpec(
            id = "gemma4-e4b-q4",
            displayName = "Gemma 4 E4B (LiteRT-LM)",
            maker = "Google · Apache 2.0",
            type = ModelType.ALL_IN_ONE_VLM,
            minRamGb = 12,
            idealRamLabel = "12 GB+ RAM flagships",
            downloadSizeLabel = "~3.6 GB",
            speedHeatLabel = "Highest Accuracy",
            plainDescription = "Maximum intelligence for flagship phones. Best for long, complex multi-app workflows and tricky layouts.",
            whatItDoes = "Full multimodal planning (text, screenshots, audio) with deeper reasoning for 10+ step cross-app tasks.",
            huggingFaceRepo = "litert-community/gemma-4-E4B-it-litert-lm",
            browserUrl = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm",
            preferredFileExtension = ".litertlm",
            preferredFileKeyword = "gemma-4-e4b",
        ),
        OnDeviceModelSpec(
            id = "qwen3.5-2b-q4",
            displayName = "Qwen 3.5 2B (GGUF)",
            maker = "Qwen · Apache 2.0",
            type = ModelType.VISION_LANGUAGE,
            minRamGb = 6,
            idealRamLabel = "6–8 GB RAM phones",
            downloadSizeLabel = "~1.5 GB",
            speedHeatLabel = "Balanced & Multilingual",
            plainDescription = "Great choice for 6 GB mid-range phones or multilingual commands across 200+ languages.",
            whatItDoes = "Reads UI trees and screenshots, understands commands in many languages, and runs smoothly with low RAM usage.",
            huggingFaceRepo = "unsloth/Qwen3.5-2B-GGUF",
            browserUrl = "https://huggingface.co/unsloth/Qwen3.5-2B-GGUF",
            preferredFileExtension = ".gguf",
            preferredFileKeyword = "q4_k_m",
        ),
        OnDeviceModelSpec(
            id = "qwen3.5-0.8b-q4",
            displayName = "Qwen 3.5 0.8B (GGUF)",
            maker = "Qwen · Apache 2.0",
            type = ModelType.VISION_LANGUAGE,
            minRamGb = 4,
            idealRamLabel = "4–6 GB RAM phones",
            downloadSizeLabel = "~500 MB",
            speedHeatLabel = "Ultra-Fast · Minimal Heat",
            plainDescription = "Tiny, snappy everyday assistant for budget or older phones that stay cool even during long sessions.",
            whatItDoes = "Fast everyday navigation, opening apps, reading screen text, and lightweight visual understanding in ~500 MB.",
            huggingFaceRepo = "unsloth/Qwen3.5-0.8B-GGUF",
            browserUrl = "https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF",
            preferredFileExtension = ".gguf",
            preferredFileKeyword = "q4_k_m",
        ),
        OnDeviceModelSpec(
            id = "lfm2.5-vl-450m-q4",
            displayName = "LFM 2.5 VL 450M (GGUF)",
            maker = "Liquid AI · Open Weights",
            type = ModelType.COMPACT_VISION,
            minRamGb = 4,
            idealRamLabel = "4 GB+ RAM · Low-Power",
            downloadSizeLabel = "~350 MB",
            speedHeatLabel = "Featherweight Vision",
            plainDescription = "Ultra-small dedicated edge vision model built specifically to inspect screenshots with minimal battery impact.",
            whatItDoes = "Reads buttons, icons, and text in image-heavy or custom apps while using a fraction of normal VLM RAM.",
            huggingFaceRepo = "LiquidAI/LFM2.5-VL-450M-GGUF",
            browserUrl = "https://huggingface.co/LiquidAI/LFM2.5-VL-450M-GGUF",
            preferredFileExtension = ".gguf",
            preferredFileKeyword = "q4_0",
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
            plainDescription = "Already included inside Dodo. Lets you start right away for app launches, taps, scrolling, and typing—upgrade to a VLM anytime in Settings.",
            whatItDoes = "Matches your commands directly against Android's Accessibility UI tree offline with zero extra download.",
            huggingFaceRepo = null,
            browserUrl = null,
            preferredFileExtension = "",
            preferredFileKeyword = "",
        ),
    )

    fun recommendedModelIdForRam(totalRamGb: Int): String = when {
        totalRamGb >= 12 -> "gemma4-e4b-q4"
        totalRamGb >= 8 -> "gemma4-e2b-q4"
        totalRamGb >= 6 -> "qwen3.5-2b-q4"
        else -> "qwen3.5-0.8b-q4"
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
