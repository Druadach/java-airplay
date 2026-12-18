package com.github.serezhka.airplay.app.gstreamer.app;

import com.github.serezhka.airplay.app.common.app.PlaybackFactory;
import com.github.serezhka.airplay.app.common.dump.DumpConfig;
import com.github.serezhka.airplay.app.common.lifecycle.ApplicationShutdown;
import com.github.serezhka.airplay.app.gstreamer.display.GstFullscreenWindow;
import org.springframework.context.annotation.Primary;
import com.github.serezhka.airplay.app.gstreamer.GstPlayer;
import com.github.serezhka.airplay.server.AirPlayConfig;
import com.github.serezhka.airplay.server.Playback;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class GstreamerPlaybackConfig {

    @Bean
    public GstPlayer fullscreenController(AirPlayConfig config, ApplicationShutdown shutdown) {
        GstFullscreenWindow.setCloseAction(() -> shutdown.request("player window close button"));
        return new GstPlayer(config.getFps(), config.isFullscreen());
    }

    @Primary
    @Bean
    public Playback playback(GstPlayer controller, DumpConfig dumpConfig) {
        return PlaybackFactory.withDump(controller, dumpConfig);
    }

    @jakarta.annotation.PreDestroy
    void closeDisplay() {
        try {
            GstFullscreenWindow.close();
        } catch (RuntimeException ignored) {
            // Do not block remaining Spring bean teardown if EDT is unavailable.
        }
    }
}
