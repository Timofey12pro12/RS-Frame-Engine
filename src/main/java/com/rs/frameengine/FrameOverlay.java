package com.rs.frameengine;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

/**
 * Configurable performance HUD. Generated/output counters remain unavailable
 * until a real frame-generation and presentation backend is implemented.
 */
public final class FrameOverlay {
    private static final int BASE_WIDTH = 190;
    private static final int BASE_HEIGHT = 94;

    private FrameOverlay() {}

    public static void render(GuiGraphics graphics) {
        if (!EngineConfig.isOverlayEnabled() || !FrameTelemetry.isInWorld()) return;

        Minecraft client = Minecraft.getInstance();
        int scale = EngineConfig.getScalePercent();
        int width = BASE_WIDTH * scale / 100;
        int height = BASE_HEIGHT * scale / 100;
        int availableX = Math.max(0, client.getWindow().getGuiScaledWidth() - width);
        int availableY = Math.max(0, client.getWindow().getGuiScaledHeight() - height);
        int left = availableX * EngineConfig.getPositionX() / 100;
        int top = availableY * EngineConfig.getPositionY() / 100;

        int opacity = EngineConfig.getOpacityPercent();
        int backgroundAlpha = 0xD9 * opacity / 100;
        int accentAlpha = 0xFF * opacity / 100;
        int backgroundColor = (backgroundAlpha << 24) | 0x00101010;
        int accentColor = (accentAlpha << 24) | 0x00FF3333;

        int unit = scale;
        graphics.fill(left, top, left + width, top + height, backgroundColor);
        graphics.fill(left, top, left + Math.max(2, 2 * unit / 100), top + height, accentColor);

        graphics.drawString(client.font, "RS PERFORMANCE", left + 8 * unit / 100, top + 5 * unit / 100, 0xFFFFFFFF, true);
        graphics.drawString(client.font, "REAL  " + FrameTelemetry.getRealFps() + " FPS",
                left + 8 * unit / 100, top + 18 * unit / 100, 0xFFFFFFFF, true);
        graphics.drawString(client.font, "FRAME  " + formatMs(FrameTelemetry.getAverageFrameTimeMs()) + " ms",
                left + 8 * unit / 100, top + 30 * unit / 100, 0xFFCCCCCC, true);
        graphics.drawString(client.font, "1% LOW  " + FrameTelemetry.getOnePercentLowFps() + " FPS",
                left + 8 * unit / 100, top + 42 * unit / 100, 0xFFCCCCCC, true);
        graphics.drawString(client.font, "JITTER  " + formatMs(FrameTelemetry.getFrameTimeJitterMs())
                        + " ms  HITCH  " + FrameTelemetry.getHitchCount(),
                left + 8 * unit / 100, top + 54 * unit / 100, 0xFFCCCCCC, true);
        graphics.drawString(client.font, "GENERATED  --   OUTPUT  --",
                left + 8 * unit / 100, top + 66 * unit / 100, 0xFFFF6666, true);
        if (BenchmarkRecorder.isRecording()) {
            graphics.drawString(client.font, "BENCH  " + BenchmarkRecorder.getPromptLabel()
                            + "  " + (20 - BenchmarkRecorder.getElapsedSeconds()) + "s",
                    left + 8 * unit / 100, top + 78 * unit / 100, 0xFFFF7777, true);
        }
    }

    private static String formatMs(double value) {
        return Double.isFinite(value) ? Double.toString(Math.round(value * 10.0) / 10.0) : "0.0";
    }
}
