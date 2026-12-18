package com.github.serezhka.airplay.app.common.lifecycle;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApplicationShutdownTest {

    @Test
    void firstRequestOwnsExitAndKeepsExitCode() throws Exception {
        AtomicBoolean quitStarted = new AtomicBoolean();
        CountDownLatch processExit = new CountDownLatch(1);
        AtomicInteger exitCode = new AtomicInteger(-1);
        AtomicInteger forced = new AtomicInteger();
        AtomicInteger runs = new AtomicInteger();

        Thread worker = ApplicationShutdown.quitAsync(
                quitStarted, "test",
                () -> {
                    runs.incrementAndGet();
                    return 7;
                },
                code -> {
                    exitCode.set(code);
                    processExit.countDown();
                },
                forced::set,
                2_000);
        assertEquals(true, worker != null, "shutdown worker created");
        Thread duplicate = ApplicationShutdown.quitAsync(
                quitStarted, "duplicate", () -> {
                    runs.incrementAndGet();
                    return 0;
                }, code -> { }, forced::set, 2_000);
        assertNull(duplicate, "duplicate request must be ignored");
        assertTrue(processExit.await(2, TimeUnit.SECONDS), "process exit was not requested");
        worker.join(2_000);
        assertEquals(1, runs.get(), "application exit ran more than once");
        assertEquals(7, exitCode.get(), "real exit code lost");
        assertEquals(0, forced.get(), "forced exit count");
        assertTrue(!worker.isDaemon(), "shutdown worker must keep the JVM alive until exit");
    }

    @Test
    void watchdogForcesExitWithTimeoutCode() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch forced = new CountDownLatch(1);
        AtomicInteger forcedCode = new AtomicInteger();

        Thread worker = ApplicationShutdown.quitAsync(
                new AtomicBoolean(), "stuck",
                () -> {
                    entered.countDown();
                    awaitUninterruptibly(release);
                    return 0;
                },
                code -> { },
                code -> {
                    forcedCode.set(code);
                    forced.countDown();
                },
                150);
        assertTrue(entered.await(2, TimeUnit.SECONDS), "application exit did not start");
        assertTrue(forced.await(2, TimeUnit.SECONDS), "watchdog did not force exit");
        assertEquals(124, forcedCode.get(), "forced exit code marks the timeout");
        release.countDown();
        worker.join(2_000);
    }

    @Test
    void failedApplicationExitStillRequestsProcessExit() throws Exception {
        CountDownLatch processExit = new CountDownLatch(1);
        AtomicInteger exitCode = new AtomicInteger();
        AtomicInteger forced = new AtomicInteger();
        ApplicationShutdown.quitAsync(
                new AtomicBoolean(), "failure",
                () -> {
                    throw new IllegalStateException("spring shutdown failed");
                },
                code -> {
                    exitCode.set(code);
                    processExit.countDown();
                },
                forced::set, 1_000);
        assertTrue(processExit.await(2, TimeUnit.SECONDS), "process exit was not requested after failure");
        assertEquals(1, exitCode.get(), "failure exit code");
        assertEquals(0, forced.get(), "forced exit count");
    }

    private static void awaitUninterruptibly(CountDownLatch latch) {
        boolean interrupted = false;
        while (true) {
            try {
                latch.await();
                break;
            } catch (InterruptedException exception) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
