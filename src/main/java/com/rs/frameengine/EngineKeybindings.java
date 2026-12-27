package com.rs.frameengine;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;

/** Registers shortcuts for RS settings and benchmark capture. */
public final class EngineKeybindings {
    private static final KeyMapping.Category CATEGORY = KeyMapping.Category.register(
            Identifier.fromNamespaceAndPath(RSFrameEngineClient.MOD_ID, "main")
    );

    public static final KeyMapping OPEN_SETTINGS = KeyBindingHelper.registerKeyBinding(
            new KeyMapping("key.rs_frame_engine.open_settings", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F9, CATEGORY)
    );

    public static final KeyMapping TOGGLE_BENCHMARK = KeyBindingHelper.registerKeyBinding(
            new KeyMapping("key.rs_frame_engine.toggle_benchmark", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F7, CATEGORY)
    );

    public static final KeyMapping TOGGLE_CAPTURE = KeyBindingHelper.registerKeyBinding(
            new KeyMapping("key.rs_frame_engine.toggle_capture", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F8, CATEGORY)
    );

    public static final KeyMapping TOGGLE_FRAME_GENERATION = KeyBindingHelper.registerKeyBinding(
            new KeyMapping("key.rs_frame_engine.toggle_frame_generation", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F6, CATEGORY)
    );

    private EngineKeybindings() {}
}
