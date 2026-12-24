import urllib.request, urllib.error, time, subprocess
U="https://api.theintrodb.org/v4/media?tvdb_id=81189&season=1&episode=1&duration_ms=3500000"
print("PROBE ip", subprocess.run(["curl","-s","https://www.cloudflare.com/cdn-cgi/trace"],capture_output=True,text=True).stdout.split("colo=")[-1][:3])
for n,h in [("node-like",{"User-Agent":"node"}),("app-like",{"User-Agent":"tauri-plugin-http/2","Accept":"application/json"}),("browser",{"User-Agent":"Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36","Accept":"application/json"}),("iphone",{"User-Agent":"JellyReco/91 CFNetwork/3860 Darwin/26.0"})]:
    try:
        with urllib.request.urlopen(urllib.request.Request(U,headers=h),timeout=20) as r: s,b,H=r.status,r.read(),r.headers
    except urllib.error.HTTPError as e: s,b,H=e.code,e.read(),e.headers
    except Exception as e: print("PROBE",n,"ERR",e); continue
    print("PROBE",n,s,"server=",H.get("server"),"mitigated=",H.get("cf-mitigated"),"limit=",H.get("x-ratelimit-remaining"),H.get("x-usagelimit-remaining"),"type=",H.get("content-type"),"body=",b[:170].decode("utf8","replace").replace("\n"," ")); time.sleep(1)
