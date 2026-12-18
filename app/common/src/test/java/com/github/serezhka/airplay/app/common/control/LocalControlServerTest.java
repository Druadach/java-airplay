package com.github.serezhka.airplay.app.common.control;

import com.github.serezhka.airplay.app.common.display.FullscreenController;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalControlServerTest {
    private static final String TOKEN = "test-control-token";

    static {
        // The control server hands display changes to the EDT; headless keeps this test
        // independent of a native toolkit in CI containers without libawt_xawt.
        System.setProperty("java.awt.headless", "true");
    }

    @Test
    void statusAuthValidationAndQuit() throws Exception {
        FakeController controller = new FakeController();
        CountDownLatch quit = new CountDownLatch(1);
        try (LocalControlServer server = new LocalControlServer(0, TOKEN, controller, quit::countDown)) {
            server.start();
            int port = server.getPort();
            assertTrue(port > 0, "ephemeral control port");

            assertEquals("ERR\tAUTH", send(port, "wrong\tSTATUS"), "invalid token");
            assertEquals(
                    "OK\tSTATUS\tRUNNING\ttrue\tFULLSCREEN_AVAILABLE\ttrue\tFULLSCREEN\tfalse",
                    send(port, TOKEN + "\tSTATUS"), "initial status");
            assertEquals("ERR\tVALUE", send(port, TOKEN + "\tFULLSCREEN\t1"), "invalid value");
            assertEquals("ERR\tCOMMAND", send(port, TOKEN + "\t" + "X".repeat(600)),
                    "oversized request");
            assertEquals("OK\tFULLSCREEN\ttrue",
                    send(port, TOKEN + "\tFULLSCREEN\ttrue"), "enable fullscreen");
            assertTrue(controller.isFullscreen(), "controller state did not change");
            assertEquals("OK\tFULLSCREEN\tfalse",
                    send(port, TOKEN + "\tFULLSCREEN\tfalse"), "disable fullscreen");
            assertEquals("OK\tQUIT", send(port, TOKEN + "\tQUIT"), "quit response");
            assertTrue(quit.await(2, TimeUnit.SECONDS), "quit action was not invoked");
        }

        try (LocalControlServer server = new LocalControlServer(0, TOKEN, null, () -> { })) {
            server.start();
            assertEquals("ERR\tUNAVAILABLE",
                    send(server.getPort(), TOKEN + "\tFULLSCREEN\ttrue"),
                    "player without fullscreen control");
            assertEquals(
                    "OK\tSTATUS\tRUNNING\ttrue\tFULLSCREEN_AVAILABLE\tfalse\tFULLSCREEN\tfalse",
                    send(server.getPort(), TOKEN + "\tSTATUS"), "unavailable status");
        }
    }

    @Test
    void idleClientIsClosedAndRestartReusesTheControlServer() throws Exception {
        LocalControlServer server = new LocalControlServer(0, TOKEN, null, () -> { });
        try {
            server.start();
            try (Socket idleClient = new Socket(InetAddress.getByName("127.0.0.1"), server.getPort())) {
                idleClient.getOutputStream().write(TOKEN.getBytes(StandardCharsets.UTF_8));
                idleClient.getOutputStream().flush();
                Thread.sleep(100);

                long started = System.nanoTime();
                java.util.concurrent.atomic.AtomicBoolean stopped = new java.util.concurrent.atomic.AtomicBoolean();
                server.stop(() -> stopped.set(true));
                long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                assertTrue(elapsedMillis < 1_500, "closing an idle client took " + elapsedMillis + " ms");
                assertTrue(stopped.get(), "stop callback was not invoked");
                idleClient.setSoTimeout(1_000);
                try {
                    assertTrue(idleClient.getInputStream().read() == -1, "idle client was not closed");
                } catch (java.net.SocketException expected) {
                    // A reset also proves the client was closed.
                }
                server.start();
                assertEquals("OK\tSTATUS\tRUNNING\ttrue\tFULLSCREEN_AVAILABLE\tfalse\tFULLSCREEN\tfalse",
                        send(server.getPort(), TOKEN + "\tSTATUS"), "status after restart");
            }
        } finally {
            server.close();
        }
    }

    @Test
    void slowDisplayChangeTimesOutWithoutBlockingStatus() throws Exception {
        FakeController controller = new FakeController();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        controller.blockChange = () -> {
            entered.countDown();
            awaitUninterruptibly(release);
        };
        try (LocalControlServer server = new LocalControlServer(0, TOKEN, controller, () -> { })) {
            server.start();
            int port = server.getPort();
            java.util.concurrent.ExecutorService client = java.util.concurrent.Executors.newSingleThreadExecutor();
            try {
                var slow = client.submit(() -> send(port, TOKEN + "\tFULLSCREEN\ttrue"));
                assertTrue(entered.await(2, TimeUnit.SECONDS), "display change did not start");
                long started = System.nanoTime();
                assertEquals(
                        "OK\tSTATUS\tRUNNING\ttrue\tFULLSCREEN_AVAILABLE\ttrue\tFULLSCREEN\tfalse",
                        send(port, TOKEN + "\tSTATUS"), "status while display thread is blocked");
                long statusMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                assertTrue(statusMillis < 1_500, "status waited for the blocked display change: " + statusMillis);

                String timedOut = slow.get(4, TimeUnit.SECONDS);
                assertEquals("ERR\tTIMEOUT", timedOut, "slow display command result");
                release.countDown();
                assertEquals(
                        "OK\tSTATUS\tRUNNING\ttrue\tFULLSCREEN_AVAILABLE\ttrue\tFULLSCREEN\ttrue",
                        waitForStatus(port, true), "completed display change is visible in STATUS");
            } finally {
                release.countDown();
                client.shutdownNow();
            }
        }
    }

    private static String waitForStatus(int port, boolean fullscreen) throws Exception {
        String expected = "OK\tSTATUS\tRUNNING\ttrue\tFULLSCREEN_AVAILABLE\ttrue\tFULLSCREEN\t" + fullscreen;
        long deadline = System.nanoTime() + 2_000_000_000L;
        String last;
        do {
            last = send(port, TOKEN + "\tSTATUS");
            if (expected.equals(last)) {
                return last;
            }
            Thread.sleep(50);
        } while (System.nanoTime() < deadline);
        return last;
    }

    private static String send(int port, String request) throws Exception {
        try (Socket socket = new Socket(InetAddress.getByName("127.0.0.1"), port);
             BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                     socket.getOutputStream(), StandardCharsets.UTF_8));
             BufferedReader reader = new BufferedReader(new InputStreamReader(
                     socket.getInputStream(), StandardCharsets.UTF_8))) {
            socket.setSoTimeout(5_000);
            writer.write(request);
            writer.newLine();
            writer.flush();
            String line = reader.readLine();
            assertNotNull(line, "missing control response");
            return line;
        }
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

    private static final class FakeController implements FullscreenController {
        private final List<Consumer<Boolean>> listeners = new ArrayList<>();
        private final AtomicInteger changes = new AtomicInteger();
        private volatile FullscreenController.State state = new FullscreenController.State(true, false);
        private volatile Runnable blockChange;

        @Override
        public boolean isFullscreen() {
            return state.fullscreen();
        }

        @Override
        public FullscreenController.State state() {
            return state;
        }

        @Override
        public void setFullscreen(boolean fullscreen) {
            Runnable blocker = blockChange;
            if (blocker != null) {
                blocker.run();
            }
            state = new FullscreenController.State(state.available(), fullscreen);
            changes.incrementAndGet();
            for (Consumer<Boolean> listener : listeners) {
                listener.accept(fullscreen);
            }
        }

        @Override
        public void addFullscreenListener(Consumer<Boolean> listener) {
            listeners.add(listener);
            listener.accept(state.fullscreen());
        }
    }
}
