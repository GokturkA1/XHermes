cmake_minimum_required(VERSION 3.22.1)
project(xhermes_ffi LANGUAGES CXX)

if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(RUST_TARGET "aarch64-linux-android")
elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
    set(RUST_TARGET "armv7-linux-androideabi")
elseif(ANDROID_ABI STREQUAL "x86")
    set(RUST_TARGET "i686-linux-android")
elseif(ANDROID_ABI STREQUAL "x86_64")
    set(RUST_TARGET "x86_64-linux-android")
else()
    message(FATAL_ERROR "Unsupported ANDROID_ABI for Rust FFI: ${ANDROID_ABI}")
endif()

set(RUST_STATICLIB "${CMAKE_CURRENT_SOURCE_DIR}/../../../rust/target/${RUST_TARGET}/release/libxhermes_ffi_core.a")
if(NOT EXISTS "${RUST_STATICLIB}")
    message(FATAL_ERROR "Missing Rust FFI staticlib for ${ANDROID_ABI}: ${RUST_STATICLIB}. Run android/xhermes-ffi/build-rust.sh first.")
endif()

set(RN_JSI_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../../node_modules/react-native/ReactCommon/jsi")

add_library(xhermes_ffi SHARED
    jsi_shim.cpp
    "${RN_JSI_DIR}/jsi/jsi.cpp"
)

target_include_directories(xhermes_ffi PRIVATE
    "${RN_JSI_DIR}"
)

set_target_properties(xhermes_ffi PROPERTIES
    CXX_STANDARD 20
    CXX_STANDARD_REQUIRED ON
    CXX_VISIBILITY_PRESET hidden
)

find_library(log-lib log)

target_link_libraries(xhermes_ffi
    -Wl,--whole-archive
    "${RUST_STATICLIB}"
    -Wl,--no-whole-archive
    dl
    ${log-lib}
)

target_link_options(xhermes_ffi PRIVATE
    "-Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/xhermes_ffi.map"
    "-Wl,--gc-sections"
)
