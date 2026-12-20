cmake_minimum_required(VERSION 3.22.1)
project("frida_jni" C)

# frida-core-devkit (frida-core.h + libfrida-core.a) is fetched by
# scripts/fetch_frida.sh into android/app/src/main/jniLibs/<abi>/.
set(FRIDA_DIR ${CMAKE_SOURCE_DIR}/../jniLibs/${ANDROID_ABI})

add_library(frida_jni SHARED frida_jni.c)

target_include_directories(frida_jni PRIVATE ${FRIDA_DIR})
target_compile_options(frida_jni PRIVATE -O2 -ffunction-sections -fdata-sections -Wall)

find_library(log-lib log)

target_link_libraries(frida_jni
        ${FRIDA_DIR}/libfrida-core.a
        ${log-lib}
        m
        dl
        atomic)

# 16 KB page size alignment (Android 15+) and dead-strip unused frida-core objects.
target_link_options(frida_jni PRIVATE
        "-Wl,-z,max-page-size=16384"
        "-Wl,--gc-sections"
        "-Wl,--exclude-libs,ALL")
