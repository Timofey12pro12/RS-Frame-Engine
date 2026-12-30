package com.rs.frameengine;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

import net.fabricmc.loader.api.FabricLoader;

/** Small dependency-free client configuration persisted in config/rs-frame-engine.properties. */
public final class EngineConfig {
    public enum Position { TOP_LEFT, TOP_CENTER, TOP_RIGHT, CENTER, BOTTOM_LEFT, BOTTOM_CENTER, BOTTOM_RIGHT }
    public enum RenderProfile { AUTO, HELIO_MALI, ADRENO }

    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("rs-frame-engine.properties");
    private static boolean overlayEnabled = true;
    private static boolean compactHud = false;
    private static boolean showRealFps = true;
    private static boolean showGeneratedFps = true;
    private static boolean showTotalFps = true;
    private static boolean frameCaptureEnabled = false;
    private static boolean frameGenerationEnabled = true;
    private static boolean frameSmoothingEnabled = true;
    private static RenderProfile renderProfile = RenderProfile.AUTO;
    private static int smoothingStrength = 25;
    private static int smoothingFactorTenths = 20;
    // Stored in tenths so 1.5x and 2.5x are represented without floating-point config drift.
    private static int outputFactorTenths = 15;
    private static int scalePercent = 100;
    private static int opacityPercent = 85;
    private static int positionX = 8;
    private static int positionY = 8;
    private static Position position = Position.TOP_LEFT;

    private EngineConfig() {}

    public static void load() {
        if (!Files.exists(FILE)) return;
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(FILE)) {
            p.load(in);
            overlayEnabled = Boolean.parseBoolean(p.getProperty("overlay.enabled", "true"));
            compactHud = Boolean.parseBoolean(p.getProperty("overlay.compact", "false"));
            showRealFps = Boolean.parseBoolean(p.getProperty("overlay.show_real_fps", "true"));
            showGeneratedFps = Boolean.parseBoolean(p.getProperty("overlay.show_generated_fps", "true"));
            showTotalFps = Boolean.parseBoolean(p.getProperty("overlay.show_total_fps", "true"));
            frameCaptureEnabled = Boolean.parseBoolean(p.getProperty("capture.enabled", "false"));
            frameGenerationEnabled = Boolean.parseBoolean(p.getProperty("framegen.enabled", "true"));
            frameSmoothingEnabled = Boolean.parseBoolean(p.getProperty("framegen.smoothing", "true"));
            smoothingStrength = clamp(Integer.parseInt(p.getProperty("framegen.smoothing_strength", "25")), 0, 100);
            smoothingFactorTenths = normalizeSmoothingFactor(Integer.parseInt(p.getProperty("framegen.smoothing_factor_tenths", "25")));
            outputFactorTenths = normalizeOutputFactor(Integer.parseInt(p.getProperty("framegen.output_factor_tenths", "15")));
            try { renderProfile = RenderProfile.valueOf(p.getProperty("framegen.profile", "AUTO")); }
            catch (IllegalArgumentException ignored) { renderProfile = RenderProfile.AUTO; }
            scalePercent = clamp(Integer.parseInt(p.getProperty("overlay.scale", "100")), 75, 150);
            opacityPercent = clamp(Integer.parseInt(p.getProperty("overlay.opacity", "85")), 30, 100);
            try { position = Position.valueOf(p.getProperty("overlay.position", "TOP_LEFT")); }
            catch (IllegalArgumentException ignored) { position = Position.TOP_LEFT; }
            positionX = clamp(Integer.parseInt(p.getProperty("overlay.x", Integer.toString(defaultX(position)))), 0, 100);
            positionY = clamp(Integer.parseInt(p.getProperty("overlay.y", Integer.toString(defaultY(position)))), 0, 100);
        } catch (IOException | NumberFormatException e) {
            RSFrameEngineClient.LOGGER.warn("Could not read RS Frame Engine config", e);
        }
    }

    public static void save() {
        Properties p = new Properties();
        p.setProperty("overlay.enabled", Boolean.toString(overlayEnabled));
        p.setProperty("overlay.compact", Boolean.toString(compactHud));
        p.setProperty("overlay.show_real_fps", Boolean.toString(showRealFps));
        p.setProperty("overlay.show_generated_fps", Boolean.toString(showGeneratedFps));
        p.setProperty("overlay.show_total_fps", Boolean.toString(showTotalFps));
        p.setProperty("capture.enabled", Boolean.toString(frameCaptureEnabled));
        p.setProperty("framegen.enabled", Boolean.toString(frameGenerationEnabled));
        p.setProperty("framegen.smoothing", Boolean.toString(frameSmoothingEnabled));
        p.setProperty("framegen.smoothing_strength", Integer.toString(smoothingStrength));
        p.setProperty("framegen.smoothing_factor_tenths", Integer.toString(smoothingFactorTenths));
        p.setProperty("framegen.output_factor_tenths", Integer.toString(outputFactorTenths));
        p.setProperty("framegen.profile", renderProfile.name());
        p.setProperty("overlay.scale", Integer.toString(scalePercent));
        p.setProperty("overlay.opacity", Integer.toString(opacityPercent));
        p.setProperty("overlay.position", position.name());
        p.setProperty("overlay.x", Integer.toString(positionX));
        p.setProperty("overlay.y", Integer.toString(positionY));
        Path temporary = FILE.resolveSibling(FILE.getFileName().toString() + ".tmp");
        try {
            Files.createDirectories(FILE.getParent());
            try (OutputStream out = Files.newOutputStream(temporary)) {
                p.store(out, "RS Frame Engine settings");
            }
            try {
                Files.move(temporary, FILE, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, FILE, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            try { Files.deleteIfExists(temporary); }
            catch (IOException cleanupError) {
                e.addSuppressed(cleanupError);
            }
            RSFrameEngineClient.LOGGER.warn("Could not save RS Frame Engine config atomically", e);
        }
    }

    public static boolean isOverlayEnabled() { return overlayEnabled; }
    public static boolean isCompactHud() { return compactHud; }
    public static boolean isShowRealFps() { return showRealFps; }
    public static boolean isShowGeneratedFps() { return showGeneratedFps; }
    public static boolean isShowTotalFps() { return showTotalFps; }
    public static boolean isFrameCaptureEnabled() { return frameCaptureEnabled; }
    public static boolean isFrameGenerationEnabled() { return frameGenerationEnabled; }
    public static void setFrameGenerationEnabled(boolean value) { frameGenerationEnabled = value; save(); }
    public static boolean isFrameSmoothingEnabled() { return frameSmoothingEnabled; }
    public static void setFrameSmoothingEnabled(boolean value) { frameSmoothingEnabled = value; save(); }
    public static int getSmoothingStrength() { return smoothingStrength; }
    public static double getSmoothingFactor() { return smoothingFactorTenths / 10.0; }
    public static void setSmoothingFactorTenths(int value) {
        if (normalizeSmoothingFactor(value) == value && smoothingFactorTenths != value) {
            smoothingFactorTenths = value;
            save();
        }
    }
    private static int normalizeSmoothingFactor(int value) {
        return switch (value) {
            case 15, 20, 30, 40 -> value;
            default -> 25;
        };
    }
    public static void changeSmoothingStrength(int delta) { smoothingStrength = clamp(smoothingStrength + delta, 0, 100); save(); }
    /** Cycles through clearly selectable filter levels, including a true zero-strength setting. */
    public static void cycleSmoothingStrength() {
        int[] values = {0, 25, 50, 75, 100};
        int next = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i] == smoothingStrength) { next = (i + 1) % values.length; break; }
            if (values[i] > smoothingStrength) { next = i; break; }
        }
        smoothingStrength = values[next];
        save();
    }
    public static RenderProfile getRenderProfile() { return renderProfile; }
    public static double getOutputFactor() { return outputFactorTenths / 10.0; }
    public static void setOutputFactorTenths(int value) {
        int normalized = normalizeOutputFactor(value);
        if (normalized != value) return;
        if (outputFactorTenths != value) {
            outputFactorTenths = value;
            save();
        }
    }
    public static void cycleOutputFactor() {
        int[] values = {15, 20, 25, 30, 40, 50, 60, 80, 100};
        int next = 0;
        for (int i = 0; i < values.length; i++) {
            if (values[i] == outputFactorTenths) { next = (i + 1) % values.length; break; }
        }
        outputFactorTenths = values[next];
        save();
    }
    private static int normalizeOutputFactor(int value) {
        int[] values = {15, 20, 25, 30, 40, 50, 60, 80, 100};
        for (int allowed : values) if (allowed == value) return value;
        return 30;
    }
    public static void nextRenderProfile() {
        RenderProfile[] profiles = RenderProfile.values();
        renderProfile = profiles[(renderProfile.ordinal() + 1) % profiles.length];
        save();
    }
    public static void setFrameCaptureEnabled(boolean value) { frameCaptureEnabled = value; save(); }
    public static void setCompactHud(boolean value) { compactHud = value; save(); }
    public static void setShowRealFps(boolean value) { showRealFps = value; save(); }
    public static void setShowGeneratedFps(boolean value) { showGeneratedFps = value; save(); }
    public static void setShowTotalFps(boolean value) { showTotalFps = value; save(); }
    public static void setOverlayEnabled(boolean value) { overlayEnabled = value; save(); }

    public static int getScalePercent() { return scalePercent; }
    public static void changeScale(int delta) { scalePercent = clamp(scalePercent + delta, 75, 150); save(); }

    public static int getOpacityPercent() { return opacityPercent; }
    public static void changeOpacity(int delta) { opacityPercent = clamp(opacityPercent + delta, 30, 100); save(); }

    public static Position getPosition() { return position; }

    /** Move the overlay by a percentage of the currently available screen travel. */
    public static void movePosition(int dx, int dy) {
        positionX = clamp(positionX + dx, 0, 100);
        positionY = clamp(positionY + dy, 0, 100);
        save();
    }

    public static void centerPosition() {
        positionX = 50;
        positionY = 50;
        save();
    }

    public static int getPositionX() { return positionX; }
    public static int getPositionY() { return positionY; }

    /** Set normalized overlay coordinates; call save() when an interactive move ends. */
    public static void setPositionPercent(int x, int y) {
        positionX = clamp(x, 0, 100);
        positionY = clamp(y, 0, 100);
    }

    public static void nextPosition() {
        position = Position.values()[(position.ordinal() + 1) % Position.values().length];
        positionX = defaultX(position);
        positionY = defaultY(position);
        save();
    }

    private static int defaultX(Position value) {
        return switch (value) {
            case TOP_CENTER, CENTER, BOTTOM_CENTER -> 50;
            case TOP_RIGHT, BOTTOM_RIGHT -> 100;
            default -> 0;
        };
    }

    private static int defaultY(Position value) {
        return switch (value) {
            case CENTER -> 50;
            case BOTTOM_LEFT, BOTTOM_CENTER, BOTTOM_RIGHT -> 100;
            default -> 0;
        };
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
