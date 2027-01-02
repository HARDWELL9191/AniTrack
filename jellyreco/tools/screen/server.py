import random,http.server,json,os,re,sys,threading,time
T0=time.time(); LOCK=threading.Lock(); N=[0]; SLOW=float(os.environ.get("SLOW","0.03"))
F=os.environ.get("FILM","/home/claude/t/movie.mkv"); SIZE=os.path.getsize(F)
U={"Id":"u1","Name":"tester","ServerId":"s1","HasPassword":True,"Policy":{"IsAdministrator":False,"EnableAllFolders":True},"Configuration":{"PlayDefaultAudioTrack":True,"SubtitleMode":"Default","OrderedViews":[],"LatestItemsExcludes":[],"MyMediaExcludes":[],"GroupedFolders":[]}}
def it(i): return {"Id":f"m{i}","Name":f"Movie {i}","ServerId":"s1","Type":"Movie","MediaType":"Video","RunTimeTicks":36000000000,"ProductionYear":2001,"ImageTags":{"Primary":f"t{i}","Thumb":f"h{i}"},"BackdropImageTags":[f"b{i}"],"UserData":{"PlaybackPositionTicks":300000000,"PlayedPercentage":40,"PlayCount":1,"IsFavorite":False,"Played":False,"Key":f"m{i}"},"Chapters":[{"StartPositionTicks":k*6000000000,"Name":f"C{k}"} for k in range(6)]}
SRC={"Id":"m1","Protocol":"File","Path":"/x/movie.mkv","Container":"mkv","Size":SIZE,"Name":"movie","IsRemote":False,"RunTimeTicks":36000000000,"SupportsDirectPlay":True,"SupportsDirectStream":True,"SupportsTranscoding":True,"MediaStreams":[{"Type":"Video","Index":0,"Codec":"h264","Width":1920,"Height":1080}],"RequiredHttpHeaders":{}}
import zlib,struct
LEN=750000000
def ep(i): return {"Id":f"e{i}","Name":f"Episode {i}","ServerId":"s1","Type":"Episode","MediaType":"Video","SeriesId":"show1","SeriesName":"Show","SeasonId":"sea1","SeasonName":"Season 1","ParentIndexNumber":1,"IndexNumber":i,"RunTimeTicks":LEN,"Overview":"Something happens in this episode, and then something else happens as well. "*3,"ImageTags":{"Primary":f"t{i}"},"ParentBackdropItemId":"show1","ParentBackdropImageTags":["b"],"UserData":{"PlaybackPositionTicks":POS if i==1 else 0,"PlayedPercentage":40 if i==1 else 0,"PlayCount":0,"IsFavorite":False,"Played":False,"Key":f"e{i}"}}
POS=int(os.environ.get("POS","38"))*10000000
SRC["RunTimeTicks"]=LEN
EPS=[ep(i) for i in range(1,9)]
def png(w,h):
    raw=b''.join(b'\0'+bytes((x*y+x*7)&255 for x in range(w*3)) for y in range(h)); c=lambda t,d: struct.pack('>I',len(d))+t+d+struct.pack('>I',zlib.crc32(t+d))
    return b'\x89PNG\r\n\x1a\n'+c(b'IHDR',struct.pack('>IIBBBBB',w,h,8,2,0,0,0))+c(b'IDAT',zlib.compress(raw,1))+c(b'IEND',b'')
PNG=png(480,270)
class H(http.server.BaseHTTPRequestHandler):
    protocol_version='HTTP/1.1'
    def log_message(s,*a):pass
    def say(s,m): print(f"{time.time()-T0:7.2f} {m}",flush=True)
    def out(s,o,c=200):
        b=b"" if o is None else json.dumps(o).encode();s.send_response(c);s.send_header('Content-Type','application/json');s.send_header('Content-Length',str(len(b)));s.end_headers();s.wfile.write(b)
    def go(s):
        n=int(s.headers.get('Content-Length') or 0); s.rfile.read(n); p=s.path.split('?')[0]
        with LOCK: N[0]+=1; k=N[0]
        if p.startswith('/Videos/') and 'stream' in p:
            a=0;m=re.match(r'bytes=(\d+)-',s.headers.get('Range',''));a=int(m[1]) if m else 0
            s.say(f"#{k} STREAM from {a}")
            s.send_response(206 if m else 200);s.send_header('Accept-Ranges','bytes');s.send_header('Content-Length',str(SIZE-a))
            if m:s.send_header('Content-Range',f'bytes {a}-{SIZE-1}/{SIZE}')
            s.end_headers()
            try:
                with open(F,'rb') as f:
                    f.seek(a)
                    while (b:=f.read(65536)): s.wfile.write(b)
            except OSError: pass
            s.say(f"#{k} STREAM end"); s.close_connection=True; return
        s.say(f"#{k} > {s.command} {p}"); time.sleep(random.random()*float(os.environ.get('JITTER','0.4')))
        if '/Images/' in p:
            b=PNG; s.send_response(200);s.send_header('Content-Type','image/png');s.send_header('Content-Length',str(len(b)));s.end_headers();s.wfile.write(b);return
        i={"ServerName":"Fake","Version":"10.11.5","Id":"s1","ProductName":"Jellyfin Server","StartupWizardCompleted":True,"LocalAddress":"http://127.0.0.1:8097"}
        r={"Items":[],"TotalRecordCount":0,"StartIndex":0}; c=200
        if p.startswith('/System/Info'): r=i
        elif p=='/Users/Public' or p.endswith('/Latest') or p in('/Sessions','/Plugins'): r=[]
        elif p=='/QuickConnect/Enabled': r=False
        elif p=='/Users/AuthenticateByName': r={"User":U,"AccessToken":"tok123","ServerId":"s1","SessionInfo":{"Id":"x"}}
        elif p in('/Users/Me','/Users/u1'): r=U
        elif p.startswith('/DisplayPreferences'): r={"Id":"x","CustomPrefs":{}}
        elif p.startswith('/Branding'): r={}
        elif 'Resume' in p: r={"Items":EPS[:3],"TotalRecordCount":3,"StartIndex":0}
        elif p.endswith('/Episodes'): r={"Items":EPS,"TotalRecordCount":8,"StartIndex":0}
        elif re.fullmatch(r'/(Users/u1/)?Items/e\d',p): r=ep(int(p[-1]))
        elif 'XResume' in p: r={"Items":[it(1),it(2),it(3)],"TotalRecordCount":3,"StartIndex":0}
        elif p.endswith('/PlaybackInfo'): r={"MediaSources":[SRC],"PlaySessionId":f"p{k}"}
        elif re.fullmatch(r'/(Users/u1/)?Items/m\d',p): r=it(1)
        elif p.startswith('/Sessions/'): r=None;c=204
        elif p=='/UserViews': r={"Items":[{"Id":"lib1","Name":"Movies","Type":"CollectionFolder","CollectionType":"movies","ImageTags":{},"ServerId":"s1"}],"TotalRecordCount":1}
        elif p=='/socket': c=404; r=None
        try: s.out(r,c)
        except OSError: s.say(f"#{k} client gone")
        s.say(f"#{k} < {p}")
    do_GET=do_POST=do_DELETE=go
http.server.ThreadingHTTPServer.daemon_threads=True
http.server.ThreadingHTTPServer(('127.0.0.1',int(sys.argv[1])),H).serve_forever()
