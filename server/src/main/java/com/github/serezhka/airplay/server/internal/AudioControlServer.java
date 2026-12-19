package com.github.serezhka.airplay.server.internal;

import com.github.serezhka.airplay.server.internal.handler.audio.AudioControlHandler;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.socket.DatagramChannel;
import lombok.extern.slf4j.Slf4j;

import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;

/**
 * AirPlay audio control UDP (timing / sync from the sender). Bound alongside the data
 * port advertised in SETUP; inbound packets are observed only (no RTP retransmit path).
 */
@Slf4j
public class AudioControlServer {

    private static final int UDP_RCVBUF_BYTES = 2 * 1024 * 1024;
    private static final long BIND_TIMEOUT_SECONDS = 15;

    private volatile int port;
    private volatile Channel serverChannel;

    public synchronized void start() throws InterruptedException {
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
                        ch.pipeline().addLast("audioControlHandler", new AudioControlHandler());
                    }
                });

        var binding = bootstrap.bind();
        try {
            if (!binding.await(BIND_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException("AirPlay audio control bind timed out after " + BIND_TIMEOUT_SECONDS + " s");
            }
            if (!binding.isSuccess()) {
                throw new IllegalStateException("AirPlay audio control bind failed", binding.cause());
            }
            Channel channel = binding.channel();
            serverChannel = channel;
            port = ((InetSocketAddress) channel.localAddress()).getPort();
            log.info("AirPlay audio control server listening on port: {}", port);
            channel.closeFuture().addListener(f -> {
                if (serverChannel == channel) {
                    serverChannel = null;
                }
                log.debug("AirPlay audio control server stopped");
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

    public int getPort() {
        return port;
    }
}
