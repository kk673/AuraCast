package com.github.serezhka.airplay.server.internal.decoder;

import com.github.serezhka.airplay.server.internal.packet.AudioPacket;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToMessageDecoder;

import java.util.List;

public class AudioDecoder extends MessageToMessageDecoder<ByteBuf> {

    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf msg, List<Object> out) {
        if (msg.readableBytes() <= 12 || msg.readableBytes() > 12 + AudioPacket.MAX_ENCODED_SIZE) return;
        byte[] headerBytes = new byte[12];
        msg.readBytes(headerBytes);

        int flag = headerBytes[0] & 0xFF;
        int type = headerBytes[1] & 0x7F;
        if ((flag & 0xDF) != 0x80 || (type != 96 && type != 97)) return;

        int seqNumber = ((headerBytes[2] & 0xFF) << 8) | (headerBytes[3] & 0xFF);

        long timestamp = readUnsignedIntBigEndian(headerBytes, 4);

        long ssrc = readUnsignedIntBigEndian(headerBytes, 8);

        int size = msg.readableBytes();
        if ((flag & 0x20) != 0) {
            int padding = msg.getUnsignedByte(msg.writerIndex() - 1);
            if (padding == 0 || padding >= size) return;
            size -= padding;
        }
        final int payloadSize = size;
        AudioPacket audioPacket = AudioPacket.builder()
                .flag(flag)
                .type(type)
                .sequenceNumber(seqNumber)
                .timestamp(timestamp)
                .ssrc(ssrc)
                .available(true)
                .encodedAudioSize(payloadSize)
                .build();
        audioPacket.encodedAudio(packet -> msg.readBytes(packet, 0, payloadSize));
        out.add(audioPacket);
    }

    private static long readUnsignedIntBigEndian(byte[] bytes, int offset) {
        return ((long) bytes[offset] & 0xFF) << 24 |
                ((long) bytes[offset + 1] & 0xFF) << 16 |
                ((long) bytes[offset + 2] & 0xFF) << 8 |
                ((long) bytes[offset + 3] & 0xFF);
    }
}
