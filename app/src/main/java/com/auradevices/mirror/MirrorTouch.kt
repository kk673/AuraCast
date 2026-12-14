package com.auradevices.mirror

import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.auradevices.wire.VideoWire.TouchAction
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sign

internal fun isImmediateVerticalSwipe(dx: Float, dy: Float, heldMillis: Long): Boolean =
    heldMillis < 450 && abs(dy) > abs(dx) * 1.25f

internal class MirrorTouch(
    context: Context,
    private val bounds: () -> VideoBounds?,
    private val canStart: () -> Boolean,
    private val swipeScroll: ((Int, ProbePoint) -> Unit)? = null,
    private val prepare: ((ProbePoint) -> Unit)? = null,
    private val send: (TouchAction, ProbePoint) -> Unit,
) : View.OnTouchListener {
    private enum class Gesture { DRAG, SCROLL }

    private val configuration = ViewConfiguration.get(context)
    private val slop = configuration.scaledTouchSlop.toFloat()
    private val scrollStep = configuration.scaledVerticalScrollFactor.coerceAtLeast(1f)
    private var pointerId = -1
    private var start: ProbePoint? = null
    private var downX = 0f
    private var downY = 0f
    private var gesture: Gesture? = null
    private var previousScrollY = 0f
    private var scrollRemainder = 0f
    private var sentScroll = false

    fun cancel() {
        start?.let { if (gesture == Gesture.DRAG || prepare != null) send(TouchAction.CANCEL, it) }
        reset()
    }

    override fun onTouch(view: View, event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            cancel()
            if (!canStart()) return false
            if (event.isFromSource(android.view.InputDevice.SOURCE_MOUSE) &&
                event.buttonState and MotionEvent.BUTTON_PRIMARY == 0
            ) return false
            val origin = bounds()?.map(event.x, event.y, false) ?: return false
            start = origin
            pointerId = event.getPointerId(0)
            downX = event.x
            downY = event.y
            previousScrollY = downY
            prepare?.invoke(origin)
            return true
        }
        val origin = start ?: return false
        val index = event.findPointerIndex(pointerId)
        if (!canStart() || index < 0 || event.actionMasked == MotionEvent.ACTION_CANCEL ||
            event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            cancel()
            return true
        }
        val x = event.getX(index)
        val y = event.getY(index)
        val point = bounds()?.map(x, y, true) ?: return true
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                val finished = event.actionMasked == MotionEvent.ACTION_UP
                if (gesture == null && hypot(x - downX, y - downY) >= slop) {
                    if (swipeScroll != null && isImmediateVerticalSwipe(x - downX, y - downY, event.eventTime - event.downTime)) {
                        gesture = Gesture.SCROLL
                    } else {
                        send(TouchAction.DRAG_START, origin)
                        gesture = Gesture.DRAG
                    }
                }
                when (gesture) {
                    Gesture.DRAG -> send(if (finished) TouchAction.DRAG_END else TouchAction.DRAG_MOVE, point)
                    Gesture.SCROLL -> scrollTo(y, origin, finished)
                    null -> if (finished) send(TouchAction.TAP, origin)
                }
                if (finished) {
                    if (gesture == Gesture.SCROLL && !sentScroll && prepare != null) send(TouchAction.CANCEL, origin)
                    reset()
                }
            }
        }
        return true
    }

    private fun scrollTo(y: Float, origin: ProbePoint, finished: Boolean) {
        scrollRemainder += y - previousScrollY
        previousScrollY = y
        val wholeSteps = (scrollRemainder / scrollStep).toInt()
        val steps = if (finished && !sentScroll && wholeSteps == 0) scrollRemainder.sign.toInt() else wholeSteps
        if (steps == 0) return
        checkNotNull(swipeScroll)(steps, origin)
        scrollRemainder -= wholeSteps * scrollStep
        sentScroll = true
    }

    private fun reset() {
        start = null
        pointerId = -1
        gesture = null
        scrollRemainder = 0f
        sentScroll = false
    }
}
