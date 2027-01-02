#!/bin/bash
# Can this machine draw the way a PC with a graphics card does (pictures handed over as DMA-BUFs)?
set -x
OUT=$1; APP=$2; mkdir -p $OUT; export XDG_RUNTIME_DIR=$(mktemp -d); chmod 700 $XDG_RUNTIME_DIR
unset DISPLAY LIBGL_ALWAYS_SOFTWARE
ls -l /dev/dri /dev/udmabuf
export WLR_BACKENDS=headless WLR_LIBINPUT_NO_DEVICES=1 WLR_RENDER_DRM_DEVICE=$(ls /dev/dri/renderD* | head -1) WLR_RENDERER_ALLOW_SOFTWARE=1 no_proxy=127.0.0.1
ffmpeg -v error -y -f lavfi -i "color=0x303030:s=320x180:r=10:d=75" -f lavfi -i "sine=330:d=75" -c:v libx264 -preset ultrafast -pix_fmt yuv420p -c:a aac $OUT/film.mkv
FILM=$OUT/film.mkv POS=52 python3 -I "$(dirname "$0")/server.py" 8123 > $OUT/server.log 2>&1 &
printf 'output HEADLESS-1 mode 1920x1200@60Hz scale 1.5\ndefault_border none\nseat * hide_cursor 0\n' > $OUT/sway.conf
dbus-run-session -- sway -d -c $OUT/sway.conf > $OUT/sway.log 2>&1 &
sleep 4; export SWAYSOCK=$(ls $XDG_RUNTIME_DIR/sway-ipc.* | head -1) WAYLAND_DISPLAY=$(ls $XDG_RUNTIME_DIR | grep -E '^wayland-[0-9]+$' | head -1)
grep -iE "renderer|dmabuf|gles|drm|egl" $OUT/sway.log | head -30
eglinfo -B 2>&1 | head -60; eglinfo 2>/dev/null | grep -iE "dma_buf|platform:|Wayland" | head
export GDK_BACKEND=wayland JELLYRECO_DEBUG_VIDEO=1 WEBKIT_DISABLE_SANDBOX_THIS_IS_DANGEROUS=1
$APP > $OUT/app.log 2>&1 &
sleep 15; grim $OUT/1.png
for p in $(pgrep -f "WebKitWebProcess|usr/bin/jellyreco"); do echo "== $p $(tr '\0' ' ' < /proc/$p/cmdline | cut -c1-80)"; ls -l /proc/$p/fd | grep -iE "dmabuf|dri|memfd|WebKit" | sort -k11 | awk '{print $NF,$(NF-1)}' | sort | uniq -c | head; grep -oE "[^ ]*(dri|gallium|llvm|EGL|gbm)[^ ]*so[^ ]*" /proc/$p/maps | sort -u | head; done
head -40 $OUT/app.log
