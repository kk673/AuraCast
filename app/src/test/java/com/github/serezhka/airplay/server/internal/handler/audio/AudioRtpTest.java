package com.github.serezhka.airplay.server.internal.handler.audio;

import com.github.serezhka.airplay.protocol.media.AudioStreamInfo;
import com.github.serezhka.airplay.protocol.media.VideoStreamInfo;
import com.github.serezhka.airplay.server.Playback;
import com.github.serezhka.airplay.server.internal.decoder.AudioDecoder;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;

public class AudioRtpTest {
    @Test
    public void deliversAcrossWrapReordersAndSkipsAMissingPacket() {
        TestPlayback playback = new TestPlayback();
        List<Long> time = playback.samples;
        AtomicInteger generation = new AtomicInteger();
        EmbeddedChannel channel = new EmbeddedChannel(new AudioDecoder(),
                new AudioHandler((bytes, size) -> { }, playback, new Object(), generation::get));
        channel.freezeTime();
        try {
            channel.writeInbound(packet(65535, 0xFFFFFF00L));
            channel.writeInbound(packet(1, 0x2C0));
            channel.writeInbound(packet(0, 0xE0));
            channel.writeInbound(packet(0, 0xE0));
            channel.writeInbound(Unpooled.buffer().writeShort(0));
            assertEquals(List.of(0L, 480L, 960L), time);
            channel.writeInbound(packet(3, 0x680));
            channel.advanceTimeBy(50, TimeUnit.MILLISECONDS);
            channel.runScheduledPendingTasks();
            assertEquals(List.of(0L, 480L, 960L, 1920L), time);
            generation.incrementAndGet();
            channel.writeInbound(packet(50, 2_000_000));
            assertEquals(List.of(0L, 480L, 960L, 1920L, 0L), time);
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    public void restartsAudioClockWhenSourceTimestampMovesBackward() {
        TestPlayback playback = new TestPlayback();
        EmbeddedChannel channel = new EmbeddedChannel(new AudioDecoder(),
                new AudioHandler((bytes, size) -> { }, playback, new Object(), () -> 0));
        try {
            channel.writeInbound(packet(10, 50_000));
            channel.writeInbound(packet(11, 50_480));
            channel.writeInbound(packet(13, 1_480));
            channel.writeInbound(packet(12, 1_000));
            assertEquals(List.of(0L, 480L, 0L, 480L), playback.samples);
            assertEquals(List.of(2), playback.flushesAtFrame);
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    public void emptyMarkersDoNotMoveTheAudioClock() {
        TestPlayback playback = new TestPlayback();
        EmbeddedChannel channel = new EmbeddedChannel(new AudioDecoder(),
                new AudioHandler((bytes, size) -> { }, playback, new Object(), () -> 0));
        try {
            channel.writeInbound(header(5, 0).writeInt(0x00683400));
            channel.writeInbound(packet(6, 40_000));
            channel.writeInbound(header(7, 0).writeInt(0x00683400));
            channel.writeInbound(packet(8, 40_960));
            assertEquals(List.of(0L, 960L), playback.samples);
            assertEquals(List.of(), playback.flushesAtFrame);
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    private static io.netty.buffer.ByteBuf packet(int seq, long timestamp) {
        return header(seq, timestamp).writeByte(1);
    }

    private static io.netty.buffer.ByteBuf header(int seq, long timestamp) {
        return Unpooled.buffer().writeByte(0x80).writeByte(96).writeShort(seq)
                .writeInt((int) timestamp).writeInt(0);
    }

    private static final class TestPlayback implements Playback {
        final List<Long> samples = new ArrayList<>();
        final List<Integer> flushesAtFrame = new ArrayList<>();

        @Override public void onVideoFormat(VideoStreamInfo info) { }
        @Override public void onVideo(byte[] bytes) { }
        @Override public void onVideoSrcDisconnect() { }
        @Override public void onAudioFormat(AudioStreamInfo info) { }
        @Override public void onAudio(byte[] bytes) { }
        @Override public void onAudioSrcDisconnect() { }
        @Override public void onAudioFrame(Object stream, byte[] bytes, int size, long rtp, long sample) {
            samples.add(sample);
        }
        @Override public void onAudioFlush(Object stream) {
            flushesAtFrame.add(samples.size());
        }
    }
}
