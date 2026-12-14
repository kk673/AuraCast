package com.auradevices.mirror

import com.auradevices.wire.VideoWire
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class VideoQualityWireTest {
    @Test fun firstConnectionDefaultsTo70PercentAt30Fps() {
        val quality = VideoWire.defaultQuality
        assertEquals(VideoWire.Quality(70, 30), quality)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { VideoWire.writeQuality(it, quality) }
        DataInputStream(ByteArrayInputStream(bytes.toByteArray())).use {
            assertEquals(quality, VideoWire.readClientMessage(it, quality = true))
        }
    }

    @Test fun olderSenderUsesCompatibleResolutionAndKeepsFrameRate() {
        val selected = VideoWire.Quality(70, 60)
        assertEquals(selected, selected.forSender(supports70Percent = true))
        assertEquals(VideoWire.Quality(75, 60), selected.forSender(supports70Percent = false))
        val previousDefault = VideoWire.Quality(0, 60)
        assertEquals(previousDefault, previousDefault.forSender(supports70Percent = false))
    }

    @Test fun qualityAndFeedbackShareTheTouchStream() {
        val touch = VideoWire.Touch(VideoWire.TouchAction.TAP, 17, 0.25f, 0.75f)
        val quality = VideoWire.Quality(75, 60)
        val feedback = VideoWire.VideoFeedback(17, overdue = true)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            VideoWire.writeTouch(output, touch)
            VideoWire.writeQuality(output, quality)
            VideoWire.writeVideoFeedback(output, feedback)
            VideoWire.writeTouch(output, touch.copy(viewportId = 18))
        }
        DataInputStream(ByteArrayInputStream(bytes.toByteArray())).use { input ->
            assertEquals(touch, VideoWire.readTouch(input))
            assertEquals(quality, VideoWire.readClientMessage(input, quality = true))
            assertEquals(feedback, VideoWire.readClientMessage(input, quality = true))
            assertEquals(touch.copy(viewportId = 18), VideoWire.readClientMessage(input, quality = true))
        }
    }

    @Test fun qualityCommandRequiresNegotiation() {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { VideoWire.writeQuality(it, VideoWire.defaultQuality) }
        DataInputStream(ByteArrayInputStream(bytes.toByteArray())).use { input ->
            assertThrows(IllegalArgumentException::class.java) { VideoWire.readTouch(input) }
        }
    }

    @Test fun navigationRequiresBothSidesToAdvertiseSupport() {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { VideoWire.writeNavigation(it, VideoWire.Navigation.RECENTS) }
        DataInputStream(ByteArrayInputStream(bytes.toByteArray())).use { input ->
            assertThrows(IllegalArgumentException::class.java) { VideoWire.readClientMessage(input, quality = true) }
        }
        DataInputStream(ByteArrayInputStream(bytes.toByteArray())).use { input ->
            assertEquals(VideoWire.Navigation.RECENTS, VideoWire.readClientMessage(input, quality = true, navigation = true))
        }
    }

    @Test fun screenDimmingDefaultsToTenPercentAndCarriesTheWholeSliderRange() {
        assertEquals(VideoWire.Dimming(enabled = true, percent = 10), VideoWire.Dimming())
        val commands = listOf(VideoWire.Dimming(true, 0), VideoWire.Dimming(false, 50))
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output -> commands.forEach { VideoWire.writeDimming(output, it) } }
        DataInputStream(ByteArrayInputStream(bytes.toByteArray())).use { input ->
            for (command in commands) {
                assertEquals(command, VideoWire.readClientMessage(input, quality = true, screenDimming = true))
            }
        }
        assertThrows(IllegalArgumentException::class.java) { VideoWire.Dimming(true, 51) }
    }

    @Test fun screenDimmingPacketsRequireNegotiatedSupport() {
        val state = VideoWire.DimmingState(VideoWire.Dimming(), permitted = false)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { VideoWire.writeDimmingState(it, state) }
        DataInputStream(ByteArrayInputStream(bytes.toByteArray())).use { input ->
            assertThrows(IllegalArgumentException::class.java) { VideoWire.read(input) }
        }
        DataInputStream(ByteArrayInputStream(bytes.toByteArray())).use { input ->
            assertEquals(state, VideoWire.read(input, screenDimming = true))
        }
        bytes.reset()
        DataOutputStream(bytes).use { VideoWire.writeDimming(it, state.settings) }
        DataInputStream(ByteArrayInputStream(bytes.toByteArray())).use { input ->
            assertThrows(IllegalArgumentException::class.java) { VideoWire.readClientMessage(input, quality = true) }
        }
    }

    @Test fun appliedEncoderRateIsSentOnlyToSupportedReceivers() {
        val format = VideoWire.Format(1280, 720, VideoWire.Viewport(1, 2400, 1350),
            byteArrayOf(1), byteArrayOf(2), encoderFps = 30)
        for (supported in listOf(false, true)) {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { output ->
                VideoWire.writeFormat(output, format, navigation = supported)
                VideoWire.writeControl(output, true)
            }
            DataInputStream(ByteArrayInputStream(bytes.toByteArray())).use { input ->
                val decoded = VideoWire.read(input, navigation = supported) as VideoWire.Format
                if (supported) assertEquals(30, decoded.encoderFps) else assertNull(decoded.encoderFps)
                assertEquals(VideoWire.Control(true), VideoWire.read(input, navigation = supported))
            }
        }
    }
}
