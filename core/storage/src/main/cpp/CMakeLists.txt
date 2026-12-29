cmake_minimum_required(VERSION 3.22.1)
project(revenera_7z LANGUAGES C)
set(CMAKE_C_STANDARD 11)
set(CMAKE_C_VISIBILITY_PRESET hidden)
set(sdk third_party/7zip)
add_library(revenera_7z SHARED seven_zip_jni.c
    ${sdk}/7zArcIn.c ${sdk}/7zBuf.c ${sdk}/7zCrc.c ${sdk}/7zCrcOpt.c ${sdk}/7zDec.c
    ${sdk}/7zStream.c ${sdk}/Bcj2.c ${sdk}/Bra.c ${sdk}/Bra86.c ${sdk}/BraIA64.c
    ${sdk}/CpuArch.c ${sdk}/Delta.c ${sdk}/LzmaDec.c ${sdk}/Lzma2Dec.c
    ${sdk}/Ppmd7.c ${sdk}/Ppmd7Dec.c)
target_include_directories(revenera_7z PRIVATE ${sdk})
target_compile_definitions(revenera_7z PRIVATE Z7_PPMD_SUPPORT Z7_EXTRACT_ONLY)
if(ANDROID)
    set(optimized "$<$<NOT:$<CONFIG:Debug>>:-O3;-flto=thin>")
    target_compile_options(revenera_7z PRIVATE "${optimized}")
    target_link_options(revenera_7z PRIVATE "-Wl,-z,max-page-size=16384" "${optimized}")
else()
    # Studio's JBR may omit development headers. Never include the NDK libc on the host.
    file(GLOB headers "${NDK_PREBUILT}/*/sysroot/usr/include/jni.h")
    list(GET headers 0 header)
    configure_file("${header}" "jni/jni.h" COPYONLY)
    target_include_directories(revenera_7z PRIVATE "${CMAKE_CURRENT_BINARY_DIR}/jni")
endif()
