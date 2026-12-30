package com.rs.frameengine;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

/**
 * Configurable performance HUD. Generated count tracks successful GPU interpolation draws,
 * not confirmed physical display presentations.
 */
public final class FrameOverlay {
    private static final int BASE_WIDTH = 190;

    private FrameOverlay() {}

    public static void render(GuiGraphics graphics) {
        Minecraft client = Minecraft.getInstance();
        if (BenchmarkRecorder.isAssistantVisible()) {
            renderAssistant(graphics, client);
        }
        if (!EngineConfig.isOverlayEnabled() || !FrameTelemetry.isInWorld()) return;
        int scale = EngineConfig.getScalePercent();
        int width = BASE_WIDTH * scale / 100;
        int fpsRows = (EngineConfig.isShowRealFps() ? 1 : 0)
                + (EngineConfig.isShowGeneratedFps() ? 1 : 0)
                + (EngineConfig.isShowTotalFps() ? 1 : 0);
        int detailRows = EngineConfig.isCompactHud() ? 0 : 7;
        int height = Math.max(28, (24 + fpsRows * 12 + detailRows * 12) * scale / 100);
        int availableX = Math.max(0, client.getWindow().getGuiScaledWidth() - width);
        int availableY = Math.max(0, client.getWindow().getGuiScaledHeight() - height);
        int left = availableX * EngineConfig.getPositionX() / 100;
        int top = availableY * EngineConfig.getPositionY() / 100;

        int opacity = EngineConfig.getOpacityPercent();
        int backgroundAlpha = 0xD9 * opacity / 100;
        int accentAlpha = 0xFF * opacity / 100;
        int backgroundColor = (backgroundAlpha << 24) | 0x000D1720;
        int accentColor = (accentAlpha << 24) | 0x00D93645;

        int unit = scale;
        graphics.fill(left, top, left + width, top + height, backgroundColor);
        graphics.fill(left, top, left + Math.max(2, 2 * unit / 100), top + height, accentColor);
        graphics.fill(left, top + Math.max(2, 2 * unit / 100), left + width, top + Math.max(3, 3 * unit / 100),
                (accentAlpha << 24) | 0x00D8B45A);

        graphics.drawString(client.font, "❄ RS PERFORMANCE", left + 8 * unit / 100, top + 5 * unit / 100, 0xFFFFE6B0, true);
        int lineY = top + 18 * unit / 100;
        int lineStep = 12 * unit / 100;
        if (EngineConfig.isShowRealFps()) {
            graphics.drawString(client.font, "REAL FPS  " + FrameTelemetry.getRealFps() + " FPS",
                    left + 8 * unit / 100, lineY, 0xFFFFFFFF, true);
            lineY += lineStep;
        }
        if (EngineConfig.isShowGeneratedFps()) {
            graphics.drawString(client.font, "GENERATED FPS  " + FrameTelemetry.getGeneratedFps() + " FPS",
                    left + 8 * unit / 100, lineY, 0xFFFF7777, true);
            lineY += lineStep;
        }
        if (EngineConfig.isShowTotalFps()) {
            graphics.drawString(client.font, "TOTAL FPS  " + FrameTelemetry.getTotalFps() + " FPS",
                    left + 8 * unit / 100, lineY, 0xFF9FE6C1, true);
            lineY += lineStep;
        }
        if (!EngineConfig.isCompactHud()) {
            graphics.drawString(client.font, "FRAME  " + formatMs(FrameTelemetry.getAverageFrameTimeMs()) + " ms",
                    left + 8 * unit / 100, lineY, 0xFFCCCCCC, true);
            lineY += lineStep;
            graphics.drawString(client.font, "1% LOW  " + FrameTelemetry.getOnePercentLowFps() + " FPS",
                    left + 8 * unit / 100, lineY, 0xFFCCCCCC, true);
            lineY += lineStep;
            graphics.drawString(client.font, "JITTER  " + formatMs(FrameTelemetry.getFrameTimeJitterMs())
                            + " ms  HITCH  " + FrameTelemetry.getHitchCount(),
                    left + 8 * unit / 100, lineY, 0xFFCCCCCC, true);
            lineY += lineStep;
            String gpuMain = GpuTimerQueryRing.hasSamples()
                    ? formatMs(GpuTimerQueryRing.getLastMainPassMs()) + " ms AVG "
                            + formatMs(GpuTimerQueryRing.getAverageMainPassMs())
                    : "--";
            graphics.drawString(client.font, "GPU MAIN  " + gpuMain,
                    left + 8 * unit / 100, lineY, 0xFFCCCCCC, true);
            lineY += lineStep;
            graphics.drawString(client.font, "GPU GEN SUBMITTED  " + FrameGenerationController.getGeneratedFrames()
                            + "  •  MODE x" + formatFactor(FrameGenerationController.getOutputFactor()),
                    left + 8 * unit / 100, lineY, 0xFFFF6666, true);
            lineY += lineStep;
            String cpuSubmit = FrameGenerationProfiler.hasSamples()
                    ? formatMs(FrameGenerationProfiler.getLastCpuSubmitMs()) + " ms AVG "
                            + formatMs(FrameGenerationProfiler.getAverageCpuSubmitMs())
                    : "--";
            graphics.drawString(client.font, "RS CPU SUBMIT  " + cpuSubmit,
                    left + 8 * unit / 100, lineY, 0xFFCCCCCC, true);
            lineY += lineStep;
            String rifeLine = RifeFramePipeline.isRequested()
                    ? "RIFE  " + RifeFramePipeline.getStatus()
                            + "  •  " + RifeFramePipeline.getAcceleratorName()
                            + "  " + formatMs(RifeFramePipeline.getInferenceMs()) + " ms"
                            + "  OUT " + RifeFramePipeline.getPublished()
                    : "RIFE AI  OFF";
            graphics.drawString(client.font, rifeLine,
                    left + 8 * unit / 100, lineY, 0xFF9FE6C1, true);
        }
    }

    private static void renderAssistant(GuiGraphics graphics, Minecraft client) {
        int screenWidth = client.getWindow().getGuiScaledWidth();
        int screenHeight = client.getWindow().getGuiScaledHeight();
        int width = Math.min(340, screenWidth - 16);
        int height = 82;
        int left = (screenWidth - width) / 2;
        int top = Math.max(8, screenHeight - height - 14);
        int alpha = 0xEE;
        graphics.fill(left, top, left + width, top + height, (alpha << 24) | 0x000D1720);
        graphics.fill(left, top, left + 3, top + height, 0xFFD93645);
        graphics.fill(left + 3, top, left + width, top + 2, 0xFFD8B45A);
        graphics.fill(left + width - 3, top, left + width, top + height, 0xFF2E765A);
        graphics.drawString(client.font, "❄ " + BenchmarkRecorder.getAssistantTitle(),
                left + 11, top + 7, 0xFFFFE6B0, true);

        String first;
        String second = "";
        switch (BenchmarkRecorder.getStage()) {
            case INTRO -> {
                first = "Привет! Я помощник по оптимизации.";
                second = "Проверим телефон и Minecraft. Ну что, приступаем?";
            }
            case RUN_JUMP -> {
                first = "Пробегись по миру вприпрыжку!";
                second = "Выполняй задание ещё " + BenchmarkRecorder.getStageSecondsRemaining() + " сек.";
            }
            case CAMERA_TURNS -> {
                first = "Теперь резко поворачивай камерой.";
                second = "Продолжай ещё " + BenchmarkRecorder.getStageSecondsRemaining() + " сек.";
            }
            case WALK -> {
                first = "Теперь спокойно походи по миру.";
                second = "Осталось " + BenchmarkRecorder.getStageSecondsRemaining() + " сек.";
            }
            case OPTIMIZING -> {
                first = "Анализирую результаты и меняю настройки...";
                second = "Не закрывай Minecraft.";
            }
            case VERIFY_RUN_JUMP -> {
                first = "Контрольный замер: бег и прыжки.";
                second = "Повтори первое задание ещё " + BenchmarkRecorder.getStageSecondsRemaining() + " сек.";
            }
            case VERIFY_CAMERA_TURNS -> {
                first = "Контрольный замер: повороты камеры.";
                second = "Повтори резкие повороты ещё " + BenchmarkRecorder.getStageSecondsRemaining() + " сек.";
            }
            case VERIFY_WALK -> {
                first = "Контрольный замер: обычная ходьба.";
                second = "Повтори прогулку ещё " + BenchmarkRecorder.getStageSecondsRemaining() + " сек.";
            }
            case COMPLETE -> {
                first = BenchmarkRecorder.wasStoppedEarly()
                        ? "Тест остановлен." : "Проверка завершена.";
                second = BenchmarkRecorder.getCompletionStatus();
            }
            default -> {
                first = "Подготовка...";
            }
        }
        String retryHint = BenchmarkRecorder.getAssistantRetryHint();
        if (!retryHint.isEmpty()) second = retryHint;
        graphics.drawString(client.font, first, left + 11, top + 27, 0xFFFFFFFF, true);
        if (!second.isEmpty()) {
            graphics.drawString(client.font, second, left + 11, top + 43, 0xFFCCCCCC, true);
        }
        int progress = BenchmarkRecorder.getProgressStep();
        graphics.fill(left + 11, top + 65, left + width - 11, top + 69, 0xFF26333C);
        if (progress > 0) {
            int progressWidth = (width - 22) * Math.min(progress, 8) / 8;
            graphics.fill(left + 11, top + 65, left + 11 + progressWidth, top + 69, 0xFFD8B45A);
        }
        graphics.drawString(client.font, "ШАГ " + Math.min(progress + 1, 8) + "/8",
                left + width - 54, top + 53, 0xFFAAAAAA, true);
    }

    private static String formatFactor(double value) {
        return value == Math.rint(value) ? Long.toString((long) value) : String.format(java.util.Locale.ROOT, "%.1f", value);
    }

    private static String formatMs(double value) {
        return Double.isFinite(value) ? Double.toString(Math.round(value * 10.0) / 10.0) : "0.0";
    }
}
