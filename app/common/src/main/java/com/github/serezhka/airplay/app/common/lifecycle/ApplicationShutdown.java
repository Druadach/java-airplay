package com.github.serezhka.airplay.app.common.lifecycle;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ApplicationContext;

import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

/**
 * Runs the quit sequence off the tray/menu thread and forces process exit when
 * Spring shutdown or cleanup blocks longer than {@link #DEFAULT_TIMEOUT_MILLIS}.
 */
public final class ApplicationShutdown {
    public static final long DEFAULT_TIMEOUT_MILLIS = 5_000;
    private static final Logger log = LoggerFactory.getLogger(ApplicationShutdown.class);

    private final ApplicationContext applicationContext;
    private final AtomicBoolean quitStarted = new AtomicBoolean();

    public ApplicationShutdown(ApplicationContext applicationContext) {
        this.applicationContext = Objects.requireNonNull(applicationContext, "applicationContext");
    }

    public Thread request(String reason) {
        return quitAsync(
                quitStarted,
                reason,
                () -> SpringApplication.exit(applicationContext, () -> 0),
                System::exit,
                code -> Runtime.getRuntime().halt(code),
                DEFAULT_TIMEOUT_MILLIS);
    }

    public static Thread quitAsync(
            AtomicBoolean quitStarted,
            String reason,
            IntSupplier applicationExit,
            IntConsumer processExit,
            IntConsumer forcedExit,
            long timeoutMillis) {
        Objects.requireNonNull(quitStarted, "quitStarted");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(applicationExit, "applicationExit");
        Objects.requireNonNull(processExit, "processExit");
        Objects.requireNonNull(forcedExit, "forcedExit");
        if (timeoutMillis <= 0) {
            throw new IllegalArgumentException("timeoutMillis must be positive");
        }
        if (!quitStarted.compareAndSet(false, true)) {
            return null;
        }

        log.info("Application quit requested by {}", reason);
        long start = System.nanoTime();
        CountDownLatch cleanupStart = new CountDownLatch(1);

        Thread shutdownThread = new Thread(() -> {
            try {
                cleanupStart.await();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }

            int code = 1;
            try {
                code = applicationExit.getAsInt();
            } catch (Throwable exception) {
                log.error("Graceful application shutdown failed", exception);
            }

            try {
                log.info("Spring shutdown finished in {} ms, exit code {}", (System.nanoTime() - start) / 1_000_000, code);
                processExit.accept(code);
            } catch (Throwable exception) {
                log.error("Normal process exit failed; forcing termination", exception);
                forcedExit.accept(1);
            }
        }, "airplay-shutdown");
        shutdownThread.setDaemon(false);

        Thread watchdogThread = new Thread(() -> {
            cleanupStart.countDown();
            try {
                shutdownThread.join(timeoutMillis);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return;
            }

            if (shutdownThread.isAlive()) {
                log.warn("Graceful shutdown exceeded {} ms; forcing termination", timeoutMillis);
                forcedExit.accept(124);
            }
        }, "airplay-shutdown-watchdog");
        watchdogThread.setDaemon(true);

        shutdownThread.start();
        watchdogThread.start();
        return shutdownThread;
    }
}
