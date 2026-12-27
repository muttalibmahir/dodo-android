package com.dodo.agent.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OnDeviceModelCatalogTest {

    @Test
    fun recommendsBestModelByDeviceRam() {
        assertEquals("qwen3.5-0.8b-q4", OnDeviceModelCatalog.recommendedModelIdForRam(4))
        assertEquals("qwen3.5-2b-q4", OnDeviceModelCatalog.recommendedModelIdForRam(6))
        assertEquals("gemma4-e2b-q4", OnDeviceModelCatalog.recommendedModelIdForRam(8))
        assertEquals("gemma4-e4b-q4", OnDeviceModelCatalog.recommendedModelIdForRam(12))
    }

    @Test
    fun orderedForDevicePinsBestMatchFirst() {
        val ordered8Gb = OnDeviceModelCatalog.orderedForDevice(8)
        assertEquals("gemma4-e2b-q4", ordered8Gb.first().id)
        assertEquals(
            DeviceCompatibility.BEST_MATCH,
            OnDeviceModelCatalog.compatibilityFor(ordered8Gb.first(), 8),
        )
    }

    @Test
    fun everyDownloadableModelIncludesVerifiedHuggingFaceLink() {
        val downloadable = OnDeviceModelCatalog.allModels.filter { it.id != "builtin-starter" }
        assertTrue(downloadable.isNotEmpty())
        downloadable.forEach { model ->
            assertTrue(model.browserUrl?.startsWith("https://huggingface.co/") == true)
            assertTrue(model.plainDescription.isNotBlank())
            assertTrue(model.whatItDoes.isNotBlank())
        }
    }
}
