package com.rs.frameengine;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;

/** Registers shortcuts for RS settings and benchmark capture. */
public final class EngineKeybindings {
    private static KeyMapping openSettings;
    private static KeyMapping toggleBenchmark;
    private static KeyMapping toggleCapture;
    private static KeyMapping toggleFrameGeneration;
    private static boolean registered;

    private EngineKeybindings() {}

    /**
     * Register all key mappings during ClientModInitializer, before Minecraft
     * constructs GameOptions. Never register key mappings lazily from a tick.
     */
    public static void register() {
        if (registered) return;

        KeyMapping.Category category = KeyMapping.Category.register(
                Identifier.fromNamespaceAndPath(RSFrameEngineClient.MOD_ID, "main")
        );

        openSettings = KeyBindingHelper.registerKeyBinding(
                new KeyMapping("key.rs_frame_engine.open_settings",
                        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F9, category)
        );
        toggleBenchmark = KeyBindingHelper.registerKeyBinding(
                new KeyMapping("key.rs_frame_engine.toggle_benchmark",
                        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F7, category)
        );
        toggleCapture = KeyBindingHelper.registerKeyBinding(
                new KeyMapping("key.rs_frame_engine.toggle_capture",
                        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F8, category)
        );
        toggleFrameGeneration = KeyBindingHelper.registerKeyBinding(
                new KeyMapping("key.rs_frame_engine.toggle_frame_generation",
                        InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F6, category)
        );

        registered = true;
        RSFrameEngineClient.LOGGER.info("RS Frame Engine key mappings registered during client initialization.");
    }

    public static boolean consumeOpenSettingsClick() {
        return openSettings != null && openSettings.consumeClick();
    }

    public static boolean consumeToggleBenchmarkClick() {
        return toggleBenchmark != null && toggleBenchmark.consumeClick();
    }

    public static boolean consumeToggleCaptureClick() {
        return toggleCapture != null && toggleCapture.consumeClick();
    }

    public static boolean consumeToggleFrameGenerationClick() {
        return toggleFrameGeneration != null && toggleFrameGeneration.consumeClick();
    }
}
