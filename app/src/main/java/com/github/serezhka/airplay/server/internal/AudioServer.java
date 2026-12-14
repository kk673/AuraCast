package com.github.serezhka.airplay.server.internal;

import com.github.serezhka.airplay.protocol.FairPlaySession;
import com.github.serezhka.airplay.protocol.media.AudioStreamInfo;
import com.github.serezhka.airplay.server.Playback;
import com.github.serezhka.airplay.server.internal.decoder.AudioDecoder;
import com.github.serezhka.airplay.server.internal.handler.audio.AudioHandler;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.socket.DatagramChannel;
import io.netty.channel.socket.nio.NioDatagramChannel;
import io.netty.handler.codec.DatagramPacketDecoder;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

@Slf4j
@RequiredArgsConstructor
public class AudioServer {

    private final FairPlaySession airPlay;

    private Thread thread;
    private Playback airPlayConsumer;
    private Object stream;
    private final AtomicInteger generation = new AtomicInteger();

    @Getter
    private int port;

    public synchronized void start(Playback airPlayConsumer, AudioStreamInfo format) throws InterruptedException {
        stop();
        this.airPlayConsumer = airPlayConsumer;
        final Object source = new Object();
        stream = source;
        airPlayConsumer.onAudioFormat(source, format);
        thread = new Thread(() -> run(airPlayConsumer, source), "airplay-audio-rtp");
        port = 0;
        thread.start();
        wait(4000);
        if (stream != source || port == 0) {
            if (stream == source) stop();
            throw new IllegalStateException("AirPlay socket did not start");
        }
    }

    public synchronized void flush() {
        if (stream == null) return;
        generation.incrementAndGet();
        airPlayConsumer.onAudioFlush(stream);
    }

    public synchronized BiConsumer<Long, Long> syncListener() {
        final Playback consumer = airPlayConsumer;
        final Object source = stream;
        return (rtp, timeUs) -> consumer.onAudioSync(source, rtp, timeUs);
    }

    public synchronized void stop() {
        if (thread != null) {
            thread.interrupt();
            thread = null;
            airPlayConsumer.onAudioClosed(stream);
            stream = null;
            airPlayConsumer = null;
            notifyAll();
        }
    }

    private void run(Playback consumer, Object source) {
        var bootstrap = new Bootstrap();
        var workerGroup = eventLoopGroup();

        try {
            bootstrap
                    .group(workerGroup)
                    .channel(datagramChannelClass())
                    .localAddress(new InetSocketAddress(0)) // bind random port
                    .handler(new ChannelInitializer<DatagramChannel>() {
                        @Override
                        public void initChannel(final DatagramChannel ch) {
                            ch.pipeline().addLast("audioDecoder", new DatagramPacketDecoder(new AudioDecoder()));
                            ch.pipeline().addLast("audioHandler", new AudioHandler(airPlay, consumer, source, generation::get));
                        }
                    });
            var channelFuture = bootstrap.bind().sync();

            synchronized (this) {
                if (stream != source) {
                    channelFuture.channel().close();
                    return;
                }
                port = ((InetSocketAddress) channelFuture.channel().localAddress()).getPort();
                log.info("AirPlay audio server listening on port: {}", port);
                notifyAll();
            }

            channelFuture.channel().closeFuture().sync();
        } catch (InterruptedException e) {
            log.debug("AirPlay audio server interrupted");
        } finally {
            synchronized (this) {
                if (stream == source && thread == Thread.currentThread()) {
                    port = 0;
                    notifyAll();
                }
            }
            log.debug("AirPlay audio server stopped");
            workerGroup.shutdownGracefully();
        }
    }

    private EventLoopGroup eventLoopGroup() {
        return NettyEventLoops.create();
    }

    private Class<? extends DatagramChannel> datagramChannelClass() {
        return NioDatagramChannel.class;
    }
}
