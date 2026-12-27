package com.rs.frameengine;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

/**
 * First HUD milestone: real FPS is measured from the client HUD render loop.
 * Generated/output FPS are shown as unavailable until actual generated frames
 * are submitted by a future backend.
 */
public final class FrameOverlay {
    private static final int LEFT = 8;
    private static final int TOP = 8;
    private static final int WIDTH = 154;
    private static final int HEIGHT = 43;

    private FrameOverlay() {}

    public static void render(GuiGraphics graphics) {
        if (!FrameTelemetry.isInWorld()) {
            return;
        }

        FrameTelemetry.onHudFrame();

        Minecraft client = Minecraft.getInstance();
        int realFps = FrameTelemetry.getRealFps();

        graphics.fill(LEFT, TOP, LEFT + WIDTH, TOP + HEIGHT, 0xD9101010);
        graphics.fill(LEFT, TOP, LEFT + 2, TOP + HEIGHT, 0xFFFF3333);

        graphics.drawString(client.font, "RS PERFORMANCE", LEFT + 8, TOP + 5, 0xFFFFFFFF, true);
        graphics.drawString(client.font, "REAL  " + realFps + " FPS", LEFT + 8, TOP + 18, 0xFFFFFFFF, true);
        graphics.drawString(client.font, "GENERATED  --   OUTPUT  --", LEFT + 8, TOP + 30, 0xFFFF6666, true);
    }
}
