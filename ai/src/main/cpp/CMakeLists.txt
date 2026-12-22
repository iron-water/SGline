cmake_minimum_required(VERSION 3.18)
project(sg_js LANGUAGES C)

# The Android Gradle module selects NDK 27. Only link the language core.
set(QUICKJS_SOURCES
  quickjs/quickjs.c
  quickjs/libregexp.c
  quickjs/libunicode.c
  quickjs/dtoa.c
)

add_library(sg_js SHARED sg_js.c ${QUICKJS_SOURCES})
set_target_properties(sg_js PROPERTIES C_STANDARD 11 C_STANDARD_REQUIRED YES)
target_include_directories(sg_js SYSTEM PRIVATE quickjs)
target_compile_definitions(sg_js PRIVATE _GNU_SOURCE)
target_compile_options(sg_js PRIVATE
  -O2 -funsigned-char -fvisibility=hidden -ffunction-sections -fdata-sections)
set_source_files_properties(${QUICKJS_SOURCES} PROPERTIES COMPILE_OPTIONS "-w")
target_link_options(sg_js PRIVATE
  -Wl,--gc-sections -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384)
target_link_libraries(sg_js PRIVATE m)
