package com.dodo.agent.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OnDeviceModelCatalogTest {

    @Test
    fun recommendsBestLiteRtLmModelByDeviceRam() {
        assertEquals("qwen3-0.6b-q4", OnDeviceModelCatalog.recommendedModelIdForRam(4))
        assertEquals("qwen2.5-1.5b-q8", OnDeviceModelCatalog.recommendedModelIdForRam(6))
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
    fun everyDownloadableModelIsNativeLiteRtLmWithVerifiedLink() {
        val downloadable = OnDeviceModelCatalog.allModels.filter { it.id != "builtin-starter" }
        assertTrue(downloadable.isNotEmpty())
        downloadable.forEach { model ->
            assertEquals(".litertlm", model.preferredFileExtension)
            assertTrue(model.browserUrl?.startsWith("https://huggingface.co/litert-community/") == true)
            assertTrue(model.plainDescription.isNotBlank())
            assertTrue(model.whatItDoes.isNotBlank())
        }
    }
}
