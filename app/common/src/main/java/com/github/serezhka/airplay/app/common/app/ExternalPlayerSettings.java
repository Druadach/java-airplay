package com.github.serezhka.airplay.app.common.app;

import org.springframework.boot.origin.OriginLookup;
import org.springframework.boot.origin.TextResourceOrigin;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MapPropertySource;

import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

/** Keep command-line and profile precedence while reading user-edited settings as UTF-8. */
final class ExternalPlayerSettings implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    @Override
    public void initialize(ConfigurableApplicationContext context) {
        var sources = context.getEnvironment().getPropertySources();
        for (var source : sources) {
            if (!(source instanceof EnumerablePropertySource<?> properties)) {
                continue;
            }
            for (String name : properties.getPropertyNames()) {
                if (!(OriginLookup.getOrigin(source, name) instanceof TextResourceOrigin origin)) {
                    break;
                }
                var resource = origin.getResource();
                if (resource.isFile() && "application.properties".equals(resource.getFilename())) {
                    try {
                        Map<String, Object> overrides = read(resource.getContentAsString(StandardCharsets.UTF_8));
                        sources.addBefore(source.getName(), new MapPropertySource("player " + source.getName(), overrides));
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                }
                break;
            }
        }
    }

    private static Map<String, Object> read(String text) throws IOException {
        Properties settings = new Properties();
        settings.load(new StringReader(text.startsWith("\uFEFF") ? text.substring(1) : text));
        Map<String, Object> result = new LinkedHashMap<>();
        Map.of("airplay.server-name", "airplay.serverName",
                "airplay.fullscreen", "player.gstreamer.fullscreen",
                "airplay.tray-enabled", "player.tray.enabled").forEach((key, legacy) -> {
            String value = settings.getProperty(key, settings.getProperty(legacy));
            if (value != null) {
                String stripped = value.strip();
                if (!"airplay.server-name".equals(key)) {
                    stripped = normalizeBoolean(stripped);
                }
                result.put(key, stripped);
            }
        });
        return result;
    }

    private static String normalizeBoolean(String value) {
        return switch (value.toLowerCase(java.util.Locale.ROOT)) {
            case "true", "on", "yes", "1" -> "true";
            case "false", "off", "no", "0" -> "false";
            default -> value;
        };
    }
}
