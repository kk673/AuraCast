package com.auradevices.mirror

import android.app.Activity
import android.app.ActivityOptions
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.util.Log
import androidx.xr.runtime.Session
import androidx.xr.runtime.SessionCreateSuccess
import androidx.xr.scenecore.SpatialWindow

/** Resizes a visible receiver's existing activity without transferring the video session. */
internal class MirrorWindow(private val activity: Activity, private val root: MirrorScreen) {
    private var waitingBounds: Rect? = null
    private var requestedSize: Pair<Int, Int>? = null
    private var requestedControlSpace = 0
    private var xrSession: Session? = null
    private var sceneCoreChecked = false
    private var changedXrWindow = false
    private var layoutRequest = 0

    fun show(sourceWidth: Int, sourceHeight: Int) {
        if (sourceWidth <= 0 || sourceHeight <= 0) return
        val source = sourceWidth to sourceHeight
        val controlSpace = root.picture.controlSpace
        if (requestedSize == source && requestedControlSpace == controlSpace) return
        val request = ++layoutRequest
        root.post {
            if (request != layoutRequest || !activity.hasWindowFocus() || activity.isFinishing) return@post
            if (root.width <= 0 || root.height <= 0) return@post
            val current = activity.windowManager.currentWindowMetrics.bounds
            val waiting = waitingBounds ?: Rect(current).also { waitingBounds = it }
            val edges = root.videoCornerInset * 2
            val buttons = controlSpace
            val room = VideoBounds(0, 0, (waiting.width() - edges).coerceAtLeast(1),
                (waiting.height() - edges - buttons).coerceAtLeast(1))
            val fit = room.fit(sourceWidth, sourceHeight)
            val width = (fit.width + edges).coerceAtMost(waiting.width())
            val height = (fit.height + edges + buttons).coerceAtMost(waiting.height())
            val left = waiting.left + (waiting.width() - width) / 2
            val top = waiting.top + (waiting.height() - height) / 2
            requestedSize = source
            requestedControlSpace = controlSpace
            resize(Rect(left, top, left + width, top + height))
        }
    }

    fun refreshControls() {
        requestedSize?.let { (width, height) -> show(width, height) }
    }

    fun showWaiting() {
        layoutRequest++
        requestedSize = null
        val waiting = waitingBounds ?: return
        waitingBounds = null
        if (activity.hasWindowFocus() && !activity.isFinishing) {
            val session = xrSession?.takeIf { changedXrWindow }
            changedXrWindow = false
            if (session != null && restoreWaitingRatio(session, waiting)) return
            resize(waiting)
        }
    }

    private fun restoreWaitingRatio(session: Session, waiting: Rect): Boolean {
        // Clearing the preference leaves the previous stream's window shape on AURA.
        val request = layoutRequest
        return runCatching {
            SpatialWindow.setPreferredAspectRatio(session, activity, waiting.width().toFloat() / waiting.height())
            root.postDelayed({
                if (request != layoutRequest || activity.isFinishing) return@postDelayed
                val actual = activity.windowManager.currentWindowMetrics.bounds
                Log.i("AuraMirrorWindow", "XR waiting requested=${waiting.width()}x${waiting.height()} actual=${actual.width()}x${actual.height()}")
                runCatching {
                    SpatialWindow.setPreferredAspectRatio(session, activity, SpatialWindow.NO_PREFERRED_ASPECT_RATIO)
                }.onFailure { Log.w("AuraMirrorWindow", "Could not clear the waiting ratio", it) }
            }, 500)
        }.onFailure { Log.w("AuraMirrorWindow", "Could not restore XR waiting ratio", it) }.isSuccess
    }

    private fun resize(bounds: Rect) {
        if (activity.packageManager.hasSystemFeature("android.software.xr.api.spatial")) {
            setHomeSpaceRatio(bounds)
            return
        }
        if (!activity.packageManager.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT)) return
        val before = activity.windowManager.currentWindowMetrics.bounds
        if (before == bounds) return
        val intent = Intent(activity, activity.javaClass)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val request = layoutRequest
        runCatching { activity.startActivity(intent, ActivityOptions.makeBasic().setLaunchBounds(bounds).toBundle()) }
            .onSuccess {
                root.postDelayed({
                    if (request != layoutRequest || activity.isFinishing) return@postDelayed
                    val actual = activity.windowManager.currentWindowMetrics.bounds
                    Log.i("AuraMirrorWindow", "before=${before.width()}x${before.height()} requested=${bounds.width()}x${bounds.height()} actual=${actual.width()}x${actual.height()}")
                }, 500)
            }
            .onFailure { Log.w("AuraMirrorWindow", "Window bounds request failed", it) }
    }

    private fun setHomeSpaceRatio(bounds: Rect) {
        if (activity.isFinishing || !activity.hasWindowFocus()) return
        if (!sceneCoreChecked) {
            sceneCoreChecked = true
            runCatching { Session.create(activity) }
                .onSuccess { result ->
                    xrSession = (result as? SessionCreateSuccess)?.session
                    if (xrSession == null) Log.i("AuraMirrorWindow", "SceneCore unavailable: ${result.javaClass.simpleName}")
                }
                .onFailure { Log.w("AuraMirrorWindow", "Could not open XR session", it) }
        }
        val session = xrSession ?: return
        val request = layoutRequest
        runCatching {
            SpatialWindow.setPreferredAspectRatio(session, activity, bounds.width().toFloat() / bounds.height())
        }.onSuccess {
            changedXrWindow = true
            root.postDelayed({
                if (request == layoutRequest && !activity.isFinishing) {
                    val actual = activity.windowManager.currentWindowMetrics.bounds
                    Log.i("AuraMirrorWindow", "XR aspect requested=${bounds.width()}x${bounds.height()} actual=${actual.width()}x${actual.height()}")
                }
            }, 500)
        }.onFailure { Log.w("AuraMirrorWindow", "Could not set XR Home Space ratio", it) }
    }
}
