package com.rs.frameengine;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Client entrypoint for RS Frame Engine.
 */
public final class RSFrameEngineClient implements ClientModInitializer {
    public static final String MOD_ID = "rs_frame_engine";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitializeClient() {
        HudElementRegistry.addLast(
                Identifier.fromNamespaceAndPath(MOD_ID, "performance_overlay"),
                (graphics, deltaTracker) -> FrameOverlay.render(graphics)
        );

        LOGGER.info("RS Frame Engine initialized: real-FPS HUD enabled; frame generation backend is not connected.");
    }
}
