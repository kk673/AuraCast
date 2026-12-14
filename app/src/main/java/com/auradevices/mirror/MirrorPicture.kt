package com.auradevices.mirror

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.widget.FrameLayout

/** Lays out the decoder surface and maps input in the same parent coordinates. */
internal class MirrorPicture(
    context: Context,
    private val cornerInset: Int,
    val video: View,
) : FrameLayout(context) {
    private data class Format(val videoWidth: Int, val videoHeight: Int, val sourceWidth: Int, val sourceHeight: Int)

    var onGeometryChanged: () -> Unit = {}
    var bounds: VideoBounds? = null
        private set
    var controlsBounds: VideoBounds? = null
        private set
    var navigationRowVisible = false
        set(visible) {
            if (field == visible) return
            field = visible
            requestLayout()
        }
    private var format: Format? = null
    private var frameReady = false
    private val buttonHeight: Int get() = resources.mirrorBarHeight()
    private val videoGap = resources.getDimensionPixelSize(R.dimen.mirror_video_control_gap)
    val controlSpace: Int get() = videoGap + buttonHeight +
        if (navigationRowVisible) videoGap + buttonHeight else 0
    private val edgePaint = Paint().apply { color = Color.BLACK }

    init {
        setBackgroundColor(Color.BLACK)
        addView(video, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun show(width: Int, height: Int, sourceWidth: Int = width, sourceHeight: Int = height) {
        val next = Format(width, height, sourceWidth, sourceHeight)
        if (format == next && frameReady) return
        format = next
        frameReady = true
        setBounds(null)
        requestLayout()
    }

    fun clear() {
        // Preserve surface size while the stream is waiting for a frame.
        frameReady = false
        setBounds(null)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        frame(measuredWidth, measuredHeight)?.let {
            video.measure(
                MeasureSpec.makeMeasureSpec(it.width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(it.height, MeasureSpec.EXACTLY),
            )
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val width = right - left
        val height = bottom - top
        val frame = frame(width, height) ?: return
        video.layout(frame.left, frame.top, frame.left + frame.width, frame.top + frame.height)
        val next = format?.takeIf { frameReady }?.let { frame.fit(it.sourceWidth, it.sourceHeight) }
        controlsBounds = next?.let { VideoBounds(it.left, it.top + it.height + videoGap, it.width, buttonHeight) }
        setBounds(next)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val current = format ?: return
        if (!frameReady || video.width < 4) return
        // Cover two coded pixels at each Surface edge without resizing the input mapping.
        val edge = (2f * video.width / current.videoWidth).coerceIn(1f, video.width / 4f)
        canvas.drawRect(video.left.toFloat(), video.top.toFloat(), video.left + edge, video.bottom.toFloat(), edgePaint)
        canvas.drawRect(video.right - edge, video.top.toFloat(), video.right.toFloat(), video.bottom.toFloat(), edgePaint)
    }

    private fun frame(width: Int, height: Int): VideoBounds? {
        if (width <= 0 || height <= 0) return null
        val container = VideoBounds(0, 0, width, height)
        val current = format ?: return container
        val safe = container.inset(cornerInset)
        val reserve = controlSpace.coerceAtMost(safe.height - 1)
        return VideoBounds(safe.left, safe.top, safe.width, safe.height - reserve).fit(current.videoWidth, current.videoHeight)
    }

    private fun setBounds(next: VideoBounds?) {
        if (bounds == next) return
        onGeometryChanged()
        bounds = next
        invalidate()
    }
}
