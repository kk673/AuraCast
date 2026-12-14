package com.github.serezhka.airplay.server.internal.handler.audio;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.socket.DatagramPacket;
import lombok.extern.slf4j.Slf4j;
import java.util.function.BiConsumer;

@Slf4j
public class AudioControlHandler extends SimpleChannelInboundHandler<DatagramPacket> {
    private final BiConsumer<Long, Long> onSync;

    public AudioControlHandler(BiConsumer<Long, Long> onSync) { this.onSync = onSync; }


    @Override
    protected void channelRead0(ChannelHandlerContext ctx, DatagramPacket msg) {
        ByteBuf content = msg.content();
        int contentLength = content.readableBytes();
        if (contentLength < 20) return;
        int start = content.readerIndex();
        if ((content.getUnsignedByte(start + 1) & 0x7F) != 0x54) return;
        long timeUs = content.getUnsignedInt(start + 8) * 1_000_000L
                + ((content.getUnsignedInt(start + 12) * 1_000_000L) >>> 32);
        if (timeUs != 0) onSync.accept(content.getUnsignedInt(start + 4), timeUs);
    }
}
