"""Capture the actual reader UI, using original, runner-local RSS fixtures."""
import datetime
import http.server
import json
import pathlib
import re
import subprocess
import threading
import time
import xml.etree.ElementTree as ET
from email.utils import format_datetime
from PIL import Image

PACKAGE = "se.kriko.rssreader"
ACTIVITY = PACKAGE + "/dev.rssreader.app.MainActivity"
PORT = 8765
OUTPUT = pathlib.Path("screenshots")
DIAGNOSTICS = pathlib.Path("screenshot-diagnostics")
TITLE = "A quieter way to read the web"
FEEDS = [
    ("digital", "Digital Notes", "Technology", [
        (TITLE, "A few thoughtful changes can turn a busy information stream into a reading habit that feels intentional."),
        ("Small tools, lasting ideas", "Why the simplest pieces of software often become the ones we rely on every day."),
        ("What makes a useful bookmark?", "A practical approach to saving interesting ideas without creating an endless backlog."),
    ]),
    ("field", "Field Journal", "Nature", [
        ("A walk along the winter coast", "Watching the light change over the water, from the first morning trail to the quiet harbour."),
        ("The little things we notice", "A field note on slowing down, looking closely and finding patterns in familiar places."),
        ("A guide to an unhurried weekend", "Leave room for a long walk, a good book and a little time outdoors."),
    ]),
    ("studio", "Studio Dispatch", "Culture", [
        ("Designing for everyday routines", "How small design choices can make familiar tasks feel more natural."),
        ("Inside the sketchbook", "Exploring the value of starting with a rough idea and letting it develop over time."),
        ("A shelf of favourite stories", "Three reasons to revisit the books and essays that stay with us."),
    ]),
    ("craft", "The Workshop", "Technology", [
        ("Building a useful home dashboard", "Starting with the information you actually need, rather than everything you can measure."),
        ("Notes on keeping things simple", "An experiment in working with fewer moving pieces and clearer priorities."),
    ]),
]
BODY = [
    "There is a particular pleasure in opening a reading list that you have chosen for yourself. Instead of following a constantly changing timeline, you can make room for the writers, projects and subjects that genuinely interest you.",
    "Start with a small collection of independent publications. Give each a simple folder and check in when you have time. A good reading routine is less about catching every update and more about finding something worthwhile.",
    "The best tools let the content take centre stage. Clear typography, enough space between paragraphs and an easy way to continue to the next article can make a short reading break feel surprisingly restorative.",
    "Keep the articles you want to return to and let the rest go. Your reading list should serve your curiosity, not become another task to complete.",
]


def adb(*args, input=None, timeout=60):
    return subprocess.run(
        ["adb", *args], input=input, stdout=subprocess.PIPE,
        stderr=subprocess.PIPE, timeout=timeout, check=True,
    ).stdout


def wait_boot():
    adb("wait-for-device", timeout=240)
    deadline = time.monotonic() + 240
    while time.monotonic() < deadline:
        if adb("shell", "getprop", "sys.boot_completed").strip() == b"1":
            return
        time.sleep(2)
    raise RuntimeError("Emulator did not finish booting")


def fixture(feed, position):
    feed_id, name, _, articles = feed
    root = ET.Element("rss", version="2.0")
    channel = ET.SubElement(root, "channel")
    for tag, value in (("title", name), ("link", "https://example.com/"), ("description", "Original sample articles")):
        ET.SubElement(channel, tag).text = value
    dates = datetime.datetime(2026, 12, 21, 12, tzinfo=datetime.timezone.utc)
    for index, (title, snippet) in enumerate(articles):
        item = ET.SubElement(channel, "item")
        body = BODY if title == TITLE else [
            snippet, "This sample article is written for the RSS Reader store screenshots.",
        ]
        for tag, value in (
            ("title", title),
            ("description", "<p>" + "</p><p>".join(body if title == TITLE else [snippet]) + "</p>"),
            ("guid", feed_id + "-" + str(index)),
            ("link", "https://example.com/" + feed_id + "/" + str(index)),
            ("pubDate", format_datetime(dates - datetime.timedelta(hours=index * 4 + position))),
            ("author", name + " editors"),
        ):
            ET.SubElement(item, tag).text = value
    return ET.tostring(root, encoding="utf-8", xml_declaration=True)


class Handler(http.server.BaseHTTPRequestHandler):
    payloads = {"/" + feed[0] + ".xml": fixture(feed, i) for i, feed in enumerate(FEEDS)}

    def do_GET(self):
        payload = self.payloads.get(self.path)
        if payload is None:
            self.send_error(404)
            return
        self.send_response(200)
        self.send_header("Content-Type", "application/rss+xml")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)


def configure():
    adb("shell", "input", "keyevent", "82")
    adb("shell", "wm", "size", "1080x1920")
    adb("shell", "wm", "density", "420")
    for name in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
        adb("shell", "settings", "put", "global", name, "0")
    adb("shell", "settings", "put", "system", "accelerometer_rotation", "0")
    adb("shell", "settings", "put", "system", "user_rotation", "0")
    adb("shell", "settings", "put", "global", "sysui_demo_allowed", "1")
    for command, *params in [
        ("enter", []),
        ("clock", ["--es", "hhmm", "0941"]),
        ("battery", ["--es", "level", "100", "--es", "plugged", "false"]),
        ("network", ["--es", "wifi", "show", "--es", "level", "4", "--es", "mobile", "hide"]),
        ("notifications", ["--es", "visible", "false"]),
    ]:
        adb("shell", "am", "broadcast", "-a", "com.android.systemui.demo", "--es", "command", command, *(params[0] if params else []))
    adb("install", "-r", "app/build/outputs/apk/debug/app-debug.apk", timeout=120)
    adb("reverse", "tcp:" + str(PORT), "tcp:" + str(PORT))
    adb("shell", "am", "force-stop", PACKAGE)
    adb("shell", "run-as", PACKAGE, "mkdir", "-p", "shared_prefs")
    preferences = ET.Element("map")
    subscriptions = ET.SubElement(preferences, "string", name="subscriptions")
    subscriptions.text = json.dumps([
        {"id": feed_id, "name": name, "category": category, "url": f"http://127.0.0.1:{PORT}/{feed_id}.xml"}
        for feed_id, name, category, _ in FEEDS
    ])
    # The adb shell transports this XML to the app's private directory, not the release build.
    adb("shell", "-T", f"run-as {PACKAGE} sh -c 'cat > shared_prefs/reading.xml'", input=ET.tostring(preferences, encoding="utf-8", xml_declaration=True))
    # Populate the normal feed cache before launch, so the list starts with all feeds
    # rather than jumping as concurrent network refreshes complete.
    adb("shell", "run-as", PACKAGE, "mkdir", "-p", "files/feeds")
    for feed_id, _, _, _ in FEEDS:
        adb("shell", "-T", f"run-as {PACKAGE} sh -c 'cat > files/feeds/{feed_id}.xml'",
            input=Handler.payloads["/" + feed_id + ".xml"])
    adb("shell", "am", "start", "-W", "-n", ACTIVITY)


def hierarchy():
    adb("shell", "uiautomator", "dump", "/sdcard/window.xml", timeout=35)
    raw = adb("shell", "cat", "/sdcard/window.xml")
    (DIAGNOSTICS / "window.xml").write_bytes(raw)
    return ET.fromstring(raw)


def find(label, timeout=75):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        try:
            tree = hierarchy()
            for node in tree.iter("node"):
                if any(label in value for value in (node.get("text", ""), node.get("content-desc", ""))):
                    bounds = tuple(map(int, re.findall(r"\d+", node.get("bounds", ""))))
                    if len(bounds) == 4 and bounds[2] > bounds[0] and bounds[3] > bounds[1]:
                        return bounds
        except (subprocess.SubprocessError, ET.ParseError):
            pass
        time.sleep(1)
    raise RuntimeError(f"Screen element not found: {label}")


def tap(label):
    l, t, r, b = find(label)
    adb("shell", "input", "tap", str((l+r)//2), str((t+b)//2))
    time.sleep(0.7)


def screenshot(name, expectation):
    find(expectation)
    time.sleep(1.0)
    tree = hierarchy()
    if any("Couldn’t refresh" in node.get("text", "") for node in tree.iter("node")):
        raise RuntimeError("Fixture refresh failed; do not capture an error state")
    path = OUTPUT / (name + ".png")
    path.write_bytes(adb("exec-out", "screencap", "-p"))
    with Image.open(path) as image:
        if image.size != (1080, 1920):
            raise RuntimeError(f"Unexpected screenshot dimensions: {image.size}")
        rgb = image.convert("RGB")
    rgb.save(path, format="PNG", optimize=True)
    if path.stat().st_size > 8_000_000:
        raise RuntimeError(f"Screenshot too large: {path}")
    print(f"Captured {path} ({path.stat().st_size} bytes)")


def main():
    OUTPUT.mkdir(exist_ok=True)
    DIAGNOSTICS.mkdir(exist_ok=True)
    server = http.server.ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        wait_boot()
        configure()
        find("Refresh")
        # Return to the top even if the device restored a list position.
        time.sleep(2)
        adb("shell", "input", "swipe", "500", "350", "500", "1600", "350")
        time.sleep(1)
        screenshot("01-article-list", TITLE)
        tap(TITLE)
        screenshot("02-article-reader", "Keep unread")
        tap("Back")
        tap("Feeds")
        screenshot("03-feed-navigation", "Technology")
        tap("Appearance")
        screenshot("04-reading-preferences", "Article text size")
    finally:
        server.shutdown()


if __name__ == "__main__":
    try:
        main()
    except Exception:
        try:
            (DIAGNOSTICS / "last-screen.png").write_bytes(adb("exec-out", "screencap", "-p"))
            (DIAGNOSTICS / "logcat.txt").write_bytes(adb("logcat", "-d", "-t", "500"))
        except (OSError, subprocess.SubprocessError):
            pass
        raise
