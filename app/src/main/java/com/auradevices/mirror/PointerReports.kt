package com.auradevices.mirror

import kotlin.math.roundToInt

internal enum class PointerMode(val displayName: String, val bluetoothName: String, val withKeyboard: Boolean = false) {
    RELATIVE("상대 이동", "Aura Mirror Mouse"),
    ABSOLUTE("절대 좌표 시험", "Aura Mirror Absolute"),
    RELATIVE_KEYBOARD("마우스와 키보드", "AuraPhone Mouse Keyboard", true),
    TOUCH_KEYBOARD("절대 터치와 키보드 시험", "AuraPhone Touch Keyboard", true),
    KEYBOARD("키보드 전용", "AuraPhone Keyboard", true),
    LE_KEYBOARD("저전력 Bluetooth 키보드", "AuraPhone LE Keyboard", true),
    LE_MOUSE_KEYBOARD("저전력 마우스와 키보드", "AuraPhone LE Mouse Keyboard", true),
    LE_IPAD_KEYBOARD_MOUSE("iPad 키보드와 절대 포인터", "AuraPhone iPad Input", true),
    LE_IPAD_COMPOSITE("저전력 키보드와 포인터", "AuraPhone iPad Input", true),
    LE_TOUCH_KEYBOARD("저전력 절대 터치와 키보드", "AuraPhone LE Touch Keyboard", true),
    LE_IPAD_GLOBE("저전력 키보드와 포인터", "AuraPhone iPad Input", true),

    ;

    val pointerReportId: Int get() = if (withKeyboard) PointerReports.POINTER_REPORT_ID else 0
    val keyboardReportId: Int get() = if (this == KEYBOARD) 0 else PointerReports.KEYBOARD_REPORT_ID
    val relative: Boolean
        get() = this == RELATIVE || this == RELATIVE_KEYBOARD || this == LE_MOUSE_KEYBOARD || iPadComposite
    val hasPointer: Boolean get() = this != KEYBOARD && this != LE_KEYBOARD
    val digitizer: Boolean get() = this == TOUCH_KEYBOARD || this == LE_TOUCH_KEYBOARD
    val iPadComposite: Boolean get() = this == LE_IPAD_COMPOSITE || this == LE_IPAD_GLOBE
    val keyboardFirst: Boolean get() = this == LE_IPAD_KEYBOARD_MOUSE || iPadComposite
    val leAbsoluteMouse: Boolean get() = this == LE_MOUSE_KEYBOARD || keyboardFirst
    val lowEnergy: Boolean get() = leAbsoluteMouse || this == LE_KEYBOARD || this == LE_TOUCH_KEYBOARD

    companion object {
        val mirrorBleInput = LE_IPAD_GLOBE
    }
}

internal object PointerReports {
    const val SILENT = 0
    // Bluetooth HID boot mode reserves ID 1 for keyboards and ID 2 for mice.
    const val KEYBOARD_REPORT_ID = 1
    const val POINTER_REPORT_ID = 2
    const val TOUCH_CAPABILITY_REPORT_ID = 3
    const val LE_ABSOLUTE_MOUSE_REPORT_ID = 4
    const val ABSOLUTE_MOUSE_REPORT_SIZE = 6
    const val TOUCH_REPORT_SIZE = 9
    private const val MAX_AXIS = 32767

    fun descriptor(mode: PointerMode, declareKeyboardLayout: Boolean = false): ByteArray {
        require(!declareKeyboardLayout || mode.leAbsoluteMouse || mode == PointerMode.LE_KEYBOARD)
        if (!mode.hasPointer) {
            return if (declareKeyboardLayout) KeyboardReports.descriptorWithLayout else KeyboardReports.standaloneDescriptor
        }
        if (mode.digitizer) return touchDescriptor() + KeyboardReports.descriptor
        val mouse = if (mode == PointerMode.LE_IPAD_KEYBOARD_MOUSE) byteArrayOf()
            else mouseDescriptor(mode.relative, mode.pointerReportId)
        val absolute = if (mode.leAbsoluteMouse)
            mouseDescriptor(false, LE_ABSOLUTE_MOUSE_REPORT_ID) else byteArrayOf()
        if (!mode.withKeyboard) return mouse
        if (mode == PointerMode.LE_IPAD_GLOBE) return KeyboardReports.descriptorWithGlobe + mouse + absolute
        if (mode.keyboardFirst) return KeyboardReports.descriptorWithLayout + mouse + absolute
        val keyboard = if (declareKeyboardLayout) KeyboardReports.descriptorWithLayout else KeyboardReports.descriptor
        return mouse + absolute + keyboard
    }

    private fun mouseDescriptor(relative: Boolean, reportId: Int): ByteArray {
        val start = bytes(
            0x05, 0x01, // Generic Desktop
            0x09, 0x02, // Mouse
            0xA1, 0x01, // Application collection
        ) + (if (reportId != 0) bytes(0x85, reportId) else byteArrayOf()) + bytes(
            0x09, 0x01, // Pointer
            0xA1, 0x00, // Physical collection
            0x05, 0x09, // Button usage page
            0x19, 0x01, 0x29, 0x03, // Buttons 1–3
            0x15, 0x00, 0x25, 0x01,
            0x75, 0x01, 0x95, 0x03, 0x81, 0x02,
            0x75, 0x05, 0x95, 0x01, 0x81, 0x03, // Padding
            0x05, 0x01, 0x09, 0x30, 0x09, 0x31, // X and Y axes
        )
        val axes = if (relative) {
            bytes(
                0x15, 0x81, 0x25, 0x7F, 0x75, 0x08, 0x95, 0x02, 0x81, 0x06,
            )
        } else {
            bytes(
                0x15, 0x00, 0x26, 0xFF, 0x7F, 0x75, 0x10, 0x95, 0x02, 0x81, 0x02,
            )
        }
        return start + axes + bytes(
            0x09, 0x38, // Relative vertical wheel
            0x15, 0x81, 0x25, 0x7F, 0x75, 0x08, 0x95, 0x01, 0x81, 0x06,
            0xC0, 0xC0,
        )
    }

    private fun touchDescriptor() = bytes(
        0x05, 0x0D, 0x09, 0x04, 0xA1, 0x01, // Digitizers / Touch Screen
        0x85, POINTER_REPORT_ID,
        0x09, 0x22, 0xA1, 0x02, // Finger collection
        0x09, 0x42, 0x09, 0x32, // Tip Switch, In Range
        0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x02, 0x81, 0x02,
        0x75, 0x06, 0x95, 0x01, 0x81, 0x03,
        0x09, 0x51, // Contact Identifier
        0x75, 0x08, 0x95, 0x01, 0x81, 0x02,
        0x05, 0x01, 0x09, 0x30, // Generic Desktop / X
        0x15, 0x00, 0x26, 0xFF, 0x7F, 0x35, 0x00,
        0x46, 0xC4, 0x09, 0x55, 0x0E, 0x65, 0x11, // 25.00 cm nominal width
        0x75, 0x10, 0x95, 0x01, 0x81, 0x02,
        0x09, 0x31, 0x46, 0x6C, 0x07, 0x81, 0x02, // Y, 19.00 cm nominal height
        0xC0, // Finger
        0x05, 0x0D, 0x09, 0x56, // Scan Time
        0x15, 0x00, 0x27, 0xFF, 0xFF, 0x00, 0x00,
        0x35, 0x00, 0x47, 0xFF, 0xFF, 0x00, 0x00,
        0x55, 0x0C, 0x66, 0x01, 0x10, // Seconds multiplied by 0.0001
        0x75, 0x10, 0x95, 0x01, 0x81, 0x02,
        0x09, 0x54, // Contact Count
        0x25, 0x01, 0x45, 0x01, 0x55, 0x00, 0x65, 0x00,
        0x75, 0x08, 0x95, 0x01, 0x81, 0x02,
        0x85, TOUCH_CAPABILITY_REPORT_ID, 0x09, 0x55, // Contact Count Maximum
        0xB1, 0x02, 0xC0,
    )

    fun relative(down: Boolean, x: Int, y: Int, wheel: Int = SILENT): ByteArray = bytes(
        if (down) 1 else 0, limit(x), limit(y), limit(wheel),
    )

    fun relativeMove(down: Boolean, previous: ProbePoint, next: ProbePoint): ByteArray = relative(
        down, ((next.x - previous.x) * 1024).roundToInt(), ((next.y - previous.y) * 1024).roundToInt(),
    )

    fun absolute(down: Boolean, x: Float, y: Float, wheel: Int = SILENT): ByteArray {
        val column = (x.coerceIn(0f, 1f) * MAX_AXIS).roundToInt()
        val row = (y.coerceIn(0f, 1f) * MAX_AXIS).roundToInt()
        return bytes(if (down) 1 else 0, column, column ushr 8, row, row ushr 8, limit(wheel))
    }

    fun touch(down: Boolean, x: Float, y: Float, scanTicks: Int = (System.nanoTime() / 100_000).toInt()): ByteArray {
        val column = (x.coerceIn(0f, 1f) * MAX_AXIS).roundToInt()
        val row = (y.coerceIn(0f, 1f) * MAX_AXIS).roundToInt()
        return bytes(if (down) 3 else 0, 1, column, column ushr 8, row, row ushr 8,
            scanTicks, scanTicks ushr 8, 1)
    }

    fun position(mode: PointerMode, down: Boolean, point: ProbePoint, wheel: Int = SILENT): ByteArray = when {
        mode.relative -> relative(down, 0, 0, wheel)
        mode.digitizer -> touch(down, point.x, point.y)
        else -> absolute(down, point.x, point.y, wheel)
    }

    private fun limit(value: Int) = value.coerceIn(-127, 127)

    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }
}
