package com.github.serezhka.airplay.server.internal;

import com.github.serezhka.airplay.protocol.FairPlaySession;
import com.github.serezhka.airplay.protocol.media.AudioStreamInfo;
import com.github.serezhka.airplay.protocol.media.VideoStreamInfo;
import com.github.serezhka.airplay.protocol.pairing.PairingIdentity;
import com.github.serezhka.airplay.server.Playback;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MediaServerEventLoopDeadlockTest {

    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    void repeatedStartFromSharedWorkerEventLoopsNeverDeadlocks() throws Exception {
        Playback noop = new Playback() {
            @Override public void onVideoFormat(VideoStreamInfo videoStreamInfo) {}
            @Override public void onVideo(byte[] bytes) {}
            @Override public void onVideoSrcDisconnect() {}
            @Override public void onAudioFormat(AudioStreamInfo audioStreamInfo) {}
            @Override public void onAudio(byte[] bytes) {}
            @Override public void onAudioSrcDisconnect() {}
        };
        FairPlaySession session = new FairPlaySession(PairingIdentity.generate());
        AudioControlServer audioControl = new AudioControlServer();
        AudioServer audio = new AudioServer(session);
        audio.compressionType(AudioStreamInfo.CompressionType.AAC_ELD);
        VideoServer video = new VideoServer(session);

        var workerGroup = NettyEventLoops.sharedWorker();
        int iterations = 24;
        try {
            // Submit directly onto sharedWorker() event loops — the exact threads that handle RTSP SETUP.
            // Previously, binding media sockets onto sharedWorker() while waiting inside the same loop
            // deadlocked as soon as round-robin chose the calling event loop.
            for (int i = 0; i < iterations; i++) {
                final int epoch = i + 1;
                CompletableFuture<Void> done = new CompletableFuture<>();
                // Execute one iteration at a time on round-robin sharedWorker() event loops
                // (mirroring sequential RTSP SETUP requests arriving on control event loops).
                workerGroup.next().execute(() -> {
                    try {
                        audioControl.start();
                        assertTrue(audioControl.getPort() > 0);
                        audio.start(noop);
                        assertTrue(audio.getPort() > 0);
                        assertTrue(audio.isRunning());
                        video.start(noop, epoch, () -> epoch);
                        assertTrue(video.getPort() > 0);
                        assertTrue(video.isRunning());

                        audioControl.stop();
                        audio.stop();
                        video.stop();
                        done.complete(null);
                    } catch (Throwable t) {
                        done.completeExceptionally(t);
                    }
                });
                done.get(10, TimeUnit.SECONDS);
            }
            assertFalse(audio.isRunning());
            assertFalse(video.isRunning());
        } finally {
            audioControl.stop();
            audio.stop();
            video.stop();
        }
    }
}
