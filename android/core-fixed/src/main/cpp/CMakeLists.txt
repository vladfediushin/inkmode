cmake_minimum_required(VERSION 3.22.1)
project(inkmode_djvu C CXX)

# DjVuLibre is old C++ (it still uses `register`).
set(CMAKE_CXX_STANDARD 14)

# DjVuLibre 3.5.28 (GPL 2 or later): the DjVu engine, built from source with a fixed config.h.
file(GLOB DJVU_SOURCES ${CMAKE_CURRENT_SOURCE_DIR}/djvulibre/libdjvu/*.cpp)

# IJG libjpeg 9f (its own permissive licence), decoding only: some DjVu pages keep pictures as JPEG.
file(GLOB JPEG_SOURCES ${CMAKE_CURRENT_SOURCE_DIR}/libjpeg/*.c)
add_library(jpeg STATIC ${JPEG_SOURCES})
target_include_directories(jpeg PUBLIC libjpeg)
target_compile_options(jpeg PRIVATE -O2 -w -fvisibility=hidden)

add_library(djvu_jni SHARED djvu_jni.cpp ${DJVU_SOURCES})
target_include_directories(djvu_jni PRIVATE djvulibre djvulibre/libdjvu)
target_compile_definitions(djvu_jni PRIVATE HAVE_CONFIG_H THREADMODEL=POSIXTHREADS)
target_compile_options(djvu_jni PRIVATE -O2 -w -fexceptions -frtti -fvisibility=hidden)
target_link_libraries(djvu_jni jpeg jnigraphics log)
# 16 KB pages, as Android 15+ devices may use.
target_link_options(djvu_jni PRIVATE "-Wl,-z,max-page-size=16384")
