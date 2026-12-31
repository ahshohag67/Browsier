"""Installs the APK on an emulator, taps through the main features and saves screenshots."""
import base64, re, subprocess, sys, time, os

OUT = "smoke-out"
os.makedirs(OUT, exist_ok=True)
failures = []

def adb(*args, check=False):
    return subprocess.run(["adb", *args], capture_output=True, text=True, errors="replace", check=check).stdout

def nodes():
    for _ in range(3):
        adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
        xml = adb("shell", "cat", "/sdcard/ui.xml")
        if "<node" in xml:
            break
        time.sleep(1)
    found = []
    for m in re.finditer(r'<node [^>]*?text="([^"]*)"[^>]*?content-desc="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
        text, desc, x1, y1, x2, y2 = m.groups()
        found.append((text.replace("&#10;", " "), desc, (int(x1) + int(x2)) // 2, (int(y1) + int(y2)) // 2))
    return found

def find(label):
    seen = nodes()
    # An exact label wins, so "Home" is not mistaken for "Add to Home".
    for text, desc, x, y in seen:
        if label in (text, desc):
            return x, y
    for text, desc, x, y in seen:
        if label in text or label in desc:
            return x, y
    return None

def state(tag):
    top = [l.strip() for l in adb("shell", "dumpsys", "activity", "activities").splitlines() if "ResumedActivity" in l]
    print("STATE", tag, top[:1])

def why():
    state("failure, pid " + adb("shell", "pidof", "app.browsier").strip())
    print("DUMP", adb("shell", "uiautomator", "dump", "/sdcard/ui.xml").strip())
    print("SEEN", [t or d for t, d, x, y in nodes() if t or d][:60])
    shot("00-failure")
    keep = re.compile(r"app\.browsier|Fatal signal|FATAL|backtrace|DEBUG  *:|has died|Force")
    print("\n".join([l for l in adb("logcat", "-d").splitlines() if keep.search(l) and "uiautomator" not in l][-80:]))

def check(name, label):
    ok = find(label) is not None
    print(("PASS " if ok else "FAIL ") + name)
    if not ok:
        if not failures:
            why()
        failures.append(name)
    return ok

def tap(label, wait=1.5):
    at = find(label)
    if not at:
        print("FAIL cannot find " + label)
        failures.append("tap " + label)
        return False
    adb("shell", "input", "tap", str(at[0]), str(at[1]))
    time.sleep(wait)
    return True

def shot(name):
    with open(f"{OUT}/{name}.png", "wb") as f:
        f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)

def publish():
    """Small copies of the screenshots go into the log, so they can be read without the artifact."""
    for name in sorted(os.listdir(OUT)):
        if name.endswith(".png"):
            data = subprocess.run(["convert", f"{OUT}/{name}", "-resize", "300x", "-quality", "55", "jpg:-"], capture_output=True).stdout
            print(f"IMG {name[:-4]} {base64.b64encode(data).decode()}")

def back(wait=1):
    adb("shell", "input", "keyevent", "4")
    time.sleep(wait)

def pull_up():
    at = find("Pull up for tabs")
    if at:
        adb("shell", "input", "swipe", str(at[0]), str(at[1]), str(at[0]), str(at[1] - 700), "250")
        time.sleep(1.5)

def open_url(url, wait=10):
    print(adb("shell", "am", "start", "-a", "android.intent.action.VIEW", "-d", url, "-n", "app.browsier/.MainActivity"))
    time.sleep(wait)
    state("opened " + url)

def menu(label, wait=2):
    pull_up()
    for _ in range(3):
        if find(label):
            break
        size = re.findall(r"(\d+)x(\d+)", adb("shell", "wm", "size"))[-1]
        w, h = int(size[0]), int(size[1])
        adb("shell", "input", "swipe", str(w // 2), str(h // 2), str(w // 2), str(h // 6), "300")
        time.sleep(1)
    return tap(label, wait)

adb("install", "-r", "app/build/outputs/apk/debug/app-debug.apk", check=True)
adb("shell", "pm", "grant", "app.browsier", "android.permission.POST_NOTIFICATIONS")
adb("logcat", "-G", "16M")
adb("logcat", "-c")
# The emulator's own apps sometimes hang; their "isn't responding" box would cover Browsier.
adb("shell", "settings", "put", "global", "hide_error_dialogs", "1")
adb("shell", "am", "broadcast", "-a", "android.intent.action.CLOSE_SYSTEM_DIALOGS")
adb("shell", "am", "start", "-W", "-n", "app.browsier/.MainActivity")
time.sleep(8)
if find("isn't responding"):
    tap("Close app", 3)
    adb("shell", "am", "start", "-W", "-n", "app.browsier/.MainActivity")
    time.sleep(3)
print("NOTE webview:", [l.strip() for l in adb("shell", "dumpsys", "webviewupdate").splitlines() if "Current WebView" in l])
shot("01-home"); check("home opens", "Library")

def hold_middle():
    at = find("Pull up for tabs")
    if at:
        adb("shell", "input", "swipe", str(at[0]), str(at[1]), str(at[0]), str(at[1]), "900")
        time.sleep(1.5)

tap("Pull up for tabs", 2); shot("01b-search"); check("tap opens search", "Close search")
tap("Close search"); back() if find("Close search") else None
hold_middle(); shot("01c-site-menu"); check("hold opens site menu", "Add shortcut"); back(); state("after back"); check("back closes site menu", "Library")

open_url("https://example.com")
if not adb("shell", "pidof", "app.browsier").strip():
    # The emulator's Play services can crash, and Android then kills every app using its fonts.
    print("NOTE app was killed, opening again:", "FontsProvider" in adb("logcat", "-d"))
    open_url("https://example.com")
nodes(); time.sleep(4)  # the first dump switches on the WebView's accessibility tree
shot("02-page"); check("page loads", "Example Domain")

pull_up(); shot("03-pulled"); check("menu shows", "Settings"); back()

menu("Save page", 4); menu("Library"); shot("04-library"); check("page saved offline", "Example Domain")
tap("Example Domain", 4); shot("05-saved-page"); check("saved page opens", "Example Domain")

open_url("https://en.wikipedia.org/wiki/Web_browser", 15)
menu("Reader", 4); shot("06-reader"); check("reader mode", "min read")

open_url("https://github.com/ahshohag67/Browsier/archive/refs/heads/v1.zip", 15)
menu("Downloads"); shot("07-downloads"); tap("Finished"); shot("08-finished"); check("download finishes", "Browsier-1.zip") ; back()

menu("Settings"); shot("09-settings"); check("settings open", "Search engine"); back()

menu("Home"); tap("Add-ons"); shot("10-addons"); check("add-ons open", "Ad blocker")
tap("Update filter lists now", 45); tap("Ad blocker"); tap("Ad blocker"); shot("11-lists"); back()

def button(label, wait=2):
    """Taps a sheet button, scrolling down to it if needed."""
    for _ in range(3):
        if find(label):
            break
        size = re.findall(r"(\d+)x(\d+)", adb("shell", "wm", "size"))[-1]
        w, h = int(size[0]), int(size[1])
        adb("shell", "input", "swipe", str(w // 2), str(h * 4 // 5), str(w // 2), str(h // 2), "300")
        time.sleep(1)
    return tap(label, wait)

menu("Private", 6)
if find("Private window"):
    print("NOTE this WebView has no profiles: entrances are not tested")
    tap("Close private window", 3)
else:
    shot("12a-private"); check("private entrance opens", "Leave private entrance")
    tap("Leave private entrance", 3)
    check("back to normal", "Library")

    # drag the bar past the middle of the screen
    at = find("Pull up for tabs") or (0, 0)
    size = re.findall(r"(\d+)x(\d+)", adb("shell", "wm", "size"))[-1]
    adb("shell", "input", "swipe", str(at[0]), str(at[1]), str(at[0]), str(int(size[1]) // 4), "500")
    time.sleep(4)
    shot("12b-new-entrance"); check("drag opens a new entrance", "Your new entrance")
    button("Done")
    shot("12c-entrance-home"); check("entrance chip shows", "Switch")
    tap("Switch", 3); shot("12d-entrances"); check("entrance list", "New entrance")
    tap("Edit", 2); back()
    tap("Switch", 3); tap("Open", 4)
    check("back in Main", "Library")
check("back to normal", "Library")
tap("Data"); shot("12-data"); check("data meter", "Data used"); back()

menu("Quick notes"); shot("13-notes"); check("notes open", "New note"); back()
menu("Time Machine"); shot("14-time"); check("time machine opens", "Recently closed"); back()
menu("Focus mode"); shot("15-focus"); check("focus mode opens", "Sites to block"); back()
menu("Read aloud", 4); shot("16-read"); back() if not find("Library") else None
menu("Settings"); button("Theme"); tap("Dark", 5); shot("17-dark"); check("theme change keeps the app open", "Library")

log = adb("logcat", "-d")
open(f"{OUT}/logcat.txt", "w").write(log)
lines = log.splitlines()
# Only our own process counts; the test tool (uiautomator) can crash by itself.
crashes = [i for i, l in enumerate(lines) if "ANR in app.browsier" in l
           or ("FATAL EXCEPTION" in l and any("Process: app.browsier" in n for n in lines[i + 1:i + 4]))]
if crashes:
    print("\n".join(lines[crashes[0]:crashes[0] + 30]))
    failures.append("crash")
if failures:
    keep = re.compile(r"app\.browsier|AndroidRuntime|chromium|Force|has died")
    print("\n".join([l for l in log.splitlines() if keep.search(l)][-150:]))
publish()
print("RESULT:", "all passed" if not failures else f"failed: {failures}")
sys.exit(1 if failures else 0)
