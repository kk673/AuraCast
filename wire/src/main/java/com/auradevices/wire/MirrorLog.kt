package com.auradevices.wire

import android.app.Application
import android.content.pm.ApplicationInfo
import android.util.Log

class MirrorApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        MirrorLog.configure(applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
    }
}

object MirrorLog {
    @Volatile
    var verbose = false
        private set

    internal fun configure(enabled: Boolean) {
        verbose = enabled
    }

    inline fun detail(tag: String, message: () -> String) {
        if (verbose) Log.d(tag, message())
    }

    @JvmStatic
    fun detail(tag: String, message: String) {
        if (verbose) Log.d(tag, message)
    }
}
