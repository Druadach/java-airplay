package com.github.serezhka.airplay.app.common.display;

import java.util.function.Consumer;

/** Player that can switch between fullscreen and a windowed picture at runtime. */
public interface FullscreenController {

    boolean isFullscreen();

    void setFullscreen(boolean fullscreen);

    void addFullscreenListener(Consumer<Boolean> listener);
}
