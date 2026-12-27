package com.rs.frameengine;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

import java.util.HashSet;
import java.util.Set;

/**
 * Reads renderer identity from the active GL context once.
 * This is informational only; it does not modify renderer state.
 */
public final class RendererProbe {
    private static boolean captured;
    private static String displayName = "Определяется...";
    private static boolean gpuTimerQueryAvailable;
    private static boolean capabilitiesCaptured;
    private static long lastAttemptNanos;

    private RendererProbe() {}

    public static void captureIfNeeded() {
        if (captured) return;
        long now = System.nanoTime();
        if (now - lastAttemptNanos < 1_000_000_000L) return;
        lastAttemptNanos = now;
        try {
            String renderer = GL11.glGetString(GL11.GL_RENDERER);
            if (renderer == null || renderer.isBlank()) return;

            Set<String> extensions = readExtensions();
            boolean mobileGlues = extensions.contains("GL_MG_mobileglues");
            gpuTimerQueryAvailable = GL.getCapabilities().OpenGL33
                    || extensions.contains("GL_ARB_timer_query")
                    || extensions.contains("GL_EXT_disjoint_timer_query");
            capabilitiesCaptured = true;
            displayName = mobileGlues ? "MobileGlues" : shorten(renderer, 30);
            captured = true;

            String vendor = GL11.glGetString(GL11.GL_VENDOR);
            String version = GL11.glGetString(GL11.GL_VERSION);
            RSFrameEngineClient.LOGGER.info(
                    "RS Frame Engine renderer probe: renderer={}, vendor={}, version={}, MobileGlues extension={}, GPU timer queries={}",
                    renderer, vendor, version, mobileGlues, gpuTimerQueryAvailable
            );
        } catch (RuntimeException exception) {
            // A missing/currently unavailable GL context must not break HUD rendering.
            displayName = "Unknown";
            // Keep retrying at a low rate: some launchers create the GL context after
            // the first HUD callback or temporarily replace it during renderer startup.
            RSFrameEngineClient.LOGGER.debug("Renderer identity probe temporarily unavailable", exception);
        }
    }

    private static Set<String> readExtensions() {
        Set<String> extensions = new HashSet<>();
        if (GL.getCapabilities().OpenGL30) {
            int extensionCount = GL11.glGetInteger(GL30.GL_NUM_EXTENSIONS);
            for (int i = 0; i < extensionCount; i++) {
                String extension = GL30.glGetStringi(GL11.GL_EXTENSIONS, i);
                if (extension != null) extensions.add(extension);
            }
        } else {
            String extensionList = GL11.glGetString(GL11.GL_EXTENSIONS);
            if (extensionList != null && !extensionList.isBlank()) {
                for (String extension : extensionList.trim().split("\\s+")) {
                    extensions.add(extension);
                }
            }
        }
        return extensions;
    }

    private static String shorten(String value, int maxLength) {
        String normalized = value.trim();
        return normalized.length() <= maxLength
                ? normalized
                : normalized.substring(0, maxLength - 1) + "…";
    }

    public static String getDisplayName() {
        return displayName;
    }

    public static boolean isCaptured() {
        return captured;
    }

    /** Capability only: no GPU time is measured until an asynchronous query backend is added. */
    public static boolean isGpuTimerQueryAvailable() {
        return capabilitiesCaptured && gpuTimerQueryAvailable;
    }

    public static String getGpuTimerQueryStatus() {
        if (!capabilitiesCaptured) return "определяется";
        return gpuTimerQueryAvailable ? "доступны" : "не обнаружены";
    }
}
