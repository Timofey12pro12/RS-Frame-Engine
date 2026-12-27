package com.rs.frameengine;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

/**
 * Initial configurable HUD. The generated/output counters remain unavailable
 * until a real frame-generation and presentation backend is implemented.
 */
public final class FrameOverlay {
    private static final int BASE_WIDTH = 154;
    private static final int BASE_HEIGHT = 43;

    private FrameOverlay() {}

    public static void render(GuiGraphics graphics) {
        if (!EngineConfig.isOverlayEnabled() || !FrameTelemetry.isInWorld()) return;

        FrameTelemetry.onHudFrame();

        Minecraft client = Minecraft.getInstance();
        int scale = EngineConfig.getScalePercent();
        int width = BASE_WIDTH * scale / 100;
        int height = BASE_HEIGHT * scale / 100;
        int margin = 8;
        int screenWidth = client.getWindow().getGuiScaledWidth();
        int screenHeight = client.getWindow().getGuiScaledHeight();

        int left;
        int top;
        switch (EngineConfig.getPosition()) {
            case TOP_CENTER -> { left = (screenWidth - width) / 2; top = margin; }
            case TOP_RIGHT -> { left = screenWidth - width - margin; top = margin; }
            case CENTER -> { left = (screenWidth - width) / 2; top = (screenHeight - height) / 2; }
            case BOTTOM_LEFT -> { left = margin; top = screenHeight - height - margin; }
            case BOTTOM_CENTER -> { left = (screenWidth - width) / 2; top = screenHeight - height - margin; }
            case BOTTOM_RIGHT -> { left = screenWidth - width - margin; top = screenHeight - height - margin; }
            default -> { left = margin; top = margin; }
        }

        int unit = scale;
        graphics.fill(left, top, left + width, top + height, 0xD9101010);
        graphics.fill(left, top, left + Math.max(2, 2 * unit / 100), top + height, 0xFFFF3333);

        graphics.drawString(client.font, "RS PERFORMANCE", left + 8 * unit / 100, top + 5 * unit / 100, 0xFFFFFFFF, true);
        graphics.drawString(client.font, "REAL  " + FrameTelemetry.getRealFps() + " FPS",
                left + 8 * unit / 100, top + 18 * unit / 100, 0xFFFFFFFF, true);
        graphics.drawString(client.font, "GENERATED  --   OUTPUT  --",
                left + 8 * unit / 100, top + 30 * unit / 100, 0xFFFF6666, true);
    }
}
