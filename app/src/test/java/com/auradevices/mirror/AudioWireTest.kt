package com.auradevices.mirror

import com.auradevices.wire.VideoWire
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AudioWireTest {
    @Test fun audioPacketsRoundTripAndRequireNegotiation() {
        val bytes = ByteArrayOutputStream()
        val output = DataOutputStream(bytes)
        val config = byteArrayOf(0x11, 0x90.toByte())
        val data = byteArrayOf(1, 2, 3)
        VideoWire.writeAudio(output, VideoWire.AudioStatus.WAITING)
        VideoWire.writeAudio(output, VideoWire.AudioFormat(1, 48000, 2, config))
        VideoWire.writeAudio(output, VideoWire.AudioFrame(1, 1500, data))
        fun input() = DataInputStream(ByteArrayInputStream(bytes.toByteArray()))
        assertThrows(IllegalArgumentException::class.java) { VideoWire.read(input()) }
        val negotiated = input()
        assertEquals(VideoWire.AudioStatus.WAITING, VideoWire.read(negotiated, audio = true))
        val format = VideoWire.read(negotiated, audio = true) as VideoWire.AudioFormat
        assertEquals(48000, format.sampleRate)
        assertEquals(VideoWire.AudioCodec.AAC_LC, format.codec)
        assertArrayEquals(config, format.config)
        val frame = VideoWire.read(negotiated, audio = true) as VideoWire.AudioFrame
        assertEquals(1500L, frame.timestampUs)
        assertArrayEquals(data, frame.data)
    }

    @Test fun pcmFormatRequiresPcmNegotiationAndHasNoCodecConfig() {
        val stream = ByteArrayOutputStream()
        val output = DataOutputStream(stream)
        val format = VideoWire.AudioFormat(1, 48000, 2, byteArrayOf(), VideoWire.AudioCodec.PCM_16_LE)
        val samples = byteArrayOf(1, 0, -1, -1)
        VideoWire.writeAudio(output, format)
        VideoWire.writeAudio(output, VideoWire.AudioFrame(1, 1500, samples))

        fun input() = DataInputStream(ByteArrayInputStream(stream.toByteArray()))
        assertThrows(IllegalArgumentException::class.java) { VideoWire.read(input(), audio = true) }
        assertThrows(IllegalArgumentException::class.java) {
            VideoWire.writeAudio(output, format.copy(config = byteArrayOf(1, 2)))
        }
        val negotiated = input()
        val actual = VideoWire.read(negotiated, audio = true, pcmAudio = true) as VideoWire.AudioFormat
        assertEquals(format.codec, actual.codec)
        assertEquals(format.channels, actual.channels)
        assertArrayEquals(format.config, actual.config)
        val frame = VideoWire.read(negotiated, audio = true, pcmAudio = true) as VideoWire.AudioFrame
        assertArrayEquals(samples, frame.data)
    }

    @Test fun largeAudioFrameIsRejectedBeforeAllocation() {
        val bytes = ByteArrayOutputStream()
        val output = DataOutputStream(bytes)
        VideoWire.writeAudio(output, VideoWire.AudioFrame(1, 5, byteArrayOf(1)))
        val frame = bytes.toByteArray()
        frame[14] = 0x21
        assertThrows(IllegalArgumentException::class.java) {
            VideoWire.read(DataInputStream(ByteArrayInputStream(frame)), audio = true)
        }
    }
}
