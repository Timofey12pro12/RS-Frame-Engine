# Renderer integration research — MobileGlues

> **Current implementation note (2026-12-28):** The older Stage 2 gate and integration-decision notes below describe the state before the PureScale JAR analysis. RS Frame Engine now contains a source-only GPU color-interpolation path in `FrameGenerationController`: two GPU history targets, a two-sampler fullscreen pipeline, a cancellable `GameRenderer.renderLevel` HEAD hook, and two generated slots per real world frame (intended x3 cadence), while Minecraft continues GUI composition. F6 toggles it. It is color blending, not optical flow; successful GPU draws are not confirmed physical presentations. The outer `GameRenderer.render` RETURN telemetry includes generated render-loop slots but is still pre-swap. It has not been built or tested on MobileGlues. See [FRAME_GENERATION.md](FRAME_GENERATION.md) for the current design and limitations.

Research snapshot: 2026-12-27

## Findings

MobileGlues is a native graphics compatibility layer that translates the Minecraft Java desktop-OpenGL-facing workload to host OpenGL ES 3.x. Its public project describes support for Sodium and Iris, but does not document a public Fabric/Java API for frame capture, frame submission, or frame interpolation.

The inspected MobileGlues source revision is `e341beb88fea57e9e4153d36efa0ba1333f77dc0`.

In `MobileGlues-cpp/egl/egl.cpp`, the native `presentSurface(...)` path calls `ApplyFSR()` (when the FSR1 setting is enabled) immediately before the backend `eglSwapBuffers(...)`. The same file routes the exported `eglSwapBuffers(...)` wrapper through that presentation function. This is a native EGL presentation boundary, not a documented Java mod callback.

In `MobileGlues-cpp/gl/FSR1/FSR1.cpp`, `ApplyFSR()` binds an internal target framebuffer, runs the FSR1 shader over the render texture, and restores GL state. This is a spatial upscaling path. It is not temporal frame interpolation and does not create intermediate frames.

MobileGlues also advertises the following GL extensions when its environment-identification setting is not hidden:

- `GL_MG_mobileglues`
- `GL_MG_backend_string_getter_access`
- `GL_MG_settings_string_dump`

These extension strings can help identify the renderer from a native GL context when available. They are not proof that a Java mod has a supported capture/injection API; the extensions can be hidden by renderer configuration.

## GPU timing capability — MobileGlues 2.x

The current MobileGlues release documentation advertises Minecraft GPU% reporting. Its native GLES loader detects `GL_EXT_disjoint_timer_query`; when the MobileGlues `enableExtTimerQuery` setting is enabled, it exposes the desktop-facing `GL_ARB_timer_query` and `GL_EXT_timer_query` extensions. The inspected current source files are `MobileGlues-cpp/config/settings.cpp` (revision `43d5dd08245a7d9bdee2f0ff05732fa4fee98c7c`) and `MobileGlues-cpp/gles/loader.cpp` (revision `ccc8e2228ae77716c92a8c96bbb6e9ae71ce43c1`).

RS Frame Engine checks for OpenGL 3.3 core or `GL_ARB_timer_query` timestamp support and now has a four-slot asynchronous query ring around Fabric's `WorldRenderEvents.START_MAIN` / `END_MAIN` boundaries. It queues start/end timestamps, checks `GL_QUERY_RESULT_AVAILABLE` before reading 64-bit results, and drops samples rather than waiting when all slots are still pending. Query names are allocated as one ring transaction: if any name allocation fails or throws, names already created in that current context are best-effort deleted and the incomplete ring is not published. A failed ring is disabled for that GL context instead of repeatedly attempting allocations every frame. Query names from a replaced context are never deleted or reused through the new context. The HUD reports the most recent completed **GPU MAIN** duration in milliseconds. This measures only the GPU timeline between those world-render phases; it is not full-frame GPU time, display-present latency, or GPU utilization. No GPU% value is claimed. Timer availability may depend on the MobileGlues backend driver and its `enableExtTimerQuery` setting. The implementation is source-only and has not been compiled or tested on MobileGlues.

## Asynchronous readback feasibility — source inspection

A deeper inspection of MobileGlues source revision `e341beb88fea57e9e4153d36efa0ba1333f77dc0` found a possible readback building block, but not a complete-frame API:

- The desktop-facing `glReadPixels` wrapper in `MobileGlues-cpp/gl/texture.cpp` creates an `mg_fsr_read_scope_t` and then forwards ordinary readback to GLES.
- When FSR1 is active and the application reads framebuffer 0, `mg_fsr_read_scope_t` temporarily redirects the READ framebuffer to MobileGlues' internal FSR render target. Therefore a readback at that point is the pre-upscale render target, not the final surface image produced by `ApplyFSR()` immediately before swap.
- MobileGlues' GLES loader includes pixel-pack-buffer and sync entry points, including buffer mapping and `glFenceSync` / `glClientWaitSync`. This makes a PBO + fence experiment technically plausible for the ordinary RGBA8 readback path, subject to the actual backend/driver and exposed desktop capabilities.
- Important exception: MobileGlues' format-conversion helper `mg_transfer_readback` handles certain non-native read formats by unbinding the pack PBO, reading RGBA into a CPU scratch vector, and then copying/encoding into the destination PBO. That path is not asynchronous end-to-end. A future experiment must request a backend-native RGBA/unsigned-byte format and verify the active read framebuffer's implementation format/type before assuming PBO behavior.
- PBO submission does not guarantee zero stalls. The only safe policy is to use a multi-slot ring, insert a fence after the readback, poll with a zero timeout on later frames, map only after signaled, and drop a sample rather than waiting. Even then, the driver may serialize the readback internally.

The Java-side renderer probe reports whether pixel-pack-buffer and GL sync-object capabilities are exposed for diagnostics only; these OpenGL flags are not prerequisites for Minecraft's backend-neutral GPU-device copy API. `FrameCaptureDiagnostics` observes the main RenderTarget object and its dimensions at `GameRenderer.render` return, tracks target-object/size generations, and clears the active-target state when `noRender` or an invalid target is observed. The F9 screen labels this as an observed Minecraft target and keeps the readback state explicitly OFF. Even when PBO and sync capabilities are visible, the UI remains neutral: the actual bound READ framebuffer, attachment implementation format/type, and MobileGlues readback behavior are not proven by observing `Minecraft.getMainRenderTarget()`. The diagnostics class itself does not allocate buffers, bind framebuffers, call `glReadPixels`, or submit fences. The separate opt-in `FrameCaptureReadback` now uses Minecraft's GPU texture-copy API; its underlying OpenGL backend performs the PBO read and Minecraft-managed fence. This path remains unverified on the target device.

This does not make Fabric's `END_MAIN` suitable for capture: it remains before particles, clouds, weather and later rendering. A separate client Mixin now observes the return of Minecraft 1.21.11 `GameRenderer.render`, after the renderer has drawn the world, screen effects, GUI, overlays, toasts and debug UI into the main render target. The inspected source mirror shows `guiRenderer.render(...)` and frame-resource cleanup immediately before the method returns. This is a much better complete-composition boundary than `END_MAIN`, but it is still pre-presentation: it does not contain MobileGlues' later FSR output, and it is not a public MobileGlues capture/present API. A later source inspection established a Minecraft-native `CommandEncoder.copyTextureToBuffer` route from the main RGBA8 texture; an opt-in three-slot asynchronous readback prototype is now connected at this hook. It still does not create or submit an intermediate frame, and the target-device behavior remains unverified.

## Fabric render-event boundary

For Minecraft 1.21.11, Fabric's current world-render API separates extraction events from drawing events. The drawing events permit GL calls and are intended for renderer-compatible custom drawing, but they are still points inside the world's render pass. In particular, `END_MAIN` occurs after terrain/entities/translucent terrain and before particles, clouds, weather, and late debug rendering. It is not a completed whole-frame callback and is not the EGL/Vulkan presentation boundary.

These events are useful for renderer diagnostics and carefully scoped in-pass effects. They do not by themselves provide:
- a stable, owned copy of two consecutive final frames;
- the renderer's complete post-processing result;
- display presentation timestamps or swap completion;
- a supported way to submit an additional frame to MobileGlues' presentation queue.

Therefore, the mod must not treat `END_MAIN`, `AFTER_ENTITIES`, or the new `GameRenderer.render` return observer as a frame-generation injection point. The return observer is only a complete-composition timing boundary. Any future Fabric-side observer must remain non-invasive and must not read back the framebuffer synchronously. A real adapter still requires a renderer-owned API or a maintained native integration at the presentation layer.

## Required native presentation adapter — Stage 2 gate

The inspected `presentSurface(...)` implementation is the decisive boundary for a real output path:

- With FSR1 disabled, it calls the backend `eglSwapBuffers` directly and returns.
- With FSR1 enabled, it calls `ApplyFSR()` and then the backend swap.
- Damage swaps with FSR1 enabled are redirected through the same full-swap path.

A standalone Fabric mod must not call this private native function, interpose EGL symbols, or perform a second Java-side swap. However, the uploaded PureScale 1.4.0 Fabric mod demonstrates a different route: it synthesizes the intermediate image inside Minecraft's own render pipeline, writes that image into the main Minecraft render target, then lets the normal outer renderer/presentation path display it. This means a native MobileGlues adapter is not a prerequisite for the first in-engine implementation.

PureScale's mixin uses the HEAD of the level-render method as a cancellable point. If an intermediate frame is ready, it draws that frame and cancels the real world render for that slot. At the RETURN boundary of the same level-render method, it completes the real-frame work and rolls the current/previous GPU snapshots. Its MobileGL compatibility path uses color-only interpolation and GPU render passes; it does not depend on CPU readback or depth reprojection. The exact method descriptor and mappings must be verified against this repository's Minecraft 1.21.11 mappings before adding the RS mixin.

The Stage 2 implementation should therefore proceed in this order:

1. Add two renderer-owned GPU color targets sized to the actual main world target and copy the completed real frame into the rolling pair using Minecraft's CommandEncoder texture-copy API.
2. Add a fullscreen-triangle RenderPipeline with two color samplers and a small uniform buffer. The mobile-safe first backend is color-only interpolation with cut/disagreement fallback. Keep the CPU readback worker out of the generated-frame hot path.
3. Add a cancellable HEAD injection at the verified level-render method. When a generated slot is due and the pair is valid, draw the synthesized image into the main world target and cancel only that world-render invocation; allow Minecraft's later GUI composition and normal frame presentation to continue. On a real slot, render the world normally and rotate the snapshot pair only after the real color target is complete.
4. Reset the pair on world changes, target resize/recreation, camera cuts, renderer/context changes, and long frame gaps. Never reuse stale textures after a generation change.
5. Count generated output only when the GPU interpolation pass completed successfully and the normal Minecraft frame continues to presentation. Track real renders, generated slots, failed passes, skipped slots, and render cost separately.

The uploaded PureScale build contains additional depth-aware reprojection, motion-vector, entity-motion, hand-layer, overscan, frame-pacing and artifact-rejection paths. These are later quality improvements, not prerequisites for a conservative color-only mobile backend. The exact MobileGlues version still needs to be identified, but the normal RenderTarget route avoids assuming a private EGL hook.

## Integration decision

1. Keep the Fabric mod responsible for Minecraft-side telemetry, UI, benchmark orchestration, and capability reporting.
2. Do not attempt to intercept or replace EGL swaps from Java code. The inspected presentation path is native, and an unsafe hook could break the renderer or its GL state.
3. Do not use synchronous `glReadPixels` as the default capture mechanism. A GPU-to-CPU readback can stall the render pipeline and would be especially costly on mobile.
4. Treat a true MobileGlues frame-generation adapter as a separate native integration project. It needs a documented extension/API or a maintained renderer-side patch that can access the rendered frame, motion data, and presentation surface safely.
5. Until that exists, RS Frame Engine remains a Fabric-side diagnostics and benchmark mod. Generated FPS and output FPS stay unavailable.

## Probe status and next milestone

A client Mixin in `GameRendererMixin.java` now samples completed render passes at `GameRenderer.render` return. This is after Minecraft's world and GUI composition, but before outer presentation and MobileGlues FSR. It replaces the earlier HUD-callback FPS sampling; the HUD label is `RENDER FPS`, not display-present FPS. The hook is source-reviewed only and has not been compiled or run on device.

An initial Fabric-side probe is now implemented in `RendererProbe.java`. It reads `GL_RENDERER`, `GL_VENDOR`, `GL_VERSION`, and checks `GL_MG_mobileglues` when the active context supports indexed extension queries. It runs once from the HUD render callback and displays the renderer name in the F9 settings screen. If the extension is hidden, the probe falls back to the renderer string; it does not infer frame-generation support.

The probe checks the thread-local LWJGL capability object at a bounded 10 Hz to notice context replacement without querying GL strings every HUD frame; full renderer/extension probing is throttled to at most once per second, and failed no-context attempts are throttled too. This is source-reviewed only. It has not been compiled or tested on the target phone. The next milestone is to compile once the project reaches a coherent test checkpoint, then confirm the reported renderer and extension behavior on MobileGlues and on a non-MobileGlues renderer.

## Sources inspected

- MobileGlues core source: https://github.com/MobileGL-Dev/MobileGlues
- EGL presentation implementation: https://github.com/MobileGL-Dev/MobileGlues/blob/e341beb88fea57e9e4153d36efa0ba1333f77dc0/MobileGlues-cpp/egl/egl.cpp
- FSR1 implementation: https://github.com/MobileGL-Dev/MobileGlues/blob/e341beb88fea57e9e4153d36efa0ba1333f77dc0/MobileGlues-cpp/gl/FSR1/FSR1.cpp
- Desktop-facing readback wrapper: https://github.com/MobileGL-Dev/MobileGlues/blob/e341beb88fea57e9e4153d36efa0ba1333f77dc0/MobileGlues-cpp/gl/texture.cpp
- Readback format conversion and pack-PBO handling: https://github.com/MobileGL-Dev/MobileGlues/blob/e341beb88fea57e9e4153d36efa0ba1333f77dc0/MobileGlues-cpp/gl/transfer.cpp
- FSR read-framebuffer redirection: https://github.com/MobileGL-Dev/MobileGlues/blob/e341beb88fea57e9e4153d36efa0ba1333f77dc0/MobileGlues-cpp/gl/framebuffer.cpp
- GLES PBO/sync entry-point loading: https://github.com/MobileGL-Dev/MobileGlues/blob/e341beb88fea57e9e4153d36efa0ba1333f77dc0/MobileGlues-cpp/gles/loader.cpp
- Framebuffer implementation notes: https://github.com/MobileGL-Dev/MobileGlues/blob/e341beb88fea57e9e4153d36efa0ba1333f77dc0/MobileGlues-cpp/gl/framebuffer.h
- MobileGlues release information: https://github.com/MobileGL-Dev/MobileGlues-release/releases

## Rust native backend feasibility

Rust is a supported implementation choice for Android native libraries. The official Rust Android targets include `aarch64-linux-android`, and Android native libraries can be cross-compiled with the Android NDK and connected to Java through JNI/FFI. This makes Rust suitable for a portable CPU reference implementation, motion-estimation experiments, and native scheduling code.

Rust does not by itself provide a frame-generation speedup. The dominant constraints are safe access to consecutive rendered frames, motion information, GPU execution, synchronization, memory bandwidth, and presentation timing. The current public MobileGlues integration inspected above does not expose a documented Fabric/Java frame-capture or frame-submission API. Therefore this repository must not advertise a working Rust frame generator until a supported capture/presentation bridge exists and the native backend is measured on the target device. The intended design is a Rust CPU reference backend plus a separately validated GPU/Vulkan backend where the renderer exposes a safe interop path; CPU fallback must remain optional on low-power devices.

## Rust native core milestone

A standalone Rust crate is present at `native/rs-frame-core`, with an Android ARM64 target path, a C ABI RGBA8 cross-dissolve primitive, and an exhaustive grayscale block-matching motion-estimation reference. This is only a native-boundary/reference milestone. It is not connected to Minecraft, does not capture frames, and does not yet perform motion-compensated frame reconstruction. The block matcher is a correctness-oriented CPU reference, not a real-time GPU implementation. The Rust Android target is officially supported through cross-compilation with the Android NDK: https://doc.rust-lang.org/rustc/platform-support/android.html


## Minecraft 1.21.11 completed-composition hook

The source-reviewed `GameRenderer.render(DeltaTracker, boolean)` method draws the world and post-effects, extracts and renders the GUI (including overlays, toasts and debug UI), closes its frame resources, and then returns. `GameRendererMixin` injects at this method's `RETURN` and calls `FrameTelemetry.onCompletedRenderFrame()`. This provides a whole-composition render-pass interval for Benchmark and the overlay. It does not measure the later outer-loop blit, EGL swap, MobileGlues FSR, or physical display presentation. The inspected source is a community 1.21.11 source mirror, not an official Mojang source distribution: https://github.com/H1lkaaaGD/Minecraft_1.21.11_Source/blob/main/net/minecraft/client/renderer/GameRenderer.java


## Read-only completed-target diagnostics

`FrameCaptureDiagnostics` runs from the `GameRenderer.render` return observer. It reads only `Minecraft.getMainRenderTarget()` and its width/height fields, then reports whether the Java-side probe found PBO and sync-object capabilities. It deliberately does not call any GL function or allocate GPU resources. A positive status means only that a target with non-zero dimensions was observed; it does not establish that the target is directly readable, that the requested pixel format is native to the backend, that transfer is truly asynchronous, or that the image includes MobileGlues FSR output. The next implementation step is to compile only after authorization, then validate the CommandEncoder readback on the exact MobileGlues build and measure frame-time impact, memory use, dropped slots, and pixel correctness on the target device.


## Target-observation hardening

The diagnostics distinguish (1) observation of Minecraft's main `RenderTarget` and dimensions, (2) GL capability visibility, and (3) the separate opt-in readback implementation. Target object replacement and dimension changes increment a generation counter; client-tick lifecycle handling clears stale target state when world rendering is unavailable. The diagnostic observer itself performs no GL work. The readback implementation is present in source but remains OFF by default and has not been validated on the target device; enabling it uses Minecraft's GPU API and its backend-managed PBO/fence path.


## Minecraft GPU API readback prototype

The source investigation found a safer route than reading the currently bound framebuffer directly. In the inspected Minecraft 1.21.11 source mirror:

- `RenderTarget.createBuffers` creates its color attachment as `TextureFormat.RGBA8` with usage flags including `GpuTexture.USAGE_COPY_SRC`; `getColorTexture()` exposes that GPU texture.
- `Minecraft.runTick` calls `gameRenderer.render(...)`, then calls `mainRenderTarget.blitToScreen()`. The Mixin at `GameRenderer.render` RETURN therefore sees the completed Minecraft texture before the outer blit/presentation.
- `CommandEncoder.copyTextureToBuffer` accepts that GPU texture and a `GpuBuffer`. The inspected OpenGL implementation binds a dedicated read FBO for the source texture, binds a pixel-pack buffer, issues the format-derived pixel read, and queues a fenced callback through `RenderSystem.queueFencedTask`.
- `RenderSystem.executePendingTasks` polls queued fences using `awaitCompletion(0L)` before rendering. The callback can map the buffer only after the fence reports completion. This avoids a deliberate blocking wait in the mod.
- Because the encoder binds a non-default read FBO attached to the Minecraft texture, this route does not depend on guessing which framebuffer happens to be bound at the Mixin return. It also avoids MobileGlues' special framebuffer-0 FSR read redirection described above.

A source-only opt-in implementation now exists in `FrameCaptureReadback.java`. It uses three GPU buffer slots, the Minecraft CommandEncoder readback API, fence-completion callbacks, and two reusable direct CPU buffers holding the latest pair of RGBA8 frames. It is limited to active gameplay with no open screen, starts with a 15 Hz ceiling and throttles to 7.5 Hz when the rolling average CPU map/copy cost across the latest eight completed readbacks reaches 4 ms, or 5 Hz at 8 ms; it rejects non-RGBA8/non-COPY_SRC targets, and skips frames rather than waiting when all slots are pending or the target is being resized. A single frame is capped at 12 MiB and the combined capacity of three GPU buffers plus two CPU frame buffers is capped at 48 MiB; capture is OFF by default and can be enabled in the F9 settings screen. Leaving the world or disabling capture releases idle buffers after pending callbacks finish.

Important limitations:

- This is an asynchronous *submission and fence-polling design*, not a guarantee that the driver never stalls internally during the pixel-read command.
- The fence callback runs on Minecraft's render/client thread. Mapping occurs only after completion, but copying up to 12 MiB into the reusable CPU frame buffer still consumes CPU time and must be profiled.
- The two CPU frame views are reusable ring storage, not immutable snapshots; a future consumer must process/copy them before the corresponding buffer is reused.
- Rows are retained in OpenGL readback order (bottom row first). A later motion pipeline must account for that consistently.
- This only captures pre-presentation Minecraft RGBA8 source frames. It does not include MobileGlues FSR output, does not generate an intermediate frame, and does not submit anything to the display.
- MobileGlues' actual driver behavior, PBO mapping support, memory cost, frame-time impact, and error behavior remain unverified on the user's installed build and device.

The source references inspected for this path are:

- `RenderTarget.java`: https://github.com/H1lkaaaGD/Minecraft_1.21.11_Source/blob/main/com/mojang/blaze3d/pipeline/RenderTarget.java
- `CommandEncoder.java`: https://github.com/H1lkaaaGD/Minecraft_1.21.11_Source/blob/main/com/mojang/blaze3d/systems/CommandEncoder.java
- `GlCommandEncoder.java`: https://github.com/H1lkaaaGD/Minecraft_1.21.11_Source/blob/main/com/mojang/blaze3d/opengl/GlCommandEncoder.java
- `RenderSystem.java`: https://github.com/H1lkaaaGD/Minecraft_1.21.11_Source/blob/main/com/mojang/blaze3d/systems/RenderSystem.java
- `GlFence.java`: https://github.com/H1lkaaaGD/Minecraft_1.21.11_Source/blob/main/com/mojang/blaze3d/opengl/GlFence.java
- `Minecraft.java`: https://github.com/H1lkaaaGD/Minecraft_1.21.11_Source/blob/main/net/minecraft/client/Minecraft.java


## Benchmark capture accounting

Benchmark CSV output records whether GPU readback was enabled at the start and report time, plus submitted, completed, dropped and failed readback-frame counter deltas, reserved buffer bytes, and adaptive capture-rate limits during that Benchmark flow. This does not remove capture overhead from FPS measurements; it makes the extra workload visible when comparing results. The capture counters are cumulative runtime counters, and the report stores their difference from the values snapshotted at Benchmark start.


## Frame-pair handoff contract

The readback ring tags every submitted slot with a monotonic sequence and submission timestamp. Completion callbacks older than the latest published sequence are discarded, and a callback checks that the current GPU device still matches the device that owns its buffers before mapping. The two retained CPU frames expose their sequence numbers and source interval. Consumers that need stable ownership should call `copyLatestPair` on the render thread into two preallocated, non-aliasing destination buffers; the method performs no allocation. The read-only frame views remain ring-backed and may be overwritten by later completions, so they must not be retained as immutable snapshots.


## Readback CPU cost telemetry

Each completed GPU-buffer mapping records the CPU time spent in Minecraft's map call and copying the mapped bytes into the reusable CPU frame ring. The settings screen shows cumulative average and maximum values, plus the current reserved GPU+CPU buffer capacity. Benchmark CSV snapshots the cumulative counters at start and reports the sample count, total CPU time, and Benchmark-local average for the run; the lifetime maximum is included separately and is explicitly labelled as a report-time value. These numbers measure CPU handling time only, not GPU copy duration or display latency.
