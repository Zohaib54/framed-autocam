package com.framed.autocam

import android.graphics.Bitmap
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class FramingTarget(
    val normalizedBox: RectF,     // 0..1 coordinates of optimal composition frame
    val targetZoomRatio: Float,   // Suggested optical/digital zoom
    val panOffsetX: Float,        // -1..1 horizontal alignment delta
    val panOffsetY: Float,        // -1..1 vertical alignment delta
    val aestheticScore: Float     // 0..100 composition score
)

/**
 * Evaluates detected subjects + image saliency/contrast energy to find
 * the strongest Rule-of-Thirds / Golden Ratio composition crop and zoom level.
 */
object CompositionAnalyzer {

    // Rule-of-thirds power points in normalized (0..1) space
    private val powerPoints = listOf(
        Pair(0.333f, 0.333f),
        Pair(0.667f, 0.333f),
        Pair(0.333f, 0.667f),
        Pair(0.667f, 0.667f)
    )

    fun analyzeScene(
        bitmap: Bitmap,
        detectedSubjectBoxes: List<RectF>,
        maxHardwareZoom: Float
    ): FramingTarget {
        val width = bitmap.width
        val height = bitmap.height

        // 1. Find primary focal anchor (ML Kit detected subject OR highest contrast/edge saliency region)
        val anchorNorm: RectF = if (detectedSubjectBoxes.isNotEmpty()) {
            // Pick largest / most prominent subject
            detectedSubjectBoxes.maxByOrNull { it.width() * it.height() }!!
        } else {
            findSaliencyHotspot(bitmap)
        }

        val subjectCenterX = anchorNorm.centerX()
        val subjectCenterY = anchorNorm.centerY()

        // 2. Choose nearest Rule-of-Thirds intersection point to place the subject on
        val bestPowerPoint = powerPoints.minByOrNull { (px, py) ->
            val dx = subjectCenterX - px
            val dy = subjectCenterY - py
            dx * dx + dy * dy
        } ?: Pair(0.5f, 0.5f)

        // 3. Calculate ideal zoom so subject fills ~35% to 55% of frame height/width
        val subjectSpan = max(anchorNorm.width(), anchorNorm.height()).coerceIn(0.15f, 0.85f)
        val desiredSpan = 0.45f
        val rawZoom = (desiredSpan / subjectSpan).coerceIn(1.15f, min(maxHardwareZoom, 3.5f))

        // 4. Compute target framing box around subject shifted toward the rule-of-thirds power point
        val boxWidth = (1f / rawZoom).coerceIn(0.28f, 0.90f)
        val boxHeight = (1f / rawZoom).coerceIn(0.28f, 0.90f)

        // Shift box so subject sits on the chosen power point instead of dead center
        val shiftX = (0.5f - bestPowerPoint.first) * boxWidth
        val shiftY = (0.5f - bestPowerPoint.second) * boxHeight

        val centerX = (subjectCenterX + shiftX).coerceIn(boxWidth / 2f, 1f - boxWidth / 2f)
        val centerY = (subjectCenterY + shiftY).coerceIn(boxHeight / 2f, 1f - boxHeight / 2f)

        val targetBox = RectF(
            centerX - boxWidth / 2f,
            centerY - boxHeight / 2f,
            centerX + boxWidth / 2f,
            centerY + boxHeight / 2f
        )

        val panX = targetBox.centerX() - 0.5f
        val panY = targetBox.centerY() - 0.5f
        val score = (75f + (1f - abs(subjectSpan - desiredSpan)) * 25f).coerceIn(0f, 100f)

        return FramingTarget(
            normalizedBox = targetBox,
            targetZoomRatio = rawZoom,
            panOffsetX = panX,
            panOffsetY = panY,
            aestheticScore = score
        )
    }

    /**
     * Fallback edge/contrast saliency scanner when no discrete person/object is detected
     * (e.g., architecture, landscapes, coffee cup, street corners).
     */
    private fun findSaliencyHotspot(bitmap: Bitmap): RectF {
        val gridCols = 6
        val gridRows = 8
        val cellW = bitmap.width / gridCols
        val cellH = bitmap.height / gridRows
        var bestScore = -1f
        var bestCol = 2
        var bestRow = 3

        for (r in 1 until gridRows - 1) {
            for (c in 1 until gridCols - 1) {
                var energy = 0f
                val startX = c * cellW
                val startY = r * cellH
                for (y in startY until (startY + cellH) step 4) {
                    for (x in startX until (startX + cellW) step 4) {
                        val p = bitmap.getPixel(x, y)
                        val pRight = bitmap.getPixel(min(x + 2, bitmap.width - 1), y)
                        val pDown = bitmap.getPixel(x, min(y + 2, bitmap.height - 1))
                        val lum = ((p shr 16 and 0xFF) + (p shr 8 and 0xFF) + (p and 0xFF)) / 3f
                        val lumR = ((pRight shr 16 and 0xFF) + (pRight shr 8 and 0xFF) + (pRight and 0xFF)) / 3f
                        val lumD = ((pDown shr 16 and 0xFF) + (pDown shr 8 and 0xFF) + (pDown and 0xFF)) / 3f
                        energy += abs(lum - lumR) + abs(lum - lumD)
                    }
                }
                if (energy > bestScore) {
                    bestScore = energy
                    bestCol = c
                    bestRow = r
                }
            }
        }

        val cx = (bestCol + 0.5f) / gridCols
        val cy = (bestRow + 0.5f) / gridRows
        return RectF(
            (cx - 0.18f).coerceAtLeast(0f),
            (cy - 0.18f).coerceAtLeast(0f),
            (cx + 0.18f).coerceAtMost(1f),
            (cy + 0.18f).coerceAtMost(1f)
        )
    }
}
