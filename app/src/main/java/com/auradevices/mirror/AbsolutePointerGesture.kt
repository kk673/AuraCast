package com.auradevices.mirror

import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/** Preserves the starting position and button state while sending absolute Bluetooth gestures. */
internal class AbsolutePointerGesture(private val pointer: BluetoothPointer) {
    private class Gesture(
        val mode: PointerMode,
        val origin: ProbePoint,
        val targetGeneration: Int,
        val pressAfter: Long,
    ) {
        var point = origin
        var sentPoint = origin
        var pressed = false
        var finished = false
    }

    private val handler = Handler(Looper.getMainLooper())
    private var gesture: Gesture? = null
    private val step = Runnable { advance() }

    fun prepare(mode: PointerMode, point: ProbePoint) {
        if (gesture == null) begin(mode, point)
    }

    fun usePreparedOrBegin(mode: PointerMode, point: ProbePoint): Boolean {
        val current = gesture
        if (current != null && current.mode == mode && current.origin == point &&
            current.targetGeneration == pointer.targetGeneration && !current.pressed &&
            !current.finished && !handler.hasCallbacks(step)) return true
        return begin(mode, point)
    }

    fun begin(mode: PointerMode, point: ProbePoint): Boolean {
        cancel()
        if (!pointer.hasTarget) return false
        // A mouse host needs a separate hover report before a button press at the new coordinates.
        if (!mode.digitizer && !pointer.send(PointerReports.position(mode, false, point))) return false
        val hoverDelay = if (mode.digitizer) 0L else HOVER_MS
        gesture = Gesture(mode, point, pointer.targetGeneration, SystemClock.uptimeMillis() + hoverDelay)
        return true
    }

    fun tap(): Boolean {
        val current = gesture ?: return false
        current.finished = true
        schedule(current)
        return true
    }

    fun drag(point: ProbePoint, finished: Boolean = false) {
        val current = gesture ?: return
        current.point = point
        current.finished = finished
        schedule(current)
    }

    fun scroll(mode: PointerMode, origin: ProbePoint, steps: Int): Boolean {
        val destination = origin.copy(y = (origin.y + steps.coerceIn(-3, 3) * 0.15f).coerceIn(0f, 1f))
        if (destination == origin || !begin(mode, origin)) return false
        drag(destination, finished = true)
        return true
    }

    fun cancel() {
        handler.removeCallbacksAndMessages(null)
        if (gesture != null) pointer.release()
        gesture = null
    }

    private fun schedule(current: Gesture) {
        if (!handler.hasCallbacks(step)) handler.postAtTime(step, current.pressAfter)
    }

    private fun advance() {
        val current = gesture ?: return
        if (pointer.inputPointerMode != current.mode || pointer.targetGeneration != current.targetGeneration) {
            cancel()
            return
        }
        val point = when {
            !current.pressed -> current.origin
            current.point != current.sentPoint -> current.point
            current.finished -> {
                cancel()
                return
            }
            else -> return
        }
        val neutral = PointerReports.position(current.mode, false, point)
        val pressed = if (current.mode.relative) PointerReports.relativeMove(true, current.sentPoint, point)
            else PointerReports.position(current.mode, true, point)
        if (!pointer.send(pressed, neutral)) {
            cancel()
            return
        }
        current.pressed = true
        current.sentPoint = point
        handler.postDelayed(step, BUTTON_MS)
    }

    private companion object {
        const val HOVER_MS = 120L
        const val BUTTON_MS = 65L
    }
}
