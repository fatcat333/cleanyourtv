#!/usr/bin/env python3
"""Push many themes to the launcher at once, for its random whole-theme rotation.

Each theme goes to its own folder under themes/ in the launcher's external files
directory - config.json, wallpaper.jpg when it has one, its wallpapers/ collection
and its CREDITS.md, never screenshots or build scripts - so the APK carries no
wallpaper bytes and one push serves every later rotation. The launcher picks from
those folders in Launcher settings (Random theme: Off, Every Home return, Hourly
or Daily); it skips the default theme, a theme whose config.json does not parse,
and a festival theme whose festival_until has passed, and this tool applies the
same rule so the pool it prints is the pool the TV rotates.

Device-local keys belong in local_overrides.json in the external files root, not
in a theme: they win over whichever theme is in force, key by key, which is how a
device keeps its stock_home_redirect (and any dock or other local key) through
every rotation. This tool never writes or removes that file.

Usage:
  tools/push_themes.py --serial <adb serial>            # every eligible theme
  tools/push_themes.py --serial <adb serial> aurora glass retro
  tools/push_themes.py --dry-run                         # print the pool only

--adb names the adb binary when it is not on PATH, --themes-dir another folder of
theme folders, --today YYYY-MM-DD the date festival_until is judged against.
Exit status: 0 pushed (or a dry run), 1 adb or a push failed, 2 a command line or
theme this tool cannot use, with nothing sent.
"""
import argparse
import datetime
import json
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parent.parent
REMOTE = "/sdcard/Android/data/com.gathin.tvhome/files"
SAFE = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]*\Z")
IMAGE = re.compile(r"[A-Za-z0-9_.-]+\.(jpg|jpeg|png|webp)\Z", re.IGNORECASE)


def eligible(folder, today):
    """(True, '') or (False, why): the launcher's own pool rule, said once here."""
    if not SAFE.match(folder.name) or ".." in folder.name:
        return False, "unsafe folder name"
    if folder.name == "default":
        return False, "the default theme is not rotated into"
    path = folder / "config.json"
    try:
        if path.stat().st_size > 64 * 1024:
            # The launcher ignores a config over 64 KB, so printing it here would promise
            # a pool the TV never rotates.
            return False, "config.json larger than 64 KB"
        config = json.loads(path.read_text(encoding="utf-8-sig"))
    except (OSError, ValueError):
        return False, "config.json missing or not JSON"
    if not isinstance(config, dict):
        return False, "config.json is not a JSON object"
    until = config.get("festival_until")
    if isinstance(until, str) and until.strip():
        try:
            end = datetime.date.fromisoformat(until.strip())
        except ValueError:
            return False, "festival_until cannot be read"
        if today > end:
            return False, "festival_until %s has passed" % until.strip()
    return True, ""


def files_of(folder):
    """The files a theme folder sends, as paths relative to it."""
    out = [Path("config.json")]
    for name in ("wallpaper.jpg", "CREDITS.md"):
        if (folder / name).is_file():
            out.append(Path(name))
    collection = folder / "wallpapers"
    if collection.is_dir():
        for path in sorted(collection.iterdir()):
            if path.is_file() and (IMAGE.match(path.name) or path.name == "captions.txt"):
                out.append(Path("wallpapers") / path.name)
    return out


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("themes", nargs="*", help="theme names (default: every eligible theme)")
    parser.add_argument("--serial", help="adb serial of the TV")
    parser.add_argument("--adb", default="adb", help="adb binary (default: adb on PATH)")
    parser.add_argument("--themes-dir", default=str(ROOT / "themes"))
    parser.add_argument("--today", help="YYYY-MM-DD to judge festival_until against")
    parser.add_argument("--dry-run", action="store_true", help="print the pool, send nothing")
    args = parser.parse_args(argv)
    try:
        today = datetime.date.fromisoformat(args.today) if args.today else datetime.date.today()
    except ValueError:
        print("--today is not YYYY-MM-DD. Nothing was sent to the TV.", file=sys.stderr)
        return 2
    base = Path(args.themes_dir)
    folders = sorted(p for p in base.iterdir() if p.is_dir()) if base.is_dir() else []
    if args.themes:
        wanted = []
        for name in args.themes:
            folder = base / name
            if not folder.is_dir() or folder.parent != base:
                print("no theme folder %s. Nothing was sent to the TV." % name, file=sys.stderr)
                return 2
            wanted.append(folder)
        folders = wanted
    pool, skipped = [], []
    for folder in folders:
        ok, why = eligible(folder, today)
        (pool if ok else skipped).append(folder if ok else "%s (%s)" % (folder.name, why))
    print("pool (%d): %s" % (len(pool), ", ".join(p.name for p in pool)))
    if skipped:
        print("skipped: %s" % "; ".join(skipped))
    if args.dry_run:
        return 0
    if not pool:
        print("no eligible theme. Nothing was sent to the TV.", file=sys.stderr)
        return 2
    if not args.serial:
        print("set --serial to the TV's adb serial. Nothing was sent to the TV.", file=sys.stderr)
        return 2

    def adb(*words):
        return subprocess.run([args.adb, "-s", args.serial, *words],
                              capture_output=True, text=True)

    for folder in pool:
        remote = "%s/themes/%s" % (REMOTE, folder.name)
        made = adb("shell", "mkdir", "-p", remote + "/wallpapers")
        if made.returncode != 0:
            print("adb could not make %s: %s" % (remote, (made.stderr or made.stdout).strip()),
                  file=sys.stderr)
            return 1
        for relative in files_of(folder):
            pushed = adb("push", str(folder / relative), "%s/%s" % (remote, relative.as_posix()))
            if pushed.returncode != 0:
                print("pushing %s/%s failed: %s" % (folder.name, relative,
                      (pushed.stderr or pushed.stdout).strip()), file=sys.stderr)
                return 1
        print("pushed %s" % folder.name)
    print("done: %d themes on the TV; choose a mode in Launcher settings, Random theme." % len(pool))
    return 0


if __name__ == "__main__":
    sys.exit(main())
