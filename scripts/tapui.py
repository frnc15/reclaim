#!/usr/bin/env python3
"""Dump the emulator UI tree, find a node whose text contains a phrase, tap its centre."""
import re
import subprocess
import sys
import time

ADB = "/home/franc/.local/share/reclaim-toolchain/android-sdk/platform-tools/adb"


def dump():
    subprocess.run([ADB, "exec-out", "uiautomator", "dump", "/sdcard/ui.xml"],
                   capture_output=True, check=True)
    return subprocess.run([ADB, "shell", "cat", "/sdcard/ui.xml"],
                          capture_output=True, text=True, check=True).stdout


def centre(xml, phrase, clickable_only=True):
    for m in re.finditer(r"<node\b([^>]*)/?>", xml):
        attrs = m.group(1)
        text = re.search(r'text="([^"]*)"', attrs)
        desc = re.search(r'content-desc="([^"]*)"', attrs)
        label = ((text.group(1) if text else "") + " " + (desc.group(1) if desc else "")).strip()
        if phrase.lower() not in label.lower():
            continue
        if clickable_only and 'clickable="true"' not in attrs:
            continue
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', attrs)
        if not b:
            continue
        x1, y1, x2, y2 = map(int, b.groups())
        return (x1 + x2) // 2, (y1 + y2) // 2, label
    return None


def main():
    phrase = sys.argv[1]
    action = sys.argv[2] if len(sys.argv) > 2 else "tap"
    for attempt in range(6):
        xml = dump()
        hit = centre(xml, phrase) or centre(xml, phrase, clickable_only=False)
        if hit:
            x, y, label = hit
            if action == "find":
                print(f"{label} -> {x},{y}")
                return
            subprocess.run([ADB, "shell", "input", "tap", str(x), str(y)], check=True)
            print(f"tapped {label} at {x},{y}")
            time.sleep(1.5)
            return
        time.sleep(1)
    print("NOT FOUND:", phrase)
    print("\n".join(t for t in re.findall(r'text="([^"]+)"', xml))[:4000])
    sys.exit(1)


main()
