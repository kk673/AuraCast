package com.auradevices.sender

import android.app.AppOpsManager
import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings.System
import android.util.Log
import com.auradevices.wire.VideoWire

internal class ShareBrightness(
    private val context: Context,
    private val onStatus: (VideoWire.DimmingState) -> Unit,
) : SharedPreferences.OnSharedPreferenceChangeListener {
    private val settings = preferences(context)
    private val appOps = context.getSystemService(AppOpsManager::class.java)
    private val permissionChanged = AppOpsManager.OnOpChangedListener { _, _ ->
        context.mainExecutor.execute(::refresh)
    }
    private var sharing = false
    private var appliedPercent: Int? = null

    fun start() {
        if (sharing) return
        sharing = true
        settings.registerOnSharedPreferenceChangeListener(this)
        appOps.startWatchingMode(AppOpsManager.OPSTR_WRITE_SETTINGS, context.packageName, permissionChanged)
        refresh()
    }

    private fun refresh() {
        if (!sharing) return
        val dimming = readSettings(context)
        val permitted = System.canWrite(context)
        if (!dimming.enabled) {
            restore(context)
            appliedPercent = null
        } else if (permitted && appliedPercent != dimming.percent) {
            appliedPercent = dimming.percent
            runCatching { dim(dimming.percent) }.onFailure {
                Log.w(TAG, "Could not lower screen brightness", it)
                restore(context)
            }
        }
        onStatus(VideoWire.DimmingState(dimming, permitted))
    }

    override fun onSharedPreferenceChanged(preferences: SharedPreferences, key: String?) {
        if (key == ENABLED || key == PERCENT) refresh()
    }

    fun stop() {
        if (!sharing) return
        sharing = false
        appliedPercent = null
        settings.unregisterOnSharedPreferenceChangeListener(this)
        appOps.stopWatchingMode(permissionChanged)
        restore(context)
    }

    private fun dim(percent: Int) {
        val resolver = context.contentResolver
        val current = System.getInt(resolver, System.SCREEN_BRIGHTNESS, -1)
        if (current <= 0) return
        val mode = System.getInt(resolver, System.SCREEN_BRIGHTNESS_MODE, System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        val stillDimmed = mode == System.SCREEN_BRIGHTNESS_MODE_MANUAL &&
            current == settings.getInt(APPLIED_BRIGHTNESS, -1)
        val before = if (stillDimmed) settings.getInt(PREVIOUS_BRIGHTNESS, current) else current
        val beforeMode = if (stillDimmed) settings.getInt(PREVIOUS_MODE, mode) else mode
        // Zero percent selects the platform minimum instead of switching the display off.
        val target = minOf(before, (percent * 255 / 100).coerceAtLeast(1))
        if (target == current && mode == System.SCREEN_BRIGHTNESS_MODE_MANUAL) {
            if (!stillDimmed) clearRestoreState(settings)
            return
        }

        // Save the original settings before writing either value so they can be recovered after a process restart.
        check(settings.edit().putInt(PREVIOUS_BRIGHTNESS, before).putInt(PREVIOUS_MODE, beforeMode)
            .putInt(APPLIED_BRIGHTNESS, target).putInt(BRIGHTNESS_BEFORE_WRITE, current).commit())
        if (mode != System.SCREEN_BRIGHTNESS_MODE_MANUAL) {
            check(System.putInt(resolver, System.SCREEN_BRIGHTNESS_MODE, System.SCREEN_BRIGHTNESS_MODE_MANUAL))
        }
        if (target != current) check(System.putInt(resolver, System.SCREEN_BRIGHTNESS, target))
        settings.edit().remove(BRIGHTNESS_BEFORE_WRITE).apply()
        Log.i(TAG, "Lowered screen brightness for sharing")
    }

    companion object {
        private const val TAG = "AuraShareBrightness"
        private const val ENABLED = "dim-while-sharing"
        private const val PERCENT = "dim-brightness-percent"
        private const val PERMISSION_OFFERED = "dim-permission-offered"
        private const val PREVIOUS_BRIGHTNESS = "brightness-before-share"
        private const val PREVIOUS_MODE = "brightness-mode-before-share"
        private const val APPLIED_BRIGHTNESS = "brightness-during-share"
        private const val BRIGHTNESS_BEFORE_WRITE = "brightness-before-dim-write"

        private fun preferences(context: Context) = context.getSharedPreferences("capture", Context.MODE_PRIVATE)

        private fun readSettings(context: Context): VideoWire.Dimming {
            val prefs = preferences(context)
            return VideoWire.Dimming(prefs.getBoolean(ENABLED, true),
                prefs.getInt(PERCENT, VideoWire.Dimming.DEFAULT_PERCENT).coerceIn(0, VideoWire.Dimming.MAX_PERCENT))
        }

        fun setSettings(context: Context, settings: VideoWire.Dimming) {
            preferences(context).edit().putBoolean(ENABLED, settings.enabled).putInt(PERCENT, settings.percent).apply()
        }

        fun shouldOfferPermission(context: Context): Boolean =
            readSettings(context).enabled && !System.canWrite(context) &&
                !preferences(context).getBoolean(PERMISSION_OFFERED, false)

        fun rememberPermissionOffer(context: Context) {
            preferences(context).edit().putBoolean(PERMISSION_OFFERED, true).apply()
        }

        fun restore(context: Context) {
            val settings = preferences(context)
            if (!settings.contains(PREVIOUS_BRIGHTNESS) || !System.canWrite(context)) return
            runCatching {
                val resolver = context.contentResolver
                val before = settings.getInt(PREVIOUS_BRIGHTNESS, -1)
                val oldMode = settings.getInt(PREVIOUS_MODE, System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                val applied = settings.getInt(APPLIED_BRIGHTNESS, -1)
                val beforeWrite = settings.getInt(BRIGHTNESS_BEFORE_WRITE, -1)
                val currentMode = System.getInt(resolver, System.SCREEN_BRIGHTNESS_MODE, -1)
                val current = System.getInt(resolver, System.SCREEN_BRIGHTNESS, -1)
                if (currentMode < 0 || current < 0) return@runCatching
                if (before > 0 && currentMode == System.SCREEN_BRIGHTNESS_MODE_MANUAL &&
                    (current == applied || current == before || current == beforeWrite)) {
                    if (current != before) check(System.putInt(resolver, System.SCREEN_BRIGHTNESS, before))
                    if (currentMode != oldMode) check(System.putInt(resolver, System.SCREEN_BRIGHTNESS_MODE, oldMode))
                    Log.i(TAG, "Restored screen brightness after sharing")
                }
                clearRestoreState(settings)
            }.onFailure { Log.w(TAG, "Could not restore screen brightness", it) }
        }

        private fun clearRestoreState(settings: SharedPreferences) {
            settings.edit().remove(PREVIOUS_BRIGHTNESS).remove(PREVIOUS_MODE)
                .remove(APPLIED_BRIGHTNESS).remove(BRIGHTNESS_BEFORE_WRITE).apply()
        }
    }
}
