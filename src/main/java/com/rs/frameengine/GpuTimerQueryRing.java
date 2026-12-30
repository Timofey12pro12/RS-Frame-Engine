package com.rs.frameengine;

import org.lwjgl.opengl.ARBTimerQuery;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GLCapabilities;

/**
 * Non-blocking GPU timestamp rings for the main Minecraft world pass and the
 * RS interpolation pass. Results are polled on later frames only.
 *
 * Timing is enabled only when the active OpenGL context exposes timestamp
 * queries and RendererProbe considers the current renderer/driver safe.
 */
public final class GpuTimerQueryRing {
    private static final int RING_SIZE = 4;
    private static final int HISTORY_SIZE = 60;
    private static final Slot[] MAIN_SLOTS = new Slot[RING_SIZE];
    private static final Slot[] GENERATED_SLOTS = new Slot[RING_SIZE];
    private static final double[] MAIN_HISTORY_MS = new double[HISTORY_SIZE];
    private static final double[] GENERATED_HISTORY_MS = new double[HISTORY_SIZE];

    private static GLCapabilities ownerCapabilities;
    private static boolean initialized;
    private static boolean failedForContext;
    private static boolean failureLogged;
    private static int activeMainSlot = -1;
    private static int activeGeneratedSlot = -1;
    private static int mainWriteCursor;
    private static int generatedWriteCursor;
    private static int mainHistoryIndex;
    private static int mainHistoryCount;
    private static int generatedHistoryIndex;
    private static int generatedHistoryCount;
    private static double lastMainPassMs;
    private static double averageMainPassMs;
    private static double lastGeneratedPassMs;
    private static double averageGeneratedPassMs;
    private static long droppedSamples;
    private static long droppedGeneratedSamples;

    private GpuTimerQueryRing() {}

    /** Called from WorldRenderEvents.START_MAIN on the render thread. */
    public static void beginMainPass() {
        beginPass(MAIN_SLOTS, true);
    }

    /** Called from WorldRenderEvents.END_MAIN on the render thread. */
    public static void endMainPass() {
        endPass(MAIN_SLOTS, true);
    }

    /** Called immediately before RS creates/submits its interpolation render pass. */
    public static void beginGeneratedPass() {
        beginPass(GENERATED_SLOTS, false);
    }

    /** Called after the RS interpolation RenderPass has been closed. */
    public static void endGeneratedPass() {
        endPass(GENERATED_SLOTS, false);
    }

    private static void beginPass(Slot[] slots, boolean mainPass) {
        try {
            int activeSlot = mainPass ? activeMainSlot : activeGeneratedSlot;
            if (activeSlot >= 0) {
                slots[activeSlot].pending = false;
                setActiveSlot(mainPass, -1);
                incrementDropped(mainPass);
            }

            GLCapabilities capabilities = GL.getCapabilities();
            if (!supportsTimestampQueries(capabilities)) return;
            if (!ensureContext(capabilities)) return;

            if (mainPass) pollCompletedQueries();
            int selected = findFreeSlot(slots, mainPass ? mainWriteCursor : generatedWriteCursor);
            if (selected < 0) {
                incrementDropped(mainPass);
                return;
            }

            Slot slot = slots[selected];
            slot.phase = mainPass ? BenchmarkRecorder.getGpuMeasurementPhase() : "generated";
            ARBTimerQuery.glQueryCounter(slot.startQuery, ARBTimerQuery.GL_TIMESTAMP);
            setActiveSlot(mainPass, selected);
        } catch (RuntimeException exception) {
            disableForCurrentContext(exception);
        }
    }

    private static void endPass(Slot[] slots, boolean mainPass) {
        int activeSlot = mainPass ? activeMainSlot : activeGeneratedSlot;
        if (activeSlot < 0) return;
        try {
            Slot slot = slots[activeSlot];
            ARBTimerQuery.glQueryCounter(slot.endQuery, ARBTimerQuery.GL_TIMESTAMP);
            slot.pending = true;
            if (mainPass) mainWriteCursor = (activeSlot + 1) % RING_SIZE;
            else generatedWriteCursor = (activeSlot + 1) % RING_SIZE;
            setActiveSlot(mainPass, -1);
        } catch (RuntimeException exception) {
            slots[activeSlot].pending = false;
            setActiveSlot(mainPass, -1);
            disableForCurrentContext(exception);
        }
    }

    private static void setActiveSlot(boolean mainPass, int slot) {
        if (mainPass) activeMainSlot = slot;
        else activeGeneratedSlot = slot;
    }

    private static void incrementDropped(boolean mainPass) {
        if (mainPass) droppedSamples++;
        else droppedGeneratedSamples++;
    }

    private static boolean supportsTimestampQueries(GLCapabilities capabilities) {
        // Refresh renderer identity before the first query in a replacement
        // context; otherwise a previous non-Mali context could authorize a
        // query before the new Mali driver safety check has run.
        RendererProbe.captureIfNeeded();
        return (capabilities.OpenGL33 || capabilities.GL_ARB_timer_query)
                && RendererProbe.isGpuTimerQueryAvailable();
    }

    private static boolean ensureContext(GLCapabilities capabilities) {
        if (failedForContext && ownerCapabilities == capabilities) return false;
        if (ownerCapabilities == capabilities && initialized) return true;

        // Query names belong to their creating GL context and are never reused
        // after a launcher/context replacement.
        ownerCapabilities = capabilities;
        initialized = false;
        failedForContext = false;
        failureLogged = false;
        activeMainSlot = -1;
        activeGeneratedSlot = -1;
        mainWriteCursor = 0;
        generatedWriteCursor = 0;
        mainHistoryIndex = 0;
        mainHistoryCount = 0;
        generatedHistoryIndex = 0;
        generatedHistoryCount = 0;
        lastMainPassMs = 0.0;
        averageMainPassMs = 0.0;
        lastGeneratedPassMs = 0.0;
        averageGeneratedPassMs = 0.0;

        Slot[] mainAllocated = new Slot[RING_SIZE];
        Slot[] generatedAllocated = new Slot[RING_SIZE];
        try {
            allocateSlots(mainAllocated);
            allocateSlots(generatedAllocated);
        } catch (RuntimeException exception) {
            deleteAllocatedQueries(mainAllocated);
            deleteAllocatedQueries(generatedAllocated);
            failedForContext = true;
            throw exception;
        }

        for (int i = 0; i < RING_SIZE; i++) {
            MAIN_SLOTS[i] = mainAllocated[i];
            GENERATED_SLOTS[i] = generatedAllocated[i];
        }
        initialized = true;
        RSFrameEngineClient.LOGGER.info(
                "RS Frame Engine asynchronous GPU timers enabled (main world pass + RS interpolation pass)");
        return true;
    }

    private static void allocateSlots(Slot[] allocated) {
        for (int i = 0; i < RING_SIZE; i++) {
            Slot slot = new Slot();
            allocated[i] = slot;
            slot.startQuery = GL15.glGenQueries();
            slot.endQuery = GL15.glGenQueries();
            if (slot.startQuery == 0 || slot.endQuery == 0) {
                throw new IllegalStateException("Could not allocate a complete GPU timestamp query ring");
            }
        }
    }

    /** Deletes only query names created in the current, still-current GL context. */
    private static void deleteAllocatedQueries(Slot[] allocated) {
        for (Slot slot : allocated) {
            if (slot != null) deleteSlotQueries(slot);
        }
    }

    private static void deleteSlotQueries(Slot slot) {
        if (slot.startQuery != 0) {
            try {
                GL15.glDeleteQueries(slot.startQuery);
            } catch (RuntimeException ignored) {
                // Context teardown can invalidate deletion; preserve the original failure.
            }
            slot.startQuery = 0;
        }
        if (slot.endQuery != 0) {
            try {
                GL15.glDeleteQueries(slot.endQuery);
            } catch (RuntimeException ignored) {
                // See above.
            }
            slot.endQuery = 0;
        }
    }

    private static void pollCompletedQueries() {
        pollRing(MAIN_SLOTS, true);
        pollRing(GENERATED_SLOTS, false);
    }

    private static void pollRing(Slot[] slots, boolean mainPass) {
        for (Slot slot : slots) {
            if (!slot.pending) continue;
            if (GL15.glGetQueryObjecti(slot.endQuery, GL15.GL_QUERY_RESULT_AVAILABLE) == 0
                    || GL15.glGetQueryObjecti(slot.startQuery, GL15.GL_QUERY_RESULT_AVAILABLE) == 0) {
                continue;
            }

            // Availability is checked before either timestamp is fetched.
            // Never request a result that could force the render thread to wait.
            long startNanos = ARBTimerQuery.glGetQueryObjecti64(
                    slot.startQuery, GL15.GL_QUERY_RESULT);
            long endNanos = ARBTimerQuery.glGetQueryObjecti64(
                    slot.endQuery, GL15.GL_QUERY_RESULT);
            slot.pending = false;

            long elapsedNanos = endNanos - startNanos;
            if (elapsedNanos <= 0L || elapsedNanos > 1_000_000_000L) continue;
            double elapsedMs = elapsedNanos / 1_000_000.0;
            if (mainPass) {
                recordMainSample(elapsedMs);
                BenchmarkRecorder.recordGpuMainPass(slot.phase, elapsedMs);
            } else {
                recordGeneratedSample(elapsedMs);
            }
        }
    }

    private static int findFreeSlot(Slot[] slots, int writeCursor) {
        for (int offset = 0; offset < RING_SIZE; offset++) {
            int index = (writeCursor + offset) % RING_SIZE;
            if (!slots[index].pending) return index;
        }
        return -1;
    }

    private static void recordMainSample(double valueMs) {
        MAIN_HISTORY_MS[mainHistoryIndex] = valueMs;
        mainHistoryIndex = (mainHistoryIndex + 1) % HISTORY_SIZE;
        mainHistoryCount = Math.min(mainHistoryCount + 1, HISTORY_SIZE);
        lastMainPassMs = valueMs;
        double total = 0.0;
        for (int i = 0; i < mainHistoryCount; i++) total += MAIN_HISTORY_MS[i];
        averageMainPassMs = total / mainHistoryCount;
    }

    private static void recordGeneratedSample(double valueMs) {
        GENERATED_HISTORY_MS[generatedHistoryIndex] = valueMs;
        generatedHistoryIndex = (generatedHistoryIndex + 1) % HISTORY_SIZE;
        generatedHistoryCount = Math.min(generatedHistoryCount + 1, HISTORY_SIZE);
        lastGeneratedPassMs = valueMs;
        double total = 0.0;
        for (int i = 0; i < generatedHistoryCount; i++) total += GENERATED_HISTORY_MS[i];
        averageGeneratedPassMs = total / generatedHistoryCount;
    }

    private static void disableForCurrentContext(RuntimeException exception) {
        failedForContext = true;
        activeMainSlot = -1;
        activeGeneratedSlot = -1;
        if (!failureLogged) {
            failureLogged = true;
            RSFrameEngineClient.LOGGER.warn(
                    "RS Frame Engine GPU timer query failed; disabling timers for this GL context", exception);
        }
    }

    public static boolean hasSamples() {
        return mainHistoryCount > 0;
    }

    public static double getLastMainPassMs() {
        return lastMainPassMs;
    }

    public static double getAverageMainPassMs() {
        return averageMainPassMs;
    }

    public static int getSampleCount() {
        return mainHistoryCount;
    }

    public static long getDroppedSampleCount() {
        return droppedSamples;
    }

    public static boolean hasGeneratedSamples() {
        return generatedHistoryCount > 0;
    }

    public static double getLastGeneratedPassMs() {
        return lastGeneratedPassMs;
    }

    public static double getAverageGeneratedPassMs() {
        return averageGeneratedPassMs;
    }

    public static int getGeneratedSampleCount() {
        return generatedHistoryCount;
    }

    public static long getDroppedGeneratedSampleCount() {
        return droppedGeneratedSamples;
    }

    public static String getGeneratedPassStatus() {
        if (!RendererProbe.isGpuTimerQueryAvailable()) {
            return RendererProbe.getGpuTimerQueryStatus();
        }
        if (failedForContext) return "ошибка контекста";
        if (generatedHistoryCount == 0) return "ожидание выборок";
        return String.format(java.util.Locale.ROOT, "%.2f / %.2f ms",
                lastGeneratedPassMs, averageGeneratedPassMs);
    }

    private static final class Slot {
        private int startQuery;
        private int endQuery;
        private boolean pending;
        private String phase = "other";
    }
}
