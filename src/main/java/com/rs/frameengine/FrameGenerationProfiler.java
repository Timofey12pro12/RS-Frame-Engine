package com.rs.frameengine;

/**
 * Low-overhead CPU-side timing for submitting one RS generated-frame pass.
 * This measures Java/driver command construction and submission only; it is
 * deliberately not labelled as GPU execution time.
 */
public final class FrameGenerationProfiler {
    private static final int HISTORY_SIZE = 120;
    private static final double[] HISTORY_MS = new double[HISTORY_SIZE];

    private static int writeIndex;
    private static int sampleCount;
    private static double rollingTotalMs;
    private static double lastCpuSubmitMs;
    private static double averageCpuSubmitMs;
    private static double maxCpuSubmitMs;
    private static long successfulSubmissions;
    private static long failedSubmissions;

    private FrameGenerationProfiler() {}

    /** Called on the render thread after each synthetic-slot submission attempt. */
    public static void recordCpuSubmission(long elapsedNanos, boolean success) {
        if (success) successfulSubmissions++;
        else failedSubmissions++;
        if (elapsedNanos < 0L || elapsedNanos > 1_000_000_000L) return;

        double elapsedMs = elapsedNanos / 1_000_000.0;
        lastCpuSubmitMs = elapsedMs;
        if (sampleCount == HISTORY_SIZE) {
            rollingTotalMs -= HISTORY_MS[writeIndex];
        } else {
            sampleCount++;
        }
        HISTORY_MS[writeIndex] = elapsedMs;
        rollingTotalMs += elapsedMs;
        writeIndex = (writeIndex + 1) % HISTORY_SIZE;
        averageCpuSubmitMs = rollingTotalMs / sampleCount;

        double maximum = 0.0;
        for (int i = 0; i < sampleCount; i++) maximum = Math.max(maximum, HISTORY_MS[i]);
        maxCpuSubmitMs = maximum;
    }

    public static boolean hasSamples() { return sampleCount > 0; }
    public static double getLastCpuSubmitMs() { return lastCpuSubmitMs; }
    public static double getAverageCpuSubmitMs() { return averageCpuSubmitMs; }
    public static double getMaxCpuSubmitMs() { return maxCpuSubmitMs; }
    public static int getSampleCount() { return sampleCount; }
    public static long getSuccessfulSubmissions() { return successfulSubmissions; }
    public static long getFailedSubmissions() { return failedSubmissions; }
}
