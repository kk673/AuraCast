package com.auradevices.mirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoBoundsTest {
    @Test
    fun `wide video is centered inside the window without accepting taps in letterboxing`() {
        val video = VideoBounds(0, 0, 1200, 1000).fit(1600, 900)
        assertEquals(VideoBounds(0, 162, 1200, 675), video)
        assertNull(video.map(600f, 161f, clamp = false))
        assertNull(video.map(600f, 837f, clamp = false))
        assertEquals(ProbePoint(0.5f, 0.5f), video.map(600f, 499.5f, clamp = false))
    }

    @Test
    fun `side margins reject a tap but keep an existing drag at the content boundary`() {
        val video = VideoBounds(0, 0, 1200, 800).fit(600, 800)
        assertEquals(VideoBounds(300, 0, 600, 800), video)
        assertNull(video.map(299f, 100f, clamp = false))
        assertNull(video.map(900f, 100f, clamp = false))
        assertEquals(ProbePoint(0f, 0f), video.map(299f, -1f, clamp = true))
        assertEquals(ProbePoint(1f, 1f), video.map(900f, 800f, clamp = true))
    }

    @Test
    fun `sender aspect ratio excludes encoder padding`() {
        val frame = VideoBounds(4, 10, 1200, 800)
        val content = frame.fit(1280, 720)
        assertEquals(VideoBounds(4, 72, 1200, 675), content)
        assertNull(content.map(600f, 50f, clamp = false))
        assertEquals(ProbePoint(0f, 0f), content.map(4f, 72f, clamp = false))
        assertNull(content.map(Float.NaN, 70f, clamp = true))
    }

    @Test
    fun `rounded window margin preserves the video corners and rejects taps outside them`() {
        val video = VideoBounds(0, 0, 513, 1197).inset(16).fit(1080, 2520)
        assertEquals(VideoBounds(16, 37, 481, 1122), video)
        assertNull(video.map(15f, 37f, clamp = false))
        assertNull(video.map(16f, 36f, clamp = false))
        assertEquals(ProbePoint(0f, 0f), video.map(16f, 37f, clamp = false))
        assertEquals(ProbePoint(1f, 1f), video.map(513f, 1197f, clamp = true))
    }
}
