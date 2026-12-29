package com.rs.frameengine;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Client entrypoint for RS Frame Engine. */
public final class RSFrameEngineClient implements ClientModInitializer {
    public static final String MOD_ID = "rs_frame_engine";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);
    private static boolean recoveryChecked;
    private static long lastAnalysisSequence;

    @Override
    public void onInitializeClient() {
        EngineConfig.load();
        EngineKeybindings.register();

        RifeRuntimeProbe.Result rifeRuntime = RifeRuntimeProbe.inspect(
                RSFrameEngineClient.class.getClassLoader());
        LOGGER.info("RS Frame Engine RIFE runtime preflight: {}", rifeRuntime.describe());
        RifeRuntimeEnvironmentProbe.Result androidHost =
                RifeRuntimeEnvironmentProbe.inspect(RSFrameEngineClient.class.getClassLoader());
        LOGGER.info("RS Frame Engine Android host preflight: {}", androidHost.describe());
        LOGGER.info("RS Frame Engine launcher Context bridge: {}", RifeAndroidContextBridge.describe());

        WorldRenderEvents.START_MAIN.register(context -> GpuTimerQueryRing.beginMainPass());
        WorldRenderEvents.END_MAIN.register(context -> GpuTimerQueryRing.endMainPass());

        HudElementRegistry.addLast(
                Identifier.fromNamespaceAndPath(MOD_ID, "performance_overlay"),
                (graphics, deltaTracker) -> {
                    RendererProbe.captureIfNeeded();
                    FrameOverlay.render(graphics);
                }
        );

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (!recoveryChecked) {
                recoveryChecked = true;
                String recovery = OptimizationManager.recoverPendingRollback(client);
                if (!recovery.isEmpty()) LOGGER.warn("RS Frame Engine recovery: {}", recovery);
                if (OptimizationManager.hasPendingRollback()) {
                    LOGGER.error("RS Frame Engine recovery is still pending. New Benchmark runs are blocked.");
                }
            }
            while (EngineKeybindings.consumeOpenSettingsClick()) {
                client.setScreen(new EngineSettingsScreen(client.screen));
            }
            while (EngineKeybindings.consumeToggleBenchmarkClick()) {
                BenchmarkRecorder.toggle();
            }
            while (EngineKeybindings.consumeToggleFrameGenerationClick()) {
                if (BenchmarkRecorder.isActive()) {
                    LOGGER.warn("Frame generation cannot be toggled during Benchmark; keep the output workload constant.");
                    continue;
                }
                FrameGenerationController.toggle();
                LOGGER.info("RS Frame Engine frame generation: {}", FrameGenerationController.isEnabled() ? "enabled" : "disabled");
            }
            while (EngineKeybindings.consumeToggleCaptureClick()) {
                if (BenchmarkRecorder.isActive()) {
                    LOGGER.warn("GPU readback cannot be toggled during Benchmark; keep the capture load constant.");
                    continue;
                }
                boolean enabled = !EngineConfig.isFrameCaptureEnabled();
                EngineConfig.setFrameCaptureEnabled(enabled);
                LOGGER.info("RS Frame Engine GPU readback: {}", enabled ? "enabled" : "disabled");
            }
            BenchmarkRecorder.tick(client);
            FrameCaptureReadback.tick(client);
            RifeFramePipeline.tick(client);
            if (FrameAnalysisWorker.isEnabled() && FrameCaptureReadback.hasFramePair()) {
                long sequence = FrameCaptureReadback.getLatestFrameSequence();
                if (sequence > 0L && sequence != lastAnalysisSequence) {
                    lastAnalysisSequence = sequence;
                    FrameAnalysisWorker.submitLatestPair(sequence);
                }
            }
            FrameCaptureDiagnostics.refreshClientState(client);
        });

        LOGGER.info("RS Frame Engine initialized: F9 settings, F8 GPU readback, F7 Benchmark, F6 GPU frame generation.");
    }
}
