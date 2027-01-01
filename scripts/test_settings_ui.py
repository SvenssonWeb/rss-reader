"""Run with python scripts/test_settings_ui.py emulator-5554.

Start from a stable, populated feed list with the drawer closed on an Android
emulator. Use an offline fixture to avoid updates during the comparison.
Requires adb on PATH. No app data is cleared or preferences edited.
"""

import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET


def check_navigation(serial):
    if not re.fullmatch(r"emulator-\d+", serial):
        raise ValueError("Specify an Android emulator serial")

    def device(*args):
        return subprocess.check_output(["adb", "-s", serial, *args], timeout=30)

    def screen(*required):
        for _ in range(4):
            time.sleep(0.6)
            path = "/data/local/tmp/rss-settings-test.xml"
            if b"dumped to" not in device("shell", "uiautomator", "dump", path):
                continue
            root = ET.fromstring(device("exec-out", "cat", path))
            nodes = [n for n in root.iter("node") if n.get("package") == "se.kriko.rssreader"]
            labels = [n.get("text") for n in nodes if n.get("text")]
            if all(label in labels for label in required):
                return nodes, labels
        raise AssertionError(f"Expected RSS Reader controls {required}")

    def tap(nodes, label):
        node = next(n for n in nodes if n.get("text") == label)
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
        device("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))

    nodes, before = screen("Feeds", "Refresh", "Read")
    if "Settings" in before:
        raise AssertionError("Close the drawer first")
    tap(nodes, "Feeds")
    nodes, drawer = screen("Settings", "Starred", "Saved", "Add feed", "New folder")
    tap(nodes, "Settings")
    nodes, settings = screen("Settings", "Appearance", "Reading", "Sort")
    tap(nodes, "Appearance")
    screen("Article text size", "Done")
    device("shell", "input", "keyevent", "BACK")
    nodes, returned = screen("Appearance", "Settings")
    if returned != settings:
        raise AssertionError("Editor did not restore the settings screen")
    device("shell", "input", "keyevent", "BACK")
    nodes, returned = screen("Settings", "Starred", "Saved")
    if returned != drawer:
        raise AssertionError("Settings changed the drawer context")
    tap(nodes, "Feeds")
    _, returned = screen("Feeds", "Refresh", "Read")
    if returned != before:
        raise AssertionError("Feed selection, visible rows or read status changed")
    print("Settings navigation passed")


if __name__ == "__main__":
    check_navigation(sys.argv[1])
