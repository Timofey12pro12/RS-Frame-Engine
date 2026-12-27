package com.rs.frameengine.mixin;

import com.rs.frameengine.FrameTelemetry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Observes the completed world + GUI composition, before Minecraft's outer
 * frame loop copies/presents the main render target.
 */
@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {
    @Inject(
            method = "render(Lnet/minecraft/client/DeltaTracker;Z)V",
            at = @At("RETURN")
    )
    private void rsFrameEngine$afterCompleteRender(DeltaTracker deltaTracker, boolean renderLevel, CallbackInfo callbackInfo) {
        if (!Minecraft.getInstance().noRender) {
            FrameTelemetry.onCompletedRenderFrame();
            FrameCaptureDiagnostics.observeCompletedRender(Minecraft.getInstance());
        }
    }
}
