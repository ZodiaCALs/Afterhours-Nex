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

pictures = True
def shot(name, always=False):
    if not (pictures or always): return
    try:
        raw = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout
        im = Image.open(io.BytesIO(raw)).convert("RGB")
        if im.width >= im.height and im.width > wide: im = im.resize((wide, im.height * wide // im.width), Image.LANCZOS)
        elif im.height > 1400: im = im.resize((im.width * 1400 // im.height, 1400), Image.LANCZOS)
        show(name, im)
    except Exception as e: say("no picture of", name, e)
def show(name, im):
    b = io.BytesIO(); im.save(b, "JPEG", quality=74, optimize=True); s = base64.b64encode(b.getvalue()).decode()
    say("PIC", name); [say(s[i:i + 6000]) for i in range(0, len(s), 6000)]; say("END", name)

def film(act, secs, size=None):
    """Films the screen while something happens: the moments that were filmed, and each as a small grey picture."""
    shell("rm -f /sdcard/r.mp4"); p = subprocess.Popen(["adb", "shell", "screenrecord %s --bit-rate 8000000 --time-limit %d /sdcard/r.mp4" % ("--size " + size if size else "", secs)], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL); nap(2); act()
    p.wait(timeout=90); nap(1); sh("pull", "/sdcard/r.mp4", "r.mp4")
    at = [float(x.split(",")[0]) for x in subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v", "-show_entries", "frame=pts_time", "-of", "csv=p=0", "r.mp4"], capture_output=True, text=True).stdout.split() if x.split(",")[0]]
    raw = subprocess.run(["ffmpeg", "-v", "error", "-i", "r.mp4", "-vf", "crop=iw:ih-24:0:16,scale=160:100,format=gray", "-fps_mode", "passthrough", "-f", "rawvideo", "-"], capture_output=True).stdout
    return at, [raw[i:i + 16000] for i in range(0, len(raw) - 15999, 16000)]
def sheet(name, across, every):
    """The film that was just made, as a sheet of small pictures."""
    try: subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", "r.mp4", "-vf", "fps=%g,scale=300:-2,tile=%dx8:padding=4" % (every, across), "-frames:v", "1", "sheet.png"], timeout=120); show(name, Image.open("sheet.png").convert("RGB"))
    except Exception as e: say("no sheet of", name, e)
def lights(at, f):
    """How light the picture was, from 0 to 255, each time that changed."""
    out = []; was = None
    for t, x in zip(at, f):
        now = sum(x) // len(x)
        if was is None or abs(now - was) > 3: out.append("%d:%d" % (t * 1000, now)); was = now
    return " ".join(out)[:900]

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
    o = shell("dumpsys media_session"); parts = re.split(r"\n(?=\s{4,8}\S.*\(userId=\d+\)\s*\n)", o); m = [l.strip() for part in parts if PKG in part.split("\n")[0] or "package=" + PKG in part for l in part.split("\n") if "state=PlaybackState" in l or ("description=" in l and "size=" in l)]
    return re.sub(r"state=(\w+)\((\d)\)", r"state=\1", re.sub(r"state=(\d)\b", lambda x: "state=" + {"3": "PLAYING", "2": "PAUSED", "6": "BUFFERING"}.get(x.group(1), x.group(1)), " // ".join(m[:2])))[:330]
def crashes(tag):
    o = sh("logcat", "-d", "-v", "brief"); lines = o.split("\n")
    bad = [l for l in lines if re.search(r"FATAL EXCEPTION|E/AndroidRuntime|ANR in " + PKG, l)]
    ends = [l for l in lines if re.search(r"Fatal signal.*afterhours|Process \S*afterhours\S* .*has died|Killing \d+:\S*afterhours|lowmemorykiller.*afterhours|SYSTEM PROCESS", l)]
    say("CRASHES", tag + ":", len([l for l in bad if "FATAL" in l or "ANR in" in l]) + sum("Fatal signal" in l for l in ends)); [say("  ", l[:260]) for l in bad[:70]]; [say("   ended:", l[:230]) for l in ends[:12]]; used(tag)
    trace = "\n".join(re.sub(r"^E/AndroidRuntime\(\s*\d+\): ?", "", l) for l in bad)
    if trace and os.path.exists("apk/mapping.txt"):
        open("trace.txt", "w").write(trace); say(subprocess.run([os.environ["ANDROID_HOME"] + "/cmdline-tools/latest/bin/retrace", "apk/mapping.txt", "trace.txt"], capture_output=True, text=True).stdout[:9000])
    odd = [l for l in lines if re.search(r"W/System.err|StrictMode|ExoPlayerImplInternal|ForegroundService|OpenGLRenderer.*(rror|ailed)|" + PKG + r".*(not allowed|denied|Exception)", l) and "SLF4J" not in l and "MediaSessionService" not in l]; [say("  noted:", l[:230]) for l in odd[:14]]
    sh("logcat", "-c")
def used(tag, who=PKG):
    """How much memory something uses of what Android lets it have."""
    p = shell("pidof " + who).strip().split(" ")[0]; q = "grep -aE '^(Heap: |Total memory|Max memory)'"; o = shell("debuggerd -j %s 2>/dev/null | %s" % (p, q)) if p else ""
    if p and "Max" not in o: shell("kill -3 " + p); nap(3); o = shell("f=$(ls -t /data/anr/* 2>/dev/null | head -1); [ -n \"$f\" ] && cat \"$f\" | %s | tail -3" % q) or shell("dumpsys meminfo %s | grep -E 'Dalvik Heap|TOTAL' | head -2" % p)
    say("  MEMORY of %s, %s: %s" % (who.split(".")[-1], tag, " | ".join(o.strip().split("\n")) if p else "it isn't running"))
def again_with(limit):
    """Starts Android once more. An emulator can start before it's told how much memory an app may have, and then that's 16 MB; no tablet gives less than 80. A limit makes it a cheap one."""
    told = lambda: " ".join(shell("getprop | grep -E 'dalvik.vm.heap(size|growthlimit|startsize)]|ro.boottime.(zygote|qemu-props|ranchu-setup|goldfish-setup)]'").split())
    say("  as Android first started:", told()); say(sh("root").strip()); nap(5); sh("wait-for-device"); used("as it first started", "com.android.systemui")
    if limit: shell("setprop dalvik.vm.heapgrowthlimit " + limit)
    shell("setprop sys.boot_completed 0; stop"); nap(5); shell("start"); nap(5); up(); say("  started once more:", told()); used("started once more", "com.android.systemui")
def size(w, h, d): shell("wm size %dx%d" % (w, h)); shell("wm density %d" % d); nap(3)
def screen():
    """The screen as it's held now, in pixels and in dp."""
    d = int(re.findall(r"\d+", shell("wm density"))[-1]); m = re.search(r"cur=(\d+)x(\d+)", shell("dumpsys window displays | grep cur=")); w, h = int(m.group(1)), int(m.group(2)); return w, h, w * 160 / d, h * 160 / d
def go(name, then=2):
    """To one of the app's places, by the sidebar, the tabs along the top or the ones at the bottom, whichever this window has."""
    n = nodes(); shut = find("Close Now Playing", among=n)
    if shut: press(shut, 1.5)
    w, h, dw, dh = screen()
    where = (lambda b: b[2] < w * 0.32) if dw >= 840 and dh >= 480 else (lambda b: b[3] < h * (0.16 if dh >= 500 else 0.24)) if dw >= 600 else (lambda b: b[1] > h * 0.84)
    if name == "Settings" and dw < 840: go("Listen Now"); return tap(name, then=then)
    b = find(name, where=where, among=None if shut else n)
    if b: places[(name, w, h)] = b
    b = b or places.get((name, w, h))            # Android 9 can't say what's on screen while a field has the keys: it's where it was
    if not b: say("  could not find", repr(name)); return False
    press(b, then); return True
places = {}

def up():
    for _ in range(300):
        if shell("getprop sys.boot_completed").strip() == "1": break
        nap(2)
def ready():
    up(); again_with(os.environ.get("HEAP", ""))
    shell("settings put system accelerometer_rotation 0; settings put system user_rotation 0; svc power stayon true; settings put secure immersive_mode_confirmations confirmed; settings put global hide_error_dialogs 1"); key(82); shell("wm dismiss-keyguard"); nap(6)
    for _ in range(40):              # until it has calmed down after starting
        m = re.search(r"load average: ([\d.]+)", shell("uptime"))       # /proc/loadavg is out of reach on Android 9
        if m and float(m.group(1)) < 3: break
        nap(4)
    key(3, 3); unblock()
    say("Android", shell("getprop ro.build.version.release").strip(), "API", shell("getprop ro.build.version.sdk").strip(), "screen", screen())
def unblock():
    """Closes "… isn't responding", should Android show it for its own launcher."""
    for _ in range(3):
        n = nodes()
        if not any("responding" in x.get("text", "") for x in n): return
        say("  in the way:", [x.get("text") for x in n if "responding" in x.get("text", "")]); b = find("Close app", among=n) or find("Wait", among=n); press(b, 2) if b else None
def turn(r):
    shell("settings put system accelerometer_rotation 0; settings put system user_rotation %d; cmd window user-rotation lock %d 2>/dev/null || wm user-rotation lock %d 2>/dev/null || wm set-user-rotation lock %d" % (r, r, r, r)); nap(5); say("  turned:", screen())
def install(apk): sh("uninstall", PKG); say("install:", sh("install", "-r", apk, t=300).strip().split("\n")[-1])
def start(then=4): o = timed("start", ACT); nap(then); return " ".join(o.split())

# ---- used by hand, with real shows from the internet ----
def ended(tag):
    """Ends the app as Android does when it needs the memory: while nothing of it is on screen, and without a word to it."""
    key(127, 2); key(3, 4); was = shell("pidof " + PKG).strip(); shell("kill -9 " + was) if was else None; nap(1.5); say("  ended", tag + ":", repr(was), "is now", repr(shell("pidof " + PKG).strip()))
def shade(name):
    """What Android itself shows of what's playing, and on Android 11, where it can be missing, what it knows of it."""
    shell("cmd statusbar expand-notifications"); nap(3); shot(name)
    if API == 30:
        shell("cmd statusbar expand-settings"); nap(3); shot(name + "-opened")
        o = shell("dumpsys notification --noredact"); i = o.find("NotificationRecord("); recs = [r for r in re.split(r"(?=NotificationRecord\()", o[i:]) if "pkg=" + PKG in r[:300]]
        say("  notifications:", len(recs)); [say("   ", l.strip()[:200]) for r in recs[:2] for l in r.split("\n") if re.search(r"NotificationRecord\(|flags=|mediaSession|android.title|template|postTime|mUpdateTime|when=", l)][:24]
        say("  service:", " ".join(l.strip() for l in shell("dumpsys activity services " + PKG).split("\n") if re.search(r"isForeground|startRequested|startForegroundCount|fgRequired|restart|lastStartId", l))[:600])
        for what in ("MediaDataManager", "MediaCarouselController", "MediaHierarchyManager", "MediaTimeoutListener"): say("  %s:" % what, " ".join(shell("dumpsys activity service com.android.systemui/.SystemUIService " + what).split())[:1500])
    shell("cmd statusbar collapse"); nap(1)
def pid(): return shell("pidof " + PKG).strip()
def buttons():
    """Every button that headphones have, while the app is closed or has nothing loaded."""
    def pressed(tag, keys, each=7):
        was = pid(); [key(k, each) for k in keys]; say("BUTTONS %s: process %r, then %r;" % (tag, was, pid()), media()[:140]); crashes("buttons, " + tag)
    shell("am force-stop " + PKG); nap(1); start(4); pressed("open, nothing loaded: pause, next, stop", (127, 87, 86)); shot("b1-still-open")
    shell("am force-stop " + PKG); key(3, 2); pressed("closed: pause", (127,)); shell("am force-stop " + PKG); nap(1); pressed("closed: previous", (88,))
    shell("am force-stop " + PKG); nap(1); pressed("closed: play", (126,), 10); shade("b2-play-from-nothing"); key(127, 2)
    # swiped away from the recent apps while paused, and then while it plays
    def swiped():
        root = found = None
        for l in shell("am stack list").split("\n"):
            m = re.match(r"\s*(?:Stack|RootTask) id=(\d+)", l); root = m.group(1) if m else root
            if "taskId=" in l and PKG + "/" in l: found = root; break
        key(3, 1.5); say("  swiped away:", found, shell("am stack remove %s" % found).strip()[:200] if found else ""); nap(4)
    start(3); swiped(); say("  after it was swiped away, paused:", repr(pid()), media()[:120]); pressed("swiped away while paused: play", (126,), 10); shade("b3-play-after-swiping-away")
    start(3); swiped(); say("  after it was swiped away, playing:", repr(pid()), media()[:120]); crashes("swiped away while playing"); key(127, 2)
    # ended by Android while it plays, and while paused
    key(126, 5); key(3, 3); shell("kill -9 " + pid()); nap(6); say("  ended while playing:", repr(pid()), media()[:120]); pressed("ended while playing: play", (126,), 10); shade("b4-play-after-the-end")
    key(127, 3); key(3, 1); shell("kill -9 " + pid()); nap(6); pressed("ended while paused, a while later: play", (126,), 10); shade("b5-play-after-the-end-paused"); key(127, 2)
def fresh():
    """Pulls Listen Now down for something new, and opens an episode while it's still looking."""
    shell("am force-stop " + PKG); nap(1); start(4); w, h, dw, dh = screen(); big = dw >= 840; x = w * (0.62 if big else 0.5); u = w / dw
    shell("input swipe %d %d %d %d 500" % (x, h * 0.3, x, h * 0.8)); nap(0.7); shot("c1-looking"); shell("input swipe %d %d %d %d 300" % (x, h * 0.7, x, h * 0.45)); nap(0.7); shot("c2-scrolled-meanwhile")
    r = next((box(n) for n in nodes() if re.search(r"^\d+ min$", n.get("text", "")) and h * 0.3 < box(n)[1] < h * 0.78 and (not big or box(n)[0] > w * 0.25)), None); say("  a row:", r)
    if r: shell("input tap %d %d" % (r[0] + 40 * u, r[1] - 24 * u)); nap(1.5); shot("c3-opened-meanwhile"); texts(12)
    crashes("looking for something new")
def net(): return "".join(re.findall(r"Active default network: (\S+)", shell("dumpsys connectivity"))[:1]) or "?"
def online(on):
    word = "enable" if on else "disable"; shell("svc wifi %s; svc data %s" % (word, word))
    for _ in range(20):
        nap(2)
        if (net() not in ("none", "?")) == on: break
    say("  the network:", net())
def offline():
    """The network goes away and comes back, as it does on a tablet that's carried about."""
    w, h, dw, dh = screen(); big = dw >= 840; x = w * (0.62 if big else 0.5); listen = lambda: len([1 for n in nodes() if n.get("text") == "Listen"])
    row = lambda: next((box(n) for n in nodes() if re.search(r"^(\d+ h )?\d+ min( left)?$", n.get("text", "")) and h * 0.2 < box(n)[1] < h * 0.8 and (not big or box(n)[0] > w * 0.25)), None)
    shell("am force-stop " + PKG); online(False); start(7); shot("f1-offline-home"); texts(16)
    b = row(); say("  a row to play:", b); press(b, 9) if b else None; say("  playing without it:", media()); shot("f2-offline-playing"); go("Radio", 8); shot("f3-offline-radio")
    say("OFFLINE says why:", bool(find("Couldn’t reach the site. Check the connection, then try again.")), "; stations:", listen())
    online(True); nap(3); shell("input swipe %d %d %d %d 500" % (x, h * 0.3, x, h * 0.8)); nap(7); shot("f4-radio-again"); say("ONLINE  stations after pulling down:", listen())
    b = find("Play", last=True, where=lambda b: b[1] > h * 0.7); say("  Play in the bar:", b); press(b, 9) if b else None; say("ONLINE  playing again:", media()); shot("f5-playing-again"); key(127, 1); crashes("offline and back")
def alone(half=False):
    """Opened for the first time without a connection, which comes later; and left for another app while it's still finding the shows, when Android 15 cuts it off."""
    def wiped(): shell("am force-stop " + PKG); shell("pm clear " + PKG); shell("pm grant %s android.permission.POST_NOTIFICATIONS 2>/dev/null" % PKG)
    def filled():
        for _ in range(32):
            nap(5); s = kept()
            if s and all(x.get("status", "ready") != "pending" for x in s): break
        return kept()
    online(False); wiped(); start(20); counted("opened for the first time, offline", kept()); shot("g1-first-time-offline"); texts(14)
    online(True); nap(8); counted("8 s after the connection came", kept()); shot("g2-connection-back"); counted("in the end", filled()); shot("g3-in-the-end"); crashes("the first time offline")
    if half: return
    wiped(); start(14); counted("opened for the first time", kept()); key(3, 2)
    for i in range(1, 5): nap(15); counted("out of sight for %d s" % (15 * i), kept())
    start(6); counted("in front again", kept()); shot("g4-in-front-again"); counted("in the end", filled()); shot("g5-in-the-end"); crashes("left while it was looking")
def typing(n=10):
    """Types a word into the search field the moment it has the keys, time and again, and into a field of Android's own to compare."""
    field = lambda on: next((x for x in on if x.get("class", "").endswith("EditText")), None)
    def rounds(whose, open_):
        got = []
        for _ in range(n):
            open_(); f = field(nodes())
            if f is None: got.append("(no field)"); (shot("d-no-field"), texts(12)) if len(got) == 1 else None; continue
            press(box(f), 1.5); shell("input text lighthouse"); nap(1.5); f = field(nodes()); got.append(f.get("text", "") if f is not None else "(gone)")
        say("TYPED   %-10s right %d times of %d: %s" % (whose, got.count("lighthouse"), n, got))
    def ours():
        go("Listen Now", 1); go("Search", 1.5); b = find("Clear")
        if b: press(b, 0.6); go("Listen Now", 1); go("Search", 1.5)
    def theirs():
        shell("am force-stop com.google.android.contacts; am force-stop com.android.contacts; am start -W -a android.intent.action.INSERT -t vnd.android.cursor.dir/contact"); nap(3)
        if field(nodes()) is None: shell("am start -W -a android.settings.APP_SEARCH_SETTINGS"); nap(3)
        b = find("Clear text") or find("Clear query"); press(b, 1) if b else None
    if API == 28: say("TYPED   left out: Android 9 can't say what's in a field that has the keys"); return
    shell("am force-stop " + PKG); nap(1); start(4); rounds("ours", ours); shot("d1-typed"); key(3, 2); rounds("Android's", theirs); shot("d2-typed-in-Android"); key(3, 2); crashes("typing")
def kept():
    """The shows on the shelf, as the app has written them down."""
    try: return json.loads(shell("cat /data/data/%s/files/afterhours/shows.json 2>/dev/null" % PKG))
    except ValueError: return []
def counted(tag, s):
    twice = lambda l: sorted({x for x in l if x and l.count(x) > 1})
    say("SHELF   %s: %d shows, %s; the same feed twice: %s; the same name twice: %s; the same id twice: %s" % (tag, len(s), {k: sum(x.get("status", "ready") == k for x in s) for k in ("ready", "pending", "missing")}, twice([x.get("feedUrl", "") for x in s]), twice([x["title"].lower() for x in s]), twice([x["sid"] for x in s])))
def moved():
    """From 1.2.0 to this one, the way the release notes describe: the shows saved to a file, the old app removed, the new one installed, the file read."""
    w, h, dw, dh = screen(); big = dw >= 840; name = "AfterhoursNex.opml"; shell("rm -f /sdcard/Download/AfterhoursNex*"); install(OLD); shell("pm grant %s android.permission.POST_NOTIFICATIONS 2>/dev/null" % PKG); start(8)
    for _ in range(30):
        nap(5); had = kept()
        if sum(x.get("status", "ready") == "ready" for x in had) >= 25: break
    counted("1.2.0", had); tap("Settings", then=2.5); b = None
    for _ in range(30):
        b = find("Export…")
        if b and b[3] < h * 0.84: break
        shell("input swipe %d %d %d %d 300" % (w * 0.6, h * 0.7, w * 0.6, h * 0.3)); nap(1)
    if b: press(b, 5)
    n = nodes(); b = next((box(x) for x in n if x.get("text", "").lower() == "save"), None); shot("e1-saving"); press(b, 3) if b else texts(30)
    say("  saved:", " ".join(shell("ls -l /sdcard/Download/").split()), "with", shell("grep -o '<outline' /sdcard/Download/%s | wc -l" % name).strip(), "shows"); crashes("1.2.0")
    install(NEW); start(5); go("Settings", 1.5); b = find("Library", where=lambda b: b[1] < h * 0.84 and (not big or b[0] > w * 0.25)); press(b, 1.5) if b else None; counted("1.3.0 before", kept())
    if tap("Import…", then=5):
        file = lambda: find(name) or find(name, part=True, last=True); b = file()        # its name, not the button beside it that previews it
        if not b: (tap("Show roots", then=2) if find("Show roots") else None); tap("Downloads", last=True, then=3); b = file()
        shot("e2-choosing"); press(b, 2.5) if b else texts(40); shot("e3-imported"); texts(30); counted("1.3.0 at once", kept())
    for _ in range(24):
        nap(5); now = kept()
        if now and all(x.get("status", "ready") != "pending" for x in now): break
    counted("1.3.0", now); here = {x.get("feedUrl") for x in now}; say("  didn't come along:", [x["title"] for x in had if x.get("feedUrl") and x["feedUrl"] not in here]); go("Library", 3); shot("e4-library"); crashes("moving over from 1.2.0")
def walk(whole=True):
    say(sh("root").strip()); nap(5); sh("wait-for-device"); install(NEW); sh("logcat", "-c"); w, h, dw, dh = screen(); big = dw >= 840
    def first(): shell("am start -W -n " + ACT); nap(1); shot("01-opening"); nap(4)
    at, f = film(first, 14, "640x400" if big else None); say("  the first opening, how light:", lights(at, f)); sheet("01-film", 6, 5); shot("02-first-moments")
    for i in range(12): nap(10); (texts(12) if i in (3, 7) else None)
    shot("03-home"); texts(80); crashes("first launch")
    go("Library", 3); shot("04-library"); names = texts(70)
    if big: head = find("Your shows", where=lambda b: b[2] < w * 0.32); shell("input tap %d %d" % (head[0] + 90, head[3] + 34 * w / dw)) if head else say("  no list of shows")
    else: shell("input tap %d %d" % (w * 0.27, h * 0.36))
    nap(6); shot("05-show"); on = nodes(); texts(40); row = next((box(n) for n in on if re.match(r"^\d+ min$", n.get("text", "")) and box(n)[1] > h * 0.45), None); say("  a row to try:", row)
    if not tap("Latest episode", part=True, then=2): tap("Play", part=True, then=2)
    for _ in range(4): nap(4); say("  media:", media())
    shot("06-playing"); crashes("playing")
    b = find("Forward 30 seconds", last=True); u = w / dw; player = b[1] - 12 * u if b else h
    if b: shell("input tap %d %d" % (b[0] - (250 if dw > 700 else 130) * u, (b[1] + b[3]) // 2)); nap(3)
    shot("07-now-playing"); on = nodes(); say("  buttons:", [n.get("content-desc") for n in on if n.get("content-desc")])
    for name, pic in (("Up Next", "08-up-next"), ("About this episode", "09-notes"), ("Captions", "09-captions")):
        b = find(name, among=on)
        if b: press(b, 2.2); shot(pic)
        if not big: on = nodes()
    tap("Translate", part=True, then=2); shot("09-tall-menu"); key(4, 1.5)
    b = find("Forward 30 seconds", last=True); say("  before +30:", media()); press(b, 3) if b else None; say("  after +30:", media())
    shell("cmd statusbar expand-notifications"); nap(2.5); shot("10-media-controls"); shell("cmd statusbar collapse"); nap(1)
    key(127, 2); say("  paused:", media()); key(4, 1.5); shot("11-back-on-the-show")
    x = w * (0.66 if big else 0.5)
    if not big: shell("input swipe %d %d %d %d 600" % (x, h * 0.72, x, h * 0.28)); nap(2)
    r = next((b for b in (box(n) for n in nodes() if re.search(r"^(\d+ min|Playing|Paused)", n.get("text", ""))) if b[1] > h * 0.24 and b[3] < player - 4 * u and b[0] > w * (0.25 if big else 0)), None); y = (r[1] - 26 * u) if r else h * 0.5; say("  the row:", r, "touched at", int(x), int(y))
    shell("input swipe %d %d %d %d 900" % (x, y, x, y)); nap(1.6); shot("12-held"); texts(40); key(4, 1.2)
    shell("input swipe %d %d %d %d 300" % (x, y, x + 110 * u, y)); nap(1.2); shot("13-swiped"); shell("input tap %d %d" % (x + 60 * u, y)); nap(1.2); shot("13-tapped-shut")
    shell("input swipe %d %d %d %d 300" % (x, y, x + 110 * u, y)); nap(1.2)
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
    go("Radio", 10); shot("19-radio"); texts(30); b = find("Listen")
    if b: press(b, 9); say("  station:", media()); shot("20-station")
    b = find("Pause", last=True)
    if b: shell("input tap %d %d" % (b[0] - (250 if dw > 700 else 130) * u, (b[1] + b[3]) // 2)); nap(3); shot("20-station-playing"); say("  buttons:", [n.get("content-desc") for n in nodes() if n.get("content-desc")])
    if tap("Close Now Playing", then=1.5) and tap("中国", then=9):
        texts(24); b = find("Listen"); press(b, 9) if b else None; say("  a station from China:", media()); shot("20-station-china")
    go("Search", 2); b = next((box(n) for n in nodes() if n.get("class", "").endswith("EditText")), None)
    if b: press(b, 1.5); shell("input text lighthouse"); key(66, 8); shot("21-search"); texts(30)
    go("Settings", 2); shot("22-settings"); tap("Captions", then=2); shot("22-settings-captions"); crashes("the walk"); key(127)
    say(shell("dumpsys meminfo %s | grep -E 'TOTAL PSS|TOTAL  |Native Heap|Dalvik Heap|Graphics' | head -8" % PKG))
    # the play button once Android has ended the app, with a station last
    ended("after a station"); key(126, 10); say("  the play button then:", media()); shell("cmd statusbar expand-notifications"); nap(2.5); shot("22-station-controls"); shell("cmd statusbar collapse"); nap(1); key(127, 2); start(3); shot("22-back-after-a-station")
    # turned, dark, in Japanese; then closed and opened again
    go("Listen Now"); turn(1); shot("23-turned"); go("Library", 2.5); shot("23-turned-library"); tap("Pause", last=True, then=1) if "PLAYING" in media() else None
    b = find("Up Next", last=True); shell("input tap %d %d" % (w * 0.3, (b[1] + b[3]) // 2)) if b else None; nap(3); shot("23-turned-playing"); turn(0); go("Listen Now")
    shell("cmd uimode night yes"); nap(3); shot("24-dark"); shell("cmd uimode night no"); nap(2)
    if int(shell("getprop ro.build.version.sdk")) >= 33: say(shell("cmd locale set-app-locales %s --locales ja" % PKG)); nap(4); shot("25-japanese"); shell("cmd locale set-app-locales %s --locales ''" % PKG); nap(3)
    key(3, 3); shot("26-home-screen"); say(" ".join(shell("cmd shortcut get-shortcuts --user 0 --flags 1 %s | grep -oE 'id=[a-z]+'" % PKG).split()))
    shell("am force-stop " + PKG); nap(1); say(start(3)); shot("27-reopened"); texts(30)
    if big: size(1080, 2340, 420); shell("am force-stop " + PKG); start(5); shot("28-phone-home"); go("Library"); shot("28-phone-library"); shell("wm size reset; wm density reset"); nap(4)
    # from outside: a link, and the play button once the app is closed
    say(" ".join(shell("am start -a android.intent.action.VIEW -d 'feed://feeds.simplecast.com/54nAGcIl' " + PKG).split())); nap(12); shot("29-link"); texts(24); (shell("input swipe %d %d %d %d 600" % (x, h * 0.72, x, h * 0.28)), nap(2)) if not big else None; b = next((box(n) for n in nodes() if re.match(r"^\d+ min$", n.get("text", ""))), None)
    if b: press(b, 8); say("  an episode of the previewed show:", media()); key(127, 2)
    ended("after an episode"); key(126, 10); say("  the play button then:", media()); shell("cmd statusbar expand-notifications"); nap(2.5); shot("30-controls-with-the-app-closed"); shell("cmd statusbar collapse"); crashes("the end"); say("running:", shell("pidof " + PKG).strip()); (buttons(), fresh(), offline(), alone(), typing(), moved()) if whole else None

# ---- the same big shelf in both versions: how soon it opens, how smoothly it scrolls ----
class Quiet(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *a): pass
def shelf(keys, video=False):
    os.makedirs("shelf", exist_ok=True); os.makedirs("feeds", exist_ok=True); r = random.Random(7); now = int(time.time() * 1000); shows = []
    words = "the tide a lamp letters from every harbour and what we found there quiet machines under slow water with an old friend who listened again".split()
    line = lambda n: " ".join(r.choice(words) for _ in range(n)).capitalize() + "."
    for i in range(30):
        sid = "u-big%02d" % i; url = "http://10.0.2.2:8899/feed-%d.xml" % i; eps = []; items = []
        for j in range(400):
            date = now - (j * 7 + i) * 86_400_000; title = "%d. %s" % (400 - j, line(6)); desc = " ".join(line(12) for _ in range(9)); guid = "%s-%d" % (sid, j); mp3 = "http://10.0.2.2:8899/video.mp4" if video and i + j == 0 else "http://10.0.2.2:8899/a.mp3?e=" + guid
            eps.append(dict(id="e-" + guid, sid=sid, title=title, url=mp3, date=date, duration=1800 + j, desc=desc, guid=guid))
            items.append("<item><title>%s</title><guid>%s</guid><pubDate>%s</pubDate><description>%s</description><enclosure url=\"%s\" type=\"audio/mpeg\" length=\"1\"/><itunes:duration>%d</itunes:duration></item>" % (title, guid, time.strftime("%a, %d %b %Y %H:%M:%S GMT", time.gmtime(date / 1000)), desc, mp3, 1800 + j))
        name = "Show %02d %s" % (i + 1, line(2)[:-1]); shows.append(dict(sid=sid, title=name, author="Nobody in particular", feedUrl=url, description=line(20), addedAt=now)); json.dump(eps, open("shelf/eps-%s.json" % sid, "w"))
        open("feeds/feed-%d.xml" % i, "w").write('<?xml version="1.0"?><rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel><title>%s</title><description>x</description>%s</channel></rss>' % (name, "".join(items)))
    if video:       # five minutes of a sharp one: 1 MB a second
        subprocess.run("ffmpeg -hide_banner -loglevel error -y -f lavfi -i testsrc2=s=1280x720:r=30,noise=alls=60:allf=t -f lavfi -i sine=440:sample_rate=44100 -t 12 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 60 -b:v 8M -minrate 8M -maxrate 8M -bufsize 4M -c:a aac -b:a 128k -ac 1 clip.mp4 && ffmpeg -hide_banner -loglevel error -y -stream_loop 24 -i clip.mp4 -c copy -movflags +faststart feeds/video.mp4", shell=True)
        say("  a video of %.0f MB" % (os.path.getsize("feeds/video.mp4") / 1e6))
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
    for _ in range(n):
        shell("am force-stop " + PKG); nap(2); o = start(4); m = re.search(r"TotalTime: (\d+)", o)
        if m and "MainActivity" in o: times.append(int(m.group(1)))
        else: say("   ", o[:200])
    times.sort(); say("OPENS   %-24s median %s ms of %s" % (label, times[len(times) // 2] if times else "?", times)); return times
def seen(label, n):
    """How long from the tap until the page is all there, and until it first shows something of its own: from a film of the screen."""
    whole, first = [], []
    for k in range(n):
        shell("am force-stop " + PKG); key(3, 3); at, f = film(lambda: shell("am start -n " + ACT), 9, "640x400")
        if len(f) < 3 or len(at) < len(f): say("    no film:", len(f), len(at)); continue
        off = lambda a, b: sum(abs(x - y) > 14 for x, y in zip(a, b)) / 160.0        # the share of the picture that's different, in percent
        was = [off(x, f[0]) for x in f]; end = [off(x, f[-1]) for x in f]; go_ = next((t for t, x in zip(at, was) if x > 2), None); last = max((i for i, x in enumerate(end) if x >= 1.5), default=-1) + 1
        done = at[last] if last < len(f) else None; mid = next((t for t, a, b in zip(at, was, end) if b < 25 and a > 2), None)
        if go_ is None or done is None: say("    unclear film"); continue
        whole.append(round((done - go_) * 1000)); first.append(round((mid - go_) * 1000)) if mid else None
        if k == 0: say("    film, share still different from the end:", " ".join("%d:%d" % ((t - go_) * 1000, x) for t, x in zip(at, end) if t >= go_)[:900]); say("    how light:", lights(at, f)); sheet("film-" + label.replace(" ", "-"), 6, 6)
    whole.sort(); first.sort(); say("SEEN    %-24s all there after %s ms of %s; most of it after %s ms of %s" % (label, whole[len(whole) // 2] if whole else "?", whole, first[len(first) // 2] if first else "?", first))

# ---- where the time goes as the app opens ----
def names():
    """What R8 calls things, and what they're called in the code."""
    cls, met, cur = {}, {}, None
    if not os.path.exists("apk/mapping.txt"): return cls, met
    for l in open("apk/mapping.txt", encoding="utf-8"):
        if l[0] in "# \n" and not l.startswith("    "): continue
        if not l.startswith(" "): a, _, b = l.strip().rstrip(":").partition(" -> "); cls[b] = a; cur = b
        elif cur and "(" in l:
            m = re.match(r"\s+(?:\d+:\d+:)?\S+ ([^\s(]+)\(.*\)(?::\d+(?::\d+)?)? -> (\S+)", l)
            if m: met.setdefault((cur, m.group(2)), []).append(m.group(1))
    return cls, met
def sampled(path, label, cls, met):
    """Reads Android's own record of what the main thread was in, sampled, and prints it as a tree."""
    raw = open(path, "rb").read(); cut = raw.index(b"*end\n") + 5; head = raw[:cut].decode("utf-8", "replace"); body = raw[cut:]
    threads = dict(l.split("\t", 1) for l in head.split("*threads\n")[1].split("*methods")[0].strip().split("\n")); ms = {}
    for l in head.split("*methods\n")[1].split("*end")[0].strip().split("\n"):
        q = l.split("\t")
        if len(q) >= 3:
            c = cls.get(q[1], q[1]); r = met.get((q[1], q[2])); r = sorted(set(r), key=r.index) if r else [q[2]]; n = r[-1] if "." in r[-1] else c.split(".")[-1] + "." + r[-1]; ms[int(q[0], 16)] = (n if n.count(".") < 3 else ".".join(n.split(".")[-2:])).replace("access$", "")
    import struct
    ver, off = struct.unpack("<HH", body[4:8]); size = struct.unpack("<H", body[16:18])[0] if ver >= 3 else 10; main = next((int(k) for k, v in threads.items() if v == "main"), None)
    root = {"n": "main", "t": 0, "c": {}}; stack = [(root, 0)]; last = 0; own = {}; lines = [0]; sys.setrecursionlimit(20000)
    for i in range(off, len(body) - size + 1, size):
        th, mid = struct.unpack("<HI", body[i:i + 6]); wall = struct.unpack("<I", body[i + size - 4:i + size])[0]
        if th != main: continue
        act = mid & 3; mid &= ~3; last = max(last, wall)
        if act == 0:
            name = ms.get(mid, hex(mid)); node = stack[-1][0]["c"].setdefault(name, {"n": name, "t": 0, "c": {}}); stack.append((node, wall))
        elif len(stack) > 1: node, was = stack.pop(); node["t"] += wall - was
    while len(stack) > 1: node, was = stack.pop(); node["t"] += last - was
    def walk(n, d):
        for k in sorted(n["c"].values(), key=lambda k: -k["t"]):
            if k["t"] < 12_000 or lines[0] > 260: break
            lines[0] += 1
            # a long run of calls that only pass things on takes one line
            chain = [k["n"]]; x = k
            while len(x["c"]) and max(c["t"] for c in x["c"].values()) > 0.93 * x["t"]: x = max(x["c"].values(), key=lambda c: c["t"]); chain.append(x["n"])
            say("    %6.0f %s%s" % (k["t"] / 1000, "  " * d, " > ".join(chain if len(chain) < 5 else chain[:2] + ["…%d…" % (len(chain) - 4)] + chain[-2:])[:230])); walk(x, d + 1)
    say("TREE   ", label, "main thread, ms (sampling slows everything down)"); walk(root, 0)
    mine = {}
    def total(n, seen_):
        for k in n["c"].values():
            own[k["n"]] = own.get(k["n"], 0) + k["t"] - sum(c["t"] for c in k["c"].values())
            if k["n"] not in seen_: mine[k["n"]] = mine.get(k["n"], 0) + k["t"]; total(k, seen_ | {k["n"]})
            else: total(k, seen_)
    total(root, frozenset()); say("  most, with what they call:"); [say("    %6.0f %s" % (t / 1000, n)) for n, t in sorted(mine.items(), key=lambda x: -x[1])[:110]]
    say("  most, by themselves:"); [say("    %6.0f %s" % (t / 1000, n)) for n, t in sorted(own.items(), key=lambda x: -x[1])[:60]]
def traced(label, cls, met):
    shell("am force-stop " + PKG); nap(2)
    shell("rm -f /data/local/tmp/s.trace; am start -W --start-profiler /data/local/tmp/s.trace --sampling 1000 -n " + ACT, t=120); nap(7); shell("am profile stop " + PKG); nap(4); sh("pull", "/data/local/tmp/s.trace", "s.trace")
    try: sampled("s.trace", label, cls, met)
    except Exception as e: say("  no sampled record:", repr(e), shell("ls -l /data/local/tmp/"))
    for k in range(5): system(label, k == 0, cls)
def system(label, whole, cls):
    """How much the app's own threads did before its first frame, by Android's own record of what ran when."""
    shell("am force-stop " + PKG); nap(2); shell("rm -f /data/misc/perfetto-traces/s; perfetto --background -o /data/misc/perfetto-traces/s -t 9s -b 64mb --app %s sched freq gfx view wm am dalvik res ss" % PKG); nap(1.5); shell("am start -W -n " + ACT); nap(10); sh("pull", "/data/misc/perfetto-traces/s", "s.pftrace")
    if not os.path.exists("trace_processor"): subprocess.run("curl -sL -o trace_processor https://get.perfetto.dev/trace_processor && chmod +x trace_processor", shell=True)
    q = """CREATE TABLE app AS SELECT p.upid AS upid, IFNULL(p.start_ts, (SELECT MIN(s.ts) FROM slice s JOIN thread_track t ON s.track_id = t.id JOIN thread h USING (utid) WHERE h.upid = p.upid)) AS t0 FROM process p WHERE p.name LIKE '%afterhoursnex' OR p.upid IN (SELECT upid FROM thread WHERE name LIKE '%afterhoursnex') ORDER BY 2 DESC LIMIT 1;
CREATE TABLE ts AS SELECT s.ts AS ts, s.dur AS dur, s.name AS name, s.depth AS depth, (s.ts - app.t0) / 1000000 AS at, h.is_main_thread AS main, h.name AS thread FROM slice s JOIN thread_track t ON s.track_id = t.id JOIN thread h USING (utid) JOIN app USING (upid);
CREATE TABLE first AS SELECT MIN(ts + dur) AS t FROM ts WHERE thread = 'RenderThread' AND name LIKE 'DrawFrame%';
SELECT 'first frame drawn' AS what, ((SELECT t FROM first) - (SELECT t0 FROM app)) / 1e6 AS ms, 'after the process began' AS name
UNION ALL SELECT * FROM (SELECT 'main thread ' || s.state || IFNULL(' io' || s.io_wait, ''), SUM(MIN(s.ts + s.dur, (SELECT t FROM first)) - s.ts) / 1e6, 'until then' FROM thread_state s JOIN thread h USING (utid) JOIN app USING (upid) WHERE h.is_main_thread AND s.ts < (SELECT t FROM first) GROUP BY 1)
UNION ALL SELECT * FROM (SELECT 'busy ' || IFNULL(h.name, '?'), SUM(s.dur) / 1e6, 'until then' FROM sched s JOIN thread h USING (utid) JOIN app USING (upid) WHERE s.ts < (SELECT t FROM first) GROUP BY h.utid ORDER BY 2 DESC LIMIT 16)
UNION ALL SELECT * FROM (SELECT 'main ' || at, dur / 1e6, SUBSTR('..............', 1, depth) || name FROM ts WHERE main AND dur > 6e6 AND depth < 12 AND ts < (SELECT t FROM first) + 1.5e9 ORDER BY ts)
UNION ALL SELECT * FROM (SELECT 'render ' || at, dur / 1e6, SUBSTR('..............', 1, depth) || name FROM ts WHERE thread = 'RenderThread' AND dur > 9e6 AND depth < 5 AND ts < (SELECT t FROM first) + 1.5e9 ORDER BY ts);"""
    open("q.sql", "w").write(q); o = subprocess.run(["./trace_processor", "-q", "q.sql", "s.pftrace"], capture_output=True, text=True, timeout=300); say("TRACE  ", label); [say("   ", re.sub(r"\bL([\w/$]+);", lambda m: "class " + cls.get(m.group(1).replace("/", "."), m.group(1)), l)[:230]) for l in (o.stdout or o.stderr[-1500:]).split("\n")[:190] if whole or re.search("first frame|main thread|busy (Render|p.after|Default)", l)]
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
    say("SCROLLS %-24s frames %d; main thread, ms a frame: middle %.1f, 90%% %.1f, 99%% %.1f, worst %.1f, over 16 ms: %.1f%%; whole frame: middle %.1f, 90%% %.1f, 99%% %.1f" % (label, len(f), q(ui, .5), q(ui, .9), q(ui, .99), max(ui or [0]), 100 * sum(u > 16 for u in ui) / max(1, len(ui)), q(al, .5), q(al, .9), q(al, .99)))
    o = shell("dumpsys gfxinfo " + PKG); say("        ", "; ".join(l.strip() for l in o.split("\n") if re.match(r"\s*(Total frames|Janky frames:|Number Slow UI|Number Missed Vsync)", l)))
    shot("bench-" + label.replace(" ", "-")); m = re.search(r"TOTAL PSS:\s+(\d+)", shell("dumpsys meminfo " + PKG)); say("MEMORY  %-24s %s KB" % (label, m.group(1) if m else "?"))
def bench(keys):
    global wide; wide = 900; say(sh("root").strip()); nap(5); sh("wait-for-device"); shelf(keys); size(1280, 800, 160); cls, met = names(); shell("cmd connectivity airplane-mode enable"); say("  offline:", shell("cmd connectivity airplane-mode").strip())
    for again in ("", " again"):
        for apk, label in ((OLD, "1.2.0"), (NEW, "1.3.0")):
            install(apk); shell("pm grant %s android.permission.POST_NOTIFICATIONS" % PKG); start(8); fill()
            if not again: opens(label + " just installed", 5)
            shell("am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE %s/androidx.profileinstaller.ProfileInstallReceiver" % PKG); nap(3)
            say("  compile:", shell("cmd package compile -m speed-profile -f " + PKG, t=240).strip()); fill()
            opens(label + again, 9); seen(label + again, 5); scrolls(label + again); crashes(label)
            if not again: fill(); traced(label, cls if apk == NEW else {}, met if apk == NEW else {})

def big(keys):
    """A shelf of 12,000 episodes: opened, looked through for new ones, gone through, and searched."""
    shelf(keys, True); w, h, dw, dh = screen(); u = w / dw; install(NEW); shell("pm grant %s android.permission.POST_NOTIFICATIONS 2>/dev/null" % PKG); start(8); fill(); sh("logcat", "-c")
    opens("a big shelf", 4); nap(75); shot("k1-home"); texts(30); crashes("a big shelf, 80 s after it opened")
    scrolls("a big shelf"); crashes("a show with 400 episodes")
    # a video podcast, of which only the sound is played
    start(3); go("Library", 2); tap("Show 01", part=True, where=lambda b: b[2] < w * 0.34, then=3); tap("Latest episode", part=True, then=2)
    for i in range(6): nap(15); say("  the video:", re.sub(r", actions.*", "", media())); used("%d s of a video" % (15 * i + 17))
    b = find("Forward 30 seconds", last=True); [press(b, 3) for _ in range(2)] if b else say("  no button to skip with"); nap(10); say("  after two skips:", re.sub(r", actions.*", "", media())); shot("k1-video"); crashes("a video podcast"); key(127, 2)
    for i in range(2, 9):
        if tap("Show %02d" % i, part=True, where=lambda b: b[2] < w * 0.34, then=2.5): [(shell("input swipe %d %d %d %d 110" % (w * 0.62, h * 0.8, w * 0.62, h * 0.25)), nap(0.5)) for _ in range(6)]
    shot("k2-eight-shows"); crashes("eight shows one after another")
    go("Listen Now", 2); [(shell("input swipe %d %d %d %d 110" % (w * 0.62, h * 0.8, w * 0.62, h * 0.25)), nap(0.5)) for _ in range(12)]; shot("k3-home-further-down"); go("Library", 2.5); shot("k4-library")
    go("Search", 2); b = next((box(n) for n in nodes() if n.get("class", "").endswith("EditText")), None)
    if b: press(b, 1.5); shell("input text harbour"); key(66, 9); shot("k5-search"); texts(30)
    crashes("searched"); turn(1); go("Listen Now", 3); shot("k6-turned"); turn(0); crashes("turned"); key(3, 5); used("out of sight"); start(4); shot("k7-back"); crashes("the end")

# ---- opened over and over, just after the network has gone ----
def stacks(pid): return [x for x in re.split(r"\n(?=\")", shell("debuggerd -j %s" % pid, t=60)) if x.startswith('"')]
def doing(p, who):
    """What a process that doesn't get on is doing, whom it's waiting for, and what Android's own services are waiting for."""
    pid = who.split()[0] if who else ""; ours = stacks(pid) if pid else []; say("  %d threads of %s" % (len(ours), p))
    text = "\n\n".join("\n".join(x.strip().split("\n")[:60 if x.startswith('"main"') else 26]) for x in ours if x.startswith('"main"') or re.search(r"at app\.|at [a-z]{1,3}\d?\.|Dispatcher|Thread-", x))
    open("t.txt", "w").write(text); r = subprocess.run([os.environ["ANDROID_HOME"] + "/cmdline-tools/latest/bin/retrace", "apk/mapping.txt", "t.txt"], capture_output=True, text=True).stdout if p == PKG and os.path.exists("apk/mapping.txt") else ""
    [say("   ", l[:190]) for l in (r if len(r) > len(text) // 2 else text).split("\n")[:330]]
    if pid and not ours: say("  natively:"); [say("   ", l[:170]) for l in shell("debuggerd -b %s" % pid, t=60).split("\n")[:70]]
    calls = [l.strip() for l in shell("cat /dev/binderfs/binder_logs/transactions /sys/kernel/debug/binder/transactions 2>/dev/null").split("\n") if "outgoing transaction" in l]
    say("  calls waiting for an answer:"); [say("    ", l[:150]) for l in calls[:40]]
    for q, t in sorted({m for l in calls if pid and " from %s:" % pid in l for m in re.findall(r" to (\d+):(\d+)", l)}):
        say("  what thread %s of %s is doing:" % (t, shell("cat /proc/%s/cmdline" % q).replace("\0", " ").strip() or q)); it = [x for x in stacks(q) if "sysTid=" + t in x] or [x for x in re.split(r"\n(?=\")", shell("debuggerd -b %s" % q, t=60)) if "sysTid=" + t in x]
        [say("    ", l[:190]) for x in it for l in x.split("\n")[:44]]
    theirs = stacks(shell("pidof system_server").strip()); say("  Android's own services: %d threads; waiting for a lock, or in the middle of something about the network or the start:" % len(theirs))
    [say("    " + "\n    ".join(l[:190] for l in x.strip().split("\n")[:34])) for x in theirs if re.search(r"waiting to lock|ConnectivityService|AppExit|startProcess|PackageManagerService\.clear|ActivityTaskManagerService\.startActivity", x)][:26]
    say("  processes:", " | ".join(l.strip() for l in shell("ps -A -o PID,STAT,WCHAN,NAME").split("\n") if re.search("afterhours|system_server|zygote|netd|installd|artd|android.phone", l))[:900])
    say("  busy:", " | ".join(l.strip() for l in shell("top -b -n 1 -m 12 -o PID,%CPU,NAME").split("\n")[-12:])[:700]); say("  load:", shell("uptime").strip())
    say("  windows:", " | ".join(l.strip() for l in shell("dumpsys activity activities").split("\n") if re.search(r"afterhours|ResumedActivity|topDisplayFocused", l))[:900])
    [say("    ", l[:230]) for l in shell("logcat -d -v threadtime -b all -t 6000", t=60).split("\n") if re.search(r"afterhours|ActivityManager|ActivityTaskManager|ConnectivityService|Watchdog|Zygote|installd|artd|am_proc|am_anr|wm_|Slow |lowmemory" + (r"|^\S+ \S+ +%s " % pid if pid else ""), l)][-130:]
def timed(tag, act):
    """Opens something and says how long that took; if it takes long, what's going on meanwhile."""
    p = act.split("/")[0]; t = time.time(); o = None
    s = subprocess.Popen(["adb", "shell", "am start -W -n " + act], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    for wait in (8, 15, 30, 60, 90):
        try: o = s.communicate(timeout=wait)[0]; break
        except subprocess.TimeoutExpired:
            who = shell("pidof " + p).strip(); say("STUCK   %s: %.0f s, process %r" % (tag, time.time() - t, who))
            if wait != 15: shot("s-%s-%d" % (tag.replace(" ", "-"), time.time() - t), True); doing(p, who)
            else: say("  another app meanwhile:", " ".join(shell("am start -W -n com.android.settings/.Settings", t=25).split())[:260])
    if o is None: s.kill()
    say("START   %-24s %6.1f s  %s" % (tag, time.time() - t, " ".join(re.findall(r"(?:Status|LaunchState|TotalTime|WaitTime): \S+", o or "")) or repr(o))); return o or ""
def again(rounds=5):
    """The whole walk, and then the part in which the app once hung as it opened, over and over."""
    global pictures; pictures = False; walk(False)
    for i in range(1, rounds + 1): say("ROUND  ", i); buttons(); fresh(); offline(); alone(True)
def starts(rounds=14):
    say(sh("root").strip()); nap(5); sh("wait-for-device"); install(NEW); crashes("before")
    main = lambda p: next((l.strip() for l in shell("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER " + p).split("\n") if "/" in l), None)
    other = main("com.google.android.deskclock") or main("com.android.deskclock") or "com.android.settings/.Settings"; say("  to compare with:", other)
    shut = lambda p: shell("am force-stop " + p)
    def wiped(): shut(PKG); a = time.time(); shell("pm clear " + PKG); b = time.time(); shell("pm grant %s android.permission.POST_NOTIFICATIONS 2>/dev/null" % PKG); say("  cleared in %.1f s" % (b - a))
    for i in range(1, rounds + 1):
        w, h, dw, dh = screen(); online(True); nap(3); wiped(); timed("%d online" % i, ACT); nap(13)
        r = next((box(n) for n in nodes() if re.search(r"^(\d+ h )?\d+ min( left)?$", n.get("text", "")) and h * 0.2 < box(n)[1] < h * 0.8 and (dw < 840 or box(n)[0] > w * 0.25)), None)
        press(r, 8) if r else None; say("  playing:", media()[:80]); key(127, 1); online(False)
        if i % 3 == 0: shut(other.split("/")[0]); timed("%d the other, offline" % i, other)
        wiped(); timed("%d ours, offline" % i, ACT); nap(3); say("  shows written down: %d" % len(kept()))
        if i % 3 == 1: shut(other.split("/")[0]); timed("%d the other, offline" % i, other)
        shut(PKG); timed("%d ours again" % i, ACT); crashes("round %d" % i)

def bars(tag):
    """The top of a show's page at several points of a slow scroll, in one picture: the big title goes, and the small one comes."""
    w, h, dw, dh = screen(); u = w / dw; big = dw >= 600; x = w * (0.66 if big else 0.5); got = []
    for step in ((30, 24, 24, 24, 24, 24, 24, 24) if big else (190, 50, 28, 28, 28, 28, 28, 28)):
        im = Image.open(io.BytesIO(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout)).convert("RGB")
        im = im.crop((int(w * 0.25) if dw >= 840 else 0, 0, w, int((230 if big else 250) * u))); wide_ = 800 if big else 420; got.append(im.resize((wide_, im.height * wide_ // im.width), Image.LANCZOS))
        shell("input swipe %d %d %d %d %d" % (x, h * 0.72, x, h * 0.72 - (step + 8) * u, 380)); nap(1.4)
    n = 2 if big else 4; a, b = got[0].size; whole = Image.new("RGB", (n * (a + 8), -(-len(got) // n) * (b + 8)), (90, 90, 90)); [whole.paste(im, (i % n * (a + 8), i // n * (b + 8))) for i, im in enumerate(got)]; show(tag, whole)

def links():
    """Links that come to nothing, with Android's own keyboard up: what's wrong has to be where it can be read."""
    shell("settings put secure show_ime_with_hard_keyboard 1"); w, h, dw, dh = screen(); big = dw >= 840; nothing = "Afterhours couldn’t find a feed or any episodes on that page."
    def keyboard(): return " ".join(shell("dumpsys window | grep -iE 'type=ime|ITYPE_IME' | head -2; dumpsys window InputMethod | grep -oE '(mGivenContentInsets|contentInsets)=[^ ]+' | head -2; dumpsys input_method | grep -oE 'mInputShown=[a-z]+' | head -1").split())[:420]
    def write(s, clear=False):
        b = next((box(n) for n in nodes() if n.get("class", "").endswith("EditText")), None)
        press(b, 1.5) if b else say("  no field"); shell("input text '%s'" % s); nap(1.5)
    def tried(tag, button):
        write("https://example.com/"); shot(tag + "-typed"); say("  the keyboard:", keyboard()); tap(button, last=True, then=1); b = None
        for _ in range(12):
            b = find(nothing)
            if b: break
            nap(2.5)
        shot(tag); say("SAID    %s: %s, on a screen of %d x %d; the keyboard: %s" % (tag, b, *screen()[:2], keyboard()))
    def source(tag):
        if not tap("More", last=True, then=1.8): return
        if not tap("Change source…", then=3): a, b, *_ = screen(); shell("input swipe %d %d %d %d 500" % (a * 0.8, b * 0.7, a * 0.8, b * 0.3)); nap(1.5); shot(tag + "-menu"); tap("Change source…", then=3)
        tried(tag, "Use this source"); tap("Cancel", last=True, then=2)
    shell("am force-stop " + PKG); start(4); go("Library", 3)
    if tap("Add a show", part=True, last=True, then=1.5) and tap("Add from a link…", then=3):
        tried("h1-add-by-link", "Add"); shell("input text x"); nap(1.5); say("CHANGED it's gone:", find(nothing) is None); shot("h2-changed"); tap("Cancel", then=2)
    if big: b = find("Your shows", where=lambda b: b[2] < w * 0.32); shell("input tap %d %d" % (b[0] + 90, b[3] + 34 * w / dw)) if b else None
    else: shell("input tap %d %d" % (w * 0.27, h * 0.36))
    nap(4)
    source("h3-source"); shot("h4-after"); texts(20); bars("h4-bar"); shot("h4-scrolled")
    turn(1); source("h6-turned"); shot("h6-after"); go("Library", 3)
    if tap("Add a show", part=True, last=True, then=1.5) and tap("Add from a link…", then=3): tried("h7-add-turned", "Add"); tap("Cancel", then=2)
    turn(0); go("Search", 2.5); write("lighthouse"); key(66, 9); say("  the keyboard after a search:", keyboard()); b = find("Add"); say("  an Add button:", b); shell("input tap %d %d" % ((b[0] + b[2]) // 2, (b[1] + b[3]) // 2)) if b else None; nap(0.8); shot("h5-added"); texts(40)
    crashes("links"); shell("settings put secure show_ime_with_hard_keyboard 0")

def lengthy(feed="feeds.simplecast.com/54nAGcIl"):
    """A daily show whose feed is 20 MB: previewed, added by link, looked at again, and there after a restart."""
    w, h, dw, dh = screen(); x = w * (0.66 if dw >= 840 else 0.5); stored = lambda: say("  kept:", shell("ls -l /data/data/%s/files/afterhours | grep eps- | sort -k5 -n | tail -1" % PKG).strip())
    shell("am force-stop " + PKG); start(6); used("before the long feed"); shell("am start -a android.intent.action.VIEW -d 'feed://%s' %s" % (feed, PKG)); nap(14); shot("l1-long-preview"); texts(10); used("the long feed, previewed"); crashes("the long feed, previewed")
    shell("am force-stop " + PKG); start(4); go("Library", 3)
    if tap("Add a show", part=True, last=True, then=1.5) and tap("Add from a link…", then=3):
        b = next((box(n) for n in nodes() if n.get("class", "").endswith("EditText")), None); press(b, 1.5) if b else say("  no field"); shell("input text 'https://%s'" % feed); nap(1.5); tap("Add", last=True, then=14)
    shot("l2-long-added"); texts(10); used("the long feed, added"); stored(); shell("input swipe %d %d %d %d 500" % (x, h * 0.3, x, h * 0.8)); nap(10); used("the long feed, looked at again")
    [(shell("input swipe %d %d %d %d 110" % (x, h * 0.8, x, h * 0.25)), nap(0.6)) for _ in range(8)]; shot("l3-long-further-down"); shell("am force-stop " + PKG); say(start(5)); used("with the long feed on the shelf"); stored(); crashes("the long feed, added")

ready(); API = int(shell("getprop ro.build.version.sdk"))
if what == "last": walk(False); links(); lengthy()
elif what == "big": big(re.findall(r'"key"\s*:\s*"([^"]+)"', open("shared/src/commonMain/kotlin/app/afterhours/core/CatalogData.kt").read()))
elif what == "starts": starts()
elif what == "again": again()
elif what == "speed": bench(re.findall(r'"key"\s*:\s*"([^"]+)"', open("shared/src/commonMain/kotlin/app/afterhours/core/CatalogData.kt").read()))
else: walk()
