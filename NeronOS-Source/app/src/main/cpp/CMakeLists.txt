cmake_minimum_required(VERSION 3.22.1)
project("neron-local-ai" LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Android 15+/Pixel devices may use 16 KiB pages. NDK r28 enables this by
# default, but keep the linker contract explicit for reproducible builds and
# for the pinned llama.cpp shared libraries built below.
if(ANDROID)
    set(CMAKE_SHARED_LINKER_FLAGS "${CMAKE_SHARED_LINKER_FLAGS} -Wl,-z,max-page-size=16384")
    set(CMAKE_MODULE_LINKER_FLAGS "${CMAKE_MODULE_LINKER_FLAGS} -Wl,-z,max-page-size=16384")
    set(CMAKE_EXE_LINKER_FLAGS "${CMAKE_EXE_LINKER_FLAGS} -Wl,-z,max-page-size=16384")
endif()

if(NERON_NCNN AND ANDROID_ABI STREQUAL "arm64-v8a")
    set(NCNN_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../.gradle/paddle-ocr/ncnn/ncnn-20261020-android-vulkan-shared/${ANDROID_ABI}")
    add_library(ncnn SHARED IMPORTED)
    set_target_properties(ncnn PROPERTIES IMPORTED_LOCATION "${NCNN_ROOT}/lib/libncnn.so")
    add_library(neron_ocr SHARED ../../paddle/cpp/ncnn_ocr.cpp)
    target_include_directories(neron_ocr PRIVATE "${NCNN_ROOT}/include/ncnn")
    target_link_libraries(neron_ocr PRIVATE ncnn android)
endif()
if(DEFINED NERON_LLAMA AND NOT NERON_LLAMA)
    return()
endif()

if(NOT DEFINED LLAMA_SRC OR NOT EXISTS "${LLAMA_SRC}/CMakeLists.txt")
    message(FATAL_ERROR "LLAMA_SRC must point to a checked-out llama.cpp source tree")
endif()

if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(GGML_SYSTEM_ARCH ARM)
    set(GGML_CPU_KLEIDIAI ON CACHE BOOL "" FORCE)
else()
    set(GGML_SYSTEM_ARCH x86 CACHE STRING "" FORCE)
    set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
endif()

# Portable Android baseline. The app may later add a device-specific backend,
# but the first runtime must work on arm64-v8a without NPU/GPU assumptions.
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON ON CACHE BOOL "" FORCE)
# Link the CPU backend into the llama shared library. Dynamic backend discovery
# cannot enumerate APK-native libraries when Android keeps them unextracted in
# the APK, which otherwise leaves llama with zero backends at runtime.
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS OFF CACHE BOOL "" FORCE)

add_subdirectory("${LLAMA_SRC}" "${CMAKE_CURRENT_BINARY_DIR}/llama")

add_library(${CMAKE_PROJECT_NAME} SHARED neron_local_ai.cpp)
target_compile_definitions(${CMAKE_PROJECT_NAME} PRIVATE
    GGML_SYSTEM_ARCH=${GGML_SYSTEM_ARCH}
    GGML_CPU_KLEIDIAI=$<BOOL:${GGML_CPU_KLEIDIAI}>
    GGML_OPENMP=0
)
target_include_directories(${CMAKE_PROJECT_NAME} PRIVATE
    "${LLAMA_SRC}"
    "${LLAMA_SRC}/common"
    "${LLAMA_SRC}/include"
    "${LLAMA_SRC}/ggml/include"
    "${LLAMA_SRC}/ggml/src"
)
target_link_libraries(${CMAKE_PROJECT_NAME} PRIVATE llama llama-common android log)

