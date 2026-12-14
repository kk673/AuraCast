package com.auradevices.mirror

import com.auradevices.wire.VideoWire
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import org.junit.Assert.assertEquals
import org.junit.Test

class TextInputWireTest {
    @Test fun transportsUnicodeAndSpecialKeysWithTheEditorRevision() {
        val inputs = listOf(
            VideoWire.TextInput(4, 9, VideoWire.TextOperation.Replace("하", "한글 Aura 😊")),
            VideoWire.TextInput(4, 9, VideoWire.TextOperation.Key(VideoWire.EditorKey.BACKSPACE, 2)),
            VideoWire.TextInput(4, 9, VideoWire.TextOperation.Key(VideoWire.EditorKey.DONE)),
        )
        val encoded = ByteArrayOutputStream()
        DataOutputStream(encoded).use { output -> inputs.forEach { VideoWire.writeTextInput(output, it) } }
        DataInputStream(ByteArrayInputStream(encoded.toByteArray())).use { input ->
            for (edit in inputs) {
                assertEquals(edit, VideoWire.readClientMessage(input, quality = true, directText = true))
            }
        }
    }

    @Test fun olderReceiversKeepTheOriginalEditorFocusPacketLength() {
        val focus = VideoWire.EditorFocus(4, 9, editable = true, multiline = false, directText = true)
        for (directText in listOf(false, true)) {
            val encoded = ByteArrayOutputStream()
            DataOutputStream(encoded).use { output ->
                VideoWire.writeEditorFocus(output, focus, directText)
                VideoWire.writeControl(output, true)
            }
            DataInputStream(ByteArrayInputStream(encoded.toByteArray())).use { input ->
                assertEquals(focus.copy(directText = directText), VideoWire.read(input, directText = directText))
                assertEquals(VideoWire.Control(true), VideoWire.read(input, directText = directText))
            }
        }
    }
}
