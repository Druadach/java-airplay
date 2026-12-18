package com.github.serezhka.airplay.launcher;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

final class ConfigStore {
    /** Old fork keys replaced by the upstream property names. */
    private static final Map<String, String> LEGACY_ALIASES = Map.of(
            "airplay.serverName", "airplay.server-name",
            "player.tray.enabled", "airplay.tray-enabled",
            "player.gstreamer.fullscreen", "airplay.fullscreen");

    private final Path path;

    ConfigStore(Path path) {
        this.path = path.toAbsolutePath().normalize();
    }

    Path path() {
        return path;
    }

    LauncherSettings load() throws IOException {
        LauncherSettings defaults = LauncherSettings.defaults();
        Properties properties = loadProperties();
        if (properties.isEmpty()) {
            return defaults;
        }
        return new LauncherSettings(
                properties.getProperty("airplay.server-name",
                        properties.getProperty("airplay.serverName", defaults.serverName())),
                legacyPort(properties, defaults.airtunesPort()),
                integer(properties, "airplay.width", defaults.width()),
                integer(properties, "airplay.height", defaults.height()),
                integer(properties, "airplay.fps", defaults.fps()),
                playerImplementation(properties.getProperty("player.implementation"),
                        defaults.playerImplementation()),
                bool(properties, "airplay.fullscreen", defaults.startFullscreen()),
                bool(properties, "launcher.autoStart.enabled", defaults.autoStartEnabled()),
                bool(properties, "launcher.autoStart.runService", defaults.autoRunService()),
                bool(properties, "launcher.startMinimized", defaults.startMinimized()),
                bool(properties, "launcher.closeToTray", defaults.closeToTray()),
                UiLanguage.fromCode(properties.getProperty("launcher.language")));
    }

    UiLanguage loadLanguage() throws IOException {
        return UiLanguage.fromCode(loadProperties().getProperty("launcher.language"));
    }

    void save(LauncherSettings settings) throws IOException {
        saveSettings(settings, true);
    }

    void saveGuiSettings(LauncherSettings settings) throws IOException {
        saveSettings(settings, false);
    }

    private void saveSettings(LauncherSettings settings, boolean includePort) throws IOException {
        Map<String, String> values = settingsValues(settings, includePort);
        Properties properties = loadProperties();
        if (properties.containsKey("airplay.tray-enabled")) {
            values.put("airplay.tray-enabled", Boolean.toString(bool(properties, "airplay.tray-enabled", true)));
        }
        update(values);
    }

    private static Map<String, String> settingsValues(
            LauncherSettings settings,
            boolean includePort) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("airplay.server-name", settings.serverName());
        if (includePort) {
            values.put("airplay.airtunesPort", Integer.toString(settings.airtunesPort()));
        }
        values.put("airplay.width", Integer.toString(settings.width()));
        values.put("airplay.height", Integer.toString(settings.height()));
        values.put("airplay.fps", Integer.toString(settings.fps()));
        values.put("player.implementation", settings.playerImplementation());
        values.put("airplay.fullscreen", Boolean.toString(settings.startFullscreen()));
        values.put("launcher.autoStart.enabled", Boolean.toString(settings.autoStartEnabled()));
        values.put("launcher.autoStart.runService", Boolean.toString(settings.autoRunService()));
        values.put("launcher.startMinimized", Boolean.toString(settings.startMinimized()));
        values.put("launcher.closeToTray", Boolean.toString(settings.closeToTray()));
        values.put("launcher.language", settings.language().code());
        return values;
    }

    void saveLanguage(UiLanguage language) throws IOException {
        update(Map.of("launcher.language", language.code()));
    }

    private void update(Map<String, String> values) throws IOException {
        List<String> source = new ArrayList<>(Files.exists(path)
                ? Files.readAllLines(path, StandardCharsets.UTF_8)
                : List.of("# Java AirPlay Server configuration"));
        if (!source.isEmpty() && source.get(0).startsWith("\uFEFF")) {
            source.set(0, source.get(0).substring(1));
        }
        List<String> output = new ArrayList<>(source.size() + values.size() + 1);
        Map<String, Boolean> written = new LinkedHashMap<>();
        for (String key : values.keySet()) {
            written.put(key, false);
        }

        for (String line : source) {
            String key = propertyKey(line);
            String alias = LEGACY_ALIASES.get(key);
            if (alias != null && values.containsKey(alias)) {
                continue;
            }
            if (values.containsKey(key)) {
                if (!written.get(key)) {
                    output.add(key + "=" + escapeValue(values.get(key)));
                    written.put(key, true);
                }
            } else {
                output.add(line);
            }
        }
        if (!output.isEmpty() && !output.get(output.size() - 1).isBlank()) {
            output.add("");
        }
        for (String key : values.keySet()) {
            if (!written.get(key)) {
                output.add(key + "=" + escapeValue(values.get(key)));
            }
        }

        Path parent = path.getParent();
        if (parent == null) {
            throw new LauncherIOException(
                    LauncherMessages.Key.ERROR_CONFIGURATION_NO_PARENT, path);
        }
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, path.getFileName().toString(), ".tmp");
        try {
            Files.write(temporary, output, StandardCharsets.UTF_8);
            try {
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static int integer(Properties properties, String key, int fallback) {
        String value = properties.getProperty(key);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException exception) {
            throw new LauncherInputException(LauncherMessages.Key.CONFIG_INTEGER_REQUIRED, key);
        }
    }

    private Properties loadProperties() throws IOException {
        Properties properties = new Properties();
        if (!Files.exists(path)) {
            return properties;
        }
        String text = Files.readString(path);
        properties.load(new StringReader(text.startsWith("\uFEFF") ? text.substring(1) : text));
        LEGACY_ALIASES.forEach((old, current) -> {
            if (properties.containsKey(old)) {
                properties.putIfAbsent(current, properties.getProperty(old));
            }
        });
        return properties;
    }

    private static int legacyPort(Properties properties, int fallback) {
        try {
            int port = Integer.parseInt(properties.getProperty("airplay.airtunesPort", "").strip());
            return port > 0 && port <= 65535 ? port : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    /** Old vlc / h264-dump settings are no longer supported; fall back to GStreamer. */
    private static String playerImplementation(String value, String fallback) {
        if (value == null || value.strip().equals("vlc") || value.strip().equals("h264-dump")) {
            return fallback;
        }
        return PlayerOption.fromImplementation(value.strip()).implementation();
    }

    private static boolean bool(Properties properties, String key, boolean fallback) {
        String value = properties.getProperty(key);
        if (value == null) {
            return fallback;
        }
        return switch (value.strip().toLowerCase(java.util.Locale.ROOT)) {
            case "true", "on", "yes", "1" -> true;
            case "false", "off", "no", "0" -> false;
            default -> throw new LauncherInputException(LauncherMessages.Key.CONFIG_BOOLEAN_REQUIRED, key);
        };
    }

    private static String propertyKey(String line) {
        String trimmed = line.stripLeading();
        if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) {
            return "";
        }
        int separator = -1;
        boolean escaped = false;
        for (int index = 0; index < trimmed.length(); index++) {
            char character = trimmed.charAt(index);
            if (!escaped && (character == '=' || character == ':' || Character.isWhitespace(character))) {
                separator = index;
                break;
            }
            escaped = !escaped && character == '\\';
            if (character != '\\') {
                escaped = false;
            }
        }
        return (separator < 0 ? trimmed : trimmed.substring(0, separator)).trim();
    }

    private static String escapeValue(String value) {
        StringBuilder escaped = new StringBuilder();
        for (char c : value.toCharArray()) {
            if (c == '\\') {
                escaped.append("\\\\");
            } else if (c < 32 || c > 126) {
                escaped.append("\\u%04X".formatted((int) c));
            } else {
                escaped.append(c);
            }
        }
        return escaped.toString();
    }
}
