export LIBGL_ALWAYS_SOFTWARE=1 JELLYRECO_DEBUG_VIDEO=1 WEBKIT_DISABLE_SANDBOX_THIS_IS_DANGEROUS=1
openbox & sleep 1
./squashfs-root/AppRun "$PWD/v.mkv" & sleep 25
xdotool search --name JellyReco getwindowgeometry
shot(){ import -window root out/$1.png; }
c(){ echo "## $1: $(python3 cs.py)"; }
c "nothing touched"; shot 0
for p in "700 400 middle" "700 820 over-the-bar" "80 60 top-left"; do set -- $p
 xdotool mousemove $(($1-30)) $(($2-10)); sleep .3; xdotool mousemove $1 $2; sleep .6; c "$3 just moved"; shot $3-a
 sleep 2.6; c "$3 3s still"; sleep 2; c "$3 5s still"; shot $3-b; sleep 3; c "$3 8s still"; done
xdotool mousemove 700 400; sleep .5; xdotool key f; sleep 2; xdotool mousemove 720 410; sleep .5; c "fullscreen moved"; sleep 4; c "fullscreen 4s still"; shot full; sleep 3; c "fullscreen 7s still"
xdotool click 1; sleep 1; c "clicked (paused)"; sleep 4; c "paused 5s"; shot paused; xdotool click 1; sleep 5; c "playing again 5s"; shot again
kill %2
