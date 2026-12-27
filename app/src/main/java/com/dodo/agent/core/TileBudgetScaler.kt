package com.dodo.agent.core

import com.dodo.agent.model.FrameTileMetadata
import kotlin.math.ceil
import kotlin.math.min

/**
 * Tile-budget frame sizing and coordinate mapping adapted from `inside-skydive`
 * research/05-reference-design/03-tile-scaling-and-sei-parsing.md.
 *
 * Maximizes uniform scale under a strict tile budget (`ceil(w/patch) * ceil(h/patch) <= maxTiles`)
 * and rounds dimensions down to even pixel counts for encoder/VLM compatibility.
 */
object TileBudgetScaler {

    fun computeScaledSize(
        sourceWidth: Int,
        sourceHeight: Int,
        patchSize: Int = 32,
        maxTiles: Int = 128,
        maxAxisTiles: Int = 64,
    ): FrameTileMetadata? {
        if (sourceWidth < 2 || sourceHeight < 2 || patchSize < 2 || maxTiles < 1) return null

        var bestNum = 0L
        var bestDen = 1L
        var bestW = 0
        var bestH = 0

        val colLimit = min(maxAxisTiles, maxTiles)
        for (cols in 1..colLimit) {
            val rows = min(maxAxisTiles, maxTiles / cols)
            if (rows < 1) continue

            val maxW = min(sourceWidth, cols * patchSize)
            val maxH = min(sourceHeight, rows * patchSize)
            if (maxW < 2 || maxH < 2) continue

            // Compare uniform scale fractions w/srcW vs h/srcH using exact 64-bit cross multiplication
            val useWidth = maxW.toLong() * sourceHeight.toLong() <= maxH.toLong() * sourceWidth.toLong()
            val num = if (useWidth) maxW.toLong() else maxH.toLong()
            val den = if (useWidth) sourceWidth.toLong() else sourceHeight.toLong()

            if (num * bestDen > bestNum * den) {
                val scaledW = ((sourceWidth.toLong() * num) / den).toInt().and(1.inv())
                val scaledH = ((sourceHeight.toLong() * num) / den).toInt().and(1.inv())
                if (scaledW >= 2 && scaledH >= 2) {
                    val tiles = countTiles(scaledW, scaledH, patchSize)
                    if (tiles <= maxTiles) {
                        bestNum = num
                        bestDen = den
                        bestW = scaledW
                        bestH = scaledH
                    }
                }
            }
        }

        if (bestW < 2 || bestH < 2) return null
        return FrameTileMetadata(
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            scaledWidth = bestW,
            scaledHeight = bestH,
            patchSize = patchSize,
            tileCount = countTiles(bestW, bestH, patchSize),
        )
    }

    fun countTiles(width: Int, height: Int, patchSize: Int): Int {
        val cols = ceil(width.toDouble() / patchSize).toInt()
        val rows = ceil(height.toDouble() / patchSize).toInt()
        return cols * rows
    }

    /**
     * Maps a point predicted in scaled frame coordinates back to physical display pixels.
     */
    fun mapFrameToDisplay(
        u: Float,
        v: Float,
        meta: FrameTileMetadata,
    ): Pair<Float, Float> {
        val clampedU = u.coerceIn(0f, meta.scaledWidth.toFloat())
        val clampedV = v.coerceIn(0f, meta.scaledHeight.toFloat())
        val x = (clampedU / meta.scaledWidth.toFloat()) * meta.sourceWidth.toFloat()
        val y = (clampedV / meta.scaledHeight.toFloat()) * meta.sourceHeight.toFloat()
        return x to y
    }
}
