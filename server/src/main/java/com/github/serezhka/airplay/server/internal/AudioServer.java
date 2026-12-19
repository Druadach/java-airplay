package com.github.serezhka.airplay.server.internal;

import com.github.serezhka.airplay.protocol.FairPlaySession;
import com.github.serezhka.airplay.protocol.media.AudioStreamInfo;
import com.github.serezhka.airplay.server.Playback;
import com.github.serezhka.airplay.server.internal.decoder.AudioDecoder;
import com.github.serezhka.airplay.server.internal.handler.audio.AudioHandler;
import com.github.serezhka.airplay.server.internal.handler.audio.AudioRtpInfo;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.socket.DatagramChannel;
import io.netty.handler.codec.DatagramPacketDecoder;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;

@Slf4j
@RequiredArgsConstructor
public class AudioServer {

    /** WiFi ALAC bursts overrun the default ~208 KiB UDP rcvbuf (seen as socket drops). */
    private static final int UDP_RCVBUF_BYTES = 2 * 1024 * 1024;
    private static final long BIND_TIMEOUT_SECONDS = 15;

    private final FairPlaySession airPlay;

    private volatile AudioStreamInfo.CompressionType compressionType;
    private volatile Channel serverChannel;
    private volatile AudioHandler audioHandler;

    @Getter
    private volatile int port;

    public void compressionType(AudioStreamInfo.CompressionType compressionType) {
        this.compressionType = compressionType;
    }

    public synchronized void start(Playback airPlayConsumer) throws InterruptedException {
        stop();
        var bootstrap = new Bootstrap();
        EventLoopGroup mediaGroup = NettyEventLoops.sharedMedia();
        bootstrap
                .group(mediaGroup)
                .channel(NettyEventLoops.datagramChannelClass())
                .option(ChannelOption.SO_RCVBUF, UDP_RCVBUF_BYTES)
                .localAddress(new InetSocketAddress(0))
                .handler(new ChannelInitializer<DatagramChannel>() {
                    @Override
                    public void initChannel(final DatagramChannel ch) {
                        AudioHandler handler = new AudioHandler(airPlay, airPlayConsumer);
                        handler.compressionType(compressionType);
                        audioHandler = handler;
                        ch.pipeline().addLast("audioDecoder", new DatagramPacketDecoder(new AudioDecoder()));
                        ch.pipeline().addLast("audioHandler", handler);
                    }
                });
        var binding = bootstrap.bind();
        try {
            if (!binding.await(BIND_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException("AirPlay audio bind timed out after " + BIND_TIMEOUT_SECONDS + " s");
            }
            if (!binding.isSuccess()) {
                throw new IllegalStateException("AirPlay audio bind failed", binding.cause());
            }
            Channel channel = binding.channel();
            serverChannel = channel;
            port = ((InetSocketAddress) channel.localAddress()).getPort();
            log.info("AirPlay audio server listening on port: {}", port);
            channel.closeFuture().addListener(f -> {
                if (serverChannel == channel) {
                    serverChannel = null;
                }
                log.debug("AirPlay audio server stopped");
            });
        } catch (InterruptedException | RuntimeException failure) {
            binding.channel().close();
            throw failure;
        }
    }

    public synchronized void stop() {
        Channel ch = serverChannel;
        serverChannel = null;
        audioHandler = null;
        if (ch != null) {
            ch.close();
        }
    }

    public boolean isRunning() {
        Channel ch = serverChannel;
        return ch != null && ch.isActive();
    }

    public void resetReorder() {
        flushReorder(AudioRtpInfo.empty());
    }

    public void flushReorder(AudioRtpInfo info) {
        AudioHandler handler = audioHandler;
        if (handler != null) {
            handler.flush(info != null ? info : AudioRtpInfo.empty());
        }
    }
}
