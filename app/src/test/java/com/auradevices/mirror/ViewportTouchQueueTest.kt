package com.auradevices.mirror

import com.auradevices.wire.VideoWire
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewportTouchQueueTest {
    @Test
    fun `replacing the video format discards pending and late touches from its predecessor`() {
        val queue = ViewportTouchQueue()
        val previous = format(1)
        val next = format(2)
        queue.replaceFormat(previous)
        queue.offer(previous, touch(1, VideoWire.TouchAction.DRAG_START))
        queue.offer(previous, touch(1, VideoWire.TouchAction.DRAG_MOVE))

        queue.replaceFormat(next)
        queue.offer(previous, touch(1, VideoWire.TouchAction.DRAG_END))
        queue.offer(next, touch(1, VideoWire.TouchAction.TAP))
        assertFalse(queue.isCurrent(previous))
        assertNull(queue.poll(0))

        val newTap = touch(2, VideoWire.TouchAction.TAP)
        queue.offer(next, newTap)
        assertEquals(newTap, queue.poll(0))
    }

    @Test
    fun `a new connection accepts only its own format even when the viewport ID is reused`() {
        val oldConnection = ViewportTouchQueue()
        val currentConnection = ViewportTouchQueue()
        val oldFormat = format(1)
        val newFormat = format(1)
        oldConnection.replaceFormat(oldFormat)
        currentConnection.replaceFormat(newFormat)

        val tap = touch(1, VideoWire.TouchAction.TAP)
        assertTrue(oldConnection.isCurrent(oldFormat))
        assertFalse(currentConnection.isCurrent(oldFormat))
        currentConnection.offer(oldFormat, tap)
        assertNull(currentConnection.poll(0))
        currentConnection.offer(newFormat, tap)
        assertEquals(tap, currentConnection.poll(0))
    }

    private fun format(id: Int) = VideoWire.Format(720, 1280, VideoWire.Viewport(id, 720, 1280), byteArrayOf(1), byteArrayOf())

    private fun touch(id: Int, action: VideoWire.TouchAction) = VideoWire.Touch(action, id, 0.5f, 0.5f)
}
