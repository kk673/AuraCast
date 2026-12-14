package com.auradevices.mirror

import com.auradevices.wire.VideoWire.Format
import com.auradevices.wire.VideoWire.Touch
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/** Holds touches for the current video format of one sender connection. */
internal class ViewportTouchQueue {
    private data class Entry(val format: Format, val touch: Touch)

    private val queue = ArrayBlockingQueue<Entry>(64)
    @Volatile private var format: Format? = null

    @Synchronized
    fun replaceFormat(next: Format) {
        format = next
        queue.clear()
    }

    fun isCurrent(candidate: Format) = candidate === format

    /** Returns false only when a current command cannot fit in the queue. */
    @Synchronized
    fun offer(candidate: Format, touch: Touch): Boolean {
        if (!isCurrent(candidate) || touch.viewportId != candidate.viewport.id) return true
        return queue.offer(Entry(candidate, touch))
    }

    fun poll(timeoutMillis: Long): Touch? {
        val entry = queue.poll(timeoutMillis, TimeUnit.MILLISECONDS) ?: return null
        return entry.touch.takeIf { isCurrent(entry.format) }
    }
}
