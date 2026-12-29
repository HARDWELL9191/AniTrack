"""mark_frames.py <in.mkv> <out.mkv> <n>: marks every n-th HEVC frame as one no other frame needs (TRAIL_R -> TRAIL_N),
although others do need it. The marks are wrong on purpose: some encoders do this."""
import subprocess,struct,sys
src,dst,mod=sys.argv[1],sys.argv[2],int(sys.argv[3])
d=bytearray(open(src,"rb").read())
P=subprocess.run(["ffprobe","-v","error","-select_streams","v","-show_entries","packet=pos,size","-of","csv=p=0",src],capture_output=True,text=True).stdout.split()
c=n=bad=0
for l in P:
    size,pos=[int(x) for x in l.strip(",").split(",")[:2]]
    # find the frame data inside the block (after its header)
    for off in range(0,24):
        i=pos+off; L=struct.unpack(">I",d[i:i+4])[0]
        j=i; ok=True; k=0
        while j<i+size and ok:
            L=struct.unpack(">I",d[j:j+4])[0]
            if L==0 or j+4+L>i+size: ok=False
            j+=4+L; k+=1
        if ok and j==i+size: break
    else: bad+=1; continue
    j=i; hit=False
    while j<i+size:
        L=struct.unpack(">I",d[j:j+4])[0]; t=(d[j+4]>>1)&63
        if t==1:
            if d[j+6]&0x80: n+=1; hit=n%mod==0; c+=hit
            if hit: d[j+4]&=0x81
        j+=4+L
open(dst,"wb").write(d); print("frames",n,"flipped",c,"not parsed",bad)
