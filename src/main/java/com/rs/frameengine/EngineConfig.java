package com.rs.frameengine;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import net.fabricmc.loader.api.FabricLoader;

/** Small dependency-free client configuration persisted in config/rs-frame-engine.properties. */
public final class EngineConfig {
    public enum Position { TOP_LEFT, TOP_CENTER, TOP_RIGHT, CENTER, BOTTOM_LEFT, BOTTOM_CENTER, BOTTOM_RIGHT }

    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("rs-frame-engine.properties");
    private static boolean overlayEnabled = true;
    private static int scalePercent = 100;
    private static Position position = Position.TOP_LEFT;

    private EngineConfig() {}

    public static void load() {
        if (!Files.exists(FILE)) return;
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(FILE)) {
            p.load(in);
            overlayEnabled = Boolean.parseBoolean(p.getProperty("overlay.enabled", "true"));
            scalePercent = clamp(Integer.parseInt(p.getProperty("overlay.scale", "100")), 75, 150);
            try { position = Position.valueOf(p.getProperty("overlay.position", "TOP_LEFT")); }
            catch (IllegalArgumentException ignored) { position = Position.TOP_LEFT; }
        } catch (IOException | NumberFormatException e) {
            RSFrameEngineClient.LOGGER.warn("Could not read RS Frame Engine config", e);
        }
    }

    public static void save() {
        Properties p = new Properties();
        p.setProperty("overlay.enabled", Boolean.toString(overlayEnabled));
        p.setProperty("overlay.scale", Integer.toString(scalePercent));
        p.setProperty("overlay.position", position.name());
        try {
            Files.createDirectories(FILE.getParent());
            try (OutputStream out = Files.newOutputStream(FILE)) {
                p.store(out, "RS Frame Engine settings");
            }
        } catch (IOException e) {
            RSFrameEngineClient.LOGGER.warn("Could not save RS Frame Engine config", e);
        }
    }

    public static boolean isOverlayEnabled() { return overlayEnabled; }
    public static void setOverlayEnabled(boolean value) { overlayEnabled = value; save(); }
    public static int getScalePercent() { return scalePercent; }
    public static void changeScale(int delta) { scalePercent = clamp(scalePercent + delta, 75, 150); save(); }
    public static Position getPosition() { return position; }
    public static void nextPosition() { position = Position.values()[(position.ordinal() + 1) % Position.values().length]; save(); }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
