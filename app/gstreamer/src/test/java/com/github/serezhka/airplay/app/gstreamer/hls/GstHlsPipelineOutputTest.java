package com.github.serezhka.airplay.app.gstreamer.hls;

import com.github.serezhka.airplay.app.gstreamer.display.GstFullscreenWindow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.JFrame;
import java.awt.Canvas;
import java.awt.Color;
import java.awt.GraphicsEnvironment;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GstHlsPipelineOutputTest {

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
    void callsForRetiredGenerationsDoNotBindNewSinks() throws Exception {
        GstHlsPipeline pipeline = new GstHlsPipeline();
        Field generationField = GstHlsPipeline.class.getDeclaredField("pipelineGeneration");
        generationField.setAccessible(true);
        pipeline.setMirrorAvailable(false);

        JFrame host = GstFullscreenWindow.host();
        Canvas canvas = new Canvas();
        canvas.setBackground(Color.BLACK);
        GstFullscreenWindow.placeFront(canvas);
        assertTrue(host.isShowing(), "shared stage is visible");

        int previous = 0;
        for (int generation = 1; generation <= 50; generation++) {
            generationField.setInt(pipeline, generation);
            AtomicInteger binds = new AtomicInteger();
            AtomicLong lastHandle = new AtomicLong();
            var output = new GstHlsPipeline.Output(generation, canvas, handle -> {
                binds.incrementAndGet();
                lastHandle.set(handle);
            });
            pipeline.registerOutput(output);
            assertTrue(GstFullscreenWindow.state().available(), "current output makes control available");

            if (previous > 0) {
                pipeline.bindHlsOverlay(previous);
                assertEquals(0, binds.get(), "stale generation " + previous + " must not bind generation " + generation);
            }
            pipeline.bindHlsOverlay(generation);
            assertEquals(1, binds.get(), "current output binds exactly once");
            assertTrue(lastHandle.get() != 0, "native canvas handle bound");
            pipeline.bindHlsOverlay(generation - 1);
            assertEquals(1, binds.get(), "older generation stays ignored");

            pipeline.retireOutput(output);
            assertFalse(GstFullscreenWindow.state().available(), "retiring HLS output restores mirror capability");
            assertEquals(null, canvas.getParent(), "retired canvas unmounted from the shared stage");
            previous = generation;
            GstFullscreenWindow.placeFront(canvas);
        }
    }
}
