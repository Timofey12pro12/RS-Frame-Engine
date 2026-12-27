# RS Frame Core (Rust)

First native-code milestone for RS Frame Engine.

## Scope

A Rust cdylib/staticlib with a stable C ABI and a portable RGBA8 cross-dissolve primitive. This validates the native core interface before motion-compensated reconstruction work.

This is NOT a working Minecraft frame-generation backend. It does not capture Minecraft/MobileGlues frames and does not submit frames to EGL/Vulkan or the display. Cross-dissolve is not optical flow and moving objects may ghost.

## Android target

Primary ABI: aarch64-linux-android (Redmi Note 14 4G). Rust Android targets are cross-compiled with the Android NDK. Documentation: https://doc.rust-lang.org/rustc/platform-support/android.html

Example checks (not run):

```sh
cargo test --manifest-path native/rs-frame-core/Cargo.toml
rustup target add aarch64-linux-android
cargo build --manifest-path native/rs-frame-core/Cargo.toml --release --target aarch64-linux-android
```

A renderer-owned capture/presentation bridge is still required. Do not call full-resolution CPU blending synchronously on the render thread.
