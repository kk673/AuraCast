package com.auradevices.mirror

import com.dd.plist.BinaryPropertyListParser
import com.dd.plist.NSData
import com.dd.plist.NSDictionary
import com.github.serezhka.airplay.protocol.media.AudioStreamInfo
import com.github.serezhka.airplay.protocol.media.VideoStreamInfo
import com.github.serezhka.airplay.server.AirPlayConfig
import com.github.serezhka.airplay.server.Playback
import com.github.serezhka.airplay.server.discovery.AdvertisedReceiver
import com.github.serezhka.airplay.server.internal.handler.control.ControlHandler
import com.github.serezhka.airplay.server.internal.handler.control.HlsFcupService
import com.github.serezhka.airplay.server.internal.handler.session.SessionManager
import io.netty.buffer.Unpooled
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.handler.codec.http.FullHttpResponse
import io.netty.handler.codec.http.HttpObjectAggregator
import io.netty.handler.codec.rtsp.RtspDecoder
import net.i2p.crypto.eddsa.Utils
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class AirPlayDiscoveryTest {
    @Test
    fun bluetoothDiscoveryReturnsTheSameTxtRecordsAsBonjour() {
        val sessions = SessionManager()
        val config = AirPlayConfig().apply {
            serverName = "AuraCast_Test"
            deviceId = "02:00:00:00:00:01"
        }
        val playback = object : Playback {
            override fun onVideoFormat(format: VideoStreamInfo) = Unit
            override fun onVideo(bytes: ByteArray) = Unit
            override fun onVideoSrcDisconnect() = Unit
            override fun onAudioFormat(format: AudioStreamInfo) = Unit
            override fun onAudio(bytes: ByteArray) = Unit
            override fun onAudioSrcDisconnect() = Unit
        }
        val fcup = HlsFcupService(sessions, playback)
        val channel = EmbeddedChannel(RtspDecoder(), HttpObjectAggregator(8192),
            ControlHandler(sessions, fcup, config, playback))
        try {
            val request = "GET /info?txtAirPlay?txtRAOP RTSP/1.0\r\n\r\n"
            channel.writeInbound(Unpooled.wrappedBuffer(request.toByteArray(Charsets.US_ASCII)))
            val response = channel.readOutbound<FullHttpResponse>()
            try {
                assertEquals(200, response.status().code())
                assertEquals("application/x-apple-binary-plist", response.headers().get("content-type"))
                assertEquals("AirTunes/" + AdvertisedReceiver.SOURCE_VERSION, response.headers().get("server"))
                val body = ByteArray(response.content().readableBytes())
                response.content().readBytes(body)
                val plist = BinaryPropertyListParser.parse(body) as NSDictionary
                val key = Utils.bytesToHex(sessions.pairingPublicKey())
                assertEquals(config.serverName, plist.objectForKey("name").toString())
                assertEquals(config.deviceId, plist.objectForKey("macAddress").toString())
                assertArrayEquals(AdvertisedReceiver.encodeTxt(AdvertisedReceiver.airPlayTxt(config.deviceId, key, false)),
                    (plist.objectForKey("txtAirPlay") as NSData).bytes())
                assertArrayEquals(AdvertisedReceiver.encodeTxt(AdvertisedReceiver.raopTxt(key, false)),
                    (plist.objectForKey("txtRAOP") as NSData).bytes())
            } finally {
                response.release()
            }
        } finally {
            channel.finishAndReleaseAll()
            fcup.close()
        }
    }
}
