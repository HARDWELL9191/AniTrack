import gi,ctypes,sys
gi.require_version('Gtk','3.0');gi.require_version('WebKit2','4.1')
from gi.repository import Gtk,WebKit2,GLib,Gdk
import subprocess
fix=sys.argv[1];where=sys.argv[2]
PX,PY=(320,310) if where=='bare' else (400,560)
class I(ctypes.Structure): _fields_=[("x",ctypes.c_short),("y",ctypes.c_short),("w",ctypes.c_ushort),("h",ctypes.c_ushort),("xh",ctypes.c_ushort),("yh",ctypes.c_ushort),("s",ctypes.c_ulong),("px",ctypes.POINTER(ctypes.c_ulong)),("a",ctypes.c_ulong),("n",ctypes.c_char_p)]
X=ctypes.CDLL("libX11.so.6");F=ctypes.CDLL("libXfixes.so.3");X.XOpenDisplay.restype=ctypes.c_void_p;d=ctypes.c_void_p(X.XOpenDisplay(None))
F.XFixesQueryExtension(d,ctypes.byref(ctypes.c_int()),ctypes.byref(ctypes.c_int()));F.XFixesGetCursorImage.restype=ctypes.POINTER(I);F.XFixesGetCursorImage.argtypes=[ctypes.c_void_p]
def cur():
    i=F.XFixesGetCursorImage(d).contents; return "HIDDEN" if not any(i.px[k]&0xffffffff for k in range(i.w*i.h)) else f"visible {i.w}x{i.h}"
print("webkit",WebKit2.get_major_version(),WebKit2.get_minor_version(),WebKit2.get_micro_version(),"fix:",fix,"pointer on:",where,flush=True)
H="""<style>body{margin:0}.player{position:fixed;inset:0;cursor:default;background:#246}.player.controls-off{cursor:none}.controls-off .c{opacity:0;pointer-events:none}</style><div class=player id=p><div class=c style='position:absolute;left:0;right:0;bottom:0;height:80px;transition:opacity .25s'><button style='position:absolute;inset:0;cursor:pointer'>x</button></div></div>
<script>let t;const poke=()=>{p.className='player';clearTimeout(t);t=setTimeout(()=>{p.className='player controls-off'},2200)};window.addEventListener('mousemove',poke);poke()</script>"""
w=Gtk.Window();w.set_default_size(800,600);v=WebKit2.WebView();v.set_background_color(Gdk.RGBA(0,0,0,0));ov=Gtk.Overlay();ar=Gtk.GLArea();ar.set_hexpand(True);ar.set_vexpand(True);ov.add(ar);ov.add_overlay(v);w.add(ov);ar.add_tick_callback(lambda a,_:(a.queue_render(),True)[1]);v.load_html(H,"http://x/");w.show_all();w.move(0,0)
def sh(*a): subprocess.run(a)
def step(ms,f): GLib.timeout_add(ms,lambda:(f(),False)[1])
def hide():
    if fix=="gdk":
        c=Gdk.Cursor.new_from_name(v.get_display(),"none"); v.get_window().set_cursor(c); v.get_display().flush()
step(2000,lambda:sh("xdotool","mousemove",str(PX-20),str(PY-5))); step(2300,lambda:sh("xdotool","mousemove",str(PX),str(PY)))
step(3300,lambda:print("just moved:",cur())); step(4700,hide)
for t in(5500,7500,9500): step(t,lambda:print("mouse still, controls hidden:",cur()))
step(10000,lambda:sh("xdotool","mousemove",str(PX+5),str(PY+3))); step(10400,lambda:print("moved again:",cur()))
step(10800,lambda:sh("xdotool","mousemove",str(PX+9),str(PY+3))); step(11200,lambda:print("moved again 2:",cur()))
step(15000,lambda:(print("still again:",cur()),Gtk.main_quit()))
Gtk.main()
