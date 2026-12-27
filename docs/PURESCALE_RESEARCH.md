# PureScale 1.4.0 research for RS Frame Engine

Inspected artifact: user-provided `purescale-normal-1.4.0-fabric-mc1.21.11.jar`.
Target artifact metadata reports Minecraft 1.21.11 / Java class major 65. This document records architectural observations from the uploaded binary; it does not copy its implementation.

## Main discovery: frame generation happens inside Minecraft's render target

The mod does not need to call EGL swap or ask MobileGlues to present a second surface image. It creates intermediate images in Minecraft's GPU render pipeline. The regular outer render/presentation path continues to own the final swap.

The inspected GameRenderer mixin has two injections on the level-render method:
- cancellable HEAD: attempt to draw a generated frame; when the pass succeeds, cancel only the current level/world-render invocation;
- RETURN: complete real-frame processing and update the stored frame pair.

This is materially different from RS's existing GameRenderer.render RETURN observer. That observer is useful for telemetry/readback, but it is too late and not cancellable for the world-render substitution path.

The exact named method in the uploaded binary is intermediary `method_3188`. Before RS adds a mixin, verify the official Mojang-mapped method name and descriptor from the exact 1.21.11 mappings already declared by this repository. Do not copy the intermediary name blindly into RS source.

## Mobile compatibility path

The uploaded mod detects a MobileGL-like renderer and selects a color-only GPU path:
- two GPU color targets retain the previous and current real frames;
- the snapshots are copied through Minecraft's CommandEncoder texture-copy path;
- a fullscreen render pass samples both textures and writes a synthesized image into the current Minecraft target;
- a small uniform buffer supplies target dimensions and interpolation fraction;
- the mobile path does not require depth targets, inverse view-projection matrices, CPU readback, JNI, or a native vendor frame-generation library.

The mobile shader is deliberately simpler than the desktop depth-aware path. It blends the two color images. This has known limitations: disocclusion, large object movement, camera cuts, particles, and independently moving entities can ghost or double. A conservative artifact/cut fallback is therefore required for the first RS implementation.

## Timing model inferred from the renderer

The GPU frame pair is rolled only after a real world frame is complete. During a generated slot, the world-render invocation is skipped and the interpolated result is drawn instead. The rest of Minecraft's frame composition continues, so later GUI/HUD drawing and the normal outer swap remain in the regular engine path.

RS must preserve that ordering:
1. At level-render HEAD, validate that a complete pair exists, dimensions/context generation match, and the previous pair is fresh.
2. If a generated slot is due, render the interpolation pass into the active main world target. Cancel world rendering only after the GPU pass has been successfully submitted.
3. At level-render RETURN for a real frame, snapshot the finished world color into the rolling pair. Never roll the pair on a generated slot.
4. Let the regular GameRenderer continue drawing GUI and let the normal presentation path run.
5. On resize, world switch, target recreation, camera cut, long stall, or renderer reset, invalidate the pair and require two fresh real frames.

A generated-slot counter is not the same as physical display-present confirmation. RS should call it a generated render/output slot and avoid claiming display-present FPS until a presentation signal is available.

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

Two original shader resources were added:
- `assets/rs_frame_engine/shaders/core/rsfe_screenquad.vsh`: fullscreen oversized-triangle vertex stage using vertex ID;
- `assets/rs_frame_engine/shaders/core/rsfe_mobile_interp.fsh`: color-only interpolation fragment stage with local disagreement rejection, scene-cut fallback and a neighborhood clamp.

The RS shader is an independent implementation, not a copied PureScale shader. It expects two color samplers and a `FrameConfig` uniform block containing output size, interpolation alpha, cut threshold and artifact guard.

These shaders are not yet registered in a RenderPipeline, supplied with GPU targets/uniform buffers, or called from a cancellable render hook. They are source assets only. No Gradle build, shader compilation, tests, CI, APK, or device validation has been run.

## Next implementation sequence

1. Verify the 1.21.11 mapped level-render method signature and inject cancellable HEAD/RETURN hooks.
2. Implement the two-target GPU snapshot ring and mobile fullscreen RenderPipeline using Minecraft's GPU abstractions; do not route the generated-frame hot path through CPU readback.
3. Wire scheduling, freshness/reset rules, safe cancellation, and distinct real/generated/failed counters into Benchmark.
4. Only after mobile output works, add depth reprojection, motion vectors, hand/entity masks, pacing and artifact controls.
