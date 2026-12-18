package com.github.serezhka.airplay.app.common.app;

import com.github.serezhka.airplay.server.AirPlayConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ExternalPlayerSettingsTest {
    @Configuration
    static class Minimal {}

    @Test
    void rawAndEscapedNamesAndLegacyKeys(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("application.properties");
        for (String name : new String[]{"客厅📺\\\\TV", "\\u5BA2\\u5385\\uD83D\\uDCFA\\\\TV"}) {
            String legacy = "\uFEFFairplay.serverName=" + name
                    + "\nplayer.gstreamer.fullscreen=false\nplayer.tray.enabled=false\n";
            Files.writeString(file, legacy);
            AirPlayConfig config = load(file);
            assertEquals("客厅📺\\TV", config.getServerName());
            assertFalse(config.isFullscreen());
            assertFalse(config.isTrayEnabled());
            assertEquals(legacy, Files.readString(file));
            Files.writeString(file, legacy + "airplay.server-name=新\nairplay.fullscreen=on\nairplay.tray-enabled=yes\n");
            try (var context = new SpringApplicationBuilder(Minimal.class).web(WebApplicationType.NONE)
                    .headless(false).initializers(new ExternalPlayerSettings())
                    .run("--spring.config.additional-location=" + file.toUri())) {
                config = Binder.get(context.getEnvironment()).bind("airplay", AirPlayConfig.class).get();
                assertEquals("新", config.getServerName());
                assertTrue(config.isFullscreen());
                assertTrue(config.isTrayEnabled());
                assertEquals("true", context.getEnvironment().getProperty("airplay.tray-enabled"));
                assertEquals("true", context.getEnvironment().getProperty("airplay.fullscreen"));
            }
        }
    }

    private AirPlayConfig load(Path file) {
        try (var context = new SpringApplicationBuilder(Minimal.class).web(WebApplicationType.NONE)
                .headless(false).initializers(new ExternalPlayerSettings())
                .run("--spring.config.additional-location=" + file.toUri())) {
            return Binder.get(context.getEnvironment()).bind("airplay", AirPlayConfig.class).get();
        }
    }
}
