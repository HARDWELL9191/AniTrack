export XDG_RUNTIME_DIR=/tmp/xr; mkdir -p -m 700 $XDG_RUNTIME_DIR
export LIBGL_ALWAYS_SOFTWARE=1 WLR_BACKENDS=headless WLR_LIBINPUT_NO_DEVICES=1 WLR_RENDERER=pixman WLR_RENDERER_ALLOW_SOFTWARE=1 XCURSOR_THEME=Adwaita XCURSOR_SIZE=24
printf 'output HEADLESS-1 mode 1400x900\nxwayland disable\nseat seat0 xcursor_theme Adwaita 24\ndefault_border none\n' > sway.cfg
sway -c sway.cfg > out/sway.log 2>&1 & sleep 3
export WAYLAND_DISPLAY=$(ls $XDG_RUNTIME_DIR | grep -E '^wayland-[0-9]+$' | head -1) SWAYSOCK=$(ls $XDG_RUNTIME_DIR/sway-ipc* | head -1)
echo "display $WAYLAND_DISPLAY"; swaymsg -t get_seats | grep -E "name|type" | head
mkfifo /tmp/ptr; ./vp < /tmp/ptr & exec 7>/tmp/ptr; sleep 1; echo 'm 600 300' >&7
for w in bare button; do for f in none view top both dev; do env -u DISPLAY WAYLAND_DEBUG=client GDK_BACKEND=wayland WEBKIT_DISABLE_SANDBOX_THIS_IS_DANGEROUS=1 timeout 30 /usr/bin/python3 -u cur.py $f $w > out/$f-$w.log 2>&1
echo "# $f on $w"; grep -E "^@@|set_cursor" out/$f-$w.log | sed -E 's/^\[ *([0-9]+)\.[0-9]+\]/\1/;s/^/## /' | cut -c1-110; done; done
exec 7>&-; pkill sway
