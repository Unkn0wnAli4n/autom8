cmake_minimum_required(VERSION 3.22)
# Inference is unusably slow at -O0, so native code is always optimised, even in debug APKs
# (AGP configures debug variants as Debug and ignores a CMAKE_BUILD_TYPE argument).
set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)
project(autom8_ai LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)

# 16 KB page alignment for every library we ship (Android 15+ devices).
set(CMAKE_SHARED_LINKER_FLAGS "${CMAKE_SHARED_LINKER_FLAGS} -Wl,-z,max-page-size=16384")
set(CMAKE_MODULE_LINKER_FLAGS "${CMAKE_MODULE_LINKER_FLAGS} -Wl,-z,max-page-size=16384")

# ggml backends are loadable modules chosen at runtime: the CPU backend is built in several
# instruction-set variants (ARMv8.0 … ARMv9.2 + SME) and the best one the phone supports is loaded.
set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
# The vision projector library (tools/mtmd) on its own, for models that can see pictures.
set(LLAMA_BUILD_MTMD ON CACHE BOOL "" FORCE)
set(MTMD_VIDEO OFF CACHE BOOL "" FORCE)

if(ANDROID_ABI STREQUAL "arm64-v8a")
  set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)
  # GPU: ggml's OpenCL backend with Adreno-tuned kernels, built when scripts/prepare-native.sh has prepared OpenCL.
  set(OPENCL_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../.local-tools/opencl")
  if(EXISTS "${OPENCL_DIR}/lib/arm64-v8a/libOpenCL.so")
    set(GGML_OPENCL ON CACHE BOOL "" FORCE)
    set(GGML_OPENCL_EMBED_KERNELS ON CACHE BOOL "" FORCE)
    set(GGML_OPENCL_USE_ADRENO_KERNELS ON CACHE BOOL "" FORCE)
    set(OpenCL_INCLUDE_DIR "${OPENCL_DIR}/include" CACHE PATH "" FORCE)
    set(OpenCL_LIBRARY "${OPENCL_DIR}/lib/arm64-v8a/libOpenCL.so" CACHE FILEPATH "" FORCE)
    message(STATUS "Autom8: building the OpenCL GPU backend")
  else()
    set(GGML_OPENCL OFF CACHE BOOL "" FORCE)
    message(STATUS "Autom8: OpenCL not prepared; GPU backend skipped")
  endif()
else()
  set(GGML_CPU_ALL_VARIANTS OFF CACHE BOOL "" FORCE)
  set(GGML_OPENCL OFF CACHE BOOL "" FORCE)
endif()

set(LLAMA_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../.local-tools/llama.cpp")
add_subdirectory("${LLAMA_DIR}" llama)

# Speech-to-text: whisper.cpp's model code on the same ggml build (scripts/prepare-native.sh fetches it).
set(WHISPER_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../.local-tools/whisper.cpp")
add_library(whisper STATIC "${WHISPER_DIR}/src/whisper.cpp" "${WHISPER_DIR}/src/aneforge/whisper-aneforge.cpp")
target_include_directories(whisper PUBLIC "${WHISPER_DIR}/include" PRIVATE "${WHISPER_DIR}/src")
target_compile_features(whisper PRIVATE cxx_std_17)
target_compile_definitions(whisper PRIVATE WHISPER_VERSION="1.9.5")
target_link_libraries(whisper PUBLIC ggml ggml-base)

add_library(autom8_ai SHARED ai_jni.cpp needle_jni.cpp whisper_jni.cpp)
target_link_libraries(autom8_ai PRIVATE llama mtmd whisper ggml ggml-base android log m dl)
if(ANDROID_ABI STREQUAL "arm64-v8a")
  set(NEEDLE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/needle")
  add_library(needle STATIC IMPORTED)
  set_target_properties(needle PROPERTIES IMPORTED_LOCATION "${NEEDLE_DIR}/libneedle.a")
  target_include_directories(autom8_ai PRIVATE "${NEEDLE_DIR}")
  target_link_libraries(autom8_ai PRIVATE needle)
  target_compile_definitions(autom8_ai PRIVATE AUTOM8_NEEDLE=1)
endif()
