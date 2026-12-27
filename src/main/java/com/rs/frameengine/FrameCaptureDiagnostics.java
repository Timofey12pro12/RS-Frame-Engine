package com.rs.frameengine;

import net.minecraft.client.Minecraft;
import com.mojang.blaze3d.pipeline.RenderTarget;

/**
 * Read-only diagnostics for the Minecraft composition target.
 *
 * This class deliberately does not bind framebuffers, read pixels, allocate
 * PBOs, create fences, or claim that a presentation-ready frame is available.
 */
public final class FrameCaptureDiagnostics {
    private static int targetWidth;
    private static int targetHeight;
    private static long observedFrames;
    private static boolean targetObserved;

    private FrameCaptureDiagnostics() {}

    /** Called after GameRenderer has completed world and GUI composition. */
    public static void observeCompletedRender(Minecraft client) {
        if (client == null || client.noRender) return;
        RenderTarget target = client.getMainRenderTarget();
        if (target == null || target.width <= 0 || target.height <= 0) {
            targetObserved = false;
            targetWidth = 0;
            targetHeight = 0;
            return;
        }

        targetWidth = target.width;
        targetHeight = target.height;
        targetObserved = true;
        observedFrames++;
    }

    public static boolean hasObservedTarget() {
        return targetObserved;
    }

    public static int getTargetWidth() {
        return targetWidth;
    }

    public static int getTargetHeight() {
        return targetHeight;
    }

    public static long getObservedFrameCount() {
        return observedFrames;
    }

    /**
     * Describes prerequisites only. Even a valid target + PBO + fence does not
     * prove that the backend readback path is asynchronous or presentation-safe.
     */
    public static boolean hasObservedPrerequisites() {
        return targetObserved && RendererProbe.isPixelPackBufferAvailable()
                && RendererProbe.isSyncObjectsAvailable();
    }

    public static String getStatus() {
        if (!targetObserved) return "цель кадра не определена";
        if (!RendererProbe.isPixelPackBufferAvailable()
                || !RendererProbe.isSyncObjectsAvailable()) {
            return "нет полного набора PBO/fence";
        }
        return "цель и PBO/fence обнаружены; захват не подключён";
    }
}
