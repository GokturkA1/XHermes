cmake_minimum_required(VERSION 3.22.1)
project(xhermes_ffi LANGUAGES CXX)

set(RN_JSI_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../../node_modules/react-native/ReactCommon/jsi")

add_library(xhermes_ffi SHARED
    xhermes_ffi.cpp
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
    dl
    ${log-lib}
)
