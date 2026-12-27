# Local native-library staging

Place each separately built Rust core library here before configuring the JNI CMake target:

- `arm64-v8a/librs_frame_core.so` for the target Redmi Note 14 4G.

The shared libraries are generated build outputs and are intentionally ignored by Git. Do not commit generated `.so` files or treat this directory as a checked-in binary distribution.
