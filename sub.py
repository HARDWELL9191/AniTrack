import ctypes,sys,os,time,glob
lib=sys.argv[1]; out=sys.argv[2]; font=sys.argv[3]; fd=sys.argv[5] if len(sys.argv)>5 else ""
m=ctypes.CDLL(lib); m.mpv_create.restype=ctypes.c_void_p
for f in("mpv_set_option_string","mpv_initialize","mpv_command","mpv_wait_event","mpv_terminate_destroy","mpv_request_log_messages"): getattr(m,f).argtypes=None
class Ev(ctypes.Structure): _fields_=[("id",ctypes.c_int),("err",ctypes.c_int),("ud",ctypes.c_uint64),("data",ctypes.c_void_p)]
class Log(ctypes.Structure): _fields_=[("p",ctypes.c_char_p),("l",ctypes.c_char_p),("t",ctypes.c_char_p),("n",ctypes.c_int)]
m.mpv_wait_event.restype=ctypes.POINTER(Ev)
h=ctypes.c_void_p(m.mpv_create()); os.makedirs(out,exist_ok=True)
o=dict(l.split("=",1) for l in f"vo=image|vo-image-format=png|vo-image-outdir={out}|ao=null|config=no|sub-font={font}|sub-font-size=52|sub-scale=1.0|sub-bold=yes|sub-border-size=3|sub-margin-y=34|sub-ass-override=scale|frames=2|untimed=yes|osc=no|load-scripts=no".split("|"))
o.pop("osc");
if fd: o["sub-fonts-dir"]=fd
for k,v in o.items():
    r=m.mpv_set_option_string(h,k.encode(),v.encode()); 
    if r<0: print("option",k,r)
m.mpv_request_log_messages(h,b"v"); print("init",m.mpv_initialize(h))
def cmd(*a): m.mpv_command(h,(ctypes.c_char_p*(len(a)+1))(*[x.encode() for x in a],None))
cmd("loadfile","av://lavfi:color=c=0x405060:s=1280x720:r=1:d=5","replace","-1","sub-files="+os.path.abspath(sys.argv[4]))
t=time.time()
while time.time()-t<30:
    e=m.mpv_wait_event(h,ctypes.c_double(1)).contents
    if e.id==2:
        l=ctypes.cast(e.data,ctypes.POINTER(Log)).contents; s=l.t.decode(errors="replace").strip()
        if "font" in s.lower() or "libass" in s: print(l.p.decode(),s)
    if e.id in(7,): break
print(glob.glob(out+"/*"))
