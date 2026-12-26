export XDG_RUNTIME_DIR=/tmp/xr; mkdir -p -m 700 $XDG_RUNTIME_DIR
export LIBGL_ALWAYS_SOFTWARE=1 WLR_BACKENDS=headless WLR_LIBINPUT_NO_DEVICES=1 WLR_RENDERER=pixman WLR_RENDERER_ALLOW_SOFTWARE=1 XCURSOR_THEME=Adwaita XCURSOR_SIZE=24
printf 'output HEADLESS-1 mode 1400x900\nxwayland disable\nseat seat0 xcursor_theme Adwaita 24\ndefault_border none\n' > sway.cfg
sway -c sway.cfg > out/sway.log 2>&1 & sleep 3
export WAYLAND_DISPLAY=$(ls $XDG_RUNTIME_DIR | grep -E '^wayland-[0-9]+$' | head -1) SWAYSOCK=$(ls $XDG_RUNTIME_DIR/sway-ipc* | head -1)
echo "display $WAYLAND_DISPLAY"; swaymsg -t get_seats | grep -E "name|type" | head
mkfifo /tmp/ptr; ./vp < /tmp/ptr & exec 7>/tmp/ptr; sleep 1; echo 'm 600 300' >&7
env -u DISPLAY WAYLAND_DEBUG=client JELLYRECO_DEBUG_VIDEO=1 GDK_BACKEND=wayland WEBKIT_DISABLE_SANDBOX_THIS_IS_DANGEROUS=1 $RUNAPP > out/app.log 2>&1 & sleep 25
T(){ echo "@@ $1" >> out/app.log; grim -c out/$1.png; }
mv_(){ echo "m $(($1-9)) $(($2-5))" >&7; sleep .1; echo "m $1 $2" >&7; }
click(){ echo "b 1" >&7; sleep .08; echo "b 0" >&7; }
n(){ python3 - "$1" <<'P'
import re,sys
L=open('out/app.log',errors='replace').read().split('@@ '+sys.argv[1])[0]
s=[l for l in L.splitlines() if 'set_cursor' in l or 'set_shape' in l]
print('## %-22s last set_cursor: %s'%(sys.argv[1],s[-1].strip()[-70:] if s else None))
P
}
i=0; for p in "700 400 middle" "700 820 bar" "80 60 topleft"; do set -- $p; mv_ $1 $2; sleep .6; T $3-moved; n $3-moved; sleep 4; T $3-still; n $3-still; sleep 4; T $3-still8; n $3-still8; done
mv_ 700 400; sleep 5; click; sleep 5; T paused; n paused
click; sleep 6; T resumed; n resumed
exec 7>&-; pkill sway
