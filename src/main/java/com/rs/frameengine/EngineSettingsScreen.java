package com.rs.frameengine;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import org.lwjgl.glfw.GLFW;
import net.minecraft.network.chat.Component;
import net.fabricmc.loader.api.FabricLoader;

/** HUD settings with a draggable live preview. */
public final class EngineSettingsScreen extends Screen {
    private static final int PREVIEW_BASE_WIDTH = 190;
    private static final int PREVIEW_BASE_HEIGHT = 106;

    private final Screen parent;
    private boolean draggingPreview;
    private double dragOffsetX;
    private double dragOffsetY;
    private double pointerX;
    private double pointerY;

    public EngineSettingsScreen(Screen parent) {
        super(Component.literal("RS Frame Engine"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        int center = this.width / 2;
        int buttonWidth = Math.min(220, this.width - 24);
        int left = center - buttonWidth / 2;
        int half = (buttonWidth - 6) / 2;
        int y = Math.max(58, Math.min(this.height - 310, this.height / 2 - 145));

        addRenderableWidget(Button.builder(overlayLabel(), button -> {
            EngineConfig.setOverlayEnabled(!EngineConfig.isOverlayEnabled());
            button.setMessage(overlayLabel());
        }).bounds(left, y, buttonWidth, 20).build());

        addRenderableWidget(Button.builder(Component.literal("−  Размер"), button -> {
            EngineConfig.changeScale(-25);
            refreshScreen();
        }).bounds(left, y + 25, half, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Размер  +"), button -> {
            EngineConfig.changeScale(25);
            refreshScreen();
        }).bounds(left + half + 6, y + 25, half, 20).build());

        addRenderableWidget(Button.builder(Component.literal("−  Прозрачность"), button -> {
            EngineConfig.changeOpacity(-10);
            refreshScreen();
        }).bounds(left, y + 50, half, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Прозрачность  +"), button -> {
            EngineConfig.changeOpacity(10);
            refreshScreen();
        }).bounds(left + half + 6, y + 50, half, 20).build());

        addRenderableWidget(Button.builder(Component.literal("←"), button -> EngineConfig.movePosition(-5, 0))
                .bounds(center - 48, y + 78, 28, 20).build());
        addRenderableWidget(Button.builder(Component.literal("↑"), button -> EngineConfig.movePosition(0, -5))
                .bounds(center - 14, y + 78, 28, 20).build());
        addRenderableWidget(Button.builder(Component.literal("↓"), button -> EngineConfig.movePosition(0, 5))
                .bounds(center + 20, y + 78, 28, 20).build());
        addRenderableWidget(Button.builder(Component.literal("→"), button -> EngineConfig.movePosition(5, 0))
                .bounds(center + 54, y + 78, 28, 20).build());

        addRenderableWidget(Button.builder(Component.literal("По центру"), button -> {
            EngineConfig.centerPosition();
            refreshScreen();
        }).bounds(left, y + 104, half, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Следующий пресет"), button -> {
            EngineConfig.nextPosition();
            refreshScreen();
        }).bounds(left + half + 6, y + 104, half, 20).build());

        addRenderableWidget(Button.builder(benchmarkLabel(), button -> {
            BenchmarkRecorder.start();
            if (BenchmarkRecorder.isActive()) onClose();
            else button.setMessage(benchmarkLabel());
        }).bounds(left, y + 160, buttonWidth, 20).build());

        addRenderableWidget(Button.builder(captureLabel(), button -> {
            if (!BenchmarkRecorder.isActive()) {
                EngineConfig.setFrameCaptureEnabled(!EngineConfig.isFrameCaptureEnabled());
                button.setMessage(captureLabel());
            }
        }).bounds(left, y + 186, half, 20).build());

        addRenderableWidget(Button.builder(frameGenerationLabel(), button -> {
            if (!BenchmarkRecorder.isActive()) {
                FrameGenerationController.toggle();
                button.setMessage(frameGenerationLabel());
            }
        }).bounds(left + half + 6, y + 186, half, 20).build());

        addRenderableWidget(Button.builder(analysisLabel(), button -> {
            if (FrameAnalysisWorker.isEnabled()) {
                FrameAnalysisWorker.setEnabled(false);
            } else if (NativeFrameCore.load()) {
                FrameAnalysisWorker.setEnabled(true);
            } else {
                FrameAnalysisWorker.setEnabled(true);
            }
            button.setMessage(analysisLabel());
        }).bounds(left, y + 212, buttonWidth, 20).build());

        addRenderableWidget(Button.builder(profileLabel(), button -> {
            EngineConfig.nextRenderProfile();
            button.setMessage(profileLabel());
        }).bounds(left, y + 238, buttonWidth, 20).build());

        addRenderableWidget(Button.builder(smoothingLabel(), button -> {
            EngineConfig.setFrameSmoothingEnabled(!EngineConfig.isFrameSmoothingEnabled());
            button.setMessage(smoothingLabel());
        }).bounds(left, y + 264, buttonWidth, 20).build());

        addRenderableWidget(Button.builder(Component.literal("− Сглаживание"), button -> {
            EngineConfig.changeSmoothingStrength(-10);
            refreshScreen();
        }).bounds(left, y + 290, half, 20).build());

        addRenderableWidget(Button.builder(rifeLabel(), button -> {
            if (BenchmarkRecorder.isActive()) {
                button.setMessage(Component.literal("RIFE AI: недоступно во время Benchmark"));
                return;
            }
            if (RifeFramePipeline.isRequested()) {
                RifeFramePipeline.stop();
                button.setMessage(rifeLabel());
                return;
            }
            EngineConfig.setFrameCaptureEnabled(true);
            if (!FrameGenerationController.isEnabled()) FrameGenerationController.toggle();
            boolean queued = RifeFramePipeline.requestStart(
                    FabricLoader.getInstance().getConfigDir().resolve("rs-frame-engine/models"));
            button.setMessage(queued ? Component.literal("RIFE AI: запуск…") : rifeLabel());
        }).bounds(left, y + 316, buttonWidth, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Сглаживание +"), button -> {
            EngineConfig.changeSmoothingStrength(10);
            refreshScreen();
        }).bounds(left + half + 6, y + 290, half, 20).build());

        addRenderableWidget(Button.builder(Component.literal("Готово"), button -> onClose())
                .bounds(left, y + 132, buttonWidth, 20).build());
    }

    private void refreshScreen() {
        if (this.minecraft != null) this.minecraft.setScreen(new EngineSettingsScreen(parent));
    }

    private static Component overlayLabel() {
        return Component.literal("FPS Overlay: " + (EngineConfig.isOverlayEnabled() ? "ВКЛ" : "ВЫКЛ"));
    }

    private static Component benchmarkLabel() {
        return Component.literal("Benchmark");
    }

    private static Component captureLabel() {
        return Component.literal("GPU Readback: " + (EngineConfig.isFrameCaptureEnabled() ? "ВКЛ" : "ВЫКЛ"));
    }

    private static Component frameGenerationLabel() {
        return Component.literal("GPU Frame Generation x3: "
                + (FrameGenerationController.isEnabled() ? "ВКЛ" : "ВЫКЛ"));
    }

    private static Component analysisLabel() {
        if (FrameAnalysisWorker.isEnabled() && NativeFrameCore.isAvailable()) {
            return Component.literal("Native Analysis: ВЫКЛЮЧИТЬ");
        }
        if (FrameAnalysisWorker.isEnabled()) {
            return Component.literal("Native Analysis: JNI НЕДОСТУПЕН");
        }
        return Component.literal("Native Analysis: ВКЛЮЧИТЬ");
    }

    private static Component profileLabel() {
        String profile = switch (EngineConfig.getRenderProfile()) {
            case AUTO -> "AUTO • " + RendererProbe.getGpuFamily();
            case HELIO_MALI -> "Helio / Mali";
            case ADRENO -> "Snapdragon / Adreno";
        };
        return Component.literal("GPU профиль: " + profile);
    }

    private static Component smoothingLabel() {
        return Component.literal("Адаптивное сглаживание: "
                + (EngineConfig.isFrameSmoothingEnabled() ? "ВКЛ" : "ВЫКЛ")
                + " • " + EngineConfig.getSmoothingStrength() + "%");
    }

    private static Component rifeLabel() {
        return Component.literal("RIFE AI: "
                + (RifeFramePipeline.isRequested() ? RifeFramePipeline.getStatus() : "ВЫКЛ"));
    }

    private int previewWidth() {
        return PREVIEW_BASE_WIDTH * EngineConfig.getScalePercent() / 100;
    }

    private int previewHeight() {
        return (EngineConfig.isCompactHud() ? 44 : PREVIEW_BASE_HEIGHT) * EngineConfig.getScalePercent() / 100;
    }

    private int previewLeft() {
        return Math.max(0, this.width - previewWidth()) * EngineConfig.getPositionX() / 100;
    }

    private int previewTop() {
        return Math.max(0, this.height - previewHeight()) * EngineConfig.getPositionY() / 100;
    }

    private void updatePreviewPosition(double mouseX, double mouseY) {
        int travelX = Math.max(1, this.width - previewWidth());
        int travelY = Math.max(1, this.height - previewHeight());
        int left = (int) Math.round(mouseX - dragOffsetX);
        int top = (int) Math.round(mouseY - dragOffsetY);
        int x = (int) Math.round(left * 100.0 / travelX);
        int y = (int) Math.round(top * 100.0 / travelY);
        EngineConfig.setPositionPercent(x, y);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent click, boolean doubled) {
        double mouseX = click.x();
        double mouseY = click.y();
        int left = previewLeft();
        int top = previewTop();
        if (click.button() == GLFW.GLFW_MOUSE_BUTTON_1 && mouseX >= left
                && mouseX <= left + previewWidth() && mouseY >= top
                && mouseY <= top + previewHeight()) {
            draggingPreview = true;
            dragOffsetX = mouseX - left;
            dragOffsetY = mouseY - top;
            pointerX = mouseX;
            pointerY = mouseY;
            return true;
        }
        return super.mouseClicked(click, doubled);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent click, double dragX, double dragY) {
        if (draggingPreview && click.button() == GLFW.GLFW_MOUSE_BUTTON_1) {
            pointerX += dragX;
            pointerY += dragY;
            updatePreviewPosition(pointerX, pointerY);
            return true;
        }
        return super.mouseDragged(click, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent click) {
        if (draggingPreview && click.button() == GLFW.GLFW_MOUSE_BUTTON_1) {
            draggingPreview = false;
            pointerX = click.x();
            pointerY = click.y();
            updatePreviewPosition(pointerX, pointerY);
            EngineConfig.save();
            return true;
        }
        return super.mouseReleased(click);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        RendererProbe.captureIfNeeded();
        // Avoid Minecraft's per-frame blur pass: another screen layer may already have blurred this frame.
        // A dark translucent fill keeps the settings screen readable without invoking blur twice.
        graphics.fill(0, 0, this.width, this.height, 0xC010141C);

        int center = this.width / 2;
        int headerPanelWidth = Math.max(1, Math.min(244, this.width - 16));
        int headerPanelLeft = center - headerPanelWidth / 2;
        graphics.fill(headerPanelLeft, 4, headerPanelLeft + headerPanelWidth, 30, 0xD91B2028);
        graphics.fill(headerPanelLeft, 4, headerPanelLeft + headerPanelWidth, 6, 0xFFFF3333);
        graphics.fill(headerPanelLeft, 28, headerPanelLeft + headerPanelWidth, 30, 0xFFD8B45A);
        graphics.drawCenteredString(this.font, "❄ RS FRAME ENGINE • WINTER ❄",
                center, 13, 0xFFFFE6B0);
        graphics.drawCenteredString(this.font, "HOLIDAY PERFORMANCE LAB",
                center, 34, 0xFFB8D8C8);
        for (int i = 0; i < 9; i++) {
            int sx = 8 + (i * 37 + 13) % Math.max(1, this.width - 16);
            int sy = 42 + (i * 29) % Math.max(1, this.height - 52);
            graphics.fill(sx, sy, sx + 2, sy + 2, i % 2 == 0 ? 0xFFB8D8E8 : 0xFFD8B45A);
        }
        int panelLeft = previewLeft();
        int panelTop = previewTop();
        int panelWidth = previewWidth();
        int panelHeight = previewHeight();
        int opacity = EngineConfig.getOpacityPercent();
        int alpha = 0xD9 * opacity / 100;
        int accentAlpha = 0xFF * opacity / 100;
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + panelHeight,
                (alpha << 24) | 0x00101010);
        graphics.fill(panelLeft, panelTop, panelLeft + 2, panelTop + panelHeight,
                (accentAlpha << 24) | 0x00FF3333);
        graphics.drawString(this.font, "RS PERFORMANCE", panelLeft + 8, panelTop + 5, 0xFFFFFFFF, true);
        graphics.drawString(this.font, "RENDER FPS  " + FrameTelemetry.getCompletedRenderFps() + " FPS",
                panelLeft + 8, panelTop + 18, 0xFFFFFFFF, true);
        graphics.drawString(this.font, "FRAME  " + Math.round(FrameTelemetry.getAverageFrameTimeMs() * 10.0) / 10.0 + " ms",
                panelLeft + 8, panelTop + 30, 0xFFCCCCCC, true);
        if (!EngineConfig.isCompactHud()) {
            graphics.drawString(this.font, "1% LOW  " + FrameTelemetry.getOnePercentLowFps() + " FPS",
                    panelLeft + 8, panelTop + 42, 0xFFCCCCCC, true);
            graphics.drawString(this.font, "JITTER  " + String.format(java.util.Locale.ROOT, "%.1f", FrameTelemetry.getFrameTimeJitterMs())
                            + " ms  HITCH  " + FrameTelemetry.getHitchCount(),
                    panelLeft + 8, panelTop + 54, 0xFFCCCCCC, true);
            String gpuMain = GpuTimerQueryRing.hasSamples()
                    ? Math.round(GpuTimerQueryRing.getLastMainPassMs() * 10.0) / 10.0 + " ms"
                    : "--";
            graphics.drawString(this.font, "GPU MAIN  " + gpuMain,
                    panelLeft + 8, panelTop + 66, 0xFFCCCCCC, true);
            graphics.drawString(this.font, "GPU GEN SUBMITTED  " + FrameGenerationController.getGeneratedFrames(),
                    panelLeft + 8, panelTop + 78, 0xFFFF6666, true);
        }

        graphics.drawCenteredString(this.font, "RS FRAME ENGINE", center, 10, 0xFFFF4444);
        graphics.drawCenteredString(this.font, "Зажми панель и перетащи её в нужное место",
                center, 48, 0xFFFFFFFF);
        graphics.drawCenteredString(this.font, "Рендерер: " + RendererProbe.getDisplayName(),
                center, 68, 0xFFCCCCCC);
        String gpuMainStatus = GpuTimerQueryRing.hasSamples()
                ? Math.round(GpuTimerQueryRing.getLastMainPassMs() * 10.0) / 10.0 + " ms"
                : "ожидание";
        graphics.drawCenteredString(this.font, "GPU MAIN: " + gpuMainStatus
                        + " • timer query: " + RendererProbe.getGpuTimerQueryStatus()
                        + " • GPU% недоступен",
                center, 82, RendererProbe.isGpuTimerQueryAvailable() ? 0xFF88CC88 : 0xFFCCCCCC);
        String readbackStatus = FrameCaptureReadback.getStatus()
                + " • " + FrameCaptureDiagnostics.getTargetWidth() + "×" + FrameCaptureDiagnostics.getTargetHeight();
        graphics.drawCenteredString(this.font, "CAPTURE: " + readbackStatus,
                center, 96, 0xFFCCCCCC);
        graphics.drawCenteredString(this.font, "MC TARGET: смена #" + FrameCaptureDiagnostics.getTargetGeneration()
                        + " • наблюдений " + FrameCaptureDiagnostics.getObservedFrameCount(),
                center, 152, 0xFFCCCCCC);
        graphics.drawCenteredString(this.font, "READBACK: " + FrameCaptureReadback.getCompletedFrames()
                        + " готово • " + FrameCaptureReadback.getDroppedFrames() + " пропущено • "
                        + FrameCaptureReadback.getFailedFrames() + " ошибок",
                center, 166, 0xFFCCCCCC);
        graphics.drawCenteredString(this.font, "PAIR: " + (FrameCaptureReadback.hasFramePair()
                        ? FrameCaptureReadback.getPreviousFrameSequence() + " → "
                                + FrameCaptureReadback.getLatestFrameSequence() + " • "
                                + Math.round(FrameCaptureReadback.getFramePairIntervalMs()) + " ms"
                        : "ожидание двух кадров"),
                center, 180, 0xFFCCCCCC);
        graphics.drawCenteredString(this.font, "CPU COPY: 8-frame avg "
                        + Math.round(FrameCaptureReadback.getRecentAverageMapCopyMs() * 100.0) / 100.0
                        + " ms • max " + Math.round(FrameCaptureReadback.getMaxMapCopyMs() * 100.0) / 100.0 + " ms",
                center, 194, 0xFFCCCCCC);
        graphics.drawCenteredString(this.font, "READBACK MEM: "
                        + Math.round(FrameCaptureReadback.getAllocatedBufferBytes() / 1024.0 / 1024.0)
                        + " / 48 MiB • " + FrameCaptureReadback.getAdaptiveCaptureRateLimitFps() + " FPS cap",
                center, 208, 0xFFCCCCCC);
        graphics.drawCenteredString(this.font, "ANALYSIS: " + FrameAnalysisWorker.getStatus()
                        + " • " + FrameAnalysisWorker.getCompleted() + "/" + FrameAnalysisWorker.getSubmitted()
                        + " • drop " + FrameAnalysisWorker.getDropped()
                        + " • " + Math.round(FrameAnalysisWorker.getLastDurationMs() * 10.0) / 10.0 + " ms",
                center, 236, 0xFFCCCCCC);
        graphics.drawCenteredString(this.font, "FRAME GEN: " + FrameGenerationController.getStatus()
                        + " • " + (FrameGenerationController.isEnabled() ? "F6 ON" : "F6 OFF"),
                center, 264, 0xFFFFAA66);
        graphics.drawCenteredString(this.font, "AI: neural backend не включён в эту версию",
                center, 48, 0xFFFFD080);
        graphics.drawCenteredString(this.font, "GEN COUNTERS: real " + FrameGenerationController.getRealFrames()
                        + " • submitted " + FrameGenerationController.getGeneratedFrames()
                        + " • skipped " + FrameGenerationController.getSkippedSlots()
                        + " • failed " + FrameGenerationController.getFailedPasses(),
                center, 278, 0xFFCCCCCC);
        graphics.drawCenteredString(this.font, "GPU HISTORY: "
                        + Math.round(FrameGenerationController.getHistoryBytes() / 1024.0 / 1024.0 * 10.0) / 10.0
                        + " / 24 MiB • 2 × RGBA8",
                center, 292, 0xFFCCCCCC);
        graphics.drawCenteredString(this.font, "SCENE: mean " + FrameAnalysisWorker.getLastSceneMean()
                        + " • changed " + FrameAnalysisWorker.getLastSceneChangedPermille() + "‰"
                        + " • valid " + FrameAnalysisWorker.getLastValidBlocks() + "/" + FrameAnalysisWorker.getLastTotalBlocks()
                        + " • workspace " + Math.round(FrameAnalysisWorker.getWorkspaceBytes() / 1024.0 / 1024.0 * 10.0) / 10.0 + " MiB",
                center, 250, 0xFFCCCCCC);
        graphics.drawCenteredString(this.font, "F8 — переключить GPU Readback",
                center, 222, 0xFFCCCCCC);
        graphics.drawCenteredString(this.font, "F7 — запустить или остановить Benchmark",
                center, 110, BenchmarkRecorder.isActive() ? 0xFFFF6666 : 0xFFCCCCCC);
        graphics.drawCenteredString(this.font,
                "Размер " + EngineConfig.getScalePercent() + "% • Прозрачность " + opacity
                        + "% • Позиция " + EngineConfig.getPositionX() + "/" + EngineConfig.getPositionY(),
                center, 124, 0xFFCCCCCC);
        graphics.drawCenteredString(this.font, BenchmarkRecorder.getLastResult(),
                center, 138, 0xFFCCCCCC);
        super.render(graphics, mouseX, mouseY, delta);
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) this.minecraft.setScreen(parent);
    }
}
