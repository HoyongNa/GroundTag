cmake_minimum_required(VERSION 3.22.1)
project(groundtag_jni C)

add_library(groundtag_jni SHARED
    tag_jni.c
    ../../../../packages/pkg_tag_kalman_core/gs_tag_kalman.c
)

target_include_directories(groundtag_jni PRIVATE
    ../../../../packages/pkg_tag_kalman_core
)

target_compile_options(groundtag_jni PRIVATE -O3 -std=c11 -ffp-contract=off -Wall -Wextra)
target_link_options(groundtag_jni PRIVATE -Wl,-z,max-page-size=16384)

target_link_libraries(groundtag_jni m)
