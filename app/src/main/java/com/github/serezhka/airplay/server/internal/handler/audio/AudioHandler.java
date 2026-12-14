package com.github.serezhka.airplay.server.internal.handler.audio;

import com.github.serezhka.airplay.protocol.FairPlaySession;
import com.github.serezhka.airplay.server.Playback;
import com.github.serezhka.airplay.server.internal.packet.AudioPacket;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;

public class AudioHandler extends ChannelInboundHandlerAdapter {
    private static final int WINDOW = 16;
    private final AudioDecryptor decryptor;
    private final Playback consumer;
    private final Object stream;
    private final IntSupplier flushGeneration;
    private final Map<Integer, AudioPacket> pending = new HashMap<>();
    private ScheduledFuture<?> deadline;
    private int expected = -1;
    private int generation;
    private long ssrc = -1;
    private long lastTimestamp = -1;
    private long samples;

    public AudioHandler(FairPlaySession airPlay, Playback consumer, Object stream, IntSupplier flushGeneration) {
        this(airPlay::decryptAudio, consumer, stream, flushGeneration);
    }

    AudioHandler(AudioDecryptor decryptor, Playback consumer, Object stream, IntSupplier flushGeneration) {
        this.decryptor = decryptor;
        this.consumer = consumer;
        this.stream = stream;
        this.flushGeneration = flushGeneration;
        generation = flushGeneration.getAsInt();
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
        AudioPacket packet = (AudioPacket) msg;
        int current = flushGeneration.getAsInt();
        if (current != generation || ssrc != packet.getSsrc()) {
            if (ssrc != -1 && ssrc != packet.getSsrc()) consumer.onAudioFlush(stream);
            reset();
            generation = current;
            ssrc = packet.getSsrc();
        }
        int seq = packet.getSequenceNumber();
        if (expected == -1) expected = seq;
        int distance = forward(seq, expected);
        if (distance >= 0x8000) return;
        if (distance >= WINDOW) {
            pending.clear();
            expected = seq;
        }
        pending.putIfAbsent(seq, packet);
        drain(ctx);
    }

    private void drain(ChannelHandlerContext ctx) throws Exception {
        if (generation != flushGeneration.getAsInt()) {
            reset();
            return;
        }
        AudioPacket packet;
        while ((packet = pending.remove(expected)) != null) {
            expected = (expected + 1) & 0xFFFF;
            int size = packet.getEncodedAudioSize();
            byte[] data = packet.getEncodedAudio();
            decryptor.decrypt(data, size);
            // AirPlay transmits this empty marker while the AAC stream starts or is paused.
            if (size == 4 && data[0] == 0 && data[1] == 0x68 && data[2] == 0x34 && data[3] == 0) continue;

            long time = packet.getTimestamp();
            if (lastTimestamp != -1) {
                // A signed 32-bit delta keeps normal RTP wraparound continuous.
                int advance = (int) (time - lastTimestamp);
                if (advance < 0) {
                    consumer.onAudioFlush(stream);
                    samples = 0;
                } else {
                    samples += advance;
                }
            }
            lastTimestamp = time;
            consumer.onAudioFrame(stream, data, size, time, samples);
        }
        if (pending.isEmpty()) {
            if (deadline != null) deadline.cancel(false);
            deadline = null;
        } else if (deadline == null) {
            deadline = ctx.executor().schedule(() -> {
                deadline = null;
                expected = pending.keySet().stream().min(java.util.Comparator.comparingInt(s -> forward(s, expected))).orElse(expected);
                try {
                    drain(ctx);
                } catch (Exception error) {
                    ctx.fireExceptionCaught(error);
                }
            }, 40, TimeUnit.MILLISECONDS);
        }
    }

    private void reset() {
        if (deadline != null) deadline.cancel(false);
        deadline = null;
        pending.clear();
        expected = -1;
        lastTimestamp = -1;
        samples = 0;
    }

    private static int forward(int seq, int from) { return (seq - from) & 0xFFFF; }

    interface AudioDecryptor { void decrypt(byte[] data, int length) throws Exception; }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        reset();
        super.channelInactive(ctx);
    }
}
