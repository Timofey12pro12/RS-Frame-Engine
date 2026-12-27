package com.rs.frameengine;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

/**
 * Reads renderer identity from the active GL context once.
 * This is informational only; it does not modify renderer state.
 */
public final class RendererProbe {
    private static boolean captured;
    private static String displayName = "Определяется...";

    private RendererProbe() {}

    public static void captureIfNeeded() {
        if (captured) return;
        try {
            String renderer = GL11.glGetString(GL11.GL_RENDERER);
            if (renderer == null || renderer.isBlank()) return;

            boolean mobileGlues = hasMobileGluesExtension();
            displayName = mobileGlues ? "MobileGlues" : shorten(renderer, 30);
            captured = true;

            String vendor = GL11.glGetString(GL11.GL_VENDOR);
            String version = GL11.glGetString(GL11.GL_VERSION);
            RSFrameEngineClient.LOGGER.info(
                    "RS Frame Engine renderer probe: renderer={}, vendor={}, version={}, MobileGlues extension={}",
                    renderer, vendor, version, mobileGlues
            );
        } catch (RuntimeException exception) {
            // A missing/currently unavailable GL context must not break HUD rendering.
            displayName = "Unknown";
            captured = true;
            RSFrameEngineClient.LOGGER.debug("Renderer identity probe unavailable", exception);
        }
    }

    private static boolean hasMobileGluesExtension() {
        if (GL.getCapabilities().OpenGL30) {
            int extensionCount = GL11.glGetInteger(GL30.GL_NUM_EXTENSIONS);
            for (int i = 0; i < extensionCount; i++) {
                String extension = GL30.glGetStringi(GL11.GL_EXTENSIONS, i);
                if ("GL_MG_mobileglues".equals(extension)) return true;
            }
            return false;
        }

        String extensions = GL11.glGetString(GL11.GL_EXTENSIONS);
        return extensions != null && extensions.contains("GL_MG_mobileglues");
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
}
