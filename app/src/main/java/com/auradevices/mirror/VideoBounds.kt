package com.auradevices.mirror

internal data class VideoBounds(val left: Int, val top: Int, val width: Int, val height: Int) {
    fun inset(pixels: Int): VideoBounds {
        val inset = minOf(pixels, (width - 1) / 2, (height - 1) / 2).coerceAtLeast(0)
        return VideoBounds(left + inset, top + inset, width - 2 * inset, height - 2 * inset)
    }

    fun map(x: Float, y: Float, clamp: Boolean): ProbePoint? {
        if (!x.isFinite() || !y.isFinite()) return null
        val nx = (x - left) / width
        val ny = (y - top) / height
        if (!clamp && (nx < 0f || nx >= 1f || ny < 0f || ny >= 1f)) return null
        return ProbePoint(nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f))
    }

    fun fit(sourceWidth: Int, sourceHeight: Int): VideoBounds {
        val scale = minOf(width.toDouble() / sourceWidth, height.toDouble() / sourceHeight)
        val fittedWidth = (sourceWidth * scale).toInt().coerceIn(1, width)
        val fittedHeight = (sourceHeight * scale).toInt().coerceIn(1, height)
        return VideoBounds(left + (width - fittedWidth) / 2, top + (height - fittedHeight) / 2, fittedWidth, fittedHeight)
    }
}
