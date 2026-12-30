package com.rs.frameengine;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GLCapabilities;

import java.util.HashSet;
import java.util.Set;

/**
 * Reads renderer identity and capability prerequisites for each active GL context.
 * This is informational only; it does not modify renderer state.
 */
public final class RendererProbe {
    private static boolean captured;
    private static String displayName = "Определяется...";
    private static String gpuFamily = "UNKNOWN";
    private static boolean gpuTimerQueryAvailable;
    private static boolean gpuTimerQueryDriverSafe;
    private static boolean pixelPackBufferAvailable;
    private static boolean syncObjectsAvailable;
    private static boolean capabilitiesCaptured;
    private static GLCapabilities ownerCapabilities;
    private static long lastAttemptNanos;

    private RendererProbe() {}

    public static void captureIfNeeded() {
        long now = System.nanoTime();
        // Bound context checks to 10 Hz while still noticing launcher-driven
        // context replacement much sooner than the full one-second probe interval.
        if (now - lastAttemptNanos < 100_000_000L) return;
        try {
            // Reading the thread-local LWJGL capabilities is cheap. Do this before
            // throttling GL string/extension queries so a newly-created context is
            // recognized immediately rather than inheriting the old renderer label
            // for up to one second.
            GLCapabilities capabilities = GL.getCapabilities();
            boolean contextChanged = ownerCapabilities != null
                    && ownerCapabilities != capabilities;
            if (captured && !contextChanged) return;
            if (!contextChanged && now - lastAttemptNanos < 1_000_000_000L) return;
            lastAttemptNanos = now;

            if (contextChanged) {
                // Never carry capabilities across GL contexts.
                clearContextState("Определяется...");
            }

            String renderer = GL11.glGetString(GL11.GL_RENDERER);
            if (renderer == null || renderer.isBlank()) return;

            Set<String> extensions = readExtensions(capabilities);
            boolean mobileGlues = extensions.contains("GL_MG_mobileglues");
            gpuTimerQueryAvailable = capabilities.OpenGL33 || capabilities.GL_ARB_timer_query;
            String vendorName = GL11.glGetString(GL11.GL_VENDOR);
            String version = GL11.glGetString(GL11.GL_VERSION);
            String identity = ((renderer == null ? "" : renderer) + " "
                    + (vendorName == null ? "" : vendorName)).toLowerCase(java.util.Locale.ROOT);
            gpuTimerQueryDriverSafe = isTimerQueryDriverSafe(identity, version);
            // These are prerequisites for a future asynchronous readback ring,
            // not proof that a complete Minecraft frame can be captured.
            pixelPackBufferAvailable = capabilities.OpenGL21
                    || capabilities.GL_ARB_pixel_buffer_object
                    || extensions.contains("GL_EXT_pixel_buffer_object");
            syncObjectsAvailable = capabilities.OpenGL32
                    || capabilities.GL_ARB_sync
                    || extensions.contains("GL_APPLE_sync");
            capabilitiesCaptured = true;
            displayName = mobileGlues ? "MobileGlues" : shorten(renderer, 30);
            if (identity.contains("mali")) gpuFamily = "HELIO_MALI";
            else if (identity.contains("adreno") || identity.contains("qualcomm")) gpuFamily = "SNAPDRAGON_ADRENO";
            else gpuFamily = "UNKNOWN";
            ownerCapabilities = capabilities;
            captured = true;

            String vendor = GL11.glGetString(GL11.GL_VENDOR);
            RSFrameEngineClient.LOGGER.info(
                    "RS Frame Engine renderer probe: renderer={}, vendor={}, version={}, MobileGlues extension={}, GPU timer queries={}, pixel-pack buffers={}, sync objects={}",
                    renderer, vendor, version, mobileGlues, gpuTimerQueryAvailable && gpuTimerQueryDriverSafe,
                    pixelPackBufferAvailable, syncObjectsAvailable
            );
        } catch (RuntimeException exception) {
            // A missing/currently unavailable GL context must not leave capability
            // flags from a previous context looking valid. Retry at a bounded rate.
            lastAttemptNanos = now;
            clearContextState("Unknown");
            RSFrameEngineClient.LOGGER.debug("Renderer identity probe temporarily unavailable", exception);
        }
    }

    private static void clearContextState(String label) {
        captured = false;
        capabilitiesCaptured = false;
        gpuTimerQueryAvailable = false;
        gpuTimerQueryDriverSafe = false;
        pixelPackBufferAvailable = false;
        syncObjectsAvailable = false;
        ownerCapabilities = null;
        displayName = label;
        gpuFamily = "UNKNOWN";
    }

    private static Set<String> readExtensions(GLCapabilities capabilities) {
        Set<String> extensions = new HashSet<>();
        if (capabilities.OpenGL30) {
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

    /** Best-effort renderer family hint; never a verified SoC identity. */
    public static String getGpuFamily() {
        return gpuFamily;
    }

    public static boolean isCaptured() {
        return captured;
    }

    /** True only when timestamp queries exist and the known Mali driver guard passes. */
    public static boolean isGpuTimerQueryAvailable() {
        return capabilitiesCaptured && gpuTimerQueryAvailable && gpuTimerQueryDriverSafe;
    }

    public static String getGpuTimerQueryStatus() {
        if (!capabilitiesCaptured) return "определяется";
        if (!gpuTimerQueryAvailable) return "не обнаружены";
        return gpuTimerQueryDriverSafe ? "доступны" : "драйвер не подтверждён";
    }

    private static boolean isTimerQueryDriverSafe(String identity, String version) {
        if (!identity.contains("mali")) return true;
        // Filament documents timer-query instability on Mali-Gxx before v1.r46.
        // For Mali-Gxx, require an explicit driver version at or beyond that
        // known-good floor; unknown wrapper strings stay disabled rather than
        // risking a driver fault on the mobile render thread.
        if (identity.contains("mali-g")) {
            if (version == null) return false;
            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("\\bv(\\d+)\\.r(\\d+)p\\d+\\b")
                    .matcher(version);
            if (!matcher.find()) return false;
            int major = Integer.parseInt(matcher.group(1));
            int release = Integer.parseInt(matcher.group(2));
            return major > 1 || (major == 1 && release >= 46);
        }
        // Older Mali-T generations are excluded from this optional profiler.
        return false;
    }

    /** Pixel-pack-buffer capability only; no frame is captured by this probe. */
    public static boolean isPixelPackBufferAvailable() {
        return capabilitiesCaptured && pixelPackBufferAvailable;
    }

    /** GL sync-object capability only; no fence is submitted by this probe. */
    public static boolean isSyncObjectsAvailable() {
        return capabilitiesCaptured && syncObjectsAvailable;
    }

    public static String getAsyncReadbackCapabilityStatus() {
        if (!capabilitiesCaptured) return "определяется";
        if (pixelPackBufferAvailable && syncObjectsAvailable) return "PBO + fence доступны";
        if (pixelPackBufferAvailable) return "PBO есть, fence не обнаружен";
        if (syncObjectsAvailable) return "fence есть, PBO не обнаружен";
        return "PBO/fence не обнаружены";
    }
}
