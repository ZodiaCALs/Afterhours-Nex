"""Opens the release APK on an emulated tablet or phone, uses it, and reports what it saw. Pictures go into the log, small, between PIC and END lines."""
import base64, functools, http.server, io, json, os, random, re, subprocess, sys, threading, time
from xml.etree import ElementTree as ET
from PIL import Image

PKG = "app.afterhoursnex"; ACT = PKG + "/app.afterhours.android.MainActivity"
NEW, OLD, what = sys.argv[1], sys.argv[2], sys.argv[3]
wide = 1280

def sh(*a, t=90):
    try: r = subprocess.run(["adb", *a], capture_output=True, text=True, timeout=t, errors="replace"); return r.stdout + r.stderr
    except subprocess.TimeoutExpired: return "(timed out: %s)" % (a,)
def shell(c, t=90): return sh("shell", c, t=t)
def say(*a): print(*a, flush=True)
nap = time.sleep

def shot(name):
    try:
        raw = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout
        im = Image.open(io.BytesIO(raw)).convert("RGB")
        if im.width >= im.height and im.width > wide: im = im.resize((wide, im.height * wide // im.width), Image.LANCZOS)
        elif im.height > 1400: im = im.resize((im.width * 1400 // im.height, 1400), Image.LANCZOS)
        b = io.BytesIO(); im.save(b, "JPEG", quality=74, optimize=True); s = base64.b64encode(b.getvalue()).decode()
        say("PIC", name); [say(s[i:i + 6000]) for i in range(0, len(s), 6000)]; say("END", name)
    except Exception as e: say("no picture of", name, e)

def key(k, then=0.6): shell("input keyevent %s" % k); nap(then)
def dump():
    o = shell("uiautomator dump /sdcard/u.xml 2>&1; cat /sdcard/u.xml 2>/dev/null; rm -f /sdcard/u.xml", t=60)
    i = o.find("<?xml")
    if i < 0: return None, o.strip()[:90]
    try: return list(ET.fromstring(o[i:o.rfind(">") + 1]).iter("node")), ""
    except ET.ParseError as e: return None, str(e)
def nodes():
    """What's on screen. The tool only answers while nothing changes, so what's playing is paused for a moment if need be."""
    n, why = dump()
    if n is not None: return n
    was = "state=PLAYING" in media()
    if was: key(127, 1)
    n, again = dump()
    if was: key(126, 0.5)
    if n is None: say("  can't see what's on screen:", why, "/", again)
    return n or []
def box(n): return [int(v) for v in re.findall(r"-?\d+", n.get("bounds", "0,0,0,0"))]
def find(text, part=False, last=False, where=None, among=None):
    hits = []
    for n in nodes() if among is None else among:
        if any((text in x) if part else (x == text) for x in (n.get("text", ""), n.get("content-desc", ""))):
            b = box(n)
            if b[2] > b[0] and b[3] > b[1] and (where is None or where(b)): hits.append(b)
    return (hits[-1] if last else hits[0]) if hits else None
def press(b, then=1.6): shell("input tap %d %d" % ((b[0] + b[2]) // 2, (b[1] + b[3]) // 2)); nap(then)
def tap(text, part=False, last=False, where=None, then=1.6):
    b = find(text, part, last, where)
    if not b: say("  could not find", repr(text)); return False
    press(b, then); return True
def texts(limit=60):
    seen = []
    for n in nodes():
        for x in (n.get("text", ""), n.get("content-desc", "")):
            if x and x not in seen: seen.append(x)
    say("  on screen:", " | ".join(s.replace("\n", " ")[:60] for s in seen[:limit])); return seen
def media():
    o = shell("dumpsys media_session"); m = [l.strip() for l in o.split("\n") if "state=PlaybackState" in l or ("description=" in l and "size=" in l)]
    return re.sub(r"state=(\w+)\((\d)\)", r"state=\1", re.sub(r"state=(\d)\b", lambda x: "state=" + {"3": "PLAYING", "2": "PAUSED", "6": "BUFFERING"}.get(x.group(1), x.group(1)), " // ".join(m[:2])))[:330]
def crashes(tag):
    o = sh("logcat", "-d", "-v", "brief"); lines = o.split("\n")
    bad = [l for l in lines if re.search(r"FATAL EXCEPTION|E/AndroidRuntime|ANR in " + PKG, l)]
    say("CRASHES", tag + ":", len([l for l in bad if "FATAL" in l or "ANR in" in l])); [say("  ", l[:260]) for l in bad[:70]]
    trace = "\n".join(re.sub(r"^E/AndroidRuntime\(\s*\d+\): ?", "", l) for l in bad)
    if trace and os.path.exists("apk/mapping.txt"):
        open("trace.txt", "w").write(trace); say(subprocess.run([os.environ["ANDROID_HOME"] + "/cmdline-tools/latest/bin/retrace", "apk/mapping.txt", "trace.txt"], capture_output=True, text=True).stdout[:9000])
    odd = [l for l in lines if re.search(r"W/System.err|StrictMode|ExoPlayerImplInternal|ForegroundServiceDidNotStart|MediaSessionService|OpenGLRenderer.*(rror|ailed)", l)]; [say("  noted:", l[:230]) for l in odd[:14]]
    sh("logcat", "-c")
def size(w, h, d): shell("wm size %dx%d" % (w, h)); shell("wm density %d" % d); nap(3)
def screen():
    """The screen as it's held now, in pixels and in dp."""
    d = int(re.findall(r"\d+", shell("wm density"))[-1]); m = re.search(r"cur=(\d+)x(\d+)", shell("dumpsys window displays | grep cur=")); w, h = int(m.group(1)), int(m.group(2)); return w, h, w * 160 / d, h * 160 / d
def go(name, then=2):
    """To one of the app's places, by the sidebar, the tabs along the top or the ones at the bottom, whichever this window has."""
    w, h, dw, dh = screen()
    where = (lambda b: b[2] < w * 0.32) if dw >= 840 and dh >= 480 else (lambda b: b[3] < h * 0.16) if dw >= 600 else (lambda b: b[1] > h * 0.84)
    if name == "Settings" and dw < 840: go("Listen Now"); return tap(name, then=then)
    return tap(name, where=where, then=then)

def ready():
    for _ in range(300):
        if shell("getprop sys.boot_completed").strip() == "1": break
        nap(2)
    shell("settings put system accelerometer_rotation 0; settings put system user_rotation 0; svc power stayon true; settings put secure immersive_mode_confirmations confirmed; settings put global hide_error_dialogs 0"); key(82); shell("wm dismiss-keyguard"); nap(6)
    say("Android", shell("getprop ro.build.version.release").strip(), "API", shell("getprop ro.build.version.sdk").strip(), "screen", screen())
def install(apk): sh("uninstall", PKG); say("install:", sh("install", "-r", apk, t=300).strip().split("\n")[-1])
def start(then=4): o = shell("am start -W -n " + ACT); nap(then); return " ".join(o.split())

# ---- used by hand, with real shows from the internet ----
def walk():
    install(NEW); sh("logcat", "-c"); w, h, dw, dh = screen(); big = dw >= 840
    say(start(1.2)); shot("01-opening"); nap(9); shot("02-first-moments")
    for i in range(12): nap(10); (texts(12) if i in (3, 7) else None)
    shot("03-home"); texts(80); crashes("first launch")
    go("Library", 3); shot("04-library"); names = texts(70)
    if big: head = find("Your shows", where=lambda b: b[2] < w * 0.32); shell("input tap %d %d" % (head[0] + 90, head[3] + 34 * w / dw)) if head else say("  no list of shows")
    else: shell("input tap %d %d" % (w * 0.27, h * 0.36))
    nap(6); shot("05-show"); texts(40)
    if not tap("Latest episode", part=True, then=2): tap("Play", part=True, then=2)
    for _ in range(4): nap(4); say("  media:", media())
    shot("06-playing"); crashes("playing")
    b = find("Forward 30 seconds", last=True); u = w / dw
    if b: shell("input tap %d %d" % (b[0] - (250 if dw > 700 else 130) * u, (b[1] + b[3]) // 2)); nap(3)
    shot("07-now-playing"); on = nodes(); say("  buttons:", [n.get("content-desc") for n in on if n.get("content-desc")])
    for name, pic in (("Up Next", "08-up-next"), ("About this episode", "09-notes"), ("Captions", "09-captions")):
        b = find(name, among=on)
        if b: press(b, 2.2); shot(pic)
        if not big: on = nodes()
    b = find("Forward 30 seconds", last=True, among=on); say("  before +30:", media()); press(b, 3) if b else None; say("  after +30:", media())
    shell("cmd statusbar expand-notifications"); nap(2.5); shot("10-media-controls"); shell("cmd statusbar collapse"); nap(1)
    key(127, 2); say("  paused:", media()); key(4, 1.5); shot("11-back-on-the-show")
    x, y = w * (0.66 if big else 0.5), h * 0.7
    shell("input swipe %d %d %d %d 900" % (x, y, x, y)); nap(1.6); shot("12-held"); texts(40); key(4, 1.2)
    shell("input swipe %d %d %d %d 300" % (x, y, x + 110 * u, y)); nap(1.2); shot("13-swiped"); shell("input swipe %d %d %d %d 200" % (x + 110 * u, y, x, y)); nap(1)
    shell("input swipe %d %d %d %d 260" % (x, h * 0.75, x, h * 0.25)); nap(2); shot("14-scrolled")
    # an episode's page, and half-way back from it under a finger
    shell("input tap %d %d" % (x, h * 0.55)); nap(3); shot("15-episode"); texts(24)
    if int(shell("getprop ro.build.version.sdk")) >= 31:
        shell("input motionevent DOWN 4 %d; for x in 60 160 300 420 560; do input motionevent MOVE $x %d; done" % (h * 0.6, h * 0.6)); shot("16-half-way-back"); shell("input motionevent UP 700 %d" % (h * 0.6)); nap(2); shot("16-back")
    else: key(4, 2)
    if big:         # a second window, with a show of its own
        b = find("Your shows", where=lambda b: b[2] < w * 0.32)
        if b:
            q = (b[0] + 90, b[3] + 90 * u); shell("input swipe %d %d %d %d 900" % (q * 2)); nap(1.6); shot("17-show-menu")
            if tap("Open in a new window", part=True, then=5): shot("17-new-window"); say("  windows:", shell("dumpsys activity activities | grep -c 'Hist .*afterhoursnex/app.afterhours.android.MainActivity'").strip()); start(2)
    go("Discover", 7); shot("18-discover"); texts(30)
    go("Radio", 10); shot("19-radio"); texts(30); b = find("Find a station", part=True)
    shell("input tap %d %d" % (w * (0.55 if big else 0.4), (b[3] if b else h * 0.36) + 70 * u)); nap(9); say("  station:", media()); shot("20-station")
    go("Search", 2); b = next((box(n) for n in nodes() if n.get("class", "").endswith("EditText")), None)
    if b: press(b, 1.5); shell("input text lighthouse"); key(66, 8); shot("21-search"); texts(30)
    go("Settings", 2); shot("22-settings"); tap("Captions", then=2); shot("22-settings-captions"); crashes("the walk"); key(127)
    say(shell("dumpsys meminfo %s | grep -E 'TOTAL PSS|TOTAL  |Native Heap|Dalvik Heap|Graphics' | head -8" % PKG))
    # turned, dark, in Japanese; then closed and opened again
    go("Listen Now"); shell("settings put system user_rotation 1"); nap(4); shot("23-turned"); go("Library", 2.5); shot("23-turned-library"); shell("settings put system user_rotation 0"); nap(3); go("Listen Now")
    shell("cmd uimode night yes"); nap(3); shot("24-dark"); shell("cmd uimode night no"); nap(2)
    if int(shell("getprop ro.build.version.sdk")) >= 33: say(shell("cmd locale set-app-locales %s --locales ja" % PKG)); nap(4); shot("25-japanese"); shell("cmd locale set-app-locales %s --locales ''" % PKG); nap(3)
    key(3, 3); shot("26-home-screen"); say(" ".join(shell("cmd shortcut get-shortcuts --user 0 --flags 1 %s | grep -oE 'id=[a-z]+'" % PKG).split()))
    shell("am force-stop " + PKG); nap(1); say(start(3)); shot("27-reopened"); texts(30)
    if big: size(1080, 2340, 420); shell("am force-stop " + PKG); start(5); shot("28-phone-home"); go("Library"); shot("28-phone-library"); shell("wm size reset; wm density reset"); nap(4)
    # from outside: a link, and the play button once the app is closed
    say(" ".join(shell("am start -W -a android.intent.action.VIEW -d 'feed://feeds.simplecast.com/54nAGcIl' " + PKG).split())); nap(9); shot("29-link"); texts(24)
    key(3, 2); shell("am kill " + PKG); nap(2); say("  closed:", repr(shell("pidof " + PKG).strip())); key(126, 9); say("  the play button, with the app closed:", media()); crashes("the end"); say("running:", shell("pidof " + PKG).strip())

# ---- the same big shelf in both versions: how soon it opens, how smoothly it scrolls ----
class Quiet(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *a): pass
def shelf(keys):
    os.makedirs("shelf", exist_ok=True); os.makedirs("feeds", exist_ok=True); r = random.Random(7); now = int(time.time() * 1000); shows = []
    words = "the tide a lamp letters from every harbour and what we found there quiet machines under slow water with an old friend who listened again".split()
    line = lambda n: " ".join(r.choice(words) for _ in range(n)).capitalize() + "."
    for i in range(30):
        sid = "u-big%02d" % i; url = "http://10.0.2.2:8899/feed-%d.xml" % i; eps = []; items = []
        for j in range(400):
            date = now - (j * 7 + i) * 86_400_000; title = "%d. %s" % (400 - j, line(6)); desc = " ".join(line(12) for _ in range(9)); guid = "%s-%d" % (sid, j); mp3 = "http://10.0.2.2:8899/a.mp3?e=" + guid
            eps.append(dict(id="e-" + guid, sid=sid, title=title, url=mp3, date=date, duration=1800 + j, desc=desc, guid=guid))
            items.append("<item><title>%s</title><guid>%s</guid><pubDate>%s</pubDate><description>%s</description><enclosure url=\"%s\" type=\"audio/mpeg\" length=\"1\"/><itunes:duration>%d</itunes:duration></item>" % (title, guid, time.strftime("%a, %d %b %Y %H:%M:%S GMT", time.gmtime(date / 1000)), desc, mp3, 1800 + j))
        name = "Show %02d %s" % (i + 1, line(2)[:-1]); shows.append(dict(sid=sid, title=name, author="Nobody in particular", feedUrl=url, description=line(20), addedAt=now)); json.dump(eps, open("shelf/eps-%s.json" % sid, "w"))
        open("feeds/feed-%d.xml" % i, "w").write('<?xml version="1.0"?><rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel><title>%s</title><description>x</description>%s</channel></rss>' % (name, "".join(items)))
    json.dump(shows, open("shelf/shows.json", "w")); json.dump(keys, open("shelf/removed.json", "w"))
    json.dump({"e-u-big%02d-%d" % (i, j): dict(t=400 + j, d=1800 + j, at=now - j * 1000, done=j > 2) for i in range(30) for j in range(40)}, open("shelf/progress.json", "w"))
    json.dump(dict(intro=False, introSeen=True, theme="light", autoCaptions=False, checkUpdates=False), open("shelf/settings.json", "w"))
    threading.Thread(target=http.server.ThreadingHTTPServer(("0.0.0.0", 8899), functools.partial(Quiet, directory="feeds")).serve_forever, daemon=True).start()
def fill():
    d = "/data/data/%s/files/afterhours" % PKG
    shell("am force-stop %s; rm -rf /data/local/tmp/shelf" % PKG); sh("push", "shelf", "/data/local/tmp/shelf", t=300); uid = shell("stat -c %u /data/data/" + PKG).strip()
    say("  shelf:", shell("mkdir -p {0} && rm -rf {0}/* && cp /data/local/tmp/shelf/* {0}/ && chown -R {1}:{1} /data/data/{2}/files && restorecon -R /data/data/{2}/files; ls {0} | wc -l".format(d, uid, PKG)).strip(), "files")
def opens(label, n):
    times = []
    for _ in range(n): shell("am force-stop " + PKG); nap(1.5); m = re.search(r"TotalTime: (\d+)", start(3)); times += [int(m.group(1))] if m else []
    times.sort(); say("OPENS   %-28s median %s ms of %s" % (label, times[len(times) // 2] if times else "?", times))
def frames(into):
    """Android's own record of the last frames: how long the app's main thread worked on each, and how long each took altogether."""
    for part in shell("dumpsys gfxinfo %s framestats" % PKG).split("---PROFILEDATA---")[1::2]:
        rows = [l.strip().rstrip(",").split(",") for l in part.strip().split("\n")]; head = rows[0]
        if "IntendedVsync" not in head: continue
        for r in rows[1:]:
            v = dict(zip(head, r))
            try:
                if v["Flags"] == "0": into[v["IntendedVsync"]] = ((int(v["SyncQueued"]) - int(v["HandleInputStart"])) / 1e6, (int(v["FrameCompleted"]) - int(v["IntendedVsync"])) / 1e6)
            except (KeyError, ValueError): pass
def scrolls(label):
    w, h, dw, dh = screen(); shell("am force-stop " + PKG); start(12)
    if not tap("Show 01", part=True, where=lambda b: b[2] < w * 0.34, then=4): texts(20)
    f = {}; shell("dumpsys gfxinfo %s reset" % PKG)
    for _ in range(3):
        for a, b, n in ((0.8, 0.25, 5), (0.3, 0.85, 4)):
            for _ in range(n): shell("input swipe %d %d %d %d 110" % (w * 0.62, h * a, w * 0.62, h * b)); nap(0.8); frames(f)
    q = lambda l, p: sorted(l)[min(len(l) - 1, int(len(l) * p))] if l else 0
    ui = [a for a, _ in f.values()]; al = [b for _, b in f.values()]
    say("SCROLLS %-28s frames %d; main thread, ms a frame: middle %.1f, 90%% %.1f, 99%% %.1f, worst %.1f, over 16 ms: %.1f%%; whole frame: middle %.1f, 90%% %.1f, 99%% %.1f" % (label, len(f), q(ui, .5), q(ui, .9), q(ui, .99), max(ui or [0]), 100 * sum(u > 16 for u in ui) / max(1, len(ui)), q(al, .5), q(al, .9), q(al, .99)))
    o = shell("dumpsys gfxinfo " + PKG); say("        ", "; ".join(l.strip() for l in o.split("\n") if re.match(r"\s*(Total frames|Janky frames:|Number Slow UI|Number Missed Vsync)", l)))
    shot("bench-" + label.replace(" ", "-")); m = re.search(r"TOTAL PSS:\s+(\d+)", shell("dumpsys meminfo " + PKG)); say("MEMORY  %-28s %s KB" % (label, m.group(1) if m else "?"))
def bench(keys):
    global wide; wide = 900; say(sh("root").strip()); nap(5); sh("wait-for-device"); shelf(keys); size(1280, 800, 160)
    for apk, label in ((OLD, "1.2.0"), (NEW, "1.3.0"), (OLD, "1.2.0 again"), (NEW, "1.3.0 again")):
        install(apk); start(6); fill(); opens(label + ", new", 7); scrolls(label + ", new")
        shell("am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE %s/androidx.profileinstaller.ProfileInstallReceiver" % PKG); nap(3)
        say("  compile:", shell("cmd package compile -m speed-profile -f " + PKG, t=240).strip(), "|", " ".join(shell("dumpsys package dexopt | grep -A3 '\\[%s\\]'" % PKG).split())[:260])
        opens(label + ", compiled", 9); scrolls(label + ", compiled"); crashes(label)

ready()
if what == "speed": bench(re.findall(r'"key"\s*:\s*"([^"]+)"', open("shared/src/commonMain/kotlin/app/afterhours/core/CatalogData.kt").read()))
else: walk()
