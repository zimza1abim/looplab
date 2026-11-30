cmake_minimum_required(VERSION 3.22.1)
project(animcore C CXX)

foreach(tool ANIM_UTILS CWEBP DWEBP GIF2WEBP IMG2WEBP VWEBP WEBPINFO WEBPMUX EXTRAS)
    set(WEBP_BUILD_${tool} OFF CACHE BOOL "" FORCE)
endforeach()
set(WEBP_BUILD_LIBWEBPMUX ON CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF)
add_subdirectory(third_party/libwebp EXCLUDE_FROM_ALL)

add_library(animcore SHARED jni.cpp gif_decoder.cpp gif_encoder.cpp webp_codec.cpp resize.cpp)
target_include_directories(animcore PRIVATE third_party/libwebp/src)
target_link_libraries(animcore PRIVATE webpdemux libwebpmux webp)

# Gifski is optional: it is linked only when its static library has been built with
# scripts/build-gifski.sh.
set(GIFSKI_LIB ${CMAKE_CURRENT_SOURCE_DIR}/third_party/gifski/${ANDROID_ABI}/libgifski.a)
if(EXISTS ${GIFSKI_LIB})
    target_sources(animcore PRIVATE gifski_encoder.cpp)
    target_compile_definitions(animcore PRIVATE HAVE_GIFSKI)
    target_include_directories(animcore PRIVATE third_party/gifski)
    target_link_libraries(animcore PRIVATE ${GIFSKI_LIB})
endif()
