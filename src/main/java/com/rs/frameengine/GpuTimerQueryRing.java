package com.rs.frameengine;

import org.lwjgl.opengl.ARBTimerQuery;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GLCapabilities;

/**
 * Non-blocking GPU timer-query ring for the main Minecraft world pass.
 *
 * Measures only the GPU timeline between Fabric START_MAIN and END_MAIN.
 * It is not full-frame GPU time, display latency, or GPU utilization.
 */
public final class GpuTimerQueryRing {
    private static final int RING_SIZE = 4;
    private static final int HISTORY_SIZE = 60;
    private static final Slot[] SLOTS = new Slot[RING_SIZE];
    private static final double[] HISTORY_MS = new double[HISTORY_SIZE];

    private static GLCapabilities ownerCapabilities;
    private static boolean initialized;
    private static boolean failedForContext;
    private static boolean failureLogged;
    private static int activeSlot = -1;
    private static int writeCursor;
    private static int historyIndex;
    private static int historyCount;
    private static double lastMainPassMs;
    private static double averageMainPassMs;
    private static long droppedSamples;

    private GpuTimerQueryRing() {}

    /** Called from WorldRenderEvents.START_MAIN on the render thread. */
    public static void beginMainPass() {
        try {
            // If END_MAIN was skipped by an interrupted render pass, abandon the
            // previous timestamp instead of permanently wedging the ring.
            if (activeSlot >= 0) {
                SLOTS[activeSlot].pending = false;
                activeSlot = -1;
                droppedSamples++;
            }
            GLCapabilities capabilities = GL.getCapabilities();
            if (!supportsTimestampQueries(capabilities)) return;
            if (!ensureContext(capabilities)) return;

            pollCompletedQueries();
            if (activeSlot >= 0) return;

            int selected = findFreeSlot();
            if (selected < 0) {
                // All slots still belong to unfinished GPU work. Never wait; count the dropped interval.
                droppedSamples++;
                return;
            }

            Slot slot = SLOTS[selected];
            slot.phase = BenchmarkRecorder.getGpuMeasurementPhase();
            ARBTimerQuery.glQueryCounter(slot.startQuery, ARBTimerQuery.GL_TIMESTAMP);
            activeSlot = selected;
        } catch (RuntimeException exception) {
            disableForCurrentContext(exception);
        }
    }

    /** Called from WorldRenderEvents.END_MAIN on the render thread. */
    public static void endMainPass() {
        if (activeSlot < 0) return;
        try {
            Slot slot = SLOTS[activeSlot];
            ARBTimerQuery.glQueryCounter(slot.endQuery, ARBTimerQuery.GL_TIMESTAMP);
            slot.pending = true;
            writeCursor = (activeSlot + 1) % RING_SIZE;
            activeSlot = -1;
        } catch (RuntimeException exception) {
            SLOTS[activeSlot].pending = false;
            activeSlot = -1;
            disableForCurrentContext(exception);
        }
    }

    private static boolean supportsTimestampQueries(GLCapabilities capabilities) {
        return capabilities.OpenGL33 || capabilities.GL_ARB_timer_query;
    }

    private static boolean ensureContext(GLCapabilities capabilities) {
        if (failedForContext && ownerCapabilities == capabilities) return false;
        if (ownerCapabilities == capabilities && initialized) return true;

        // LWJGL capabilities are context-specific. Query names from a replaced
        // context must never be reused in the new one.
        ownerCapabilities = capabilities;
        initialized = false;
        failedForContext = false;
        failureLogged = false;
        activeSlot = -1;
        writeCursor = 0;
        historyIndex = 0;
        historyCount = 0;
        lastMainPassMs = 0.0;
        averageMainPassMs = 0.0;

        // Allocate into a temporary array. Publishing partially-created slots
        // would leave zero query names in the ring and make later polling unsafe.
        Slot[] allocated = new Slot[RING_SIZE];
        try {
            for (int i = 0; i < RING_SIZE; i++) {
                Slot slot = new Slot();
                // Register the slot before generating either name so an
                // exception between the two calls is also cleaned up.
                allocated[i] = slot;
                slot.startQuery = GL15.glGenQueries();
                slot.endQuery = GL15.glGenQueries();
                if (slot.startQuery == 0 || slot.endQuery == 0) {
                    deleteAllocatedQueries(allocated, null);
                    failedForContext = true;
                    RSFrameEngineClient.LOGGER.warn(
                            "RS Frame Engine could not allocate the complete GPU timer query ring");
                    return false;
                }
            }
        } catch (RuntimeException exception) {
            deleteAllocatedQueries(allocated, null);
            failedForContext = true;
            throw exception;
        }

        System.arraycopy(allocated, 0, SLOTS, 0, RING_SIZE);
        initialized = true;
        RSFrameEngineClient.LOGGER.info("RS Frame Engine asynchronous GPU main-pass timer enabled");
        return true;
    }

    /**
     * Deletes only names allocated in the current, still-current GL context.
     * A context replacement deliberately does not attempt to delete names
     * owned by the old context.
     */
    private static void deleteAllocatedQueries(Slot[] allocated, Slot incomplete) {
        for (Slot slot : allocated) {
            if (slot != null) deleteSlotQueries(slot);
        }
        if (incomplete != null) deleteSlotQueries(incomplete);
    }

    private static void deleteSlotQueries(Slot slot) {
        if (slot.startQuery != 0) {
            try {
                GL15.glDeleteQueries(slot.startQuery);
            } catch (RuntimeException ignored) {
                // Context teardown can invalidate deletion; do not mask the
                // original allocation failure.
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
        for (Slot slot : SLOTS) {
            if (!slot.pending) continue;
            if (GL15.glGetQueryObjecti(slot.endQuery, GL15.GL_QUERY_RESULT_AVAILABLE) == 0
                    || GL15.glGetQueryObjecti(slot.startQuery, GL15.GL_QUERY_RESULT_AVAILABLE) == 0) {
                continue;
            }

            // Availability is checked before either 64-bit result is read.
            // This avoids the implicit GPU wait caused by requesting an unfinished result.
            long startNanos = ARBTimerQuery.glGetQueryObjecti64(
                    slot.startQuery, GL15.GL_QUERY_RESULT);
            long endNanos = ARBTimerQuery.glGetQueryObjecti64(
                    slot.endQuery, GL15.GL_QUERY_RESULT);
            slot.pending = false;

            long elapsedNanos = endNanos - startNanos;
            if (elapsedNanos <= 0L || elapsedNanos > 1_000_000_000L) continue;
            double elapsedMs = elapsedNanos / 1_000_000.0;
            recordSample(elapsedMs);
            BenchmarkRecorder.recordGpuMainPass(slot.phase, elapsedMs);
        }
    }

    private static int findFreeSlot() {
        for (int offset = 0; offset < RING_SIZE; offset++) {
            int index = (writeCursor + offset) % RING_SIZE;
            if (!SLOTS[index].pending) return index;
        }
        return -1;
    }

    private static void recordSample(double valueMs) {
        HISTORY_MS[historyIndex] = valueMs;
        historyIndex = (historyIndex + 1) % HISTORY_SIZE;
        historyCount = Math.min(historyCount + 1, HISTORY_SIZE);
        lastMainPassMs = valueMs;

        double total = 0.0;
        for (int i = 0; i < historyCount; i++) total += HISTORY_MS[i];
        averageMainPassMs = total / historyCount;
    }

    private static void disableForCurrentContext(RuntimeException exception) {
        failedForContext = true;
        activeSlot = -1;
        if (!failureLogged) {
            failureLogged = true;
            RSFrameEngineClient.LOGGER.warn(
                    "RS Frame Engine GPU timer query failed; disabling it for this GL context", exception);
        }
    }

    public static boolean hasSamples() {
        return historyCount > 0;
    }

    public static double getLastMainPassMs() {
        return lastMainPassMs;
    }

    public static double getAverageMainPassMs() {
        return averageMainPassMs;
    }

    /** Number of timing intervals deliberately dropped rather than stalling the render thread. */
    public static long getDroppedSampleCount() {
        return droppedSamples;
    }

    public static int getSampleCount() {
        return historyCount;
    }

    public static long getDroppedSampleCount() {
        return droppedSamples;
    }

    private static final class Slot {
        private int startQuery;
        private int endQuery;
        private boolean pending;
        private String phase = "other";
    }
}
