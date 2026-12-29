#!/bin/bash
# The backup player (mpv) for Android, with mpv-android's own build scripts, as LGPL: without
# FFmpeg's and mpv's GPL parts and without Lua (only mpv's own on-screen controls need it).
# Result: android/engines/mpv/{jniLibs/<abi>/*.so, java/is/xyz/mpv/MPVLib.kt, config.txt}
set -euo pipefail
cd "$(dirname "$0")/.."; HERE=$PWD
. tools/versions.env
W=$HERE/engines/work/mpv; OUT=$HERE/engines/mpv
rm -rf "$OUT"; mkdir -p "$W" "$OUT/java/is/xyz/mpv"
[ -d "$W/a" ] || git clone -q https://github.com/mpv-android/mpv-android "$W/a"
cd "$W/a"; git checkout -qf "$MPV_ANDROID"
S=buildscripts
sed -i 's/--enable-{gpl,version3}/--enable-version3/' $S/scripts/ffmpeg.sh
sed -i 's/-D{lua,libcurl}=enabled/-Dgpl=false -Dlua=disabled -Dlibcurl=enabled/' $S/scripts/mpv.sh
sed -i 's/^dep_mpv=(ffmpeg libass lua libplacebo curl)/dep_mpv=(ffmpeg libass libplacebo curl)/' $S/include/depinfo.sh
# Code that ends up in a shared library has to be position independent (the NDK's default is only for programs).
grep -q '^export CC=' $S/buildall.sh || sed -i 's|^\texport CC=.*|&\n\texport CFLAGS="-O2 -fPIC" CXXFLAGS="-O2 -fPIC"|' $S/buildall.sh
grep -q "CFLAGS=.-O2 -fPIC" $S/buildall.sh
grep -q -- '--enable-version3$' $S/scripts/ffmpeg.sh; grep -q 'gpl=false' $S/scripts/mpv.sh; ! grep -q 'libass lua' $S/include/depinfo.sh
mkdir -p $S/deps $S/sdk/bin; ln -sfn "$ANDROID_HOME/ndk/$NDK" "$S/sdk/android-ndk-r30"
cd $S/deps
g() { [ -d "$1" ] || git clone -q --depth 1 -b "$3" ${4:-} "$2" "$1"; }
g dav1d https://github.com/videolan/dav1d "$DAV1D"
g ffmpeg https://github.com/FFmpeg/FFmpeg "$FFMPEG_MPV"
g libass https://github.com/libass/libass "$LIBASS"
g libplacebo https://github.com/haasn/libplacebo "$LIBPLACEBO" "--recurse-submodules --shallow-submodules"
g mpv https://github.com/mpv-player/mpv "$MPV"
cd ..; IN_CI=1 ./include/download-deps.sh
declare -A ABI=([arm64]=arm64-v8a [x86_64]=x86_64)
for arch in ${ARCHS:-arm64 x86_64}; do ./buildall.sh --arch $arch mpv; done
P=$PWD/prefix
for arch in ${ARCHS:-arm64 x86_64}; do
  L="$P/$arch/lib"
  if [ $arch = arm64 ]; then V=PREFIX64; else V=PREFIX_X64; fi
  env "$V=$P/$arch" "$ANDROID_HOME/ndk/$NDK/ndk-build" -C ../app/src/main -j"$(nproc)" APP_PLATFORM=android-35
  mkdir -p "$OUT/jniLibs/${ABI[$arch]}"; cp ../app/src/main/libs/${ABI[$arch]}/*.so "$OUT/jniLibs/${ABI[$arch]}/"
  rm -rf ../app/src/main/{libs,obj}
  # Proof of the licence: what the finished files say themselves.
  strings "$L/libavutil.so" | grep -m1 'LGPL version'
  ! strings "$L/libavcodec.so" | grep -q -- '--enable-gpl'
  ! strings "$L/libavcodec.so" | grep -qE 'libx26[45]'
  strings "$L/libavcodec.so" | grep -m1 -- '--enable-version3' > "$OUT/config.txt"
done
cp ../app/src/main/java/is/xyz/mpv/MPVLib.kt "$OUT/java/is/xyz/mpv/"
{ echo; echo "mpv $MPV: -Dgpl=false -Dlua=disabled"; grep '^v_' include/depinfo.sh; } >> "$OUT/config.txt"
ls -lR "$OUT/jniLibs"
