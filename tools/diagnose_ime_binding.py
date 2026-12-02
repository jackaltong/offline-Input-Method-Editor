#!/usr/bin/env python3
"""Read-only ADB snapshot: selected/bound IME and host package; no editor text.

Run once in an ordinary app and once with the unexpected keyboard visible.
Requires platform-tools adb on the connected computer. Does not change settings.
"""
import argparse
import datetime
import json
import re
import subprocess


def collect(adb, label):
    def shell(*args):
        result = subprocess.run(adb + ["shell", *args], capture_output=True, text=True, timeout=20)
        if result.returncode:
            raise RuntimeError("ADB failed; check device connection and USB authorization.")
        return result.stdout

    ime = shell("dumpsys", "input_method")
    window = shell("dumpsys", "window", "windows")
    # Whitelist scalar IDs/booleans only. Never output full dumps, EditorInfo,
    # initialSurroundingText, selected text, window titles or logcat.
    ids = {}
    for field in ("mCurMethodId", "mCurId", "mSelectedMethodId",
                  "mInputShown", "mShowRequested", "mImeWindowVis"):
        values = re.findall(r"\b" + field + r"=([A-Za-z0-9_./$:+-]+)", ime)
        if values:
            ids[field] = list(dict.fromkeys(values))
    editor_packages = sorted(set(re.findall(r"\bpackageName=([A-Za-z0-9_.]+)", ime)))
    focus = []
    for line in window.splitlines():
        if "mCurrentFocus=" in line or "mFocusedApp=" in line:
            focus.extend(re.findall(r"\b([A-Za-z][A-Za-z0-9_.]+)/(?:[A-Za-z0-9_.$]+)", line))
    version = shell("dumpsys", "package", "com.hexin.plat.android")
    versions = re.findall(r"\bversionName=([A-Za-z0-9_.+-]+)", version)
    return dict(label=label, captured_at=datetime.datetime.now().astimezone().isoformat(),
                model=shell("getprop", "ro.product.model").strip(),
                android=shell("getprop", "ro.build.version.release").strip(),
                default_input_method=shell("settings", "get", "secure", "default_input_method").strip(),
                enabled_input_methods=shell("settings", "get", "secure", "enabled_input_methods").strip(),
                binding_fields=ids, editor_packages=editor_packages,
                focused_packages=sorted(set(focus)), ths_version=versions,
                note="Field availability varies by Android/OEM; multiple IDs may represent multiple users/displays.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--label", required=True)
    parser.add_argument("--serial", help="Optional ADB device serial; not written to the report")
    parser.add_argument("--output", required=True)
    args = parser.parse_args()
    adb = ["adb"] + (["-s", args.serial] if args.serial else [])
    try:
        report = collect(adb, args.label)
    except (OSError, subprocess.TimeoutExpired, RuntimeError) as error:
        parser.exit(1, f"{error}\n")
    with open(args.output, "w", encoding="utf-8") as stream:
        json.dump(report, stream, ensure_ascii=False, indent=2)
        stream.write("\n")
    print("Saved binding snapshot:", args.output)
