#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

case "${1:-}" in
    windows) library=libdeflate.dll ;;
    linux) library=libdeflate.so ;;
    *) echo "Usage: $0 windows|linux" >&2; exit 2 ;;
esac

version=1.25
archive="build/native/libdeflate-$version.tar.gz"
source_dir="build/native/libdeflate-$version"
build_dir="build/native/libdeflate-$1"
resources=common/src/main/resources/natives
mkdir -p build/native "$resources"
curl --fail --location --retry 3 "https://codeload.github.com/ebiggers/libdeflate/tar.gz/refs/tags/v$version" --output "$archive"
echo "d11473c1ad4c57d874695e8026865e38b47116bbcb872bfc622ec8f37a86017d  $archive" | sha256sum --check
tar -xf "$archive" -C build/native
cmake -S "$source_dir" -B "$build_dir" -G Ninja -DCMAKE_BUILD_TYPE=Release \
    -DLIBDEFLATE_BUILD_STATIC_LIB=OFF -DLIBDEFLATE_BUILD_GZIP=OFF
cmake --build "$build_dir"
cp "$build_dir/$library" "$resources/$library"
