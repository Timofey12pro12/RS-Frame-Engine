package com.rs.frameengine.config;

/** In-memory configuration model; persistence/UI will follow in later milestones. */
public final class EngineConfig {
    public enum GenerationMode { OFF, AUTO_1_5_TO_6X, AUTO_5_TO_10X, FIXED }
    public enum SmoothingMode { OFF, X1_5, X2, X3 }

    private boolean overlayEnabled = true;
    private float overlayScale = 1.0f;
    private float overlayX = 0.02f;
    private float overlayY = 0.04f;
    private GenerationMode generationMode = GenerationMode.OFF;
    private int fixedMultiplier = 2;
    private SmoothingMode smoothingMode = SmoothingMode.OFF;
    private boolean adaptiveFramePacing = true;
    private boolean autoBenchmarkEnabled;

    public boolean isOverlayEnabled() { return overlayEnabled; }
    public void setOverlayEnabled(boolean value) { overlayEnabled = value; }
    public float getOverlayScale() { return overlayScale; }
    public void setOverlayScale(float value) { overlayScale = clamp(value, 0.5f, 2.0f); }
    public float getOverlayX() { return overlayX; }
    public void setOverlayX(float value) { overlayX = clamp(value, 0.0f, 1.0f); }
    public float getOverlayY() { return overlayY; }
    public void setOverlayY(float value) { overlayY = clamp(value, 0.0f, 1.0f); }
    public GenerationMode getGenerationMode() { return generationMode; }
    public void setGenerationMode(GenerationMode value) {
        generationMode = value == null ? GenerationMode.OFF : value;
    }
    public int getFixedMultiplier() { return fixedMultiplier; }
    public void setFixedMultiplier(int value) { fixedMultiplier = Math.max(2, Math.min(10, value)); }
    public SmoothingMode getSmoothingMode() { return smoothingMode; }
    public void setSmoothingMode(SmoothingMode value) {
        smoothingMode = value == null ? SmoothingMode.OFF : value;
    }
    public boolean isAdaptiveFramePacing() { return adaptiveFramePacing; }
    public void setAdaptiveFramePacing(boolean value) { adaptiveFramePacing = value; }
    public boolean isAutoBenchmarkEnabled() { return autoBenchmarkEnabled; }
    public void setAutoBenchmarkEnabled(boolean value) { autoBenchmarkEnabled = value; }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
