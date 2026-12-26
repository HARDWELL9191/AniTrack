import ctypes
class I(ctypes.Structure): _fields_=[("x",ctypes.c_short),("y",ctypes.c_short),("w",ctypes.c_ushort),("h",ctypes.c_ushort),("xh",ctypes.c_ushort),("yh",ctypes.c_ushort),("s",ctypes.c_ulong),("px",ctypes.POINTER(ctypes.c_ulong)),("a",ctypes.c_ulong),("n",ctypes.c_char_p)]
X=ctypes.CDLL("libX11.so.6");F=ctypes.CDLL("libXfixes.so.3");X.XOpenDisplay.restype=ctypes.c_void_p;d=ctypes.c_void_p(X.XOpenDisplay(None))
F.XFixesQueryExtension(d,ctypes.byref(ctypes.c_int()),ctypes.byref(ctypes.c_int()));F.XFixesGetCursorImage.restype=ctypes.POINTER(I);F.XFixesGetCursorImage.argtypes=[ctypes.c_void_p]
i=F.XFixesGetCursorImage(d).contents
print("HIDDEN" if not any(i.px[k]&0xffffffff for k in range(i.w*i.h)) else f"VISIBLE {i.w}x{i.h}",f"at {i.x},{i.y}")
