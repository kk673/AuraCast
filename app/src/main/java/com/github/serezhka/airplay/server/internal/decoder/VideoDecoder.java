package com.github.serezhka.airplay.server.internal.decoder;

import com.github.serezhka.airplay.protocol.mirror.MirrorPacketLayout;
import com.github.serezhka.airplay.server.internal.packet.VideoPacket;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.CorruptedFrameException;
import io.netty.handler.codec.ReplayingDecoder;
import lombok.extern.slf4j.Slf4j;

import java.util.List;

@Slf4j
public class VideoDecoder extends ReplayingDecoder<VideoDecoder.DecoderState> {
    private static final int MAX_PACKET_BYTES = 8 * 1024 * 1024;

    public enum DecoderState {
        READ_HEADER,
        READ_PAYLOAD
    }

    public VideoDecoder() {
        super(DecoderState.READ_HEADER);
    }

    private int payloadSize;
    private short payloadType;
    private long sourceTimeUs;

    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
        switch (state()) {
            case READ_HEADER:
                ByteBuf headerBuf = in.readSlice(128);
                payloadSize = (int) headerBuf.readUnsignedIntLE();
                if (payloadSize < 0 || payloadSize > MAX_PACKET_BYTES) {
                    ctx.close();
                    throw new CorruptedFrameException("Invalid AirPlay video packet size");
                }
                payloadType = (short) (headerBuf.readUnsignedShortLE() & 0xff);
                sourceTimeUs = (headerBuf.getUnsignedIntLE(12) * 1_000_000L)
                        + ((headerBuf.getUnsignedIntLE(8) * 1_000_000L) >>> 32);
                checkpoint(DecoderState.READ_PAYLOAD);
            case READ_PAYLOAD:
                if (payloadType == MirrorPacketLayout.PAYLOAD_VIDEO
                        || payloadType == MirrorPacketLayout.PAYLOAD_CODEC) {
                    ByteBuf payloadBuf = in.readSlice(payloadSize);
                    byte[] payloadBytes = new byte[payloadSize];
                    payloadBuf.readBytes(payloadBytes);
                    checkpoint(DecoderState.READ_HEADER);
                    out.add(new VideoPacket(payloadType, payloadSize, payloadBytes, sourceTimeUs));
                } else {
                    log.debug("Video packet with type: {}, length: {} bytes is skipped", payloadType, payloadSize);
                    in.skipBytes(payloadSize);
                    checkpoint(DecoderState.READ_HEADER);
                }
                break;
            default:
                throw new Error("Shouldn't reach here.");
        }
    }
}
