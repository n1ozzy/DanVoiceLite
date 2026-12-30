#!/bin/sh
: "${ANDROID_HOME:?Set ANDROID_HOME}"
: "${BUILD:?Set BUILD to the build cache directory}"
set -eu
cmake -S native -B "$BUILD/arm-fast" -G Ninja "-DCMAKE_TOOLCHAIN_FILE=$ANDROID_HOME/ndk/27.2.12479018/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 -DANDROID_STL=c++_static -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON -DCMAKE_BUILD_TYPE=Release -DGGML_CPU_ARM_ARCH=armv8-a+dotprod+fp16 > "$BUILD/fast-cmake.log" 2>&1
cmake --build "$BUILD/arm-fast" -j 7 --target voice >> "$BUILD/fast-cmake.log" 2>&1 || { tail -16 "$BUILD/fast-cmake.log"; exit 1; }
mkdir -p local/libs/arm64-v8a
cp "$BUILD/arm-fast/libvoice.so" local/libs/arm64-v8a/libvoice_fast.so
tail -3 "$BUILD/fast-cmake.log"
