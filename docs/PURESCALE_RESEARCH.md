# PureScale 1.4.0 research for RS Frame Engine

Inspected artifact: user-provided `purescale-normal-1.4.0-fabric-mc1.21.11.jar`.
Target artifact metadata reports Minecraft 1.21.11 / Java class major 65. This document records architectural observations from the uploaded binary; RS uses its own independently written code and shader.

## Main discovery: frame generation happens inside Minecraft's render target

PureScale does not need to call EGL swap or ask MobileGlues to present a second surface image. It creates intermediate images in Minecraft's GPU render pipeline. The regular outer render/presentation path continues to own the final swap.

The uploaded GameRenderer mixin uses the level-render method:
- cancellable HEAD: attempt to draw a generated frame; when the pass succeeds, cancel only the current level/world-render invocation;
- RETURN: complete real-frame processing and update the stored frame pair.

The exact intermediary method is `method_3188`. For this repository's official Mojang mappings, the 1.21.11 method is `GameRenderer.renderLevel(DeltaTracker)`. The 1.21.11 GameRenderer source confirms that the outer `render` method calls `renderLevel`, then performs the post-chain, clears depth, and continues GUI extraction/rendering. This is why the cancellable world-render hook is preferable to cancelling all of `GameRenderer.render`.

## Mobile compatibility path

The uploaded mod detects a MobileGL-like renderer and selects a color-only GPU path:
- two GPU color targets retain the previous and current real frames;
- snapshots are copied through Minecraft's `CommandEncoder.copyTextureToTexture` path;
- a fullscreen render pass samples both textures and writes a synthesized image into the current Minecraft target;
- a small uniform buffer supplies target dimensions and interpolation fraction;
- the mobile path does not require depth targets, inverse view-projection matrices, CPU readback, JNI, or a native vendor frame-generation library.

The mobile shader is deliberately simpler than the desktop depth-aware path. It blends the two color images. Disocclusion, large object movement, camera cuts, particles, and independently moving entities can ghost or double. This is a compatibility-first baseline, not high-quality motion-compensated interpolation.

## Timing model

The GPU frame pair is rolled only after a real world frame is complete. During a generated slot, the world-render invocation is skipped and the interpolated result is drawn instead. The rest of Minecraft's frame composition continues, so later post-processing, GUI/HUD drawing and the normal outer swap remain in the regular engine path.

RS follows that ordering:
1. At `GameRenderer.renderLevel(DeltaTracker)` HEAD, validate that a complete pair exists and try the generated GPU pass.
2. Cancel only the world-render method after the render pass has been submitted successfully.
3. At `renderLevel` RETURN for a real frame, snapshot the finished world color into the rolling pair. The pair is never rolled on a generated slot.
4. Let the regular `GameRenderer.render` method continue through post-processing and GUI composition.
5. The outer `GameRenderer.render` RETURN telemetry counts completed render-loop slots, including generated slots. This is not a physical display-present signal.
6. On resize, world switch, target recreation, renderer reset, or a stale pair, invalidate history and require two fresh real frames. RS currently rejects pairs older than 250 ms.

A generated draw-submission counter is not the same as GPU completion or physical display-present confirmation. RS records draw submissions, failed passes and skipped slots separately; it does not claim that the display physically showed every submitted image.

## Other useful subsystems found in the artifact

- Depth-aware camera reprojection with previous/current view-projection matrices.
- Separate depth snapshots and reversed-Z handling.
- Motion-vector generation from depth and camera matrices.
- Optional per-entity motion regions.
- Separate hand/near-layer handling to reduce doubled held items.
- Overscan to reduce empty borders after reprojection.
- Optical-flow refinement and local disagreement rejection.
- Frame pacing, generated-frame factor limits, stale-pair detection and camera-cut resets.
- Benchmark logic separates warmup and measurement windows and snapshots settings to detect user changes during a benchmark.

These are quality stages after the mobile color-only path is stable. RS should not attempt to port all of them at once.

## RS source work from this research

RS now has an independent GPU-only mobile path:
- `FrameGenerationPipelines` defines a fullscreen pipeline with two color samplers, a uniform block, explicit no-depth testing and no depth writes;
- `FrameGenerationController` owns two GPU `TextureTarget` history buffers, a linear sampler and a small uniform buffer;
- `GameRendererMixin` draws generated slots at `renderLevel` HEAD and captures real world frames at RETURN;
- the fragment shader uses two texture samples and one color blend at alpha 1/3 and 2/3, scheduling two generated slots between real world renders (intended x3 cadence);
- F6 toggles frame generation; it is enabled by default, persisted in config, and cannot be changed during an active Benchmark;
- generated slots are excluded from the optional CPU readback path;
- Benchmark CSV records enabled state, real-frame captures, GPU draw submissions, failed passes and skipped slots.

The RS shader is original and deliberately simple. It does not contain motion vectors, depth reprojection, local disagreement rejection, or a neighborhood clamp. The GPU draw counter is incremented after the render pass closes; no completion fence is awaited.

## Performance target and limits

At 20 real world FPS, x3 scheduling could theoretically approach 60 render-loop slots per second if the outer loop presents both generated slots. That is a target calculation, not a measured result. GPU copy/render cost, shader-pack workload, MobileGlues behavior, vsync and frame pacing can all reduce the result. If the real world-render rate falls below 20 FPS, x3 alone cannot mathematically reach 60 output slots per second.

The current implementation does **not** guarantee 60 FPS with shaders. It must be built and tested on the exact target device, Minecraft version, Fabric Loader, MobileGlues version, shader pack and render resolution before any FPS claim is made.

## Next implementation sequence

1. Build once the user explicitly authorizes it; resolve compile/API mismatches before device testing.
2. Verify shader compilation and GPU target copies on MobileGlues with the user's shader pack enabled.
3. Confirm that cancelled `renderLevel` calls still reach the outer presentation path and measure actual output cadence separately from world-render FPS.
4. Measure GPU draw time, frame pacing, memory use and visual artifacts.
5. Only after the color-only path is stable, add motion vectors, depth reprojection, hand/entity masks, cut detection and improved pacing.

No Gradle build, Cargo build, tests, CI, APK, or device validation has been run for this source update.
