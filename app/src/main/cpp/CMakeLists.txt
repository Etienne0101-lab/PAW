cmake_minimum_required(VERSION 3.22.1)
project(paw_native CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Pinned llama.cpp. CPU-first: no Vulkan/OpenCL/Metal, GPU layers stay 0.
# KleidiAI is opt-in (-DPAW_KLEIDIAI=ON) until validated on-device per-core;
# ggml's runtime CPU-feature dispatch is the safe default on heterogeneous SoCs.
option(PAW_KLEIDIAI "Enable ARM KleidiAI kernels in ggml" OFF)
set(PAW_LLAMA_TAG "b5740" CACHE STRING "Pinned llama.cpp tag")

# Force optimized native code in every variant: AGP debug builds otherwise
# compile ggml at -O0, which measured 1.7 tok/s / 52 s TTFT on-device for a
# 360M Q4 model (v1.0.1). Inference kernels must never ship debug.
set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)
set(CMAKE_C_FLAGS_RELEASE "-O3 -DNDEBUG" CACHE STRING "" FORCE)
set(CMAKE_CXX_FLAGS_RELEASE "-O3 -DNDEBUG" CACHE STRING "" FORCE)

include(FetchContent)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_CPU_REPACK ON CACHE BOOL "" FORCE)  # Q4_K repack for ARM i8mm/dotprod
set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
set(GGML_OPENCL OFF CACHE BOOL "" FORCE)
set(GGML_CUDA OFF CACHE BOOL "" FORCE)
set(GGML_METAL OFF CACHE BOOL "" FORCE)
if(PAW_KLEIDIAI)
    set(GGML_CPU_KLEIDIAI ON CACHE BOOL "" FORCE)
endif()

FetchContent_Declare(llama_cpp
    URL "https://github.com/ggml-org/llama.cpp/archive/refs/tags/${PAW_LLAMA_TAG}.tar.gz")
FetchContent_MakeAvailable(llama_cpp)

# libmtmd (vision/audio projector) built from the pinned tree directly;
# tools stay OFF so no CLI executables are configured.
add_library(mtmd STATIC
    ${llama_cpp_SOURCE_DIR}/tools/mtmd/mtmd.cpp
    ${llama_cpp_SOURCE_DIR}/tools/mtmd/mtmd-audio.cpp
    ${llama_cpp_SOURCE_DIR}/tools/mtmd/clip.cpp
    ${llama_cpp_SOURCE_DIR}/tools/mtmd/mtmd-helper.cpp)
target_include_directories(mtmd PUBLIC ${llama_cpp_SOURCE_DIR}/tools/mtmd)
target_include_directories(mtmd PRIVATE ${llama_cpp_SOURCE_DIR} ${llama_cpp_SOURCE_DIR}/vendor)
target_compile_features(mtmd PRIVATE cxx_std_17)
target_compile_options(mtmd PRIVATE -O3 -Wno-cast-qual)
target_link_libraries(mtmd PUBLIC ggml llama)

add_library(paw_native SHARED paw_jni.cpp)
target_compile_options(paw_native PRIVATE -O3 -fvisibility=hidden -Wall -Wextra)
target_link_libraries(paw_native PRIVATE llama mtmd android log)
