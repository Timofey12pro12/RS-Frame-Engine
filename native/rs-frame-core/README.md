# RS Frame Core (Rust)

First native-code milestone for RS Frame Engine.

## Scope

The current C ABI version is `4` (`RSFE_CORE_ABI_VERSION` in the header and `rsfe_core_abi_version()` at runtime).

A Rust cdylib/staticlib with a C ABI and portable CPU reference primitives: RGBA8 cross-dissolve, stride-aware RGBA-to-luma conversion, box-filter luma downsampling, scene-change metrics, exhaustive and coarse-to-fine grayscale block-motion estimation, bidirectional motion validation, confidence-mask application, and experimental motion-compensated midpoint reconstruction using a supplied motion field. The exhaustive block matcher uses checked signed coordinate offsets and stops evaluating a losing candidate as soon as its accumulated SAD cannot beat the best match. A separate coarse-to-fine estimator bounds candidate count but is approximate; neither routine has been benchmarked on the target phone.

This is NOT a working Minecraft frame-generation backend. It does not capture Minecraft/MobileGlues frames and does not submit frames to EGL/Vulkan or the display. Motion estimation is CPU reference code (one exhaustive and one approximate coarse-to-fine implementation); midpoint reconstruction uses bilinearly interpolated block vectors, falls back to cross-dissolve for high-SAD/out-of-bounds pixels, and is not occlusion-aware. It can still ghost, tear at motion boundaries, and is not suitable for synchronous full-resolution mobile rendering.

## Android target

Primary ABI: aarch64-linux-android (Redmi Note 14 4G). Rust Android targets are cross-compiled with the Android NDK. Documentation: https://doc.rust-lang.org/rustc/platform-support/android.html

Example checks (not run):

```sh
cargo test --manifest-path native/rs-frame-core/Cargo.toml
rustup target add aarch64-linux-android
cargo build --manifest-path native/rs-frame-core/Cargo.toml --release --target aarch64-linux-android
```

A renderer-owned capture/presentation bridge is still required. Do not call full-resolution CPU motion estimation or reconstruction synchronously on the render thread. The C ABI contract and status codes are documented in `include/rs_frame_core.h` and `ABI.md`; ABI integration and all tests remain unbuilt and unverified.
