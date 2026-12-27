package com.rs.frameengine;

import net.fabricmc.api.ClientModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Client entrypoint. Rendering hooks are intentionally not registered yet:
 * the first milestone is to establish safe telemetry and integration boundaries.
 */
public final class RSFrameEngineClient implements ClientModInitializer {
    public static final String MOD_ID = "rs_frame_engine";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitializeClient() {
        LOGGER.info("RS Frame Engine initialized. Experimental modules are not active yet.");
    }
}
