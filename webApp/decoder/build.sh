#!/bin/sh
# Makes src/wasmJsMain/resources/decoder.wasm from FFmpeg's source, with Emscripten: only needed to change or update it
# Usage: build.sh <work folder>
set -e
VERSION=7.1.1
here=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$1"
cd "$1"
[ -d ffmpeg-$VERSION ] || curl -sSf https://ffmpeg.org/releases/ffmpeg-$VERSION.tar.xz | tar xJ
mkdir -p build
cd build
[ -f config.h ] || emconfigure ../ffmpeg-$VERSION/configure --cc=emcc --ar=emar --ranlib=emranlib --nm=emnm \
    --target-os=none --arch=x86_32 --enable-cross-compile --disable-asm --disable-stripping --disable-programs \
    --disable-doc --disable-debug --disable-everything --disable-network --disable-autodetect --disable-pthreads \
    --disable-avdevice --disable-avfilter --disable-swscale --enable-small \
    --enable-demuxer=asf,ogg --enable-parser=opus --enable-decoder=wmav1,wmav2,wmapro,wmalossless,wmavoice,opus
emmake make -j"${JOBS:-4}" libavformat/libavformat.a libavcodec/libavcodec.a libswresample/libswresample.a libavutil/libavutil.a
emcc -Os -I. -I../ffmpeg-$VERSION "$here/decoder.c" libavformat/libavformat.a libavcodec/libavcodec.a \
    libswresample/libswresample.a libavutil/libavutil.a \
    -sSTANDALONE_WASM --no-entry -sALLOW_MEMORY_GROWTH -sSTACK_SIZE=1MB \
    -o "$here/../src/wasmJsMain/resources/decoder.wasm"
