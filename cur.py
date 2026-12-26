import gi,ctypes,sys
gi.require_version('Gtk','3.0');gi.require_version('WebKit2','4.1')
from gi.repository import Gtk,WebKit2,GLib,Gdk
import subprocess
fix=sys.argv[1];where=sys.argv[2]
PX,PY=(320,310) if where=='bare' else (400,560)
def cur(): return ""
print("webkit",WebKit2.get_major_version(),WebKit2.get_minor_version(),WebKit2.get_micro_version(),"fix:",fix,"pointer on:",where,flush=True)
H="""<style>body{margin:0}.player{position:fixed;inset:0;cursor:default;background:#246}.player.controls-off{cursor:none}.controls-off .c{opacity:0;pointer-events:none}</style><div class=player id=p><div class=c style='position:absolute;left:0;right:0;bottom:0;height:80px;transition:opacity .25s'><button title='Tip here' style='position:absolute;inset:0;cursor:pointer'>x</button></div></div>
<script>let t;const poke=()=>{p.className='player';clearTimeout(t);t=setTimeout(()=>{p.className='player controls-off'},2200)};window.addEventListener('mousemove',poke);poke()</script>"""
w=Gtk.Window();w.set_default_size(800,600);v=WebKit2.WebView();v.set_background_color(Gdk.RGBA(0,0,0,0));ov=Gtk.Overlay();ar=Gtk.GLArea();ar.set_hexpand(True);ar.set_vexpand(True);ov.add(ar);ov.add_overlay(v);w.add(ov);ar.add_tick_callback(lambda a,_:(a.queue_render(),True)[1]);v.load_html(H,"http://x/");w.show_all();w.move(0,0)
import os,subprocess
fifo=open("/tmp/ptr","w")
def m(x,y): fifo.write(f"m {x} {y}\n"); fifo.flush()
def note(t):
    sys.stderr.write(f"@@ {fix}-{where} {t}\n"); sys.stderr.flush(); subprocess.Popen(["grim","-c",f"out/{fix}-{where}-{t}.png"],env={k:x for k,x in os.environ.items() if k!="WAYLAND_DEBUG"})
def step(ms,f): GLib.timeout_add(ms,lambda:(f(),False)[1])
def hide():
    if fix=="none": return
    none=Gdk.Cursor.new_from_name(v.get_display(),"none")
    if fix=="view": v.get_window().set_cursor(none)
    if fix=="top": w.get_window().set_cursor(none)
    if fix=="both":
        v.get_window().set_cursor(None); v.get_window().set_cursor(none)
    if fix=="dev":
        s=v.get_display().get_default_seat(); d=s.get_pointer(); g=v.get_window()
        g.set_device_cursor(d,none)
    v.get_display().flush()
    v.set_has_tooltip(False); v.trigger_tooltip_query()
PX,PY=(320,310) if where=="bare" else (400,850)
step(2500,lambda:m(PX-20,PY-5)); step(2700,lambda:m(PX,PY)); step(3300,lambda:note("1moved"))
step(5600,hide); step(7000,lambda:note("2still")); step(9500,lambda:note("3still"))
step(9900,lambda:m(PX+5,PY+3)); step(10500,lambda:note("4moved")); step(11500,lambda:m(PX+9,PY+3)); step(11700,lambda:m(PX+12,PY+3)); step(12300,lambda:note("5moved"))
step(12800,Gtk.main_quit)
Gtk.main()
