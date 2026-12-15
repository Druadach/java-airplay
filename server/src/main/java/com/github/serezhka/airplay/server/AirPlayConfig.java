package com.github.serezhka.airplay.server;

import lombok.Data;

@Data
public class AirPlayConfig {
    private String serverName;
    private int width;
    private int height;
    private int fps;
    private boolean hlsEnabled;
    private boolean mdnsLoopback;
    /** System tray menu (cast picker + quit). Bound from {@code airplay.tray-enabled}. */
    private boolean trayEnabled = true;
    /** Fullscreen (default) or a resizable 1280x720 window; toggled at runtime by GStreamer. */
    private boolean fullscreen = true;
}
