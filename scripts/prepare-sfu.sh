#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
root=$PWD
cd sfu
go mod verify
go test ./...
toolchain="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"
build_abi() {
  local lib="$root/app/src/main/jniLibs/$1/libguide_sfu.so"
  mkdir -p "$(dirname "$lib")"
  # anet 0.0.5 references private Android net symbols. This pinned build
  # alone relaxes the linker check. Runtime uses a prebound ICE mux.
  GOOS=android GOARCH="$2" CGO_ENABLED=1 CC="$toolchain/$3-linux-android26-clang" \
    go build -trimpath -buildmode=c-shared \
    -ldflags="-s -w -checklinkname=0 -extldflags=-Wl,-z,max-page-size=16384" -o "$lib" .
  "$toolchain/llvm-readelf" -l "$lib" | grep LOAD
}
build_abi arm64-v8a arm64 aarch64
build_abi x86_64 amd64 x86_64
cd "$root"
espeak-ng -v ru -s 148 -w app/build-sfu.wav 'Перед нами дом Андерсена в Оденсе. Посмотрите на жёлтую стену и низкие окна. Как вы думаете, почему дверь такая маленькая?'
node live/compare.cjs app/build-sfu.wav app/src/main/assets/group
