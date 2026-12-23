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

set(THIRD_PARTY_JSI_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../third_party/jsi")

# Build each JSI ABI adapter as an isolated OBJECT library with its own vendored
# jsi headers + jsi.cpp and a unique namespace remap (-Dfacebook=xhermes_fb_<abi>)
# to guarantee zero duplicate symbols, zero ODR conflicts, and zero COMDAT merging.
function(xhermes_add_jsi_adapter ABI_KEY)
    set(TARGET_NAME "xhermes_jsi_${ABI_KEY}")
    set(VENDOR_DIR "${THIRD_PARTY_JSI_DIR}/${ABI_KEY}")

    add_library(${TARGET_NAME} OBJECT
        jsi_adapter.cpp
        "${VENDOR_DIR}/jsi/jsi.cpp"
    )
    target_include_directories(${TARGET_NAME} PRIVATE
        "${CMAKE_CURRENT_SOURCE_DIR}"
        "${VENDOR_DIR}"
    )
    target_compile_definitions(${TARGET_NAME} PRIVATE
        "facebook=xhermes_fb_${ABI_KEY}"
        "XHERMES_JSI_ENTRY=xhermes_jsi_install_${ABI_KEY}"
        "XHERMES_JSI_ABI_LABEL=\"${ABI_KEY}\""
    )
    set_target_properties(${TARGET_NAME} PROPERTIES
        CXX_STANDARD 20
        CXX_STANDARD_REQUIRED ON
        CXX_VISIBILITY_PRESET hidden
        POSITION_INDEPENDENT_CODE ON
    )
endfunction()

xhermes_add_jsi_adapter(pre79)
xhermes_add_jsi_adapter(79_80)
xhermes_add_jsi_adapter(81)
xhermes_add_jsi_adapter(82_85)
xhermes_add_jsi_adapter(86_89)

add_library(xhermes_ffi SHARED
    jsi_shim.cpp
    $<TARGET_OBJECTS:xhermes_jsi_pre79>
    $<TARGET_OBJECTS:xhermes_jsi_79_80>
    $<TARGET_OBJECTS:xhermes_jsi_81>
    $<TARGET_OBJECTS:xhermes_jsi_82_85>
    $<TARGET_OBJECTS:xhermes_jsi_86_89>
)

target_include_directories(xhermes_ffi PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}"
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
