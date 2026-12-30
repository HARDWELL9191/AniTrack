#!/usr/bin/env bash
# Linux x86_64 build dependencies for JellyReco (run on Ubuntu 24.04, as in CI):
#  - The base in $BASE: GTK, GLib, GStreamer and everything under them (linux_base.lock, updated with
#    linux_base.py), the newest versions conda-forge does not have (linux_extra.py) and the web view itself, WebKitGTK, built on the same
#    base by the webkitgtk-build branch. Ubuntu's own packages only give the compilers and what has to come from
#    the PC anyway (glibc, the graphics driver's libraries).
#  - FFmpeg 9 (BtbN's LGPL shared build: every codec JellyReco plays, plus VA-API, NVDEC/CUDA, Vulkan and QSV
#    decoders; nothing GPL goes into the app), libass, libplacebo and the smaller libraries around them at their newest versions
#    (Ubuntu's are up to three years older), and libmpv built against them, installed
#    to $PREFIX (found through run paths, never by the machine's own tools), so the app links libmpv and the
#    AppImage bundler copies it with everything it needs.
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
# Sources by commit, so a moved tag can't change what's built: v7.387.0, 0.17.5. mpv is the one from
# 28 Dec 2026, between 0.42.0 and 0.43.0, as in the Windows app: libmpv draws with gpu-next from there on, which
# shows the picture subtitles of HDR discs white instead of gray. Back to the stable release with 0.43.0.
MPV_COMMIT="ec8b33a694830f50e9eb77e98de522963db94eb4"
MPV_AHEAD_OF="0.42.0"   # (latest_check.py: fine for as long as this is the newest stable one)
PLACEBO_COMMIT="275f7dea27924cdd34ab2e6c20e448b6bc4fab65"
LIBASS_COMMIT="64ebcac709d949e6059bdacf5356c3af7848e8e5"
# 8.0.1, 2026.5, 3.8.12. (lcms2, zimg, libjpeg-turbo and uchardet come with the base.)
UNIBREAK_COMMIT="ff24f284a567a006c183b3507b6c650d6ec68b94"
SHADERC_COMMIT="a990be083b48bd2357fe0c2db553ca92ac125494"
LIBARCHIVE_COMMIT="68acf70c1fb6e490e45bbd0c29590945c29a069d"
BLURAY_TAG="1.5.2"
BASE="/opt/jr"   # (the web view is built for this folder)
MICROMAMBA_SHA256="ac4e93e4e20c41525042e7c789efc6a3a615a954dfed52afebe83ddafe4199ad"   # 2.10.0-1
WEBKIT_VERSION="2.54.6"
WEBKIT_COMMIT="b24eeb6022dc0312aa405c985486ef9ae0229ab3"   # on the webkitgtk-binaries branch
WEBKIT_SHA256="a18c1a83b9a34ef5ba78a2b999002fadf961be764b19c9f2fdeda3a898f94d02"
FFMPEG_SERIES="${FFMPEG_SERIES:-9}"
ORT_VERSION="1.32.0"
WEBGPU_EP_VERSION="0.6.0"
OPENVINO_EP_VERSION="1.9.0"
SUDO=""; [ "$(id -u)" -ne 0 ] && SUDO="sudo"
mkdir -p "$WORK"

echo "::group::Build tools"
$SUDO apt-get update -qq
# (The last lines: what the base doesn't have. gbm belongs to the PC's graphics driver.)
$SUDO apt-get install -y --no-install-recommends groff \
  build-essential meson ninja-build pkg-config nasm git curl xz-utils zstd python3-pip python3-venv patchelf file dpkg-dev \
  autoconf automake libtool cmake m4 gettext autopoint texinfo \
  libfuse2t64 xvfb xauth x11-utils imagemagick dbus \
  libgbm-dev ocl-icd-libopencl1
echo "::endgroup::"

echo "::group::Linux base ($(grep -c ^http "$HERE/linux_base.lock") packages)"
if [ -z "${MICROMAMBA:-}" ]; then
  mkdir -p "$WORK/mm"
  curl -fsSL --retry 5 https://conda.anaconda.org/conda-forge/linux-64/micromamba-2.10.0-1.tar.bz2 -o "$WORK/mm.tar.bz2"
  echo "$MICROMAMBA_SHA256  $WORK/mm.tar.bz2" | sha256sum -c -
  tar xjf "$WORK/mm.tar.bz2" -C "$WORK/mm" bin/micromamba
  export MICROMAMBA="$WORK/mm/bin/micromamba"
fi
$SUDO rm -rf "$BASE" && $SUDO mkdir -p "$BASE" && $SUDO chown "$(id -u)" "$BASE"
python3 "$HERE/linux_base.py" install "$BASE" > "$WORK/base.log" 2>&1 || { tail -40 "$WORK/base.log"; exit 1; }
WORK="$WORK" python3 "$HERE/linux_extra.py" "$BASE"
echo "::endgroup::"

echo "::group::WebKitGTK $WEBKIT_VERSION"
rm -rf "$WORK/webkit" && mkdir -p "$WORK/webkit"
webkit_from="https://raw.githubusercontent.com/${GITHUB_REPOSITORY:-HARDWELL9191/AniTrack}/$WEBKIT_COMMIT"
curl -fsSL --retry 5 "$webkit_from/parts.sha256" -o "$WORK/webkit/parts.sha256"
for part in $(awk '{print $2}' "$WORK/webkit/parts.sha256"); do curl -fsSL --retry 5 "$webkit_from/$part" -o "$WORK/webkit/$part"; done
cat "$WORK/webkit/"part-* > "$WORK/webkit/all.tar.zst"
echo "$WEBKIT_SHA256  $WORK/webkit/all.tar.zst" | sha256sum -c -
$SUDO tar -C / --zstd -xf "$WORK/webkit/all.tar.zst"
# Built on another base, it could need library versions the AppImage doesn't have.
webkit_lib=/usr/lib/x86_64-linux-gnu
python3 "$HERE/linux_base.py" fits "$BASE" "$webkit_lib/libwebkit2gtk-4.1.so.0" "$webkit_lib/libjavascriptcoregtk-4.1.so.0" "$webkit_lib"/webkit2gtk-4.1/WebKit*Process
echo "::endgroup::"

# Where pkg-config looks: the player's own libraries, the base, and the few named ones of Ubuntu's.
$SUDO mkdir -p "$PREFIX/lib/pkgconfig" "$PREFIX/include" "$PREFIX/bin" "$PREFIX/host-pc"
for pc in gbm webkit2gtk-4.1 webkit2gtk-web-extension-4.1 javascriptcoregtk-4.1; do
  $SUDO cp "/usr/lib/x86_64-linux-gnu/pkgconfig/$pc.pc" "$PREFIX/host-pc/"
done
export PKG_CONFIG_PATH= PKG_CONFIG_LIBDIR="$PREFIX/lib/pkgconfig:$BASE/lib/pkgconfig:$BASE/share/pkgconfig:$PREFIX/host-pc"
export CMAKE_PREFIX_PATH="$PREFIX:$BASE" CPPFLAGS="-I$PREFIX/include -I$BASE/include"
export LDFLAGS="-L$PREFIX/lib -L$BASE/lib -Wl,-rpath,$PREFIX/lib -Wl,-rpath,$BASE/lib -Wl,-rpath-link,$BASE/lib"

echo "::group::FFmpeg $FFMPEG_SERIES (BtbN, LGPL, shared)"
# The newest release in the series from BtbN's "latest" release, e.g.
# ffmpeg-n9.1-latest-linux64-lgpl-shared-9.1.tar.xz.
api="https://api.github.com/repos/BtbN/FFmpeg-Builds/releases/tags/latest"
auth=(); [ -n "${GITHUB_TOKEN:-}" ] && auth=(-H "Authorization: Bearer $GITHUB_TOKEN")
name="$( (curl -fsSL "${auth[@]}" "$api" || echo '{"assets": []}') | python3 -c "
import json, re, sys
names = [a['name'] for a in json.load(sys.stdin).get('assets', [])]
pat = re.compile(r'ffmpeg-n${FFMPEG_SERIES}\.(\d+)-latest-linux64-lgpl-shared-${FFMPEG_SERIES}\.\d+\.tar\.xz$')
best = sorted((int(m.group(1)), n) for n in names if (m := pat.match(n)))
print(best[-1][1] if best else '')")"
# Without the API (rate limits): the newest minor version that downloads.
if [ -z "$name" ]; then
  for minor in 9 8 7 6 5 4 3 2 1 0; do
    try="ffmpeg-n$FFMPEG_SERIES.$minor-latest-linux64-lgpl-shared-$FFMPEG_SERIES.$minor.tar.xz"
    if curl -fsSL -r 0-0 -o /dev/null "https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/$try"; then name="$try"; break; fi
  done
fi
[ -n "$name" ] || { echo "::error::No FFmpeg $FFMPEG_SERIES.x linux64 lgpl-shared build in BtbN's latest release"; exit 1; }
echo "Using $name"
curl -fsSL "https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/$name" -o "$WORK/ffmpeg.tar.xz"
rm -rf "$WORK/ffmpeg" && mkdir -p "$WORK/ffmpeg"
tar -xJf "$WORK/ffmpeg.tar.xz" -C "$WORK/ffmpeg" --strip-components=1
$SUDO cp -a "$WORK/ffmpeg/lib/"*.so* "$PREFIX/lib/"
$SUDO cp -a "$WORK/ffmpeg/include/"* "$PREFIX/include/"
$SUDO cp -a "$WORK/ffmpeg/bin/ffmpeg" "$WORK/ffmpeg/bin/ffprobe" "$PREFIX/bin/"
for pc in "$WORK/ffmpeg/lib/pkgconfig/"*.pc; do
  sed -e "s|^prefix=.*|prefix=$PREFIX|" "$pc" | $SUDO tee "$PREFIX/lib/pkgconfig/$(basename "$pc")" > /dev/null
done
LD_LIBRARY_PATH="$PREFIX/lib" "$PREFIX/bin/ffmpeg" -hide_banner -version > "$WORK/ffmpeg-version.txt"
sed -n 1p "$WORK/ffmpeg-version.txt"
grep -qE -- "--enable-(gpl|nonfree)" "$WORK/ffmpeg-version.txt" && { echo "::error::This FFmpeg has GPL parts"; exit 1; }
# Only for the checks, never in the app: the GPL build, which can also make the test films (x264, x265).
testname="${name/lgpl-shared/gpl}"
curl -fsSL "https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/$testname" -o "$WORK/ffmpeg-test.tar.xz"
rm -rf "$WORK/ffmpeg-test" && mkdir -p "$WORK/ffmpeg-test"
tar -xJf "$WORK/ffmpeg-test.tar.xz" -C "$WORK/ffmpeg-test" --strip-components=1
echo "::endgroup::"

# A source tree at one commit (with its submodules).
source_at() {
  rm -rf "$WORK/$1"
  git init -q "$WORK/$1"
  git -C "$WORK/$1" fetch -q --depth 1 "$2" "$3"
  git -C "$WORK/$1" -c advice.detachedHead=false checkout -q FETCH_HEAD
  git -C "$WORK/$1" submodule --quiet update --init --recursive --depth 1
}

echo "::group::Newest libunibreak, shaderc, libarchive and libbluray"
source_at unibreak https://github.com/adah1972/libunibreak "$UNIBREAK_COMMIT"
(cd "$WORK/unibreak" && { [ -x configure ] || autoreconf -fi; } && ./configure --prefix="$PREFIX" --disable-static --enable-shared && make -j"$(nproc)" && $SUDO make install) > "$WORK/unibreak.log" 2>&1 || { tail -40 "$WORK/unibreak.log"; exit 1; }
source_at shaderc https://github.com/google/shaderc "$SHADERC_COMMIT"
(cd "$WORK/shaderc" && python3 utils/git-sync-deps > /dev/null 2>&1 && cmake -S . -B build -G Ninja -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$PREFIX" -DCMAKE_INSTALL_LIBDIR=lib \
  -DSHADERC_SKIP_TESTS=ON -DSHADERC_SKIP_EXAMPLES=ON -DSHADERC_SKIP_COPYRIGHT_CHECK=ON -DSPIRV_SKIP_EXECUTABLES=ON -DENABLE_GLSLANG_BINARIES=OFF > /dev/null \
  && cmake --build build | tail -1 && $SUDO cmake --install build > /dev/null)
source_at libarchive https://github.com/libarchive/libarchive "$LIBARCHIVE_COMMIT"
(cd "$WORK/libarchive" && cmake -S . -B build -G Ninja -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$PREFIX" -DCMAKE_INSTALL_LIBDIR=lib -DENABLE_TEST=OFF -DENABLE_TAR=OFF \
  -DENABLE_CPIO=OFF -DENABLE_CAT=OFF -DENABLE_UNZIP=OFF -DENABLE_OPENSSL=OFF -DENABLE_NETTLE=ON -DENABLE_ACL=OFF -DENABLE_XATTR=OFF > /dev/null && cmake --build build | tail -1 && $SUDO cmake --install build > /dev/null)
source_at bluray https://code.videolan.org/videolan/libbluray.git "refs/tags/$BLURAY_TAG"
(cd "$WORK/bluray" && meson setup build --prefix="$PREFIX" --libdir=lib --buildtype=release -Ddefault_library=shared -Denable_docs=false -Denable_tools=false -Denable_devtools=false \
  -Denable_examples=false -Dbdj_jar=disabled -Dembed_udfread=true && meson compile -C build && $SUDO meson install -C build --quiet)
for pc in libunibreak shaderc libarchive libbluray; do echo "$pc $(pkg-config --modversion "$pc") from $(pkg-config --variable=prefix "$pc")"; [ "$(pkg-config --variable=prefix "$pc")" = "$PREFIX" ]; done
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
# JACK is left out too (as before): it would have to be on every PC for the app to start.
# -Dgpl=false: the LGPL parts only. That leaves out mpv's own X11 windows and the zero-copy VA-API path that goes
# through them (on X11, decoded frames are copied), and Rubber Band (GPL): speed changes use mpv's own scaletempo2.
grep -q "libva.found() and features\['wayland'\]" "$WORK/mpv/meson.build"
sed -i "s/libva.found() and features\['wayland'\]/libva.found()/" "$WORK/mpv/meson.build"
(
  cd "$WORK/mpv"
  meson setup build --prefix="$PREFIX" --libdir=lib --buildtype=release -Db_lto=false \
    -Dgpl=false -Dlibmpv=true -Dcplayer=false -Dtests=false -Dmanpage-build=disabled -Dhtml-build=disabled -Dpdf-build=disabled \
    -Dlua=disabled -Djavascript=disabled -Dcdda=disabled -Dlibcurl=disabled \
    -Dgl=enabled -Degl=enabled -Dwayland=disabled -Dx11=disabled -Dvaapi=enabled -Dvaapi-wayland=enabled -Dvulkan=disabled \
    -Dpulse=enabled -Dalsa=enabled -Dpipewire=enabled -Duchardet=enabled -Dlcms2=enabled -Dzimg=enabled -Drubberband=disabled \
    -Dlibbluray=enabled -Dlibarchive=enabled -Ddvdnav=disabled -Djack=disabled
  meson compile -C build
  $SUDO meson install -C build --quiet
)
ls -la "$PREFIX/lib/libmpv.so"*
grep -aq -- "-Dgpl=false" "$PREFIX/lib/libmpv.so" || { echo "::error::This libmpv has GPL parts"; exit 1; }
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

echo "::group::Licences"
python3 -I "$HERE/licences/make_licences.py" linux "$APP/src-tauri/resources/licenses" --base "$BASE" --pkgs "${MAMBA_ROOT_PREFIX:-$HOME/mamba}/pkgs" --extra "$WORK/extra-licences"
echo "::endgroup::"

if [ -n "${GITHUB_ENV:-}" ]; then
  echo "FFMPEG_BIN=$WORK/ffmpeg-test/bin/ffmpeg" >> "$GITHUB_ENV"
  echo "MPV_PREFIX=$PREFIX" >> "$GITHUB_ENV"
  echo "PKG_CONFIG_LIBDIR=$PKG_CONFIG_LIBDIR" >> "$GITHUB_ENV"
  # The packer (linuxdeploy and its GTK plugin) looks for GTK here instead of among Ubuntu's.
  echo "LD_GTK_LIBRARY_PATH=$BASE/lib" >> "$GITHUB_ENV"
  # ...and lists GTK's input methods and picture loaders with GTK's own tools (only these: the rest stays Ubuntu's).
  mkdir -p "$WORK/gtk-tools"
  for t in gtk-query-immodules-3.0 gdk-pixbuf-query-loaders glib-compile-schemas gio-querymodules; do ln -sf "$BASE/bin/$t" "$WORK/gtk-tools/$t"; done
  # It asks ldd where libraries are, also for files it has already pointed at the AppImage's own folder, and stops at the
  # few that stay the PC's (sound): this one always knows the base.
  printf '#!/bin/bash\nLD_LIBRARY_PATH="%s/lib:%s/lib" exec /usr/bin/ldd "$@"\n' "$PREFIX" "$BASE" > "$WORK/gtk-tools/ldd"
  chmod +x "$WORK/gtk-tools/ldd"
  echo "$WORK/gtk-tools" >> "$GITHUB_PATH"
  echo "RUSTFLAGS=-Clink-arg=-L$BASE/lib -Clink-arg=-Wl,-rpath,$PREFIX/lib -Clink-arg=-Wl,-rpath,$BASE/lib -Clink-arg=-Wl,-rpath-link,$BASE/lib" >> "$GITHUB_ENV"
fi
