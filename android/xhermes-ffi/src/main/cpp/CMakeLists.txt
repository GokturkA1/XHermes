cmake_minimum_required(VERSION 3.22.1)
project(xhermes_ffi LANGUAGES CXX)

add_library(xhermes_ffi SHARED xhermes_ffi.cpp)

set_target_properties(xhermes_ffi PROPERTIES
    CXX_STANDARD 17
    CXX_STANDARD_REQUIRED ON
)

find_library(log-lib log)

target_link_libraries(xhermes_ffi
    dl
    ${log-lib}
)
