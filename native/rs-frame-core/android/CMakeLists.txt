cmake_minimum_required(VERSION 3.22.1)
project(rs_frame_jni C)

if(NOT ANDROID)
    message(FATAL_ERROR "RS Frame Engine JNI bridge must be configured with the Android NDK toolchain")
endif()
if(NOT ANDROID_ABI)
    message(FATAL_ERROR "ANDROID_ABI must be set by the Android NDK toolchain")
endif()

# Build the Rust core separately for each Android ABI and place its shared
# library at android/prebuilt/<ANDROID_ABI>/librs_frame_core.so.
set(RSFE_CORE_LIBRARY "${CMAKE_CURRENT_LIST_DIR}/prebuilt/${ANDROID_ABI}/librs_frame_core.so")
if(NOT EXISTS "${RSFE_CORE_LIBRARY}")
    message(FATAL_ERROR "Missing Rust core for ${ANDROID_ABI}: ${RSFE_CORE_LIBRARY}")
endif()

add_library(rs_frame_core SHARED IMPORTED)
set_target_properties(rs_frame_core PROPERTIES IMPORTED_LOCATION "${RSFE_CORE_LIBRARY}")

add_library(rs_frame_jni SHARED jni_bridge.c)
target_include_directories(rs_frame_jni PRIVATE "${CMAKE_CURRENT_LIST_DIR}/../include")
target_compile_features(rs_frame_jni PRIVATE c_std_11)
target_compile_options(rs_frame_jni PRIVATE -Wall -Wextra -Werror)
target_link_libraries(rs_frame_jni PRIVATE rs_frame_core)
