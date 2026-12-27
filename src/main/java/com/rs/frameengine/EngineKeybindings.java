package com.rs.frameengine;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;

/** Registers the F9 shortcut for the RS settings screen. */
public final class EngineKeybindings {
    private static final KeyMapping.Category CATEGORY = KeyMapping.Category.register(
            Identifier.fromNamespaceAndPath(RSFrameEngineClient.MOD_ID, "main")
    );

    public static final KeyMapping OPEN_SETTINGS = KeyBindingHelper.registerKeyBinding(
            new KeyMapping("key.rs_frame_engine.open_settings", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F9, CATEGORY)
    );

    private EngineKeybindings() {}
}
