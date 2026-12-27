package com.rs.frameengine;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Client entrypoint for RS Frame Engine. */
public final class RSFrameEngineClient implements ClientModInitializer {
    public static final String MOD_ID = "rs_frame_engine";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitializeClient() {
        EngineConfig.load();

        HudElementRegistry.addLast(
                Identifier.fromNamespaceAndPath(MOD_ID, "performance_overlay"),
                (graphics, deltaTracker) -> {
                    FrameTelemetry.onHudFrame();
                    RendererProbe.captureIfNeeded();
                    FrameOverlay.render(graphics);
                }
        );

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (EngineKeybindings.OPEN_SETTINGS.consumeClick()) {
                client.setScreen(new EngineSettingsScreen(client.screen));
            }
            while (EngineKeybindings.TOGGLE_BENCHMARK.consumeClick()) {
                BenchmarkRecorder.toggle();
            }
            BenchmarkRecorder.tick(client);
        });

        LOGGER.info("RS Frame Engine initialized: F9 settings, F7 AutoBenchmark; frame generation backend is not connected.");
    }
}
