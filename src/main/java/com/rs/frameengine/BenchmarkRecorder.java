package com.rs.frameengine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import net.fabricmc.loader.api.FabricLoader;

/**
 * Records one short, manually guided movement scenario.
 * Frame intervals come from Minecraft's HUD render callback, not display-present timestamps.
 */
public final class BenchmarkRecorder {
    public enum Scenario {
        RUN_JUMP("Running + jumping"),
        CAMERA_TURNS("Fast camera turns"),
        SLOW_WALK("Slow walking");

        private final String label;
        Scenario(String label) { this.label = label; }
        public String label() { return label; }
    }

    private static final long DURATION_NANOS = 20_000_000_000L;
    private static final long HITCH_THRESHOLD_NANOS = 50_000_000L;
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");

    private static final List<Long> samples = new ArrayList<>();
    private static Scenario scenario = Scenario.RUN_JUMP;
    private static boolean recording;
    private static boolean finishPending;
    private static long startedAtNanos;
    private static long lastRecordedFrameNanos;
    private static String lastResult = "No benchmark yet";
    private static String lastFile = "";

    private BenchmarkRecorder() {}

    public static void nextScenario() {
        if (recording) return;
        Scenario[] values = Scenario.values();
        scenario = values[(scenario.ordinal() + 1) % values.length];
    }

    public static void toggle() {
        if (recording) {
            finishPending = true;
            return;
        }
        if (!FrameTelemetry.isInWorld()) {
            RSFrameEngineClient.LOGGER.info("Enter a Minecraft world before starting AutoBenchmark.");
            return;
        }
        samples.clear();
        finishPending = false;
        recording = true;
        startedAtNanos = System.nanoTime();
        lastRecordedFrameNanos = 0L;
        lastFile = "";
        RSFrameEngineClient.LOGGER.info("AutoBenchmark started: {} (20 seconds). Follow the movement prompt.", scenario.label());
    }

    public static void recordFrame(long frameIntervalNanos) {
        if (!recording || frameIntervalNanos <= 0L) return;
        long now = System.nanoTime();
        if (lastRecordedFrameNanos == 0L) {
            lastRecordedFrameNanos = now;
            return;
        }
        if (now - startedAtNanos >= DURATION_NANOS) {
            finishPending = true;
            return;
        }
        samples.add(frameIntervalNanos);
        lastRecordedFrameNanos = now;
    }

    /** Called on the client tick so file I/O never runs inside the render callback. */
    public static void tick() {
        if (recording && System.nanoTime() - startedAtNanos >= DURATION_NANOS) {
            finishPending = true;
        }
        if (!recording || !finishPending) return;
        recording = false;
        finishPending = false;
        finishBenchmark();
    }

    private static void finishBenchmark() {
        if (samples.size() < 10) {
            lastResult = "Not enough frames (" + samples.size() + ")";
            RSFrameEngineClient.LOGGER.warn("AutoBenchmark discarded: only {} frame intervals collected.", samples.size());
            return;
        }

        List<Long> sorted = new ArrayList<>(samples);
        Collections.sort(sorted);
        long total = 0L;
        int hitches = 0;
        for (long value : samples) {
            total += value;
            if (value >= HITCH_THRESHOLD_NANOS) hitches++;
        }
        double mean = total / (double) samples.size();
        double squaredDeviationTotal = 0.0;
        for (long value : samples) {
            double difference = value - mean;
            squaredDeviationTotal += difference * difference;
        }
        double jitterMs = Math.sqrt(squaredDeviationTotal / samples.size()) / 1_000_000.0;
        double fps = 1_000_000_000.0 / mean;
        double p95 = percentile(sorted, 0.95) / 1_000_000.0;
        double p99 = percentile(sorted, 0.99) / 1_000_000.0;
        double min = sorted.get(0) / 1_000_000.0;
        double max = sorted.get(sorted.size() - 1) / 1_000_000.0;
        int onePercentCount = Math.max(1, (int) Math.ceil(sorted.size() * 0.01));
        long slowTotal = 0L;
        for (int i = sorted.size() - onePercentCount; i < sorted.size(); i++) slowTotal += sorted.get(i);
        double onePercentLow = onePercentCount * 1_000_000_000.0 / slowTotal;

        lastResult = String.format(Locale.ROOT, "%.1f FPS avg | 1%% low %.1f | jitter %.1f ms | p95 %.1f ms | hitches %d",
                fps, onePercentLow, jitterMs, p95, hitches);
        saveCsv(fps, onePercentLow, jitterMs, p95, p99, min, max, hitches);
        RSFrameEngineClient.LOGGER.info("AutoBenchmark complete: scenario={}, samples={}, {}, p99={} ms, max={} ms, file={}",
                scenario.label(), samples.size(), lastResult, p99, max, lastFile);
    }

    private static long percentile(List<Long> sorted, double percentile) {
        int index = (int) Math.ceil(percentile * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(sorted.size() - 1, index)));
    }

    private static void saveCsv(double fps, double onePercentLow, double jitterMs,
                                double p95, double p99, double min, double max, int hitches) {
        try {
            Path directory = FabricLoader.getInstance().getConfigDir()
                    .resolve("rs-frame-engine").resolve("benchmarks");
            Files.createDirectories(directory);
            String stamp = LocalDateTime.now().format(FILE_TIME);
            Path file = directory.resolve("benchmark-" + stamp + ".csv");
            StringBuilder csv = new StringBuilder();
            csv.append("scenario,sample_index,frame_interval_ns,frame_interval_ms\n");
            for (int i = 0; i < samples.size(); i++) {
                long value = samples.get(i);
                csv.append('"').append(scenario.label()).append('"').append(',')
                        .append(i + 1).append(',').append(value).append(',')
                        .append(String.format(Locale.ROOT, "%.4f", value / 1_000_000.0)).append('\n');
            }
            csv.append("\nmetric,value\n")
                    .append("average_fps,").append(String.format(Locale.ROOT, "%.3f", fps)).append('\n')
                    .append("one_percent_low_fps,").append(String.format(Locale.ROOT, "%.3f", onePercentLow)).append('\n')
                    .append("frametime_jitter_ms,").append(String.format(Locale.ROOT, "%.4f", jitterMs)).append('\n')
                    .append("p95_ms,").append(String.format(Locale.ROOT, "%.4f", p95)).append('\n')
                    .append("p99_ms,").append(String.format(Locale.ROOT, "%.4f", p99)).append('\n')
                    .append("min_ms,").append(String.format(Locale.ROOT, "%.4f", min)).append('\n')
                    .append("max_ms,").append(String.format(Locale.ROOT, "%.4f", max)).append('\n')
                    .append("hitches_50ms_or_more,").append(hitches).append('\n');
            Files.writeString(file, csv, StandardCharsets.UTF_8);
            lastFile = file.toString();
        } catch (IOException exception) {
            lastFile = "Save failed";
            RSFrameEngineClient.LOGGER.warn("Could not save AutoBenchmark CSV", exception);
        }
    }

    public static boolean isRecording() { return recording; }
    public static String getScenarioLabel() { return scenario.label(); }
    public static String getPromptLabel() {
        return switch (scenario) {
            case RUN_JUMP -> "RUN + JUMP";
            case CAMERA_TURNS -> "TURN CAMERA LEFT / RIGHT";
            case SLOW_WALK -> "WALK SLOWLY";
        };
    }
    public static String getStatusLabel() { return recording ? "RECORDING" : "IDLE"; }
    public static int getElapsedSeconds() {
        return recording ? (int) Math.min(20L, (System.nanoTime() - startedAtNanos) / 1_000_000_000L) : 0;
    }
    public static String getLastResult() { return lastResult; }
    public static String getLastFile() { return lastFile; }
}
