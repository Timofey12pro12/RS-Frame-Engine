# Android JNI bridge

This directory contains the C JNI adapter for the standalone Rust core. It is
source scaffolding only; the Fabric Gradle project does not build, package, or
load these libraries yet.

## Library layout

For each packaged Android ABI, place the separately built Rust shared library at:

```text
android/prebuilt/<ANDROID_ABI>/librs_frame_core.so
```

`JNI_OnLoad` rejects a core/header ABI mismatch before Java can call any bridge method. The CMake target in this directory builds `librs_frame_jni.so` and links it
against that imported Rust library. Both shared libraries must be packaged in
the same Android ABI split so Android's linker can resolve the dependency.

## ARM64 reference build sequence

1. Build the Rust crate for Android ARM64 with the Android NDK toolchain (for
   example, using `cargo-ndk -t arm64-v8a --platform 24 -- build --release`).
2. Copy the resulting `librs_frame_core.so` into
   `prebuilt/arm64-v8a/`.
3. Configure this directory with the Android NDK CMake toolchain for
   `arm64-v8a` and Android API 24 or newer, using
   `-B native/rs-frame-core/android/build/arm64-v8a` as the CMake build directory.
4. Build the CMake target. The JNI output must be
   `android/build/arm64-v8a/librs_frame_jni.so`.
5. The Fabric Gradle `stageAndroidNativeLibraries` task copies both existing
   libraries into `META-INF/native/arm64-v8a/` in the mod resources. It only
   stages files; it does not compile Rust/C or invoke the NDK. If either file
   is missing, staging is skipped and the mod remains Java-only.

These are documented commands, not commands run for this repository. No
Gradle externalNativeBuild, APK packaging, or launcher-specific extraction
integration is configured.

## Java loading contract

`com.rs.frameengine.NativeFrameCore.load()` is explicit and checks
`rsfe_core_abi_version()` against ABI 4. It must only be called after the host
launcher makes both native libraries visible to the mod's class loader.
Missing libraries, unsupported ABI, or load/link errors leave the bridge
unavailable; Java callers receive `STATUS_UNAVAILABLE` instead of invoking
native methods.

The bridge accepts direct `ByteBuffer` instances only; Java requires position zero and limit equal to capacity because JNI reads from the direct-buffer base address. Capacities, strides,
dimensions, alignment, and output/input overlap are checked before entering
the Rust ABI. Motion vector and SAD buffers use native-endian int16/uint32
layouts. Java must allocate those direct buffers with suitable alignment and
interpret their contents using `ByteOrder.nativeOrder()`.

## Exposed operations

- ABI version query.
- RGBA8 to luma conversion.
- Box-filter luma downsampling.
- Scene-change metrics.
- Approximate coarse-to-fine motion estimation.
- Forward/backward motion confidence validation.
- Confidence-mask application to forward SAD values.
- Experimental CPU midpoint reconstruction.

The opt-in Java worker now calls the midpoint routine after bidirectional
motion validation and vector scaling. The result is retained in a worker-owned
RGBA buffer for diagnostics only. The bridge is not called by the render loop;
no generated frame is presented, and CPU performance on Android is unmeasured.
