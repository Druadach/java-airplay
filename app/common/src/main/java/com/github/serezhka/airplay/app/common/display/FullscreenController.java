package com.github.serezhka.airplay.app.common.display;

import java.util.function.Consumer;

/** Player that can switch between fullscreen and a windowed picture at runtime. */
public interface FullscreenController {

    record State(boolean available, boolean fullscreen) {}

    boolean isFullscreen();

    default State state() {
        return new State(true, isFullscreen());
    }

    void setFullscreen(boolean fullscreen);

    void addFullscreenListener(Consumer<Boolean> listener);
}
