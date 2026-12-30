#!/bin/sh
# Build the NeMo decoder from pinned source and export the original INT8 weights once.
set -eu
: "${BUILD:?Set BUILD to a private cache directory}" "${ANDROID_HOME:?Set ANDROID_HOME}"
: "${1:?Pass the directory with Parakeet INT8 graphs, external weights and tokens.txt}"
input=$(cd "$1" && pwd)
root=$(cd "$(dirname "$0")/.." && pwd)
out="$root/local/libs/arm64-v8a"
models="$root/local/assets/models"
cache="$BUILD/sherpa-lite"
mkdir -p "$out" "$models" "$cache"
cd "$cache"
fetch() {
    test -s "$1" || curl -fsSL --retry 2 -o "$1" "$2"
    printf '%s  %s\n' "$3" "$1" | shasum -a 256 -c -
}
fetch sherpa-src.tar.gz https://codeload.github.com/k2-fsa/sherpa-onnx/tar.gz/refs/tags/v2.0.4 \
    f3688e5c97c6f2bf8cfd2bcfb4740005373a281054663162c52b026eebca2de1
fetch ort.zip https://github.com/csukuangfj/onnxruntime-libs/releases/download/v1.28.2/onnxruntime-android-1.28.2.zip \
    01518867f78241138b6aa25925802e843a4fa9085af8d303d49e35bbb52aff4d
unzip -qo ort.zip 'headers/*' 'jni/arm64-v8a/*' -d ort
tar -xzf sherpa-src.tar.gz
(cd sherpa-onnx-2.0.4/sherpa-onnx/csrc && patch -sf -p0 -i "$root/native/parakeet.patch")
export SHERPA_ONNXRUNTIME_INCLUDE_DIR="$cache/ort/headers"
export SHERPA_ONNXRUNTIME_LIB_DIR="$cache/ort/jni/arm64-v8a"
ndk="$ANDROID_HOME/ndk/27.2.12479018"
cmake -S sherpa-onnx-2.0.4 -B build -G Ninja "-DPARAKEET_JNI=$root/native/parakeet.cpp" \
    "-DCMAKE_TOOLCHAIN_FILE=$ndk/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 -DANDROID_STL=c++_static \
    -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=ON \
    -DSHERPA_ONNX_ENABLE_TTS=OFF -DSHERPA_ONNX_ENABLE_SPEAKER_DIARIZATION=OFF \
    -DSHERPA_ONNX_ENABLE_BINARY=OFF -DSHERPA_ONNX_ENABLE_PORTAUDIO=OFF \
    -DSHERPA_ONNX_ENABLE_WEBSOCKET=OFF -DSHERPA_ONNX_ENABLE_JNI=OFF \
    -DSHERPA_ONNX_LINK_LIBSTDCPP_STATICALLY=OFF -DSHERPA_ONNX_ENABLE_C_API=OFF \
    "-DCMAKE_CXX_FLAGS_RELEASE=-DNDEBUG -O3 -ffunction-sections -fdata-sections -fvisibility=hidden -fvisibility-inlines-hidden"
cmake --build build -j 7 --target parakeet
"$ndk"/toolchains/llvm/prebuilt/*/bin/llvm-strip --strip-unneeded -o "$out/libparakeet.so" build/lib/libparakeet.so
cp "$SHERPA_ONNXRUNTIME_LIB_DIR/libonnxruntime.so" "$out/"
if [ "${2:-}" != --native-only ]; then
    python3 "$root/native/pack-parakeet.py" "$input" "$models"
    cp "$input/tokens.txt" "$models/tokens.txt"
fi
