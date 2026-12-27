package com.dodo.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TileBudgetScalerTest {

    @Test
    fun computeScaledSizeRespectsBudgetAndEvenDimensions() {
        val meta = TileBudgetScaler.computeScaledSize(
            sourceWidth = 1080,
            sourceHeight = 2400,
            patchSize = 32,
            maxTiles = 128,
        )
        assertNotNull(meta)
        meta!!
        assertTrue(meta.tileCount <= 128)
        assertEquals(0, meta.scaledWidth % 2)
        assertEquals(0, meta.scaledHeight % 2)
        assertTrue(meta.scaledWidth >= 2 && meta.scaledHeight >= 2)
    }

    @Test
    fun mapFrameToDisplayMapsCenterAccurately() {
        val meta = TileBudgetScaler.computeScaledSize(1080, 2400, patchSize = 32, maxTiles = 128)!!
        val (x, y) = TileBudgetScaler.mapFrameToDisplay(
            u = meta.scaledWidth / 2f,
            v = meta.scaledHeight / 2f,
            meta = meta,
        )
        assertEquals(540f, x, 2f)
        assertEquals(1200f, y, 2f)
    }
}
