# Renderer integration research — MobileGlues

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

## Integration decision

1. Keep the Fabric mod responsible for Minecraft-side telemetry, UI, benchmark orchestration, and capability reporting.
2. Do not attempt to intercept or replace EGL swaps from Java code. The inspected presentation path is native, and an unsafe hook could break the renderer or its GL state.
3. Do not use synchronous `glReadPixels` as the default capture mechanism. A GPU-to-CPU readback can stall the render pipeline and would be especially costly on mobile.
4. Treat a true MobileGlues frame-generation adapter as a separate native integration project. It needs a documented extension/API or a maintained renderer-side patch that can access the rendered frame, motion data, and presentation surface safely.
5. Until that exists, RS Frame Engine remains a Fabric-side diagnostics and benchmark mod. Generated FPS and output FPS stay unavailable.

## Probe status and next milestone

An initial Fabric-side probe is now implemented in `RendererProbe.java`. It reads `GL_RENDERER`, `GL_VENDOR`, `GL_VERSION`, and checks `GL_MG_mobileglues` when the active context supports indexed extension queries. It runs once from the HUD render callback and displays the renderer name in the F9 settings screen. If the extension is hidden, the probe falls back to the renderer string; it does not infer frame-generation support.

The probe is source-reviewed only. It has not been compiled or tested on the target phone. The next milestone is to compile once the project reaches a coherent test checkpoint, then confirm the reported renderer and extension behavior on MobileGlues and on a non-MobileGlues renderer.

## Sources inspected

- MobileGlues core source: https://github.com/MobileGL-Dev/MobileGlues
- EGL presentation implementation: https://github.com/MobileGL-Dev/MobileGlues/blob/e341beb88fea57e9e4153d36efa0ba1333f77dc0/MobileGlues-cpp/egl/egl.cpp
- FSR1 implementation: https://github.com/MobileGL-Dev/MobileGlues/blob/e341beb88fea57e9e4153d36efa0ba1333f77dc0/MobileGlues-cpp/gl/FSR1/FSR1.cpp
- Framebuffer implementation notes: https://github.com/MobileGL-Dev/MobileGlues/blob/e341beb88fea57e9e4153d36efa0ba1333f77dc0/MobileGlues-cpp/gl/framebuffer.h
- MobileGlues release information: https://github.com/MobileGL-Dev/MobileGlues-release/releases

## Rust native backend feasibility

Rust is a supported implementation choice for Android native libraries. The official Rust Android targets include `aarch64-linux-android`, and Android native libraries can be cross-compiled with the Android NDK and connected to Java through JNI/FFI. This makes Rust suitable for a portable CPU reference implementation, motion-estimation experiments, and native scheduling code.

Rust does not by itself provide a frame-generation speedup. The dominant constraints are safe access to consecutive rendered frames, motion information, GPU execution, synchronization, memory bandwidth, and presentation timing. The current public MobileGlues integration inspected above does not expose a documented Fabric/Java frame-capture or frame-submission API. Therefore this repository must not advertise a working Rust frame generator until a supported capture/presentation bridge exists and the native backend is measured on the target device. The intended design is a Rust CPU reference backend plus a separately validated GPU/Vulkan backend where the renderer exposes a safe interop path; CPU fallback must remain optional on low-power devices.

## Rust native core milestone

A standalone Rust crate is present at `native/rs-frame-core`, with an Android ARM64 target path, a C ABI RGBA8 cross-dissolve primitive, and an exhaustive grayscale block-matching motion-estimation reference. This is only a native-boundary/reference milestone. It is not connected to Minecraft, does not capture frames, and does not yet perform motion-compensated frame reconstruction. The block matcher is a correctness-oriented CPU reference, not a real-time GPU implementation. The Rust Android target is officially supported through cross-compilation with the Android NDK: https://doc.rust-lang.org/rustc/platform-support/android.html
