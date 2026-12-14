package com.auradevices.mirror

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IpadKeyboardHintTest {
    @Test
    fun findsKeyboardHintsNearTheCenterAndRightEdgeInBothThemes() {
        assertTrue(sample(micX = 524, keyX = 434, foreground = 0xffbdbdbd.toInt(), background = 0xff292929.toInt()))
        assertTrue(sample(micX = 930, keyX = 902, foreground = 0xff292929.toInt(), background = 0xffdedede.toInt()))
    }

    @Test
    fun requiresBothSymbolsAtTheKeyboardBarHeight() {
        assertFalse(sample(micX = 524, keyX = null, foreground = 0xffbdbdbd.toInt(), background = 0xff292929.toInt()))
        assertFalse(sample(micX = 524, keyX = 434, foreground = 0xffbdbdbd.toInt(), background = 0xff292929.toInt(), y = 12))
    }

    private fun sample(micX: Int, keyX: Int?, foreground: Int, background: Int, y: Int = 32): Boolean {
        val width = 960
        val height = 66
        val frame = IntArray(width * height) { background }
        fun mark(x: Int, row: Int) {
            frame[(y + row) * width + x] = foreground
        }

        for (dx in -2..2) {
            mark(micX + dx, 0)
            mark(micX + dx, 14)
        }
        for (row in 1..7) {
            mark(micX - 3, row)
            mark(micX + 2, row)
        }
        for (dx in listOf(-5, 5)) mark(micX + dx, 8)
        for (dx in listOf(-4, 4)) mark(micX + dx, 10)
        mark(micX, 12)

        if (keyX != null) {
            for (dx in -6..6) {
                mark(keyX + dx, 1)
                mark(keyX + dx, 12)
            }
            for (row in 3..10) {
                mark(keyX - 8, row)
                mark(keyX + 8, row)
            }
        }
        return IpadKeyboardHint.isVisible(frame, width, height)
    }
}
