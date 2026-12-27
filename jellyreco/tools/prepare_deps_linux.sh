#!/usr/bin/env bash
# Linux x86_64 build dependencies for JellyReco (run on Ubuntu 24.04, as in CI):
#  - FFmpeg 9 (BtbN's GPL shared build: every codec, plus VA-API, NVDEC/CUDA, Vulkan and QSV
#    decoders), libass, libplacebo and the smaller libraries around them at their newest versions
#    (Ubuntu's are up to three years older), and libmpv built against them, installed
#    to $PREFIX and registered with ldconfig, so the app links libmpv and the AppImage bundler copies
#    it with everything it needs.
#  - The on-device AI: ONNX Runtime (CPU, uses AVX2/AVX-512 where the CPU has them) plus its WebGPU
#    plugin (any Vulkan GPU: AMD, Intel, Nvidia), Intel's OpenVINO plugin in ai/openvino (Core Ultra
#    NPU, with Intel's NPU driver installed), and the bge-small model with fixed shapes.
# Writes FFMPEG_BIN (for the playback check) to $GITHUB_ENV when that's set.
set -euo pipefail
# A failure shows up as an annotation on the run, with the line and the command.
trap 'echo "::error title=prepare_deps_linux.sh::line $LINENO: $BASH_COMMAND (exit $?)"' ERR

HERE="$(cd "$(dirname "$0")" && pwd)"
APP="$(cd "$HERE/.." && pwd)"
PREFIX="${PREFIX:-/opt/jellyreco-mpv}"
WORK="${WORK:-${RUNNER_TEMP:-/tmp}/jellyreco-deps}"
# Sources by commit, so a moved tag can't change what's built: v0.42.0, v7.387.0, 0.17.5.
MPV_COMMIT="b0841e8c4d156b8403dc1876c4cbd9011eb583f3"
PLACEBO_COMMIT="275f7dea27924cdd34ab2e6c20e448b6bc4fab65"
LIBASS_COMMIT="64ebcac709d949e6059bdacf5356c3af7848e8e5"
# 8.0.1, 2.20, 2026.5, 3.0.6, 4.0.0, 3.8.12, 1.4.1. (HarfBuzz, FreeType, FriBidi and Fontconfig aren't in the
# AppImage: the desktop's own are used, as AppImages have to.)
UNIBREAK_COMMIT="ff24f284a567a006c183b3507b6c650d6ec68b94"
LCMS_COMMIT="7717fce0d85447ef3b2df0cca2e99207c15eeecd"
SHADERC_COMMIT="a990be083b48bd2357fe0c2db553ca92ac125494"
ZIMG_COMMIT="f819b14e8f39d1282400b0d9543e8ef73c1b2bbd"
RUBBERBAND_COMMIT="1d95888bec3ae0a17c0c4af791810d5a63f6bc35"
LIBARCHIVE_COMMIT="68acf70c1fb6e490e45bbd0c29590945c29a069d"
BLURAY_TAG="1.4.1"
JPEG_COMMIT="1c00544ba99ec151c3f4aa3c93c099f9079950cc"   # libjpeg-turbo 3.2.2
FFMPEG_SERIES="${FFMPEG_SERIES:-9}"
ORT_VERSION="1.32.0"
WEBGPU_EP_VERSION="0.6.0"
OPENVINO_EP_VERSION="1.9.0"
SUDO=""; [ "$(id -u)" -ne 0 ] && SUDO="sudo"
mkdir -p "$WORK"

echo "::group::Build tools and libraries for libmpv"
$SUDO apt-get update -qq
$SUDO apt-get install -y --no-install-recommends \
  build-essential meson ninja-build pkg-config nasm git curl xz-utils python3-pip python3-venv patchelf file \
  libwebkit2gtk-4.1-dev libgtk-3-dev libayatana-appindicator3-dev librsvg2-dev libssl-dev libsoup-3.0-dev \
  autoconf automake libtool cmake libsamplerate0-dev libxml2-dev libfreetype-dev libfribidi-dev libharfbuzz-dev libfontconfig-dev \
  libx11-dev libxext-dev libxinerama-dev libxrandr-dev libxss-dev libxpresent-dev libxkbcommon-dev \
  libwayland-dev wayland-protocols libegl-dev libgl-dev libgbm-dev libdrm-dev libva-dev libvdpau-dev libvulkan-dev \
  libpulse-dev libasound2-dev libpipewire-0.3-dev zlib1g-dev libuchardet-dev \
  libacl1-dev liblzma-dev libzstd-dev liblz4-dev libbz2-dev nettle-dev libsecret-1-dev \
  libfuse2t64 xvfb xauth x11-utils imagemagick \
  ocl-icd-libopencl1
echo "::endgroup::"

echo "::group::FFmpeg $FFMPEG_SERIES (BtbN, GPL, shared)"
# The newest release in the series from BtbN's "latest" release, e.g.
# ffmpeg-n9.1-latest-linux64-gpl-shared-9.1.tar.xz.
api="https://api.github.com/repos/BtbN/FFmpeg-Builds/releases/tags/latest"
auth=(); [ -n "${GITHUB_TOKEN:-}" ] && auth=(-H "Authorization: Bearer $GITHUB_TOKEN")
name="$( (curl -fsSL "${auth[@]}" "$api" || echo '{"assets": []}') | python3 -c "
import json, re, sys
names = [a['name'] for a in json.load(sys.stdin).get('assets', [])]
pat = re.compile(r'ffmpeg-n${FFMPEG_SERIES}\.(\d+)-latest-linux64-gpl-shared-${FFMPEG_SERIES}\.\d+\.tar\.xz$')
best = sorted((int(m.group(1)), n) for n in names if (m := pat.match(n)))
print(best[-1][1] if best else '')")"
# Without the API (rate limits): the newest minor version that downloads.
if [ -z "$name" ]; then
  for minor in 9 8 7 6 5 4 3 2 1 0; do
    try="ffmpeg-n$FFMPEG_SERIES.$minor-latest-linux64-gpl-shared-$FFMPEG_SERIES.$minor.tar.xz"
    if curl -fsSL -r 0-0 -o /dev/null "https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/$try"; then name="$try"; break; fi
  done
fi
[ -n "$name" ] || { echo "::error::No FFmpeg $FFMPEG_SERIES.x linux64 gpl-shared build in BtbN's latest release"; exit 1; }
echo "Using $name"
curl -fsSL "https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/$name" -o "$WORK/ffmpeg.tar.xz"
rm -rf "$WORK/ffmpeg" && mkdir -p "$WORK/ffmpeg"
tar -xJf "$WORK/ffmpeg.tar.xz" -C "$WORK/ffmpeg" --strip-components=1
$SUDO mkdir -p "$PREFIX/lib/pkgconfig" "$PREFIX/include" "$PREFIX/bin"
$SUDO cp -a "$WORK/ffmpeg/lib/"*.so* "$PREFIX/lib/"
$SUDO cp -a "$WORK/ffmpeg/include/"* "$PREFIX/include/"
$SUDO cp -a "$WORK/ffmpeg/bin/ffmpeg" "$WORK/ffmpeg/bin/ffprobe" "$PREFIX/bin/"
for pc in "$WORK/ffmpeg/lib/pkgconfig/"*.pc; do
  sed -e "s|^prefix=.*|prefix=$PREFIX|" "$pc" | $SUDO tee "$PREFIX/lib/pkgconfig/$(basename "$pc")" > /dev/null
done
echo "$PREFIX/lib" | $SUDO tee /etc/ld.so.conf.d/jellyreco-mpv.conf > /dev/null
$SUDO ldconfig
"$PREFIX/bin/ffmpeg" -hide_banner -version > "$WORK/ffmpeg-version.txt"
sed -n 1p "$WORK/ffmpeg-version.txt"
echo "::endgroup::"

# A source tree at one commit (with its submodules).
source_at() {
  rm -rf "$WORK/$1"
  git init -q "$WORK/$1"
  git -C "$WORK/$1" fetch -q --depth 1 "$2" "$3"
  git -C "$WORK/$1" -c advice.detachedHead=false checkout -q FETCH_HEAD
  git -C "$WORK/$1" submodule --quiet update --init --recursive --depth 1
}
export PKG_CONFIG_PATH="$PREFIX/lib/pkgconfig${PKG_CONFIG_PATH:+:$PKG_CONFIG_PATH}"

echo "::group::Newest libunibreak, lcms2, shaderc, zimg, Rubber Band, libarchive and libbluray"
source_at unibreak https://github.com/adah1972/libunibreak "$UNIBREAK_COMMIT"
(cd "$WORK/unibreak" && { [ -x configure ] || autoreconf -fi; } && ./configure --prefix="$PREFIX" --disable-static --enable-shared && make -j"$(nproc)" && $SUDO make install) > "$WORK/unibreak.log" 2>&1 || { tail -40 "$WORK/unibreak.log"; exit 1; }
source_at lcms2 https://github.com/mm2/Little-CMS "$LCMS_COMMIT"
(cd "$WORK/lcms2" && meson setup build --prefix="$PREFIX" --libdir=lib --buildtype=release -Ddefault_library=shared -Dtests=disabled -Djpeg=disabled -Dtiff=disabled \
  && meson compile -C build && $SUDO meson install -C build --quiet)
source_at shaderc https://github.com/google/shaderc "$SHADERC_COMMIT"
(cd "$WORK/shaderc" && python3 utils/git-sync-deps > /dev/null 2>&1 && cmake -S . -B build -G Ninja -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$PREFIX" -DCMAKE_INSTALL_LIBDIR=lib \
  -DSHADERC_SKIP_TESTS=ON -DSHADERC_SKIP_EXAMPLES=ON -DSHADERC_SKIP_COPYRIGHT_CHECK=ON -DSPIRV_SKIP_EXECUTABLES=ON -DENABLE_GLSLANG_BINARIES=OFF > /dev/null \
  && cmake --build build | tail -1 && $SUDO cmake --install build > /dev/null)
source_at zimg https://github.com/sekrit-twc/zimg "$ZIMG_COMMIT"
(cd "$WORK/zimg" && autoreconf -fi && ./configure --prefix="$PREFIX" --disable-static --enable-shared && make -j"$(nproc)" && $SUDO make install) > "$WORK/zimg.log" 2>&1 || { tail -40 "$WORK/zimg.log"; exit 1; }
source_at rubberband https://github.com/breakfastquay/rubberband "$RUBBERBAND_COMMIT"
(cd "$WORK/rubberband" && meson setup build --prefix="$PREFIX" --libdir=lib --buildtype=release -Ddefault_library=shared -Dfft=builtin -Dresampler=builtin \
  -Djni=disabled -Dladspa=disabled -Dlv2=disabled -Dvamp=disabled -Dcmdline=disabled -Dtests=disabled && meson compile -C build && $SUDO meson install -C build --quiet)
source_at libarchive https://github.com/libarchive/libarchive "$LIBARCHIVE_COMMIT"
(cd "$WORK/libarchive" && cmake -S . -B build -G Ninja -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$PREFIX" -DCMAKE_INSTALL_LIBDIR=lib -DENABLE_TEST=OFF -DENABLE_TAR=OFF \
  -DENABLE_CPIO=OFF -DENABLE_CAT=OFF -DENABLE_UNZIP=OFF -DENABLE_OPENSSL=OFF -DENABLE_NETTLE=ON > /dev/null && cmake --build build | tail -1 && $SUDO cmake --install build > /dev/null)
# (With libjpeg 8's interface, as Ubuntu's: GTK and WebKit in the AppImage use the same file.)
source_at jpeg https://github.com/libjpeg-turbo/libjpeg-turbo "$JPEG_COMMIT"
(cd "$WORK/jpeg" && cmake -S . -B build -G Ninja -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$PREFIX" -DCMAKE_INSTALL_LIBDIR=lib -DWITH_JPEG8=ON -DENABLE_STATIC=OFF \
  -DWITH_TOOLS=OFF -DWITH_TESTS=OFF > /dev/null && cmake --build build | tail -1 && $SUDO cmake --install build > /dev/null)
source_at bluray https://code.videolan.org/videolan/libbluray.git "refs/tags/$BLURAY_TAG"
(cd "$WORK/bluray" && meson setup build --prefix="$PREFIX" --libdir=lib --buildtype=release -Ddefault_library=shared -Denable_docs=false -Denable_tools=false -Denable_devtools=false \
  -Denable_examples=false -Dbdj_jar=disabled -Djava9=false -Dembed_udfread=true && meson compile -C build && $SUDO meson install -C build --quiet)
$SUDO ldconfig
for pc in libunibreak lcms2 shaderc zimg rubberband libarchive libbluray libjpeg; do echo "$pc $(pkg-config --modversion "$pc") from $(pkg-config --variable=prefix "$pc")"; [ "$(pkg-config --variable=prefix "$pc")" = "$PREFIX" ]; done
echo "::endgroup::"

echo "::group::libass and libplacebo"
source_at libass https://github.com/libass/libass "$LIBASS_COMMIT"
(
  cd "$WORK/libass"
  meson setup build --prefix="$PREFIX" --libdir=lib --buildtype=release -Ddefault_library=shared \
    -Dfontconfig=enabled -Dlibunibreak=enabled -Dtest=disabled -Dcompare=disabled -Dprofile=disabled -Dfuzz=disabled
  meson compile -C build
  $SUDO meson install -C build --quiet
)
source_at libplacebo https://github.com/haasn/libplacebo "$PLACEBO_COMMIT"
(
  cd "$WORK/libplacebo"
  meson setup build --prefix="$PREFIX" --libdir=lib --buildtype=release -Ddefault_library=shared \
    -Dvulkan=enabled -Dopengl=enabled -Dshaderc=enabled -Dlcms=enabled -Dtests=false -Ddemos=false
  meson compile -C build
  $SUDO meson install -C build --quiet
)
$SUDO ldconfig
echo "::endgroup::"

echo "::group::libmpv"
source_at mpv https://github.com/mpv-player/mpv "$MPV_COMMIT"
cat "$WORK/mpv/MPV_VERSION"
# The app draws mpv's frames in its own window (the render API), so mpv's Wayland windows, which want
# a newer Wayland than Ubuntu 24.04 has, are left out. VA-API's Wayland side is kept: with it,
# hardware-decoded frames go to the screen without a copy.
# DVD menus (dvd:// addresses) are left out: the app never opens a disc, and libdvdnav has open
# security holes (CVE-2026-112058).
# mpv's own Vulkan output is left out for the same reason (the app draws with OpenGL).
grep -q "libva.found() and features\['wayland'\]" "$WORK/mpv/meson.build"
sed -i "s/libva.found() and features\['wayland'\]/libva.found()/" "$WORK/mpv/meson.build"
(
  cd "$WORK/mpv"
  meson setup build --prefix="$PREFIX" --libdir=lib --buildtype=release -Db_lto=false \
    -Dlibmpv=true -Dcplayer=false -Dtests=false -Dmanpage-build=disabled -Dhtml-build=disabled -Dpdf-build=disabled \
    -Dlua=disabled -Djavascript=disabled -Dcdda=disabled -Dlibcurl=disabled \
    -Dgl=enabled -Degl=enabled -Dwayland=disabled -Dx11=enabled -Dvaapi=enabled -Dvaapi-wayland=enabled -Dvulkan=disabled \
    -Dpulse=enabled -Dalsa=enabled -Dpipewire=enabled -Duchardet=enabled -Dlcms2=enabled -Dzimg=enabled -Drubberband=enabled \
    -Dlibbluray=enabled -Dlibarchive=enabled -Ddvdnav=disabled
  meson compile -C build
  $SUDO meson install -C build --quiet
)
$SUDO ldconfig
ls -la "$PREFIX/lib/libmpv.so"*
echo "::endgroup::"

echo "::group::On-device AI (ONNX Runtime $ORT_VERSION + WebGPU plugin $WEBGPU_EP_VERSION + OpenVINO plugin $OPENVINO_EP_VERSION, bge-small)"
AI="$APP/src-tauri/resources/ai"
mkdir -p "$AI" "$WORK/wheels"
python3 -m pip download --no-deps --only-binary=:all: --platform manylinux_2_28_x86_64 --python-version 3.12 \
  -d "$WORK/wheels" "onnxruntime==$ORT_VERSION" "onnxruntime-ep-webgpu==$WEBGPU_EP_VERSION" "onnxruntime-ep-openvino==$OPENVINO_EP_VERSION"
rm -rf "$WORK/ort" "$WORK/webgpu" "$WORK/openvino"
python3 -I -m zipfile -e "$WORK/wheels/onnxruntime-$ORT_VERSION-cp312-cp312-manylinux_2_28_x86_64.whl" "$WORK/ort"
python3 -I -m zipfile -e "$WORK/wheels/onnxruntime_ep_webgpu-$WEBGPU_EP_VERSION-py3-none-manylinux_2_28_x86_64.whl" "$WORK/webgpu"
cp "$WORK/ort/onnxruntime/capi/libonnxruntime.so.$ORT_VERSION" "$AI/libonnxruntime.so"
cp "$WORK/ort/onnxruntime/capi/libonnxruntime_providers_shared.so" "$AI/"
cp "$WORK/webgpu/onnxruntime_ep_webgpu/libonnxruntime_providers_webgpu.so" "$AI/"
cp "$WORK/webgpu/onnxruntime_ep_webgpu-$WEBGPU_EP_VERSION.dist-info/licenses/ThirdPartyNotices.txt" "$AI/WebGPU_ThirdPartyNotices.txt"
# OpenVINO: the plugin and its runtime as Intel ships them (they find each other through $ORIGIN);
# the plugin's two versioned copies (.so.1, .so.1.x.y) are the same file and aren't needed.
python3 -I -m zipfile -e "$WORK/wheels/onnxruntime_ep_openvino-$OPENVINO_EP_VERSION-py3-none-manylinux_2_28_x86_64.whl" "$WORK/openvino"
rm -rf "$AI/openvino" && mkdir -p "$AI/openvino"
find "$WORK/openvino/onnxruntime_ep_openvino" -maxdepth 1 -type f ! -name "*.py" ! -name "libonnxruntime_providers_openvino_plugin.so.*" -exec cp {} "$AI/openvino/" \;
[ -f "$AI/openvino/libonnxruntime_providers_openvino_plugin.so" ] && [ -f "$AI/openvino/libopenvino_intel_npu_plugin.so" ] || { echo "::error::OpenVINO plugin files missing"; exit 1; }
# The AppImage bundler stops at any library whose dependencies it can't find: name them here instead.
# (OpenVINO's GPU plugin needs the OpenCL loader, libOpenCL.so.1, installed above; like Vulkan's
# loader it only finds the PC's own driver.)
missing=""
for so in $(find "$AI" -name "*.so*" -type f); do
  m=$(LD_LIBRARY_PATH="$AI:$AI/openvino" ldd "$so" 2>/dev/null | grep "not found" || true)
  [ -n "$m" ] && missing="$missing $(basename "$so"):$(echo "$m" | awk '{print $1}' | tr '\n' ' ')"
done
[ -z "$missing" ] || { echo "::error::AI libraries with dependencies the build machine doesn't have:$missing"; exit 1; }
MODEL="https://huggingface.co/BAAI/bge-small-en-v1.5/resolve/main"
curl -fsSL "$MODEL/onnx/model.onnx" -o "$AI/model.onnx"
curl -fsSL "$MODEL/vocab.txt" -o "$AI/vocab.txt"
# onnx in its own environment (python3 -I doesn't see packages pip put in the user's folder).
python3 -m venv "$WORK/venv"
"$WORK/venv/bin/pip" install --quiet onnx
"$WORK/venv/bin/python" -I "$HERE/static_shapes.py" "$AI/model.onnx" 128
ls -la "$AI"
echo "::endgroup::"

if [ -n "${GITHUB_ENV:-}" ]; then
  echo "FFMPEG_BIN=$PREFIX/bin/ffmpeg" >> "$GITHUB_ENV"
  echo "MPV_PREFIX=$PREFIX" >> "$GITHUB_ENV"
  echo "PKG_CONFIG_PATH=$PKG_CONFIG_PATH" >> "$GITHUB_ENV"
fi
