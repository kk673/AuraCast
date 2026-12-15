package com.auradevices.mirror

import android.view.View

internal class BluetoothScroll(private val view: View, private val pointer: BluetoothPointer) {
    private var wheelFollowUp: Runnable? = null
    private var pageKeyPending = false
    private val releasePageKey = Runnable { finishPageKey() }

    fun wheel(mode: PointerMode, position: ProbePoint, steps: Int): Boolean {
        cancelWheelFollowUp()
        val report = PointerReports.position(mode, false, position, steps)
        if (!pointer.send(report)) return false
        if (!pointer.usesLeAbsoluteMouse || steps !in -1..1) return true

        // An isolated low-energy absolute mouse tick can be too small to move an iPad list.
        val target = pointer.targetGeneration
        val followUp = object : Runnable {
            private var remaining = 3

            override fun run() {
                wheelFollowUp = null
                if (target != pointer.targetGeneration || !pointer.usesLeAbsoluteMouse || !pointer.send(report)) return
                remaining--
                if (remaining > 0 && view.postDelayed(this, 14)) wheelFollowUp = this
            }
        }
        if (view.postDelayed(followUp, 14)) wheelFollowUp = followUp
        return true
    }

    fun page(steps: Int): Boolean {
        if (pageKeyPending) return false
        val stroke = if (steps > 0) KeyboardReports.pageUp else KeyboardReports.pageDown
        if (!pointer.pressKey(stroke)) return false
        pageKeyPending = true
        if (view.postDelayed(releasePageKey, 45)) return true
        finishPageKey()
        return false
    }

    fun cancel() {
        cancelWheelFollowUp()
        finishPageKey()
    }

    private fun cancelWheelFollowUp() {
        wheelFollowUp?.let(view::removeCallbacks)
        wheelFollowUp = null
    }

    private fun finishPageKey() {
        if (!pageKeyPending) return
        pageKeyPending = false
        view.removeCallbacks(releasePageKey)
        if (!pointer.releaseKey()) pointer.recoverFailedRelease()
    }
}
