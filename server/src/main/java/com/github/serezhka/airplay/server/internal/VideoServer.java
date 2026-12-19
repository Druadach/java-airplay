package com.github.serezhka.airplay.server.internal;

import com.github.serezhka.airplay.protocol.FairPlaySession;
import com.github.serezhka.airplay.server.Playback;
import com.github.serezhka.airplay.server.internal.decoder.VideoDecoder;
import com.github.serezhka.airplay.server.internal.handler.video.VideoHandler;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.handler.timeout.IdleStateHandler;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;

@Slf4j
@RequiredArgsConstructor
public class VideoServer {

    /**
     * No mirror bytes (video or the sender's heartbeat) for this long means the phone
     * is gone. A static screen still sends heartbeats, so this does not trip on a still image.
     */
    static final int CLIENT_READ_IDLE_SECONDS = 8;
    private static final long BIND_TIMEOUT_SECONDS = 15;

    private final FairPlaySession airPlay;

    private volatile Channel serverChannel;

    @Getter
    private volatile int port;

    public synchronized void start(Playback airPlayConsumer, int epoch, IntSupplier currentEpoch)
            throws InterruptedException {
        stop();
        IntSupplier epochSupplier = currentEpoch == null ? () -> epoch : currentEpoch;
        var serverBootstrap = new ServerBootstrap();
        EventLoopGroup bossGroup = NettyEventLoops.sharedBoss();
        EventLoopGroup mediaGroup = NettyEventLoops.sharedMedia();
        serverBootstrap
                .group(bossGroup, mediaGroup)
                .channel(NettyEventLoops.serverSocketChannelClass())
                .localAddress(new InetSocketAddress(0))
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    public void initChannel(final SocketChannel ch) {
                        ch.pipeline().addLast("videoIdle",
                                new IdleStateHandler(CLIENT_READ_IDLE_SECONDS, 0, 0, TimeUnit.SECONDS));
                        ch.pipeline().addLast("videoDecoder", new VideoDecoder());
                        ch.pipeline().addLast("videoHandler",
                                new VideoHandler(airPlay, airPlayConsumer, epoch, epochSupplier));
                    }
                })
                .childOption(ChannelOption.TCP_NODELAY, true)
                .childOption(ChannelOption.SO_REUSEADDR, true)
                .childOption(ChannelOption.SO_KEEPALIVE, true);
        var binding = serverBootstrap.bind();
        try {
            if (!binding.await(BIND_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException("AirPlay video bind timed out after " + BIND_TIMEOUT_SECONDS + " s");
            }
            if (!binding.isSuccess()) {
                throw new IllegalStateException("AirPlay video bind failed", binding.cause());
            }
            Channel channel = binding.channel();
            serverChannel = channel;
            port = ((InetSocketAddress) channel.localAddress()).getPort();
            log.info("AirPlay video server listening on port: {}", port);
            channel.closeFuture().addListener(f -> {
                if (serverChannel == channel) {
                    serverChannel = null;
                }
                log.debug("AirPlay video server stopped");
            });
        } catch (InterruptedException | RuntimeException failure) {
            binding.channel().close();
            throw failure;
        }
    }

    public synchronized void stop() {
        Channel ch = serverChannel;
        serverChannel = null;
        if (ch != null) {
            ch.close();
        }
    }

    /** True while the accept socket is active (mirror video path). */
    public boolean isRunning() {
        Channel ch = serverChannel;
        return ch != null && ch.isActive();
    }
}
