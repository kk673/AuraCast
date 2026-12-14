package com.auradevices.mirror

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Surface
import android.view.View
import com.auradevices.wire.MirrorLog
import kotlin.math.roundToInt

/** Samples the remote video's keyboard bar after an iPad pointer tap. */
internal class IpadKeyboardFocusProbe(
    private val video: View,
    private val videoSurface: () -> Surface?,
    private val onFocus: (visible: Boolean, appearedAfterTap: Boolean) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val sample = Runnable { requestSample(beforeTap = false) }
    private var source: Rect? = null
    private var bitmap: Bitmap? = null
    private var pixels = IntArray(0)
    private var generation = 0
    private var copying = false
    private var beforeHint: Boolean? = null
    private var lastHint: Boolean? = null
    private var samples = 0

    fun setVideoSize(width: Int, height: Int) {
        cancel()
        val shortSide = minOf(width, height)
        if (shortSide <= 0) {
            source = null
            return
        }
        val scale = NORMALIZED_SHORT_SIDE.toDouble() / shortSide
        val sourceRows = (SCAN_ROWS / scale).roundToInt().coerceIn(1, height)
        source = Rect(0, height - sourceRows, width, height)
        val sampleWidth = (width * scale).roundToInt()
        if (bitmap?.width != sampleWidth) {
            bitmap = Bitmap.createBitmap(sampleWidth, SCAN_ROWS, Bitmap.Config.ARGB_8888)
            pixels = IntArray(sampleWidth * SCAN_ROWS)
        }
    }

    fun beforeRemoteTap() {
        if (source == null) return
        cancel()
        requestSample(beforeTap = true)
        handler.postDelayed(sample, FIRST_SAMPLE_DELAY_MS)
    }

    fun cancel() {
        generation++
        handler.removeCallbacks(sample)
        beforeHint = null
        lastHint = null
        samples = 0
    }

    private fun requestSample(beforeTap: Boolean) {
        val rect = source ?: return
        val target = bitmap ?: return
        val surface = videoSurface()?.takeIf { it.isValid } ?: return
        if (!video.hasWindowFocus()) return
        if (copying) {
            if (!beforeTap) handler.postDelayed(sample, 40)
            return
        }
        val request = generation
        copying = true
        try {
            PixelCopy.request(surface, rect, target, { result ->
                copying = false
                if (request == generation && result == PixelCopy.SUCCESS && video.hasWindowFocus()) {
                    target.getPixels(pixels, 0, target.width, 0, 0, target.width, target.height)
                    val hint = IpadKeyboardHint.isVisible(pixels, target.width, target.height)
                    if (beforeTap) {
                        beforeHint = hint
                    } else {
                        samples++
                        if (hint == lastHint) {
                            val appeared = hint && beforeHint == false
                            MirrorLog.detail("AuraIpadFocus") { "iPad keyboard bar visible=$hint appeared=$appeared" }
                            onFocus(hint, appeared)
                        } else if (samples < 3) {
                            lastHint = hint
                            handler.postDelayed(sample, CONFIRMATION_DELAY_MS)
                        }
                    }
                } else if (request == generation) {
                    MirrorLog.detail("AuraIpadFocus") { "iPad keyboard bar sample unavailable ($result)" }
                }
            }, handler)
        } catch (error: IllegalArgumentException) {
            copying = false
            MirrorLog.detail("AuraIpadFocus") { "iPad keyboard bar sample lost its surface" }
        }
    }

    private companion object {
        const val NORMALIZED_SHORT_SIDE = 720
        const val SCAN_ROWS = 66
        const val FIRST_SAMPLE_DELAY_MS = 420L
        const val CONFIRMATION_DELAY_MS = 220L
    }
}
