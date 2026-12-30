# RS Frame Engine — Motion-Compensated Generation Roadmap

Status: engineering plan based on source inspection and public platform documentation, 2026-12-30. This document does not claim that any planned stage is implemented or device-validated.

## Verified target constraints

- Xiaomi's official REDMI Note 14 specification identifies the 4G model's SoC as MediaTek Helio G99-Ultra and GPU as Arm Mali-G57 MC2.
- The current project target is Minecraft Java 1.21.11 on Fabric, running through MobileGlues.
- MobileGlues is an OpenGL ES implementation intended for Minecraft Java. Its published compatibility information describes a host OpenGL ES 3.x backend (best on 3.2; minimum 3.0). The current mod's active frame-generation path uses Minecraft's GPU abstraction and a fullscreen shader, not a native Vulkan swapchain.
- The exact Mali driver build, GLES version, extensions, render-target format support, and thermal behavior must be read from the actual game process on the phone. They must not be inferred from the SoC name or a benchmark result.

## Current implementation truth

The active controller on `fix/allow-normal-motion` stores two RGBA8 GPU history targets and uses a two-sampler fragment shader that performs a same-UV temporal blend. It schedules two synthetic slots per real frame (fixed 3x cadence). It does not estimate motion, compensate camera/object movement, detect disocclusion, or reconstruct missing background. It therefore cannot meet the no-ghosting requirement during movement.

The Rust `rs-frame-core` module contains CPU reference primitives for luma conversion, downsampling, block matching, forward/backward consistency checks, confidence masks, and midpoint reconstruction. The Java `FrameAnalysisWorker` can run an opt-in analysis path when a compatible JNI library is available. Its output is diagnostic only: it is not connected to the active GPU presentation path. The native Android prebuilt library is not present in the repository, and the CMake configuration expects it to be supplied separately. No native Android runtime or on-device timing is established.

The neural/RIFE direction is also not a connected generator. The existing documentation correctly identifies ncnn + Vulkan as a possible research direction, but no packaged ncnn runtime/model or validated GL/Vulkan texture-sharing path is present. A GPU inference engine cannot be called a solution until frame transfer, inference, and presentation all fit the real-time budget.

## Design decision: improve the active renderer path before neural inference

The immediate development target is a GPU-resident, multi-pass motion-estimation pipeline compatible with the renderer actually used by Minecraft. Do not start by routing every frame through CPU readback or by assuming Vulkan can directly consume MobileGlues' OpenGL textures.

### Required stages

1. **Capability and timing baseline**
   - Record GL vendor, renderer, GL version, GLSL version, extensions, framebuffer dimensions, color format, and relevant MobileGlues version from the live context.
   - Measure real world-render interval, generation-pass GPU duration where safe, generated draw completion, and outer render-loop interval separately.
   - Never label a submitted draw as a physically presented frame. Keep real FPS, generated submissions, and display/present FPS distinct.
   - Disable optional timing queries on driver versions not confirmed safe; never block the render thread waiting for a query.

2. **Stable frame-pair capture**
   - Keep capture and generated presentation at the same render stage. Exclude GUI/HUD from the history pair so text, crosshair, and menus are not interpolated as world geometry.
   - Reset history on resize, context replacement, world transition, shader reload, pause, or a detected scene cut.
   - Preserve source-frame timestamps and sequence numbers. Never interpolate stale or out-of-order pairs.

3. **Coarse-to-fine GPU motion field**
   - Build a small luma pyramid from the two GPU frames.
   - Estimate block motion at the coarsest level, refine at subsequent levels, and scale vectors into full-resolution coordinates.
   - Use confidence from matching error and forward/backward consistency. A vector that fails the round-trip check is invalid.
   - Detect global scene changes and camera cuts before spending work on local matching.
   - Keep the first implementation bounded and GPU-resident. CPU block matching remains a correctness/reference path, not a render-thread algorithm.

4. **Disocclusion and artifact rejection**
   - Forward/backward consistency alone is not full visibility reasoning. Mark holes, many-to-one mappings, out-of-bounds warps, and motion-boundary disagreements.
   - Warp both source frames toward the requested temporal position and combine only samples with consistent motion.
   - For invalid pixels, prefer a conservative nearer real-frame sample or a spatially supported fill; do not cross-dissolve unrelated positions as a universal fallback.
   - Add edge-aware neighborhood checks to avoid smearing thin geometry, foliage, particles, and high-contrast shader details.
   - If confidence is globally poor, bypass interpolation for that pair rather than producing a visibly corrupted frame.

5. **Frame pacing**
   - Generate only when the real frame pair is fresh and the generation pass can finish before its presentation deadline.
   - Use a bounded queue of at most the newest pair. Drop obsolete work rather than increasing latency.
   - Adapt the output cadence to measured real FPS and GPU budget. A fixed 3x/4x counter is not evidence of a matching display refresh rate.
   - Do not trade input responsiveness for a higher synthetic-FPS counter.

6. **Validation matrix**
   - Static scene; slow walk; sprint; strafe; jump/fall; rapid yaw/pitch; foliage; particles; water; translucent blocks; shader shadows; animated entities; scene transition; UI/HUD.
   - Test at native resolution and reduced internal analysis resolutions.
   - Compare baseline blend, motion-compensated result, and interpolation-disabled output.
   - Record average/p95/p99 frame time, dropped slots, pass time, memory, temperature/throttling indicators where available, and artifact observations.
   - A release candidate is not accepted on FPS alone. Movement artifacts and camera stability are blocking quality criteria.

## Algorithm references and applicability

- AMD FidelityFX Frame Interpolation documents a multi-stage pipeline including motion vectors, optical flow, disocclusion masks, interpolation, and inpainting. It is a useful architectural reference, not a drop-in Android/OpenGL ES implementation. Its published integration requirements and resource assumptions differ from this Fabric/MobileGlues mod.
- AMD's Optical Flow reference describes image-pyramid preparation, scene-change detection, and iterative refinement of block motion. These concepts are directly relevant to a bounded mobile image-space estimator.
- RIFE is a learned frame-interpolation approach. The upstream ncnn/Vulkan implementation demonstrates an inference route for offline frame pairs, but it does not prove that inference plus transfer and presentation can meet this phone's Minecraft frame deadline.
- MobileGlues' published developer notes are the authority for shader compatibility in its GL ES environment. Runtime support must still be checked on the actual device and launcher build.

## Public references

- Xiaomi REDMI Note 14 processor specification: https://www.mi.com/global/support/faq/details/KA-529582/
- MobileGlues release and shader-developer notes: https://github.com/MobileGL-Dev/MobileGlues-release
- AMD FidelityFX Frame Interpolation: https://gpuopen.com/manuals/fidelityfx_sdk/techniques/frame-interpolation/
- AMD FidelityFX Optical Flow: https://gpuopen.com/manuals/fidelityfx_sdk/techniques/optical-flow/
- RIFE ncnn Vulkan reference: https://github.com/nihui/rife-ncnn-vulkan

## Acceptance rule

No claim of "stable 60 FPS", "artifact-free", "AI-powered", or "works on all devices" is permitted until the corresponding output has been measured and visually checked on the stated device, Minecraft version, renderer, resolution, and shader pack. A successful CI build proves compilation/package creation only.
