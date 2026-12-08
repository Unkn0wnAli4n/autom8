#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
revision=$(tr -d '\n' < third_party/llama.commit)
if [[ ! -f .local-tools/llama.cpp/include/llama.h ]]; then
  mkdir -p .local-tools
  archive=$(mktemp)
  trap 'rm -f "$archive"' EXIT
  curl --fail --location --retry 3 "https://github.com/ggml-org/llama.cpp/archive/$revision.tar.gz" -o "$archive"
  mkdir -p .local-tools/llama.cpp
  tar -xzf "$archive" --strip-components=1 -C .local-tools/llama.cpp
fi
# Speech-to-text model code (whisper.cpp), built on the same ggml as llama.cpp.
whisper_revision=$(tr -d '\n' < third_party/whisper.commit)
if [[ ! -f .local-tools/whisper.cpp/include/whisper.h ]]; then
  mkdir -p .local-tools/whisper.cpp
  curl --fail --location --retry 3 "https://github.com/ggml-org/whisper.cpp/archive/$whisper_revision.tar.gz" | tar -xz --strip-components=1 -C .local-tools/whisper.cpp
fi
# Optional GPU support: OpenCL headers and an ICD loader to link ggml's OpenCL (Adreno) backend against.
# They are only used at link time; on the device the vendor libOpenCL.so is loaded. Skipped with AUTOM8_NO_GPU=1.
opencl_tag=v2024.10.24
if [[ -z "${AUTOM8_NO_GPU:-}" && ! -f .local-tools/opencl/lib/arm64-v8a/libOpenCL.so ]]; then
  sdk=$(sed -n 's/^sdk.dir=//p' local.properties 2>/dev/null || true); sdk=${sdk:-${ANDROID_HOME:-$HOME/Android/Sdk}}
  ndk="$sdk/ndk/29.0.14206865"; cmake="$sdk/cmake/3.31.6/bin/cmake"
  work=$(mktemp -d); trap 'rm -rf "$work"' EXIT
  curl --fail --location --retry 3 "https://github.com/KhronosGroup/OpenCL-Headers/archive/refs/tags/$opencl_tag.tar.gz" | tar -xz -C "$work"
  curl --fail --location --retry 3 "https://github.com/KhronosGroup/OpenCL-ICD-Loader/archive/refs/tags/$opencl_tag.tar.gz" | tar -xz -C "$work"
  mkdir -p .local-tools/opencl/include .local-tools/opencl/lib/arm64-v8a
  cp -r "$work/OpenCL-Headers-${opencl_tag#v}/CL" .local-tools/opencl/include/
  "$cmake" -S "$work/OpenCL-ICD-Loader-${opencl_tag#v}" -B "$work/icd" -G Ninja -DCMAKE_MAKE_PROGRAM="$sdk/cmake/3.31.6/bin/ninja" \
    -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=26 \
    -DOPENCL_ICD_LOADER_HEADERS_DIR="$PWD/.local-tools/opencl/include" -DBUILD_TESTING=OFF -DCMAKE_BUILD_TYPE=Release >/dev/null
  "$cmake" --build "$work/icd" --target OpenCL >/dev/null
  cp "$work/icd/libOpenCL.so" .local-tools/opencl/lib/arm64-v8a/
  echo "OpenCL $opencl_tag prepared: the GPU backend will be built."
fi
python3 - <<'PY'
import hashlib, pathlib
expected={'third_party/needle/libneedle.a':'7aa6de6132a22bf45f5e903425feb66f159ad46f47fa558921bc4fd02c3a2fa0','third_party/needle/needle.h':'a27dac4b3239eead91d124b7f7dbce5495c13019903fd817b68c16d39b055a99','app/src/main/assets/needle3.cact':'c9d915eca282ed42d1a09b143b592adb4cc6744ffe2d294adf5cfc5548170c38'}
for p, sha in expected.items():
 assert hashlib.sha256(pathlib.Path(p).read_bytes()).hexdigest()==sha, f'Artifact changed: {p}'
print('Native source prepared; Needle artifact hashes verified.')
PY
