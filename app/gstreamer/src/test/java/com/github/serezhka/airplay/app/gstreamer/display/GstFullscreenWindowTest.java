package com.github.serezhka.airplay.app.gstreamer.display;

import com.sun.jna.Native;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.JFrame;
import java.awt.Canvas;
import java.awt.Color;
import java.awt.GraphicsEnvironment;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GstFullscreenWindowTest {

    @BeforeEach
    void requireDisplay() {
        Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(), "needs a real display");
        GstFullscreenWindow.close();
        GstFullscreenWindow.setFullscreen(false);
    }

    @AfterEach
    void closeWindow() {
        if (!GraphicsEnvironment.isHeadless()) {
            GstFullscreenWindow.close();
        }
    }

    @Test
    void modeSwitchKeepsCanvasPeerAndSingleFrame() throws Exception {
        JFrame host = GstFullscreenWindow.host();
        assertFalse(host.isShowing(), "frame is not revealed before a picture is mounted");
        Canvas canvas = canvas();
        GstFullscreenWindow.placeFront(canvas);

        assertTrue(host.isShowing(), "frame shown with first picture");
        assertEquals(1, GstFullscreenWindow.visibleWindowCount(), "only the stage window is visible");
        assertFalse(GstFullscreenWindow.stageFullscreen(), "starts windowed");
        long peer = Native.getComponentID(canvas);
        assertTrue(peer != 0, "canvas native peer exists while visible");

        GstFullscreenWindow.setFullscreen(true);
        assertTrue(GstFullscreenWindow.isFullscreen(), "fullscreen state committed");
        assertTrue(waitForStageFullscreen(true), "frame covers the screen after switching to fullscreen");
        assertEquals(peer, Native.getComponentID(canvas), "fullscreen must not recreate the canvas peer");
        assertTrue(host.isShowing(), "frame stays visible");
        assertEquals(1, GstFullscreenWindow.visibleWindowCount(), "no second window opened");

        GstFullscreenWindow.setFullscreen(false);
        assertFalse(GstFullscreenWindow.isFullscreen(), "windowed state committed");
        assertTrue(waitForStageFullscreen(false), "frame returns to its windowed bounds");
        assertEquals(peer, Native.getComponentID(canvas), "windowed switch must not recreate the canvas peer");
        assertTrue(host.isShowing(), "frame stays visible after switch");
    }

    @Test
    void switchingBeforeShowAndWhileHiddenDoesNotThrow() throws Exception {
        JFrame host = GstFullscreenWindow.host();
        assertFalse(host.isShowing(), "host created hidden");
        GstFullscreenWindow.setFullscreen(true);
        assertTrue(GstFullscreenWindow.isFullscreen(), "pre-show mode preference kept");

        Canvas canvas = canvas();
        GstFullscreenWindow.placeFront(canvas);
        assertTrue(host.isShowing(), "revealed for first picture");
        assertTrue(waitForStageFullscreen(true), "revealed directly fullscreen");

        GstFullscreenWindow.hide(host);
        assertFalse(host.isShowing(), "hidden frame");
        GstFullscreenWindow.setFullscreen(false);
        assertFalse(GstFullscreenWindow.isFullscreen(), "hidden switch accepted");
        long peer = Native.getComponentID(canvas);
        GstFullscreenWindow.placeFront(canvas);
        assertTrue(host.isShowing(), "re-revealed");
        assertTrue(waitForStageFullscreen(false), "hidden switch applied on reveal");
        assertEquals(peer, Native.getComponentID(canvas), "hidden switch keeps the canvas peer");
    }

    @Test
    void overlappingMountAndModeSwitchFinishWithoutDeadlock() throws Exception {
        GstFullscreenWindow.setFullscreen(false);
        JFrame host = GstFullscreenWindow.host();
        Canvas front = canvas();
        Canvas back = canvas();
        GstFullscreenWindow.placeFront(front);

        AtomicInteger notifications = new AtomicInteger();
        GstFullscreenWindow.addListener(value -> notifications.incrementAndGet());
        assertTrue(notifications.get() >= 1, "listener receives initial state");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<?> switching = pool.submit(() -> {
                start.await();
                for (int index = 0; index < 20; index++) {
                    GstFullscreenWindow.setFullscreen(index % 2 == 0);
                }
                return null;
            });
            Future<?> mounting = pool.submit(() -> {
                start.await();
                for (int index = 0; index < 20; index++) {
                    if (index % 2 == 0) {
                        GstFullscreenWindow.cutTo(back);
                    } else {
                        GstFullscreenWindow.placeFront(front);
                    }
                }
                return null;
            });
            start.countDown();
            switching.get(6, TimeUnit.SECONDS);
            mounting.get(6, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertTrue(host.isShowing(), "frame still visible after concurrent commands");
        assertEquals(1, GstFullscreenWindow.visibleWindowCount(), "no stray window after concurrency");
        assertTrue(notifications.get() > 1, "mode changes notify listeners");
        assertTrue(GstFullscreenWindow.state().available(), "window remains controllable");
    }

    @Test
    void availabilitySnapshotIsIndependentOfWindowState() throws Exception {
        GstFullscreenWindow.setAvailable(false);
        assertFalse(GstFullscreenWindow.state().available(), "availability flag");
        GstFullscreenWindow.setAvailable(true);
        assertTrue(GstFullscreenWindow.state().available(), "availability restored");
        AtomicReference<Boolean> last = new AtomicReference<>();
        GstFullscreenWindow.addListener(last::set);
        GstFullscreenWindow.setFullscreen(true);
        assertEquals(Boolean.TRUE, last.get(), "listener sees committed fullscreen value");
    }

    @Test
    void modeSwitchClearsHeldStillFrame() throws Exception {
        GstFullscreenWindow.setFullscreen(true);
        Canvas canvas = canvas();
        GstFullscreenWindow.placeFront(canvas);
        assertTrue(waitForStageFullscreen(true), "starts fullscreen");

        var stillField = GstFullscreenWindow.class.getDeclaredField("still");
        stillField.setAccessible(true);
        var ensureStill = GstFullscreenWindow.class.getDeclaredMethod("ensureStill");
        ensureStill.setAccessible(true);
        GstFullscreenWindow.onEdt(() -> {
            try {
                ensureStill.invoke(null);
                ((Canvas) stillField.get(null)).setVisible(true);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        assertTrue(((Canvas) stillField.get(null)).isVisible(), "still cover armed");

        GstFullscreenWindow.setFullscreen(false);
        assertTrue(waitForStageFullscreen(false), "switched to windowed");
        assertFalse(((Canvas) stillField.get(null)).isVisible(), "mode switch must clear still cover");
    }

    @Test
    void titleBarMaximizeEntersFullscreenAndCloseRunsCallback() throws Exception {
        GstFullscreenWindow.setFullscreen(false);
        Canvas canvas = canvas();
        GstFullscreenWindow.placeFront(canvas);
        assertTrue(waitForStageFullscreen(false), "starts windowed");

        var closed = new AtomicReference<>(Boolean.FALSE);
        GstFullscreenWindow.setCloseAction(() -> closed.set(Boolean.TRUE));

        var titleField = GstFullscreenWindow.class.getDeclaredField("title");
        titleField.setAccessible(true);
        java.awt.Container titleBar = (java.awt.Container) titleField.get(null);
        java.util.List<javax.swing.JButton> buttons = new java.util.ArrayList<>();
        GstFullscreenWindow.onEdt(() -> collectButtons(titleBar, buttons));
        assertEquals(3, buttons.size(), "minimize, fullscreen, and close buttons");
        for (javax.swing.JButton button : buttons) {
            assertEquals(java.awt.Cursor.DEFAULT_CURSOR, button.getCursor().getType(),
                    "title-bar buttons must use default cursor, not move cursor");
        }

        GstFullscreenWindow.onEdt(() -> buttons.get(1).doClick());
        assertTrue(waitForStageFullscreen(true), "maximize button enters fullscreen");

        GstFullscreenWindow.onEdt(() -> buttons.get(2).doClick());
        assertEquals(Boolean.TRUE, closed.get(), "close button runs closeAction");
        assertFalse(GstFullscreenWindow.host().isVisible(), "close button hides window immediately");
        GstFullscreenWindow.placeFront(canvas);
        assertFalse(GstFullscreenWindow.host().isVisible(), "late frames must not re-show a closing window");
    }

    private static void collectButtons(java.awt.Container container, java.util.List<javax.swing.JButton> out) {
        for (java.awt.Component child : container.getComponents()) {
            if (child instanceof javax.swing.JButton button) {
                out.add(button);
            } else if (child instanceof java.awt.Container nested) {
                collectButtons(nested, out);
            }
        }
    }

    private static Canvas canvas() {
        Canvas canvas = new Canvas();
        canvas.setBackground(Color.BLACK);
        return canvas;
    }

    private static boolean waitForStageFullscreen(boolean expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (System.nanoTime() < deadline) {
            if (GstFullscreenWindow.stageFullscreen() == expected) {
                return true;
            }
            Thread.sleep(50);
        }
        return GstFullscreenWindow.stageFullscreen() == expected;
    }
}
