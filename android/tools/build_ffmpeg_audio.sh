#!/bin/bash
# Google's FFmpeg audio decoder for Media3 (its own build script and FFmpeg version, LGPL): sound the
# phone can't decode by itself. Result: android/engines/media/libraries/decoder_ffmpeg with FFmpeg built.
set -euo pipefail
cd "$(dirname "$0")/.."
. tools/versions.env
mkdir -p engines; [ -d engines/media ] || git clone -q --depth 1 -b "$MEDIA3" https://github.com/androidx/media engines/media
M=$PWD/engines/media/libraries/decoder_ffmpeg/src/main
[ -d "$M/jni/ffmpeg" ] || git clone -q --depth 1 -b "$FFMPEG_AUDIO" https://github.com/FFmpeg/FFmpeg "$M/jni/ffmpeg"
# 64-bit phones only: leave out the script's two 32-bit builds.
python3 - "$M/jni/build_ffmpeg.sh" <<'P'
import re,sys
p=sys.argv[1]; s=open(p).read()
parts=re.split(r'(?m)^(?=\./configure \\$)',s)
keep=[parts[0]]+[x for x in parts[1:] if 'android-libs/arm64-v8a' in x or 'android-libs/x86_64' in x]
assert len(keep)==3; open(p,'w').write(''.join(keep))
P
cd "$M/jni"
./build_ffmpeg.sh "$M" "$ANDROID_HOME/ndk/$NDK" linux-x86_64 35 vorbis opus flac alac pcm_mulaw pcm_alaw mp3 amrnb amrwb aac ac3 eac3 dca mlp truehd
strings ffmpeg/android-libs/arm64-v8a/libavutil.a | grep -m1 'LGPL version'
! grep -q 'CONFIG_GPL 1' ffmpeg/config.h
