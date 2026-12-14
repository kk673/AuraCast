package com.auradevices.mirror

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MirrorSwipeTest {
    @Test fun immediateVerticalMotionScrollsInEitherDirection() {
        assertTrue(isImmediateVerticalSwipe(4f, -42f, 120))
        assertTrue(isImmediateVerticalSwipe(-4f, 42f, 120))
    }

    @Test fun holdingFirstOrDraggingSidewaysPreservesDragging() {
        assertFalse(isImmediateVerticalSwipe(0f, -42f, 450))
        assertFalse(isImmediateVerticalSwipe(42f, -4f, 120))
        assertFalse(isImmediateVerticalSwipe(30f, -34f, 120))
    }
}
