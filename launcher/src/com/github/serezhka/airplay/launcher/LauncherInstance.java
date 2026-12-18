package com.github.serezhka.airplay.launcher;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

final class LauncherInstance implements AutoCloseable {
    private final FileChannel channel;
    private final Path signal;
    private final java.util.concurrent.ScheduledExecutorService watcher =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread thread = new Thread(r, "launcher-activation");
                thread.setDaemon(true);
                return thread;
            });

    private LauncherInstance(FileChannel channel, Path signal) {
        this.channel = channel;
        this.signal = signal;
    }

    static LauncherInstance acquire(Path base) throws IOException {
        return acquire(base, 0);
    }

    static LauncherInstance acquire(Path base, long waitMillis) throws IOException {
        Path signal = base.resolve(".launcher-activate");
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0, waitMillis));
        while (true) {
            FileChannel channel = FileChannel.open(base.resolve(".launcher.lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            try {
                if (channel.tryLock() != null) {
                    return new LauncherInstance(channel, signal);
                }
            } catch (OverlappingFileLockException ignored) {
                // Another launcher in the same JVM owns this installation.
            } catch (IOException error) {
                channel.close();
                throw error;
            }
            channel.close();
            if (System.nanoTime() >= deadline) {
                break;
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        try {
            Files.createFile(signal);
        } catch (IOException ignored) {
            // An activation is already pending or the installation directory is read-only.
        }
        return null;
    }

    void listen(Runnable show) {
        watcher.scheduleWithFixedDelay(() -> {
            try {
                if (Files.deleteIfExists(signal)) {
                    show.run();
                }
            } catch (IOException failure) {
                System.err.println(failure.getMessage());
            }
        }, 0, 500, TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() throws IOException {
        watcher.shutdownNow();
        channel.close();
    }
}
