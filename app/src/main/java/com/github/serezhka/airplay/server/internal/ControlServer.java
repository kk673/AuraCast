package com.github.serezhka.airplay.server.internal;

import com.github.serezhka.airplay.protocol.pairing.PairingIdentity;
import com.github.serezhka.airplay.server.AirPlayConfig;
import com.github.serezhka.airplay.server.Playback;
import com.github.serezhka.airplay.server.internal.handler.control.ControlHandler;
import com.github.serezhka.airplay.server.internal.handler.control.HlsFcupService;
import com.github.serezhka.airplay.server.internal.handler.session.SessionManager;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.socket.ServerSocketChannel;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.rtsp.RtspDecoder;
import io.netty.handler.codec.rtsp.RtspEncoder;
import io.netty.handler.logging.ByteBufFormat;
import io.netty.handler.logging.LogLevel;
import io.netty.handler.logging.LoggingHandler;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import java.net.BindException;
import java.net.InetSocketAddress;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

@Slf4j
public class ControlServer implements Runnable {

    private static final int DEFAULT_CONTROL_PORT = 7000;
    private final CountDownLatch ready = new CountDownLatch(1);
    private final SessionManager sessionManager;
    private final HlsFcupService hlsFcupService;

    private final AirPlayConfig airPlayConfig;
    private final Playback airPlayConsumer;

    private Thread thread;

    @Getter
    private int port;

    public ControlServer(AirPlayConfig airPlayConfig, Playback airPlayConsumer, PairingIdentity identity) {
        this.sessionManager = new SessionManager(identity);
        this.airPlayConfig = airPlayConfig;
        this.airPlayConsumer = airPlayConsumer;
        this.hlsFcupService = new HlsFcupService(sessionManager, airPlayConsumer);
        airPlayConsumer.setObserver(new Playback.Observer() {
            @Override
            public void onEnded() {
                hlsFcupService.refreshActivePlaylists();
            }

            @Override
            public void onPresented() {
                hlsFcupService.onPlaybackPresented();
            }

            @Override
            public void onSeekDisplayed() {
                hlsFcupService.onSeekDisplayed();
            }
        });
    }

    public void start() throws InterruptedException {
        thread = new Thread(this);
        thread.start();
        if (!ready.await(4, TimeUnit.SECONDS) || port == 0) {
            stop();
            throw new IllegalStateException("AirPlay socket did not start");
        }
    }

    public void stop() {
        hlsFcupService.close();
        Thread stopping = thread;
        thread = null;
        if (stopping != null) {
            stopping.interrupt();
            try {
                stopping.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public void run() {
        var serverBootstrap = new ServerBootstrap();
        var bossGroup = eventLoopGroup();
        var workerGroup = eventLoopGroup();
        Channel listener = null;
        try {
            serverBootstrap
                    .group(bossGroup, workerGroup)
                    .channel(serverSocketChannelClass())
                    .option(ChannelOption.SO_REUSEADDR, true)
                    .childHandler(new ChannelInitializer<SocketChannel>() {
                        @Override
                        public void initChannel(final SocketChannel ch) {
                            ch.pipeline().addLast(
                                    new RtspDecoder(),
                                    new RtspEncoder(),
                                    new HttpObjectAggregator(2 * 1024 * 1024),
                                    new LoggingHandler(LogLevel.DEBUG, ByteBufFormat.SIMPLE),
                                    new ControlHandler(sessionManager, hlsFcupService, airPlayConfig, airPlayConsumer));
                        }
                    })
                    .childOption(ChannelOption.TCP_NODELAY, true)
                    .childOption(ChannelOption.SO_REUSEADDR, true)
                    .childOption(ChannelOption.SO_KEEPALIVE, true);
            var binding = serverBootstrap.bind(DEFAULT_CONTROL_PORT).await();
            if (!binding.isSuccess() && binding.cause() instanceof BindException) {
                log.warn("AirPlay control port {} is already in use", DEFAULT_CONTROL_PORT);
                binding = serverBootstrap.bind(0).await();
            }
            listener = binding.sync().channel();

            log.info("AirPlay control server listening on port: {}",
                    port = ((InetSocketAddress) listener.localAddress()).getPort());
            ready.countDown();

            listener.closeFuture().sync();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.error("AirPlay control server failed", e);
        } finally {
            if (listener != null) listener.close().awaitUninterruptibly();
            ready.countDown();
            log.info("AirPlay control server stopped");
            sessionManager.close();
            bossGroup.shutdownGracefully();
            workerGroup.shutdownGracefully();
        }
    }

    private EventLoopGroup eventLoopGroup() {
        return NettyEventLoops.create();
    }

    private Class<? extends ServerSocketChannel> serverSocketChannelClass() {
        return NioServerSocketChannel.class;
    }
}
