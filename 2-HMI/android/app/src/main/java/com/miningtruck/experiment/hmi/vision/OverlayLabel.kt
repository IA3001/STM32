package com.miningtruck.experiment.hmi.vision

import kotlin.math.roundToInt

internal data class OverlayLabelRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    fun intersects(other: OverlayLabelRect): Boolean =
        left < other.right && right > other.left && top < other.bottom && bottom > other.top
}

internal data class OverlayLabelLayout(
    val text: String,
    val rect: OverlayLabelRect,
)

internal fun formatOverlayLabel(label: String, confidence: Float): String {
    val cleanLabel = label.trim().ifEmpty { "unknown" }
    val normalized = if (confidence.isFinite()) confidence.coerceIn(0f, 1f) else 0f
    return "$cleanLabel ${(normalized * 100f).roundToInt()}%"
}

/**
 * Places a measured label inside the visible canvas. Candidates prefer above/below the box,
 * then inside/side positions; already placed labels are avoided when another candidate fits.
 */
internal fun placeOverlayLabel(
    box: OverlayLabelRect,
    labelWidth: Float,
    labelHeight: Float,
    canvasWidth: Float,
    canvasHeight: Float,
    placed: List<OverlayLabelRect> = emptyList(),
    gap: Float = 4f,
): OverlayLabelRect {
    val width = labelWidth.coerceIn(0f, canvasWidth)
    val height = labelHeight.coerceIn(0f, canvasHeight)
    if (width == 0f || height == 0f || canvasWidth <= 0f || canvasHeight <= 0f) {
        return OverlayLabelRect(0f, 0f, width, height)
    }

    val above = box.top - height - gap
    val below = box.bottom + gap
    val candidates = buildList {
        if (above >= 0f) add(OverlayLabelRect(box.left, above, box.left + width, above + height))
        if (below + height <= canvasHeight) add(OverlayLabelRect(box.left, below, box.left + width, below + height))
        add(OverlayLabelRect(box.left, box.top + gap, box.left + width, box.top + gap + height))
        add(OverlayLabelRect(box.left, box.bottom - gap - height, box.left + width, box.bottom - gap))
        add(OverlayLabelRect(box.right + gap, box.top, box.right + gap + width, box.top + height))
        add(OverlayLabelRect(box.left - gap - width, box.top, box.left - gap, box.top + height))
    }.map { it.clamped(canvasWidth, canvasHeight) }

    return candidates.firstOrNull { candidate -> placed.none(candidate::intersects) }
        ?: candidates.minByOrNull { candidate -> placed.count(candidate::intersects) }
        ?: OverlayLabelRect(0f, 0f, width, height)
}

private fun OverlayLabelRect.clamped(canvasWidth: Float, canvasHeight: Float): OverlayLabelRect {
    val width = width.coerceIn(0f, canvasWidth)
    val height = height.coerceIn(0f, canvasHeight)
    val maxLeft = (canvasWidth - width).coerceAtLeast(0f)
    val maxTop = (canvasHeight - height).coerceAtLeast(0f)
    val left = this.left.coerceIn(0f, maxLeft)
    val top = this.top.coerceIn(0f, maxTop)
    return OverlayLabelRect(left, top, left + width, top + height)
}
