# Calculation sandbox: QuickJS-ng core (no quickjs-libc) + sg_js.c.
# Built by the Android Gradle plugin; Windows host tests use
# tool/build_js_sandbox_host.cmd instead.
cmake_minimum_required(VERSION 3.18)
project(sg_js C)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)

set(QUICKJS_SOURCES
  quickjs/quickjs.c
  quickjs/libregexp.c
  quickjs/libunicode.c
  quickjs/dtoa.c
)
# Vendored code is upstream as-is; keep its warnings out of the build log.
set_source_files_properties(${QUICKJS_SOURCES} PROPERTIES COMPILE_OPTIONS "-w")

add_library(sg_js SHARED sg_js.c ${QUICKJS_SOURCES})
target_compile_definitions(sg_js PRIVATE _GNU_SOURCE)
target_compile_options(sg_js PRIVATE
  -O2 -funsigned-char -fvisibility=hidden -ffunction-sections -fdata-sections)
target_link_options(sg_js PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384)
target_link_libraries(sg_js m)
