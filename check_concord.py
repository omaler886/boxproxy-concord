#!/usr/bin/env python3
"""Offline integration guard for the BoxProxy fork. Run from the repository root."""
import argparse
import hashlib
from pathlib import Path
import re
import sys
import zipfile

ROOT = Path(__file__).resolve().parent
RUST = ROOT / "native-upstream/boxctl/src"
KOTLIN = ROOT / "app/src/main/java/com/box/app"
FLAVORS = ("concord", "concord-smart")


def require(ok, message):
    if not ok:
        raise ValueError(message)


def code(base, suffix):
    files = sorted(base.rglob("*." + suffix))
    require(files, "missing sources: " + str(base))
    return "\n".join(p.read_text(encoding="utf-8") for p in files)


def audit_package(path, controller):
    with zipfile.ZipFile(path) as apk:
        require(apk.testzip() is None, "invalid APK archive")
        targets = [n for n in apk.namelist() if n.startswith("assets/boxctl/") and n.endswith("/boxctl")]
        require(len(targets) == 1, "missing or ambiguous controller asset")
        for entry in apk.namelist():
            require(not entry.startswith("assets/concord/"), "bundled core: " + entry)
            if entry.startswith("assets/") and entry not in (targets[0], "assets/boxctl/arm64-v8a/boxbpf"):
                with apk.open(entry) as stream:
                    require(stream.read(4) != b"\x7fELF", "unexpected executable: " + entry)
        elf = apk.read(targets[0])
        require(b"box-concord-dns" in elf, "legacy TUN-only controller")
        require(elf[:6] == b"\x7fELF\x02\x01" and elf[18:20] == bytes([183, 0]), "expected ARM64 controller")
        require(elf == controller.read_bytes(), "APK contains a stale or different boxctl")
        dex = [apk.read(n) for n in apk.namelist() if re.fullmatch(r"classes[0-9]*[.]dex", n)]
        for name in FLAVORS:
            require(name.encode() in elf, "missing in native controller: " + name)
            require(any(name.encode() in b for b in dex), "missing in app: " + name)
        print("APK and ARM64 controller match:", hashlib.sha256(elf).hexdigest())


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", type=Path)
    ap.add_argument("--controller", type=Path)
    args = ap.parse_args()
    for theme in ("material", "miuix"):
        screen = KOTLIN / "ui/screen/settings" / theme / f"ProxyConfig{theme.capitalize()}Screen.kt"
        require("val availableModes = RootProxyRunMode.entries" in screen.read_text(encoding="utf-8"),
                f"{theme}: missing five-mode selector")
    app = code(KOTLIN, "kt")
    require("downloadConcord(core)" in app and "installBundledIfMissing" not in app,
            "expected explicit external download only")
    require(bool(args.apk) == bool(args.controller), "supply --apk and --controller together")
    for name, src in [("Android", code(KOTLIN, "kt")), ("boxctl", code(RUST, "rs"))]:
        for core in (*FLAVORS, "meow", "mihomo", "sing-box", "xray"):
            require(chr(34) + core + chr(34) in src, f"{name}: missing core ID {core}")
        print(name, "core ID inventory OK")
    if args.apk:
        audit_package(args.apk, args.controller)
    else:
        print("Source inventory only. APK, device routing and leak checks have NOT been run by this command.")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, zipfile.BadZipFile) as exc:
        sys.exit(str(exc))
