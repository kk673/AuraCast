package com.auradevices.mirror

import com.auradevices.wire.VideoWire.Navigation
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PointerReportsTest {
    @Test fun relativePointerUsesSignedBoundedBytes() {
        assertArrayEquals(
            byteArrayOf(1, 127, -127, -1),
            PointerReports.relative(down = true, x = 1000, y = -1000, wheel = -1),
        )
    }

    @Test fun absolutePointerUsesLittleEndianCoordinates() {
        assertArrayEquals(
            byteArrayOf(0, -1, 127, 0, 64, 0),
            PointerReports.absolute(down = false, x = 1.25f, y = 0.5f),
        )
    }

    @Test fun pointerModesAdvertiseDifferentAxisFormats() {
        assertFalse(PointerReports.descriptor(PointerMode.RELATIVE).contentEquals(PointerReports.descriptor(PointerMode.ABSOLUTE)))
    }

    @Test fun keyboardOnlyUsesAnUnnumberedReportAndComboUsesSeparateIds() {
        val keyboard = PointerReports.descriptor(PointerMode.KEYBOARD)
        val combo = PointerReports.descriptor(PointerMode.RELATIVE_KEYBOARD)
        assertFalse(PointerMode.KEYBOARD.hasPointer)
        assertFalse(keyboard.asList().windowed(2).contains(listOf(0x85.toByte(), 1.toByte())))
        assertTrue(combo.asList().windowed(2).contains(listOf(0x85.toByte(), 1.toByte())))
        assertEquals(0, PointerMode.KEYBOARD.keyboardReportId)
        assertEquals(1, PointerMode.RELATIVE_KEYBOARD.keyboardReportId)
        assertEquals(2, PointerMode.RELATIVE_KEYBOARD.pointerReportId)
        assertEquals(0, PointerMode.RELATIVE.pointerReportId)
    }

    @Test fun lowEnergyMouseKeepsRelativeAndAbsoluteAxesInSeparateReports() {
        val descriptor = PointerReports.descriptor(PointerMode.LE_MOUSE_KEYBOARD)
        val reportIds = descriptor.asList().windowed(2)
            .filter { it[0] == 0x85.toByte() }.map { it[1].toInt() }

        assertEquals(listOf(1, 2, 4), reportIds.sorted())
        assertEquals(4, PointerReports.relative(true, 5, -5).size)
        assertEquals(6, PointerReports.absolute(true, 0.25f, 0.75f).size)
    }

    @Test fun ipadComparisonAddsOnlyAStaticLayoutFeatureToTheKeyboardCollection() {
        val baseline = PointerReports.descriptor(PointerMode.LE_MOUSE_KEYBOARD)
        val annotated = PointerReports.descriptor(PointerMode.LE_MOUSE_KEYBOARD, declareKeyboardLayout = true)
        assertArrayEquals(baseline.copyOf(baseline.lastIndex), annotated.copyOf(baseline.lastIndex))
        assertArrayEquals(
            byteArrayOf(0x05, 0x0C, 0x0A, 0xC0.toByte(), 0x02, 0xA1.toByte(), 0x02,
                0x0A, 0xC3.toByte(), 0x02, 0x15, 0x00, 0x25, 0x06, 0x75, 0x08, 0x95.toByte(), 0x01,
                0xB1.toByte(), 0x03, 0xC0.toByte(), 0xC0.toByte()),
            annotated.copyOfRange(baseline.lastIndex, annotated.size),
        )
    }

    @Test fun ipadKeyboardOnlyComparisonKeepsTheIdenticalKeyboardReportMap() {
        val combo = PointerReports.descriptor(PointerMode.LE_MOUSE_KEYBOARD, declareKeyboardLayout = true)
        val standalone = PointerReports.descriptor(PointerMode.LE_KEYBOARD, declareKeyboardLayout = true)
        assertFalse(PointerMode.LE_KEYBOARD.hasPointer)
        assertArrayEquals(combo.copyOfRange(combo.size - standalone.size, combo.size), standalone)
        val reportIds = standalone.asList().windowed(2)
            .filter { it[0] == 0x85.toByte() }.map { it[1].toInt() }
        assertEquals(listOf(PointerReports.KEYBOARD_REPORT_ID), reportIds)
    }

    @Test fun ipadKeyboardAndPointerBeginsWithTheStandaloneKeyboardMap() {
        val standalone = PointerReports.descriptor(PointerMode.LE_KEYBOARD, declareKeyboardLayout = true)
        val mode = PointerMode.LE_IPAD_KEYBOARD_MOUSE
        val combined = PointerReports.descriptor(mode)
        val reportIds = combined.asList().windowed(2)
            .filter { it[0] == 0x85.toByte() }.map { it[1].toInt() }

        assertArrayEquals(standalone, combined.copyOf(standalone.size))
        assertEquals(listOf(PointerReports.KEYBOARD_REPORT_ID, PointerReports.LE_ABSOLUTE_MOUSE_REPORT_ID), reportIds)
        assertTrue(mode.leAbsoluteMouse)
        assertFalse(mode.relative)
    }

    @Test fun ipadCompatibilityModeRetainsBothMouseCollectionsAfterTheKeyboard() {
        val keyboard = KeyboardReports.descriptorWithLayout
        val mouseFirst = PointerReports.descriptor(PointerMode.LE_MOUSE_KEYBOARD, declareKeyboardLayout = true)
        val combined = PointerReports.descriptor(PointerMode.LE_IPAD_COMPOSITE)
        val mouseSize = mouseFirst.size - keyboard.size

        assertArrayEquals(keyboard, combined.copyOf(keyboard.size))
        assertArrayEquals(mouseFirst.copyOf(mouseSize), combined.copyOfRange(keyboard.size, combined.size))
        assertTrue(PointerMode.LE_IPAD_COMPOSITE.relative)
    }

    @Test fun digitizerUsesTipAndInRangeAndReleasesAtTheSamePosition() {
        assertArrayEquals(byteArrayOf(3, 1, 0, 64, -1, 127, -35, -52, 1),
            PointerReports.touch(true, 0.5f, 1f, scanTicks = 0xAABBCCDD.toInt()))
        assertArrayEquals(byteArrayOf(0, 1, 0, 64, -1, 127, -34, -52, 1),
            PointerReports.touch(false, 0.5f, 1f, scanTicks = 0xAABBCCDE.toInt()))
    }

    @Test fun keyboardMapsShiftPunctuationAndTwoSetSyllables() {
        assertEquals(
            listOf(KeyboardReports.Stroke(4, true), KeyboardReports.Stroke(0x1E, true),
                KeyboardReports.Stroke(0x36, true), KeyboardReports.enter),
            KeyboardReports.encode("A!<\n", koreanLayout = false),
        )
        // 한글 types as gksrmf in the Korean two-set layout.
        assertEquals(
            KeyboardReports.encode("gksrmf", koreanLayout = false),
            KeyboardReports.encode("한글", koreanLayout = true),
        )
        assertNull(KeyboardReports.encode("A한", koreanLayout = true))
    }

    @Test fun iPadInputSourceSwitchHoldsControlWhileSpaceIsPressedAndReleased() {
        val steps = KeyboardReports.switchWithHeldControl
        assertEquals(listOf(false, false, true), steps.map { it.releaseAfter })
        assertArrayEquals(byteArrayOf(1, 0, 0, 0, 0, 0, 0, 0), steps.first().stroke.report())
        assertArrayEquals(byteArrayOf(1, 0, 0x2C, 0, 0, 0, 0, 0), steps[1].stroke.report())
        assertArrayEquals(steps.first().stroke.report(), steps.last().stroke.report())
    }

    @Test fun iPadCapsLockLanguageSwitchReleasesTheKeyBeforeTyping() {
        val step = KeyboardReports.switchWithCapsLock.single()
        assertArrayEquals(byteArrayOf(0, 0, 0x39, 0, 0, 0, 0, 0), step.stroke.report())
        assertTrue(step.releaseAfter)
        assertTrue(step.settleMillis > 0)
    }

    @Test fun iPadBackSendsCommandAndLeftBracket() {
        assertArrayEquals(byteArrayOf(8, 0, 0x2F, 0, 0, 0, 0, 0),
            KeyboardReports.iPadNavigation(Navigation.BACK).single().stroke.report())
    }

    @Test fun defaultBleInputKeepsThePointerReportsAndDeclaresGlobeInTheKeyboard() {
        val stable = PointerReports.descriptor(PointerMode.LE_IPAD_COMPOSITE)
        val globe = PointerReports.descriptor(PointerMode.mirrorBleInput)
        val stableKeyboard = KeyboardReports.descriptorWithLayout
        val globeKeyboard = KeyboardReports.descriptorWithGlobe
        val globeUsage = byteArrayOf(0x05, 0x0C, 0x0A, 0x9D.toByte(), 0x02)
        assertFalse(stableKeyboard.asList().windowed(globeUsage.size).contains(globeUsage.asList()))
        assertTrue(globeKeyboard.asList().windowed(globeUsage.size).contains(globeUsage.asList()))
        assertArrayEquals(stable.drop(stableKeyboard.size).toByteArray(),
            globe.drop(globeKeyboard.size).toByteArray())
    }

    @Test fun globeStaysHeldWhileTheNavigationKeyIsPressedAndReleased() {
        for ((action, key) in listOf(Navigation.HOME to 0x0B, Navigation.RECENTS to 0x52)) {
            val steps = KeyboardReports.iPadNavigation(action)
            val globeOnly = byteArrayOf(0, 1, 0, 0, 0, 0, 0, 0)
            assertEquals(listOf(false, false, true), steps.map { it.releaseAfter })
            assertArrayEquals(globeOnly, steps[0].stroke.report())
            assertArrayEquals(byteArrayOf(0, 1, key.toByte(), 0, 0, 0, 0, 0), steps[1].stroke.report())
            assertArrayEquals(globeOnly, steps[2].stroke.report())
        }
    }

    @Test fun controlCenterUsesGlobeC() {
        val steps = KeyboardReports.iPadControlCenter()
        assertEquals(listOf(false, false, true), steps.map { it.releaseAfter })
        assertArrayEquals(byteArrayOf(0, 1, 0, 0, 0, 0, 0, 0), steps[0].stroke.report())
        assertArrayEquals(byteArrayOf(0, 1, 0x06, 0, 0, 0, 0, 0), steps[1].stroke.report())
        assertArrayEquals(steps[0].stroke.report(), steps[2].stroke.report())
    }

}
