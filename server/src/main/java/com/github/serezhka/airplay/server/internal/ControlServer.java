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
import io.netty.channel.socket.SocketChannel;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.rtsp.RtspDecoder;
import io.netty.handler.codec.rtsp.RtspEncoder;
import io.netty.handler.logging.ByteBufFormat;
import io.netty.handler.logging.LogLevel;
import io.netty.handler.logging.LoggingHandler;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;

@Slf4j
public class ControlServer {

    private final SessionManager sessionManager;
    private final HlsFcupService hlsFcupService;

    private final AirPlayConfig airPlayConfig;
    private final Playback airPlayConsumer;

    private volatile Channel channel;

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
        bind(0);
    }

    void bind(int requestedPort) throws InterruptedException {
        var serverBootstrap = new ServerBootstrap();
        EventLoopGroup bossGroup = NettyEventLoops.sharedBoss();
        EventLoopGroup workerGroup = NettyEventLoops.sharedWorker();
        serverBootstrap
                .group(bossGroup, workerGroup)
                .channel(NettyEventLoops.serverSocketChannelClass())
                .localAddress(new InetSocketAddress(requestedPort))
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    public void initChannel(final SocketChannel ch) {
                        ch.pipeline().addLast(
                                new RtspDecoder(),
                                new RtspEncoder(),
                                new HttpObjectAggregator(2 * 1024 * 1024));
                        // LoggingHandler allocates on every message — only when DEBUG is on.
                        if (log.isDebugEnabled()) {
                            ch.pipeline().addLast(
                                    new LoggingHandler(LogLevel.DEBUG, ByteBufFormat.SIMPLE));
                        }
                        ch.pipeline().addLast(
                                new ControlHandler(sessionManager, hlsFcupService, airPlayConfig, airPlayConsumer));
                    }
                })
                .childOption(ChannelOption.TCP_NODELAY, true)
                .childOption(ChannelOption.SO_REUSEADDR, true)
                .childOption(ChannelOption.SO_KEEPALIVE, true);
    var binding = serverBootstrap.bind();
        channel = binding.channel();
        try {
            if (!binding.await(15, TimeUnit.SECONDS)) {
                throw new IllegalStateException("AirPlay control bind timed out after 15 s");
            }
            if (!binding.isSuccess()) {
                throw new IllegalStateException("AirPlay control bind failed", binding.cause());
            }
            port = ((InetSocketAddress) binding.channel().localAddress()).getPort();
            log.info("AirPlay control server listening on port: {}", port);
        } catch (InterruptedException | RuntimeException failure) {
            binding.channel().close();
            throw failure;
        }
    }

    public void stop() {
        Channel current = channel;
        if (current != null) {
            current.close();
            channel = null;
        }
    }
}
