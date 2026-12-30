package com.rs.frameengine.mixin;

import com.rs.frameengine.FrameCaptureDiagnostics;
import com.rs.frameengine.FrameTelemetry;
import com.rs.frameengine.FrameCaptureReadback;
import com.rs.frameengine.FrameGenerationController;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Observes completed world + GUI composition before outer-loop presentation. */
@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {
    @Inject(
            method = "renderLevel(Lnet/minecraft/client/DeltaTracker;)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private void rsFrameEngine$presentGeneratedWorldFrame(DeltaTracker deltaTracker, CallbackInfo callbackInfo) {
        if (FrameGenerationController.onRenderHead(Minecraft.getInstance())) callbackInfo.cancel();
    }

    @Inject(
            method = "renderLevel(Lnet/minecraft/client/DeltaTracker;)V",
            at = @At("RETURN")
    )
    private void rsFrameEngine$captureRealWorldFrame(DeltaTracker deltaTracker, CallbackInfo callbackInfo) {
        Minecraft client = Minecraft.getInstance();
        FrameGenerationController.onRealFrameCompleted(client);
        // Capture the world pass here, before GameRenderer.render() draws HUD/GUI layers.
        FrameCaptureReadback.captureCompletedWorldFrame(client);
    }

    @Inject(
            method = "render(Lnet/minecraft/client/DeltaTracker;Z)V",
            at = @At("RETURN")
    )
    private void rsFrameEngine$afterCompleteRender(DeltaTracker deltaTracker, boolean renderLevel, CallbackInfo callbackInfo) {
        Minecraft client = Minecraft.getInstance();
        // Per-tick lifecycle handling clears stale state when this render hook is skipped.
        FrameCaptureDiagnostics.observeCompletedRender(client);
        boolean generatedFrame = FrameGenerationController.consumeGeneratedFrameFlag();
        if (!client.noRender) {
            FrameTelemetry.onCompletedRenderFrame(generatedFrame);
        }
    }
}
