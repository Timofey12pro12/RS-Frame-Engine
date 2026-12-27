package com.rs.frameengine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;

/**
 * One-button guided benchmark flow: assistant prompts, movement sampling,
 * then automatic safe optimization and a final report.
 */
public final class BenchmarkRecorder {
    public enum Stage {
        INTRO, RUN_JUMP, CAMERA_TURNS, WALK, OPTIMIZING, VERIFY_RUN_JUMP, VERIFY_CAMERA_TURNS, VERIFY_WALK, COMPLETE
    }

    private static final long INTRO_NANOS = 4_000_000_000L;
    private static final long STAGE_NANOS = 20_000_000_000L;
    private static final long RETRY_STAGE_NANOS = 10_000_000_000L;
    private static final int MAX_ACTIVITY_RETRIES = 2;
    private static final long HITCH_THRESHOLD_NANOS = 50_000_000L;
    private static final long MAX_BENCHMARK_FRAME_INTERVAL_NANOS = 1_000_000_000L;
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");
    private static final List<Long> samples = new ArrayList<>();
    private static final List<Long> stageSamples = new ArrayList<>();
    private static final List<Long> baselineSamples = new ArrayList<>();
    private static final List<Long> verificationSamples = new ArrayList<>();
    private static final List<Long> failedSamples = new ArrayList<>();
    private static final List<Double> baselineGpuMainMs = new ArrayList<>();
    private static final List<Double> verificationGpuMainMs = new ArrayList<>();
    private static final List<Double> otherGpuMainMs = new ArrayList<>();
    private static final List<ActivitySample> activitySamples = new ArrayList<>();
    private record ActivitySample(String phase, String stage, double travelBlocks, double netDistanceBlocks,
                                   double yawDegrees, double pitchDegrees, int jumps,
                                   double verticalRangeBlocks, int frameIntervals, int retries) {}
    private static double baselineOnePercentLow;
    private static double verificationOnePercentLow;
    private static boolean captureEnabledAtBenchmarkStart;
    private static long captureSubmittedAtBenchmarkStart;
    private static long captureCompletedAtBenchmarkStart;
    private static long captureDroppedAtBenchmarkStart;
    private static long captureFailedAtBenchmarkStart;
    private static long captureMapCopySamplesAtBenchmarkStart;
    private static long captureMapCopyTotalNanosAtBenchmarkStart;
    private static long captureReservedBytesAtBenchmarkStart;
    private static double captureRateLimitAtBenchmarkStart;
    private static boolean analysisEnabledAtBenchmarkStart;
    private static long analysisSubmittedAtBenchmarkStart;
    private static long analysisCompletedAtBenchmarkStart;
    private static long analysisDroppedAtBenchmarkStart;
    private static long analysisFailedAtBenchmarkStart;
    private static boolean frameGenerationEnabledAtBenchmarkStart;
    private static long frameGenerationGeneratedAtBenchmarkStart;
    private static long frameGenerationRealAtBenchmarkStart;
    private static long frameGenerationFailedAtBenchmarkStart;
    private static long frameGenerationSkippedAtBenchmarkStart;

    private static Stage stage = Stage.COMPLETE;
    private static boolean active;
    private static boolean finishPending;
    private static long stageStartedAtNanos;
    private static String lastResult = "Тест ещё не запускался";
    private static String lastFile = "";
    private static String optimizationReport = "";
    private static double baselineFps;
    private static double optimizedFps;
    private static boolean stoppedEarly;
    private static long assistantVisibleUntilNanos;
    private static long currentStageDurationNanos = STAGE_NANOS;
    private static int stageRetries;
    private static String stageRetryHint = "";
    private static String activityFailureReason = "";
    private static boolean activityInitialized;
    private static double lastPlayerX, lastPlayerY, lastPlayerZ;
    private static double stageStartX, stageStartZ;
    private static double stageTravelBlocks;
    private static double stageYawTravelDegrees;
    private static double stagePitchTravelDegrees;
    private static double stageMinY, stageMaxY;
    private static int stageJumpCount;
    private static float lastPlayerYaw, lastPlayerPitch;
    private static boolean lastPlayerOnGround;

    private BenchmarkRecorder() {}

    public static void start() {
        if (active) return;
        if (OptimizationManager.hasPendingRollback()) {
            lastResult = "Обнаружено незавершённое восстановление. Перезапусти мир или игру и проверь журнал.";
            RSFrameEngineClient.LOGGER.warn("Benchmark start blocked by a pending optimization recovery journal.");
            return;
        }
        if (!FrameTelemetry.isInWorld()) {
            lastResult = "Сначала войди в мир Minecraft";
            RSFrameEngineClient.LOGGER.info("Benchmark requires an active Minecraft world.");
            return;
        }
        samples.clear();
        stageSamples.clear();
        baselineSamples.clear();
        verificationSamples.clear();
        failedSamples.clear();
        baselineGpuMainMs.clear();
        verificationGpuMainMs.clear();
        otherGpuMainMs.clear();
        activitySamples.clear();
        baselineOnePercentLow = 0.0;
        verificationOnePercentLow = 0.0;
        captureEnabledAtBenchmarkStart = EngineConfig.isFrameCaptureEnabled();
        captureSubmittedAtBenchmarkStart = FrameCaptureReadback.getSubmittedFrames();
        captureCompletedAtBenchmarkStart = FrameCaptureReadback.getCompletedFrames();
        captureDroppedAtBenchmarkStart = FrameCaptureReadback.getDroppedFrames();
        captureFailedAtBenchmarkStart = FrameCaptureReadback.getFailedFrames();
        captureMapCopySamplesAtBenchmarkStart = FrameCaptureReadback.getMapCopySamples();
        captureMapCopyTotalNanosAtBenchmarkStart = FrameCaptureReadback.getMapCopyTotalNanos();
        captureReservedBytesAtBenchmarkStart = FrameCaptureReadback.getAllocatedBufferBytes();
        captureRateLimitAtBenchmarkStart = FrameCaptureReadback.getAdaptiveCaptureRateLimitFps();
        analysisEnabledAtBenchmarkStart = FrameAnalysisWorker.isEnabled();
        analysisSubmittedAtBenchmarkStart = FrameAnalysisWorker.getSubmitted();
        analysisCompletedAtBenchmarkStart = FrameAnalysisWorker.getCompleted();
        analysisDroppedAtBenchmarkStart = FrameAnalysisWorker.getDropped();
        analysisFailedAtBenchmarkStart = FrameAnalysisWorker.getFailed();
        frameGenerationEnabledAtBenchmarkStart = FrameGenerationController.isEnabled();
        frameGenerationGeneratedAtBenchmarkStart = FrameGenerationController.getGeneratedFrames();
        frameGenerationRealAtBenchmarkStart = FrameGenerationController.getRealFrames();
        frameGenerationFailedAtBenchmarkStart = FrameGenerationController.getFailedPasses();
        frameGenerationSkippedAtBenchmarkStart = FrameGenerationController.getSkippedSlots();
        finishPending = false;
        active = true;
        stage = Stage.INTRO;
        stageStartedAtNanos = System.nanoTime();
        currentStageDurationNanos = INTRO_NANOS;
        stageRetries = 0;
        stageRetryHint = "";
        activityFailureReason = "";
        activityInitialized = false;
        lastFile = "";
        optimizationReport = "";
        baselineFps = 0.0;
        optimizedFps = 0.0;
        assistantVisibleUntilNanos = 0L;
        stoppedEarly = false;
        RSFrameEngineClient.LOGGER.info("RS Benchmark assistant started.");
    }

    /** F7 acts as a safety stop while the guided flow is running. */
    public static void toggle() {
        if (active) {
            finishPending = true;
            return;
        }
        start();
    }

    public static void recordFrame(long frameIntervalNanos) {
        if (!active || frameIntervalNanos <= 0L
                || frameIntervalNanos > MAX_BENCHMARK_FRAME_INTERVAL_NANOS
                || stage == Stage.INTRO || stage == Stage.OPTIMIZING || stage == Stage.COMPLETE) return;
        stageSamples.add(frameIntervalNanos);
    }

    /** Called from END_CLIENT_TICK; optimization and file I/O stay off the render callback. */
    public static void tick(Minecraft client) {
        if (!active) return;
        if (!FrameTelemetry.isInWorld()) {
            recordInterruptedActivity();
            failedSamples.addAll(stageSamples);
            if (stage == Stage.VERIFY_RUN_JUMP || stage == Stage.VERIFY_CAMERA_TURNS || stage == Stage.VERIFY_WALK) {
                verificationSamples.clear();
                verificationSamples.addAll(samples);
            } else if (stage == Stage.RUN_JUMP || stage == Stage.CAMERA_TURNS || stage == Stage.WALK) {
                baselineSamples.clear();
                baselineSamples.addAll(samples);
            }
            stageSamples.clear();
            if (OptimizationManager.hasPendingRollback()) {
                optimizationReport += "; закрытие мира: " + OptimizationManager.rollback(client);
            }
            stoppedEarly = true;
            completeFlow(client, true);
            lastResult = "Benchmark прерван: мир был закрыт";
            return;
        }
        if (finishPending) {
            finishPending = false;
            recordInterruptedActivity();
            failedSamples.addAll(stageSamples);
            if (stage == Stage.VERIFY_RUN_JUMP || stage == Stage.VERIFY_CAMERA_TURNS
                    || stage == Stage.VERIFY_WALK) {
                verificationSamples.clear();
                verificationSamples.addAll(samples);
                optimizationReport += "; ручная остановка: " + OptimizationManager.rollback(client);
            } else if (stage == Stage.RUN_JUMP || stage == Stage.CAMERA_TURNS || stage == Stage.WALK) {
                baselineSamples.clear();
                baselineSamples.addAll(samples);
            }
            stageSamples.clear();
            completeFlow(client, true);
            return;
        }

        updateStageActivity(client);
        long elapsed = System.nanoTime() - stageStartedAtNanos;
        if (stage == Stage.INTRO && elapsed >= currentStageDurationNanos) {
            advance(Stage.RUN_JUMP, client);
        } else if (stage == Stage.RUN_JUMP && elapsed >= currentStageDurationNanos) {
            if (completeMovementStage(client)) advance(Stage.CAMERA_TURNS, client);
        } else if (stage == Stage.CAMERA_TURNS && elapsed >= currentStageDurationNanos) {
            if (completeMovementStage(client)) advance(Stage.WALK, client);
        } else if (stage == Stage.WALK && elapsed >= currentStageDurationNanos) {
            if (completeMovementStage(client)) {
                baselineFps = calculateAverageFps(samples);
                baselineOnePercentLow = calculateOnePercentLowFps(samples);
                baselineSamples.clear();
                baselineSamples.addAll(samples);
                stage = Stage.OPTIMIZING;
                stageStartedAtNanos = System.nanoTime();
                currentStageDurationNanos = 0L;
                optimizationReport = OptimizationManager.apply(client);
                samples.clear();
                if (optimizationReport.contains("Ошибка оптимизации") || !OptimizationManager.hasPendingRollback()) {
                    if (OptimizationManager.hasPendingRollback()) {
                        optimizationReport += "; повторное восстановление: " + OptimizationManager.rollback(client);
                    }
                    active = false;
                    stage = Stage.COMPLETE;
                    finishPending = false;
                    stoppedEarly = true;
                    assistantVisibleUntilNanos = System.nanoTime() + 8_000_000_000L;
                    completeFlow(client, true);
                    lastResult = "Оптимизация не завершена. Контрольный проход отменён.";
                    return;
                }
                advance(Stage.VERIFY_RUN_JUMP, client);
            }
        } else if (stage == Stage.VERIFY_RUN_JUMP && elapsed >= currentStageDurationNanos) {
            if (completeMovementStage(client)) advance(Stage.VERIFY_CAMERA_TURNS, client);
        } else if (stage == Stage.VERIFY_CAMERA_TURNS && elapsed >= currentStageDurationNanos) {
            if (completeMovementStage(client)) advance(Stage.VERIFY_WALK, client);
        } else if (stage == Stage.VERIFY_WALK && elapsed >= currentStageDurationNanos) {
            if (completeMovementStage(client)) {
                optimizedFps = calculateAverageFps(samples);
                verificationOnePercentLow = calculateOnePercentLowFps(samples);
                verificationSamples.clear();
                verificationSamples.addAll(samples);
                String activityMismatch = movementComparisonProblem();
                if (baselineFps <= 0.0 || optimizedFps <= 0.0
                        || baselineSamples.size() < 10 || verificationSamples.size() < 10
                        || !activityMismatch.isEmpty()) {
                    String rollback = OptimizationManager.rollback(client);
                    String reason = activityMismatch.isEmpty()
                            ? "недостаточно данных в исходном или контрольном проходе"
                            : "проходы отличаются: " + activityMismatch;
                    optimizationReport += "; " + rollback + " (" + reason + ")";
                } else {
                    boolean averageRegressed = optimizedFps < baselineFps * 0.95;
                    boolean onePercentLowRegressed = baselineOnePercentLow > 0.0
                            && verificationOnePercentLow > 0.0
                            && verificationOnePercentLow < baselineOnePercentLow * 0.85;
                    if (averageRegressed || onePercentLowRegressed) {
                        String rollback = OptimizationManager.rollback(client);
                        String reason = averageRegressed
                                ? "средний FPS снизился более чем на 5%"
                                : "1% low снизился более чем на 15%";
                        optimizationReport += "; " + rollback + " (регрессия производительности: " + reason + ")";
                    } else {
                        optimizationReport += "; " + OptimizationManager.commit();
                    }
                }
                completeFlow(client, false);
            }
        }
    }

    private static void advance(Stage next, Minecraft client) {
        stage = next;
        stageStartedAtNanos = System.nanoTime();
        currentStageDurationNanos = next == Stage.INTRO ? INTRO_NANOS : STAGE_NANOS;
        stageRetries = 0;
        stageRetryHint = "";
        stageSamples.clear();
        resetStageActivity(client);
    }

    private static boolean isMovementStage(Stage value) {
        return value == Stage.RUN_JUMP || value == Stage.CAMERA_TURNS || value == Stage.WALK
                || value == Stage.VERIFY_RUN_JUMP || value == Stage.VERIFY_CAMERA_TURNS
                || value == Stage.VERIFY_WALK;
    }

    private static void resetStageActivity(Minecraft client) {
        if (client.player == null) {
            activityInitialized = false;
            return;
        }
        var player = client.player;
        lastPlayerX = stageStartX = player.getX();
        lastPlayerY = player.getY();
        lastPlayerZ = stageStartZ = player.getZ();
        lastPlayerYaw = player.getYRot();
        lastPlayerPitch = player.getXRot();
        lastPlayerOnGround = player.onGround();
        stageTravelBlocks = 0.0;
        stageYawTravelDegrees = 0.0;
        stagePitchTravelDegrees = 0.0;
        stageMinY = stageMaxY = lastPlayerY;
        stageJumpCount = 0;
        activityInitialized = true;
    }

    private static void updateStageActivity(Minecraft client) {
        if (!isMovementStage(stage) || client.player == null) return;
        var player = client.player;
        double x = player.getX();
        double y = player.getY();
        double z = player.getZ();
        float yaw = player.getYRot();
        float pitch = player.getXRot();
        boolean onGround = player.onGround();
        if (!activityInitialized) {
            resetStageActivity(client);
            return;
        }

        double dx = x - lastPlayerX;
        double dz = z - lastPlayerZ;
        double stepDistance = Math.sqrt(dx * dx + dz * dz);
        // Ignore large single-tick teleports so they cannot satisfy a movement task.
        if (Double.isFinite(stepDistance) && stepDistance <= 1.5) stageTravelBlocks += stepDistance;

        stageYawTravelDegrees += Math.abs(wrapDegrees(yaw - lastPlayerYaw));
        stagePitchTravelDegrees += Math.abs(pitch - lastPlayerPitch);
        if (lastPlayerOnGround && !onGround) stageJumpCount++;
        stageMinY = Math.min(stageMinY, y);
        stageMaxY = Math.max(stageMaxY, y);

        lastPlayerX = x;
        lastPlayerY = y;
        lastPlayerZ = z;
        lastPlayerYaw = yaw;
        lastPlayerPitch = pitch;
        lastPlayerOnGround = onGround;
    }

    private static float wrapDegrees(float value) {
        value %= 360.0f;
        if (value >= 180.0f) value -= 360.0f;
        if (value < -180.0f) value += 360.0f;
        return value;
    }

    private static void recordInterruptedActivity() {
        if (!isMovementStage(stage) || !activityInitialized) return;
        double netDistance = Math.hypot(lastPlayerX - stageStartX, lastPlayerZ - stageStartZ);
        activitySamples.add(new ActivitySample("interrupted", stage.name(), stageTravelBlocks, netDistance,
                stageYawTravelDegrees, stagePitchTravelDegrees, stageJumpCount,
                stageMaxY - stageMinY, stageSamples.size(), stageRetries));
    }

    private static boolean completeMovementStage(Minecraft client) {
        double netDistance = Math.hypot(lastPlayerX - stageStartX, lastPlayerZ - stageStartZ);
        boolean valid = switch (stage) {
            case RUN_JUMP, VERIFY_RUN_JUMP ->
                    stageTravelBlocks >= 2.5 && netDistance >= 1.0
                            && (stageJumpCount >= 1 || stageMaxY - stageMinY >= 0.45);
            case CAMERA_TURNS, VERIFY_CAMERA_TURNS ->
                    stageYawTravelDegrees >= 120.0
                            || (stageYawTravelDegrees >= 70.0 && stagePitchTravelDegrees >= 55.0);
            case WALK, VERIFY_WALK -> stageTravelBlocks >= 1.5 && netDistance >= 1.0;
            default -> true;
        };
        if (valid) {
            String phase = stage.name().startsWith("VERIFY_") ? "verification" : "baseline";
            activitySamples.add(new ActivitySample(phase, stage.name(), stageTravelBlocks, netDistance,
                    stageYawTravelDegrees, stagePitchTravelDegrees, stageJumpCount,
                    stageMaxY - stageMinY, stageSamples.size(), stageRetries));
            samples.addAll(stageSamples);
            stageSamples.clear();
            stageRetryHint = "";
            return true;
        }

        if (stageRetries < MAX_ACTIVITY_RETRIES) {
            failedSamples.addAll(stageSamples);
            activitySamples.add(new ActivitySample("retry", stage.name(), stageTravelBlocks, netDistance,
                    stageYawTravelDegrees, stagePitchTravelDegrees, stageJumpCount,
                    stageMaxY - stageMinY, stageSamples.size(), stageRetries + 1));
            stageRetries++;
            stageStartedAtNanos = System.nanoTime();
            currentStageDurationNanos = RETRY_STAGE_NANOS;
            stageSamples.clear();
            stageRetryHint = switch (stage) {
                case RUN_JUMP, VERIFY_RUN_JUMP -> "Не удалось подтвердить бег и прыжок.";
                case CAMERA_TURNS, VERIFY_CAMERA_TURNS -> "Не удалось подтвердить повороты камеры.";
                case WALK, VERIFY_WALK -> "Не удалось подтвердить перемещение.";
                default -> "Повтори задание.";
            };
            resetStageActivity(client);
            return false;
        }

        boolean verification = stage == Stage.VERIFY_RUN_JUMP
                || stage == Stage.VERIFY_CAMERA_TURNS || stage == Stage.VERIFY_WALK;
        activityFailureReason = stageRetryHint.isBlank()
                ? "Не удалось подтвердить выполнение задания Benchmark."
                : stageRetryHint + " Попытки закончились.";
        if (verification) {
            verificationSamples.clear();
            verificationSamples.addAll(samples);
        } else {
            baselineSamples.clear();
            baselineSamples.addAll(samples);
        }
        failedSamples.addAll(stageSamples);
        activitySamples.add(new ActivitySample("failed", stage.name(), stageTravelBlocks, netDistance,
                stageYawTravelDegrees, stagePitchTravelDegrees, stageJumpCount,
                stageMaxY - stageMinY, stageSamples.size(), stageRetries));
        stageSamples.clear();
        if (verification && OptimizationManager.hasPendingRollback()) {
            optimizationReport += "; проверка активности не пройдена: " + OptimizationManager.rollback(client);
        }
        active = false;
        stage = Stage.COMPLETE;
        finishPending = false;
        stoppedEarly = !verification;
        assistantVisibleUntilNanos = System.nanoTime() + 8_000_000_000L;
        lastResult = verification
                ? "Контрольный Benchmark прерван: действия не подтверждены"
                : "Benchmark прерван: действия не подтверждены; оптимизация не применялась";
        completeFlow(client, true);
        return false;
    }

    /**
     * The same three actions must be reasonably similar in both passes.
     * A wildly different movement workload makes a before/after FPS comparison unreliable.
     */
    private static String movementComparisonProblem() {
        String[] measuredStages = {"RUN_JUMP", "CAMERA_TURNS", "WALK"};
        for (String stageName : measuredStages) {
            ActivitySample baseline = findActivitySample("baseline", stageName);
            ActivitySample verification = findActivitySample("verification", "VERIFY_" + stageName);
            if (baseline == null || verification == null) {
                return "нет парных данных для " + stageName;
            }
            if (baseline.frameIntervals() < 10 || verification.frameIntervals() < 10) {
                return stageName + ": менее 10 кадровых интервалов в одном из проходов";
            }

            double baselineMetric = "CAMERA_TURNS".equals(stageName)
                    ? baseline.yawDegrees() : baseline.travelBlocks();
            double verificationMetric = "CAMERA_TURNS".equals(stageName)
                    ? verification.yawDegrees() : verification.travelBlocks();
            if (!withinRatio(baselineMetric, verificationMetric, 0.50, 2.00)) {
                return stageName + ": активность контрольного прохода слишком отличается";
            }
        }
        return "";
    }

    private static ActivitySample findActivitySample(String phase, String stageName) {
        for (ActivitySample sample : activitySamples) {
            if (phase.equals(sample.phase()) && stageName.equals(sample.stage())) return sample;
        }
        return null;
    }

    private static boolean withinRatio(double baseline, double verification, double minRatio, double maxRatio) {
        if (!Double.isFinite(baseline) || !Double.isFinite(verification)
                || baseline <= 0.0 || verification <= 0.0) return false;
        double ratio = verification / baseline;
        return ratio >= minRatio && ratio <= maxRatio;
    }


    private static void completeFlow(Minecraft client, boolean wasStoppedEarly) {
        stoppedEarly = wasStoppedEarly;
        active = false;
        stage = Stage.COMPLETE;
        assistantVisibleUntilNanos = System.nanoTime() + 8_000_000_000L;
        finishPending = false;
        if (samples.size() < 10) {
            lastResult = !activityFailureReason.isBlank()
                    ? "Неполный Benchmark: " + activityFailureReason
                    : "Неполный Benchmark: недостаточно данных для анализа";
            saveCsv(0.0, 0.0, 0.0, 0.0, 0.0, 0, wasStoppedEarly);
            RSFrameEngineClient.LOGGER.info("RS Benchmark incomplete: {}, optimization={}, file={}",
                    lastResult, optimizationReport, lastFile);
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
        double squared = 0.0;
        for (long value : samples) {
            double difference = value - mean;
            squared += difference * difference;
        }
        double jitterMs = Math.sqrt(squared / samples.size()) / 1_000_000.0;
        double fps = 1_000_000_000.0 / mean;
        double p95 = percentile(sorted, 0.95) / 1_000_000.0;
        double p99 = percentile(sorted, 0.99) / 1_000_000.0;
        int lowCount = Math.max(1, (int) Math.ceil(sorted.size() * 0.01));
        long slowTotal = 0L;
        for (int i = sorted.size() - lowCount; i < sorted.size(); i++) slowTotal += sorted.get(i);
        double onePercentLow = lowCount * 1_000_000_000.0 / slowTotal;

        String comparison = baselineFps > 0.0 && optimizedFps > 0.0
                ? String.format(Locale.ROOT, " | до %.1f → после %.1f FPS (%+.1f%%)",
                        baselineFps, optimizedFps, ((optimizedFps - baselineFps) / baselineFps) * 100.0)
                : " | сравнение недоступно";
        lastResult = String.format(Locale.ROOT,
                "%.1f FPS avg | 1%% low %.1f | jitter %.1f ms | p95 %.1f ms | hitches %d%s",
                fps, onePercentLow, jitterMs, p95, hitches, comparison);
        saveCsv(fps, onePercentLow, jitterMs, p95, p99, hitches, wasStoppedEarly);
        RSFrameEngineClient.LOGGER.info("RS Benchmark complete: {}, optimization={}, file={}",
                lastResult, optimizationReport, lastFile);
    }

    private static double calculateAverageFps(List<Long> values) {
        if (values.isEmpty()) return 0.0;
        long total = 0L;
        for (long value : values) total += value;
        return total > 0L ? values.size() * 1_000_000_000.0 / total : 0.0;
    }

    private static double calculateOnePercentLowFps(List<Long> values) {
        if (values.isEmpty()) return 0.0;
        List<Long> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int lowCount = Math.max(1, (int) Math.ceil(sorted.size() * 0.01));
        long slowTotal = 0L;
        for (int i = sorted.size() - lowCount; i < sorted.size(); i++) slowTotal += sorted.get(i);
        return slowTotal > 0L ? lowCount * 1_000_000_000.0 / slowTotal : 0.0;
    }

    private static long percentile(List<Long> sorted, double percentile) {
        int index = (int) Math.ceil(percentile * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(sorted.size() - 1, index)));
    }

    private static void saveCsv(double fps, double onePercentLow, double jitterMs,
                                double p95, double p99, int hitches, boolean stoppedEarly) {
        Path temporary = null;
        try {
            Path directory = FabricLoader.getInstance().getConfigDir()
                    .resolve("rs-frame-engine").resolve("benchmarks");
            Files.createDirectories(directory);
            Path file = directory.resolve("benchmark-" + LocalDateTime.now().format(FILE_TIME) + ".csv");
            StringBuilder csv = new StringBuilder();
            Runtime runtime = Runtime.getRuntime();
            long heapUsedMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024L * 1024L);
            long heapCommittedMb = runtime.totalMemory() / (1024L * 1024L);
            long heapMaxMb = runtime.maxMemory() / (1024L * 1024L);
            csv.append("metric,value\n")
                    .append("flow_completed,").append(!stoppedEarly).append('\n')
                    .append("activity_failure_reason,").append(csvValue(activityFailureReason)).append('\n')
                    .append("os_name,").append(csvValue(System.getProperty("os.name", "unknown"))).append('\n')
                    .append("os_arch,").append(csvValue(System.getProperty("os.arch", "unknown"))).append('\n')
                    .append("java_version,").append(csvValue(System.getProperty("java.version", "unknown"))).append('\n')
                    .append("available_processors,").append(runtime.availableProcessors()).append('\n')
                    .append("java_heap_used_mb,").append(heapUsedMb).append('\n')
                    .append("java_heap_committed_mb,").append(heapCommittedMb).append('\n')
                    .append("java_heap_max_mb,").append(heapMaxMb).append('\n')
                    .append("renderer,").append(csvValue(RendererProbe.getDisplayName())).append('\n')
                    .append("gpu_timer_query_available,").append(RendererProbe.isGpuTimerQueryAvailable()).append('\n')
                    .append("gpu_main_pass_measurement_source,").append("fabric_start_main_end_main_timestamp_queries").append('\n')
                    .append("baseline_gpu_main_samples,").append(baselineGpuMainMs.size()).append('\n')
                    .append("verification_gpu_main_samples,").append(verificationGpuMainMs.size()).append('\n')
                    .append("other_gpu_main_samples,").append(otherGpuMainMs.size()).append('\n')
                    .append("gpu_main_dropped_samples,").append(GpuTimerQueryRing.getDroppedSampleCount()).append('\n')
                    .append("capture_enabled_at_benchmark_start,").append(captureEnabledAtBenchmarkStart).append('\n')
                    .append("capture_enabled_at_report,").append(EngineConfig.isFrameCaptureEnabled()).append('\n')
                    .append("capture_reserved_bytes_at_benchmark_start,").append(captureReservedBytesAtBenchmarkStart).append('\n')
                    .append("capture_reserved_bytes_at_report,").append(FrameCaptureReadback.getAllocatedBufferBytes()).append('\n')
                    .append("capture_rate_limit_fps_at_benchmark_start,").append(captureRateLimitAtBenchmarkStart).append('\n')
                    .append("capture_rate_limit_fps_at_report,").append(FrameCaptureReadback.getAdaptiveCaptureRateLimitFps()).append('\n')
                    .append("capture_submitted_during_benchmark,").append(Math.max(0L, FrameCaptureReadback.getSubmittedFrames() - captureSubmittedAtBenchmarkStart)).append('\n')
                    .append("capture_completed_during_benchmark,").append(Math.max(0L, FrameCaptureReadback.getCompletedFrames() - captureCompletedAtBenchmarkStart)).append('\n')
                    .append("capture_dropped_during_benchmark,").append(Math.max(0L, FrameCaptureReadback.getDroppedFrames() - captureDroppedAtBenchmarkStart)).append('\n')
                    .append("capture_failed_during_benchmark,").append(Math.max(0L, FrameCaptureReadback.getFailedFrames() - captureFailedAtBenchmarkStart)).append('\n')
                    .append("capture_map_copy_samples_during_benchmark,").append(Math.max(0L, FrameCaptureReadback.getMapCopySamples() - captureMapCopySamplesAtBenchmarkStart)).append('\n')
                    .append("capture_map_copy_total_ms_during_benchmark,").append(String.format(Locale.ROOT, "%.3f", Math.max(0L, FrameCaptureReadback.getMapCopyTotalNanos() - captureMapCopyTotalNanosAtBenchmarkStart) / 1_000_000.0)).append('\n')
                    .append("capture_map_copy_average_ms_during_benchmark,").append(formatCaptureMapCopyAverage()).append('\n')
                    .append("capture_map_copy_max_ms_at_report,").append(String.format(Locale.ROOT, "%.3f", FrameCaptureReadback.getMaxMapCopyMs())).append('\n')
                    .append("capture_frame_pair_ready_at_report,").append(FrameCaptureReadback.hasFramePair()).append('\n')
                    .append("native_core_available_at_report,").append(NativeFrameCore.isAvailable()).append('\n')
                    .append("analysis_enabled_at_benchmark_start,").append(analysisEnabledAtBenchmarkStart).append('\n')
                    .append("analysis_enabled_at_report,").append(FrameAnalysisWorker.isEnabled()).append('\n')
                    .append("analysis_submitted_during_benchmark,").append(Math.max(0L, FrameAnalysisWorker.getSubmitted() - analysisSubmittedAtBenchmarkStart)).append('\n')
                    .append("analysis_completed_during_benchmark,").append(Math.max(0L, FrameAnalysisWorker.getCompleted() - analysisCompletedAtBenchmarkStart)).append('\n')
                    .append("analysis_dropped_during_benchmark,").append(Math.max(0L, FrameAnalysisWorker.getDropped() - analysisDroppedAtBenchmarkStart)).append('\n')
                    .append("analysis_failed_during_benchmark,").append(Math.max(0L, FrameAnalysisWorker.getFailed() - analysisFailedAtBenchmarkStart)).append('\n')
                    .append("analysis_midpoint_ready_at_report,").append(FrameAnalysisWorker.hasMidpointFrame()).append('\n')
                    .append("analysis_midpoint_sequence_at_report,").append(FrameAnalysisWorker.getLastMidpointSequence()).append('\n')
                    .append("analysis_last_duration_ms_at_report,").append(String.format(Locale.ROOT, "%.3f", FrameAnalysisWorker.getLastDurationMs())).append('\n')
                    .append("analysis_last_valid_motion_blocks_at_report,").append(FrameAnalysisWorker.getLastValidBlocks()).append('\n')
                    .append("analysis_last_total_motion_blocks_at_report,").append(FrameAnalysisWorker.getLastTotalBlocks()).append('\n')
                    .append("frame_generation_enabled_at_benchmark_start,").append(frameGenerationEnabledAtBenchmarkStart).append('\n')
                    .append("frame_generation_enabled_at_report,").append(FrameGenerationController.isEnabled()).append('\n')
                    .append("frame_generation_output_factor,").append(FrameGenerationController.getOutputFactor()).append('\n')
                    .append("frame_generation_gpu_draws_during_benchmark,").append(Math.max(0L, FrameGenerationController.getGeneratedFrames() - frameGenerationGeneratedAtBenchmarkStart)).append('\n')
                    .append("frame_generation_real_frames_during_benchmark,").append(Math.max(0L, FrameGenerationController.getRealFrames() - frameGenerationRealAtBenchmarkStart)).append('\n')
                    .append("frame_generation_failed_passes_during_benchmark,").append(Math.max(0L, FrameGenerationController.getFailedPasses() - frameGenerationFailedAtBenchmarkStart)).append('\n')
                    .append("frame_generation_skipped_slots_during_benchmark,").append(Math.max(0L, FrameGenerationController.getSkippedSlots() - frameGenerationSkippedAtBenchmarkStart)).append('\n')
                    .append("frame_generation_status_at_report,").append(csvValue(FrameGenerationController.getStatus())).append('\n')
                    .append("frame_generation_measurement_note,").append(csvValue("GPU interpolation draw commands submitted; GPU completion and physical display presentation are not independently confirmed")).append('\n')
                    .append("baseline_gpu_main_average_ms,").append(formatAverage(baselineGpuMainMs)).append('\n')
                    .append("verification_gpu_main_average_ms,").append(formatAverage(verificationGpuMainMs)).append('\n')
                    .append("optimization_committed,").append(optimizationReport.contains("Транзакция оптимизации подтверждена")).append('\n')
                    .append("rollback_pending,").append(OptimizationManager.hasPendingRollback()).append('\n')
                    .append("baseline_frame_intervals,").append(baselineSamples.size()).append('\n')
                    .append("verification_frame_intervals,").append(verificationSamples.size()).append('\n')
                    .append("failed_or_interrupted_frame_intervals,").append(failedSamples.size()).append('\n')
                    .append("baseline_average_fps,").append(String.format(Locale.ROOT, "%.3f", baselineFps)).append('\n')
                    .append("baseline_one_percent_low_fps,").append(String.format(Locale.ROOT, "%.3f", baselineOnePercentLow)).append('\n')
                    .append("verification_average_fps,").append(String.format(Locale.ROOT, "%.3f", optimizedFps)).append('\n')
                    .append("verification_one_percent_low_fps,").append(String.format(Locale.ROOT, "%.3f", verificationOnePercentLow)).append('\n')
                    .append("verification_change_percent,").append(baselineFps > 0.0 && optimizedFps > 0.0
                            ? String.format(Locale.ROOT, "%.3f", ((optimizedFps - baselineFps) / baselineFps) * 100.0) : "n/a").append('\n')
                    .append("one_percent_low_change_percent,").append(baselineOnePercentLow > 0.0 && verificationOnePercentLow > 0.0
                            ? String.format(Locale.ROOT, "%.3f", ((verificationOnePercentLow - baselineOnePercentLow) / baselineOnePercentLow) * 100.0) : "n/a").append('\n')
                    .append("measurement_source,minecraft_game_renderer_render_return\n")
                    .append("captured_frame_intervals,").append(samples.size()).append('\n')
                    .append("average_fps,").append(String.format(Locale.ROOT, "%.3f", fps)).append('\n')
                    .append("one_percent_low_fps,").append(String.format(Locale.ROOT, "%.3f", onePercentLow)).append('\n')
                    .append("frametime_jitter_ms,").append(String.format(Locale.ROOT, "%.4f", jitterMs)).append('\n')
                    .append("p95_ms,").append(String.format(Locale.ROOT, "%.4f", p95)).append('\n')
                    .append("p99_ms,").append(String.format(Locale.ROOT, "%.4f", p99)).append('\n')
                    .append("hitches_50ms_or_more,").append(hitches).append('\n')
                    .append("optimization_report,\"").append(optimizationReport.replace("\"", "\"\"")).append("\"\n")
                    .append("\nphase,frame_index,frame_interval_ns,frame_interval_ms\n");
            appendSamples(csv, "baseline", baselineSamples);
            appendSamples(csv, "verification", verificationSamples);
            csv.append("\ngpu_phase,sample_index,gpu_main_pass_ms\n");
            appendGpuSamples(csv, "baseline", baselineGpuMainMs);
            appendGpuSamples(csv, "verification", verificationGpuMainMs);
            appendGpuSamples(csv, "other_or_outside_benchmark", otherGpuMainMs);
            if (stoppedEarly && verificationSamples.isEmpty() && baselineSamples.isEmpty()) {
                appendSamples(csv, "interrupted", samples);
            }
            appendSamples(csv, "failed_or_interrupted", failedSamples);
            csv.append("\naction_phase,stage,travel_blocks,net_distance_blocks,yaw_degrees,pitch_degrees,jump_events,vertical_range_blocks,frame_intervals,retries\n");
            for (ActivitySample activity : activitySamples) {
                csv.append(activity.phase()).append(',')
                        .append(activity.stage()).append(',')
                        .append(String.format(Locale.ROOT, "%.3f", activity.travelBlocks())).append(',')
                        .append(String.format(Locale.ROOT, "%.3f", activity.netDistanceBlocks())).append(',')
                        .append(String.format(Locale.ROOT, "%.1f", activity.yawDegrees())).append(',')
                        .append(String.format(Locale.ROOT, "%.1f", activity.pitchDegrees())).append(',')
                        .append(activity.jumps()).append(',')
                        .append(String.format(Locale.ROOT, "%.3f", activity.verticalRangeBlocks())).append(',')
                        .append(activity.frameIntervals()).append(',')
                        .append(activity.retries()).append('\n');
            }
            temporary = file.resolveSibling(file.getFileName().toString() + ".tmp");
            Files.writeString(temporary, csv, StandardCharsets.UTF_8);
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
            lastFile = file.toString();
        } catch (IOException exception) {
            if (temporary != null) {
                try { Files.deleteIfExists(temporary); }
                catch (IOException cleanupError) { exception.addSuppressed(cleanupError); }
            }
            lastFile = "Не удалось сохранить CSV";
            RSFrameEngineClient.LOGGER.warn("Could not save RS Benchmark CSV atomically", exception);
        }
    }

    private static String csvValue(String value) {
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private static void appendGpuSamples(StringBuilder csv, String phase, List<Double> values) {
        for (int i = 0; i < values.size(); i++) {
            csv.append(phase).append(',').append(i + 1).append(',')
                    .append(String.format(Locale.ROOT, "%.4f", values.get(i))).append('\n');
        }
    }

    private static String formatCaptureMapCopyAverage() {
        long samples = Math.max(0L,
                FrameCaptureReadback.getMapCopySamples() - captureMapCopySamplesAtBenchmarkStart);
        long nanos = Math.max(0L,
                FrameCaptureReadback.getMapCopyTotalNanos() - captureMapCopyTotalNanosAtBenchmarkStart);
        return String.format(Locale.ROOT, "%.3f", samples == 0L ? 0.0 : nanos / (double) samples / 1_000_000.0);
    }

    private static String formatAverage(List<Double> values) {
        if (values.isEmpty()) return "n/a";
        double total = 0.0;
        for (double value : values) total += value;
        return String.format(Locale.ROOT, "%.4f", total / values.size());
    }

    /** GPU timestamp result is attributed to the phase captured when its query began. */
    public static String getGpuMeasurementPhase() {
        if (!active) return "other";
        return switch (stage) {
            case RUN_JUMP, CAMERA_TURNS, WALK -> "baseline";
            case VERIFY_RUN_JUMP, VERIFY_CAMERA_TURNS, VERIFY_WALK -> "verification";
            default -> "other";
        };
    }

    public static void recordGpuMainPass(String phase, double milliseconds) {
        if (!Double.isFinite(milliseconds) || milliseconds <= 0.0) return;
        switch (phase) {
            case "baseline" -> baselineGpuMainMs.add(milliseconds);
            case "verification" -> verificationGpuMainMs.add(milliseconds);
            default -> otherGpuMainMs.add(milliseconds);
        }
    }

    private static void appendSamples(StringBuilder csv, String phase, List<Long> values) {
        for (int i = 0; i < values.size(); i++) {
            long value = values.get(i);
            csv.append(phase).append(',').append(i + 1).append(',').append(value).append(',')
                    .append(String.format(Locale.ROOT, "%.4f", value / 1_000_000.0)).append('\n');
        }
    }

    public static boolean isActive() { return active; }
    public static boolean isAssistantVisible() { return active || System.nanoTime() < assistantVisibleUntilNanos; }
    public static Stage getStage() { return stage; }
    public static int getStageSecondsRemaining() {
        if (!active) return 0;
        long duration = currentStageDurationNanos;
        return (int) Math.max(0L, (duration - (System.nanoTime() - stageStartedAtNanos) + 999_999_999L) / 1_000_000_000L);
    }
    public static int getProgressStep() {
        return switch (stage) {
            case INTRO -> 0;
            case RUN_JUMP -> 1;
            case CAMERA_TURNS -> 2;
            case WALK -> 3;
            case OPTIMIZING -> 4;
            case VERIFY_RUN_JUMP -> 5;
            case VERIFY_CAMERA_TURNS -> 6;
            case VERIFY_WALK -> 7;
            case COMPLETE -> 8;
        };
    }
    public static String getAssistantRetryHint() {
        return active && stageRetries > 0 && !stageRetryHint.isBlank()
                ? stageRetryHint + " Повтори ещё " + getStageSecondsRemaining() + " сек."
                : "";
    }
    public static String getAssistantTitle() { return "RS • ПОМОЩНИК ПО ОПТИМИЗАЦИИ"; }
    public static String getAssistantMessage() {
        String message = switch (stage) {
            case INTRO -> "Привет! Я помощник по оптимизации. Сейчас проверим телефон и Minecraft. Ну что, приступаем?";
            case RUN_JUMP -> "Пробегись по миру вприпрыжку! Продолжай двигаться до следующего задания.";
            case CAMERA_TURNS -> "Теперь резко поворачивай камерой в разные стороны.";
            case WALK -> "А теперь спокойно походи по миру. Осталось совсем немного!";
            case OPTIMIZING -> "Анализирую результаты и автоматически применяю безопасные настройки...";
            case VERIFY_RUN_JUMP -> "Настройки применены! Повтори бег и прыжки для контрольного замера.";
            case VERIFY_CAMERA_TURNS -> "Теперь повтори резкие повороты камеры.";
            case VERIFY_WALK -> "Повтори обычную прогулку для завершения контрольного замера.";
            case COMPLETE -> getCompletionStatus();
        };
        String retry = getAssistantRetryHint();
        return retry.isEmpty() ? message : message + " " + retry;
    }
    public static String getLastResult() { return lastResult; }
    public static String getLastFile() { return lastFile; }
    public static String getOptimizationReport() { return optimizationReport; }
    public static String getCompletionStatus() {
        if (!activityFailureReason.isBlank()) {
            if (optimizationReport.contains("Откат не завершён")) {
                return "Действия не подтверждены; откат не завершён, журнал сохранён для восстановления.";
            }
            if (optimizationReport.contains("Откат выполнен")) {
                return "Действия не подтверждены. Исходные настройки восстановлены.";
            }
            return "Действия не подтверждены. Оптимизация не применялась.";
        }
        if (optimizationReport.contains("Не удалось удалить журнал")) {
            return "Проверка завершена, но журнал не удалось закрыть. При следующем запуске будет выполнено восстановление.";
        }
        if (optimizationReport.contains("Откат не завершён")) {
            return "Откат не завершён. Журнал восстановления сохранён; проверь конфиг перед следующим Benchmark.";
        }
        if (optimizationReport.contains("недостаточно данных для достоверного сравнения")) {
            return "Недостаточно данных для сравнения. Исходные настройки восстановлены.";
        }
        if (optimizationReport.contains("проходы отличаются:")) {
            return "Проходы получились слишком разными. Настройки восстановлены, сравнение FPS не принято.";
        }
        if (optimizationReport.contains("Ошибка оптимизации")) {
            return optimizationReport.contains("Откат не завершён")
                    ? "Оптимизация не завершена; откат не завершён, журнал сохранён для восстановления."
                    : "Оптимизация не завершена; выполнена попытка возврата исходных настроек.";
        }
        if (stoppedEarly && optimizationReport.contains("Откат выполнен")) {
            return "Тест остановлен; исходные настройки восстановлены.";
        }
        if (stoppedEarly) return "Тест остановлен до применения оптимизации.";
        if (optimizationReport.contains("регрессия производительности")) {
            return "Настройки возвращены: средний FPS или 1% low ухудшились сверх порога.";
        }
        return "Контрольный замер завершён.";
    }
    public static boolean wasStoppedEarly() { return stoppedEarly; }
}
