#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

case "${1:-}" in
    windows) library=libturbojpeg.dll; linker_flags=-static ;;
    linux) library=libturbojpeg.so; linker_flags= ;;
    *) echo "Usage: $0 windows|linux" >&2; exit 2 ;;
esac

version=3.2.1
archive="build/native/libjpeg-turbo-$version.tar.gz"
source_dir="build/native/libjpeg-turbo-$version"
build_dir="build/native/turbojpeg-$1"
resources=common/src/main/resources/natives
mkdir -p build/native "$resources"
curl --fail --location --retry 3 "https://github.com/libjpeg-turbo/libjpeg-turbo/releases/download/$version/libjpeg-turbo-$version.tar.gz" --output "$archive"
echo "c27ad72a68da151177929aa969ae773a2da5ac2af9ce946079314fdac8cece7f  $archive" | sha256sum --check
tar -xf "$archive" -C build/native
cmake -S "$source_dir" -B "$build_dir" -G Ninja -DCMAKE_BUILD_TYPE=Release \
    "-DCMAKE_SHARED_LINKER_FLAGS=$linker_flags" \
    -DENABLE_STATIC=OFF -DWITH_TOOLS=OFF -DWITH_TESTS=OFF -DREQUIRE_SIMD=ON
cmake --build "$build_dir" --target turbojpeg
cp "$build_dir/$library" "$resources/$library"
