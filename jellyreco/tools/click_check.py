"""Clicks through the app in a browser, with a made-up server and player: the title in the player opens
the show, titles and descriptions can be selected and copied (right-click too), many seasons fit.
click_check.py [folder for pictures]   (needs: npm ci, pip install playwright, Chrome)"""
import io, json, re, struct, subprocess, sys, time, urllib.request, zlib
from pathlib import Path
from urllib.parse import urlparse
from playwright.sync_api import sync_playwright

here = Path(__file__).parent.parent
out = Path(sys.argv[1] if len(sys.argv) > 1 else "click-check")
out.mkdir(parents=True, exist_ok=True)


def pic(color, w, h, t=None):
    chunk = lambda k, d: struct.pack(">I", len(d)) + k + d + struct.pack(">I", zlib.crc32(k + d))
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">2I5B", w, h, 8, 6, 0, 0, 0)) + chunk(b"IDAT", zlib.compress((b"\0" + bytes(color) * w) * h)) + chunk(b"IEND", b"")


U={"Id":"u1","Name":"viewer","Policy":{"IsAdministrator":False},"Configuration":{}}
n = 12  # seasons: more than one line
show={"Id":"show1","Name":"Example Show","Type":"Series","IsFolder":True,"ProductionYear":2016,"Status":"Ended","ChildCount":n,"Overview":"A made-up show for testing. "*9,"ImageTags":{"Primary":"a","Logo":"l"},"BackdropImageTags":["b"],"UserData":{},"Genres":["Action"]}
seasons=[{"Id":f"s{k}","Name":f"Season {k}","IndexNumber":k,"Type":"Season","SeriesId":"show1","ChildCount":25 if k<n else 11,"UserData":{}} for k in range(1,n+1)]
eps=[{"Id":f"e{k}","Name":f"Episode {k}","Type":"Episode","MediaType":"Video","SeriesId":"show1","SeriesName":"Example Show","SeasonId":"s1","SeasonName":"Season 1","ParentIndexNumber":1,"IndexNumber":k,"RunTimeTicks":14400000000,"ParentLogoItemId":"show1","ParentLogoImageTag":"l","UserData":{},"Overview":"Something happens.","ImageTags":{}} for k in range(1,6)]
def L(x): return {"Items":x,"TotalRecordCount":len(x)}
def serve(r):
    u=urlparse(r.request.url); p=u.path
    H={"Access-Control-Allow-Origin":"*","Access-Control-Allow-Headers":"*","Access-Control-Allow-Methods":"*"}
    if r.request.method=="OPTIONS": return r.fulfill(status=204,headers=H)
    if "/Images/" in p:
        b=pic((225,235,255,255),1280,720) if "Backdrop" in p else pic((255,255,255,255),420,90,"EXAMPLE SHOW") if "Logo" in p else pic((240,190,30,255),300,450)
        return r.fulfill(status=200,headers=H,body=b,content_type="image/png")
    m=re.search(r"/Items/(\w+)$",p)
    if p.endswith("/Users/Me") or p=="/Users/u1": o=U
    elif "PlaybackInfo" in p: o={"MediaSources":[{"Id":"m1","Protocol":"File","Container":"mkv","SupportsDirectPlay":True,"SupportsDirectStream":True,"SupportsTranscoding":True,"RunTimeTicks":14400000000,"MediaStreams":[{"Type":"Video","Index":0,"Codec":"hevc"},{"Type":"Audio","Index":1,"Codec":"flac","Language":"jpn"}]}],"PlaySessionId":"x"}
    elif "Seasons" in p: o=L(seasons)
    elif "Episodes" in p or "NextUp" in p: o=L(eps[:1] if "NextUp" in p else eps)
    elif "Views" in p: o=L([{"Id":"lib","Name":"Shows","Type":"CollectionFolder","CollectionType":"tvshows","ImageTags":{}}])
    elif m and m[1]=="show1": o=show
    elif m and m[1][0]=="e": o=next(e for e in eps if e["Id"]==m[1])
    elif "Latest" in p: o=[]
    elif "System/Info" in p: o={"Id":"srv","ServerName":"Test","Version":"10.11.5"}
    elif p.endswith("/Items") and "parentid=lib" in u.query.lower(): o=L([show])
    else: o=L([])
    r.fulfill(status=200,headers=H,json=o)
acc={"servers":[{"id":"srv","name":"Test","url":"http://jf.test","lastUserId":"u1","accounts":[{"userId":"u1","name":"viewer","token":"t"}]}],"current":"srv","anilist":{}}
failed = 0


def check(ok, what):
    global failed
    failed += not ok
    print("ok  " if ok else "FAIL", what)


# (Straight to vite: stopping npx would leave the server running.)
server = subprocess.Popen(["node", "node_modules/vite/bin/vite.js", "--port", "5199", "--strictPort"], cwd=here, stdout=subprocess.DEVNULL)
try:
    for _ in range(60):
        try: urllib.request.urlopen("http://localhost:5199/", timeout=2); break
        except OSError: time.sleep(0.5)
    with sync_playwright() as w:
        b = w.chromium.launch(channel="chrome", args=["--no-sandbox"])
        c = b.new_context(viewport={"width": 1400, "height": 870}, color_scheme="dark", permissions=["clipboard-read", "clipboard-write"])
        c.route("http://jf.test/**", serve)
        c.add_init_script(f"localStorage.setItem('dev-accounts',{json.dumps(json.dumps(acc))})")
        c.add_init_script("window.__TAURI_EVENT_PLUGIN_INTERNALS__={unregisterListener(){}};window.__TAURI_INTERNALS__={metadata:{currentWindow:{label:'main'},currentWebview:{label:'main',windowLabel:'main'}},invoke:async()=>null,transformCallback:()=>1}")
        g = c.new_page()
        g.set_default_timeout(15_000)
        g.goto("http://localhost:5199/?mockplayer")
        g.locator(".card-title").first.wait_for()
        clip = lambda: g.evaluate("navigator.clipboard.readText()")
        selected = lambda: g.evaluate("getSelection().toString()")
        labels = lambda: [x.strip() for x in g.locator(".context-menu .menu-item").all_inner_texts()]
        pages = lambda: g.locator(".detail:visible").count()

        def play():
            g.evaluate("jellyreco.player.playItem(%s)" % json.dumps(eps[2]))
            g.locator(".pd-title-text strong").wait_for()
            g.mouse.move(600, 300)

        def drag(l):
            b = l.bounding_box()
            y = b["y"] + min(b["height"] / 2, 9)
            g.mouse.move(b["x"] + 1, y); g.mouse.down(); g.mouse.move(b["x"] + 40, y, steps=5); g.mouse.move(b["x"] + 70, y, steps=5); g.mouse.up()
            g.wait_for_timeout(300)
            return b["x"] + 20, y

        def right(l, pick=None):
            l.click(button="right")
            g.locator(".context-menu").wait_for()
            found = labels()
            if pick: g.locator(".context-menu .menu-item", has_text=re.compile(f"^{pick}$")).click()
            else: g.keyboard.press("Escape")
            g.wait_for_timeout(300)
            return found

        for how in (".pd-open-logo", ".pd-title-text .pd-open"):
            play()
            g.click(how)
            g.locator(".season-tabs").wait_for()
            check(g.locator(".player").count() == 0 and g.locator(".back-float").count() == 1, f"the player's {'logo' if 'logo' in how else 'title'} closes it and opens the show, once")

        g.screenshot(path=out / "show.png")
        side, banner = g.locator(".sidebar").bounding_box(), g.locator(".detail-banner").bounding_box()
        check(banner["x"] - side["x"] - side["width"] >= 9, "the picture keeps its distance from the sidebar")
        tabs = g.locator(".season-tabs")
        tabs.scroll_into_view_if_needed()
        tabs.screenshot(path=out / "seasons.png")
        check(tabs.bounding_box()["height"] > 60, "twelve seasons take two lines")
        check(tabs.evaluate("e => parseFloat(getComputedStyle(e).borderRadius)") <= 20, "and the corners are as round as one line's")

        right(g.locator(".synopsis p"), "Copy")
        check(clip().startswith("A made-up show"), "right-click on a description: Copy")
        x, y = drag(g.locator(".episode-list .episode-text strong").first)
        check(selected() != "" and g.locator(".season-tabs").count() == 1, f"an episode's name can be selected, without opening it ({selected()!r})")
        g.mouse.click(x, y, button="right")
        g.wait_for_timeout(300)
        check(labels() == ["Copy"], "right-click on a selection offers Copy")
        g.keyboard.press("Escape")
        found = right(g.locator(".episode-list .episode-text strong").nth(1), "Copy description")
        check(found[:2] == ["Copy title", "Copy description"] and clip() == "Something happens.", "an episode's menu copies title and description")

        g.locator(".nav-item", has_text="Home").click()
        title = g.locator(".card-title:visible").first
        title.wait_for()
        drag(title)
        check(selected() != "" and pages() == 0, f"a title on Home can be selected, without opening it ({selected()!r})")
        g.mouse.click(1390, 860)
        right(title, "Copy title")
        check(clip() == "Episode 1", "and copied from its menu")
        title.click()
        g.wait_for_timeout(700)
        check(pages() == 1, "a plain click still opens it")

        play()
        check(right(g.locator(".pd-title-text strong")) == ["Copy"], "right-click on the player's title: Copy")
        g.evaluate("jellyreco.player.close()")
        g.locator(".nav-item", has_text="Shows").first.click()
        g.locator("[title='View']:visible").first.click()
        g.get_by_text("List", exact=True).first.click()
        row = g.locator(".rows .row:visible .row-title").first
        row.wait_for()
        drag(row)
        check(selected() != "" and pages() == 0, f"a title in a list can be selected, without opening it ({selected()!r})")
        g.mouse.click(1000, 700)
        right(row, "Copy title")
        check(clip() == "Example Show", "and copied from its menu")
        row.click()
        g.wait_for_timeout(700)
        check(pages() == 1, "a plain click still opens it")
        b.close()
finally:
    server.terminate()
sys.exit(1 if failed else 0)
