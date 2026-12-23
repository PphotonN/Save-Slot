"""Builds the box-art index the app ships with.

    python tools/build_libretro_index.py [work_dir]

Lists every file of each libretro-thumbnails repository the app supports (names only: a blobless
clone fetches no images) and writes assets/libretro-index.bin:

(gzip; not named .gz because the Android packager unpacks those)

    #<system folder>
    <flags><name>        flags: sum of 1 box art, 2 in-game snap, 4 title screen

The app used to ask GitHub for these listings at run time. They are megabytes each and limited to
60 requests an hour, so a search for a console's games timed out and fell back to other systems'
covers. Re-run this to pick up additions to the archive.
"""
import concurrent.futures as cf
import gzip
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
KOTLIN = ROOT / "android/app/src/main/kotlin/com/saveslot/app/data/remote/media/LibretroProvider.kt"
OUT = ROOT / "android/app/src/main/assets/libretro-index.bin"
FOLDERS = {"Named_Boxarts": 1, "Named_Snaps": 2, "Named_Titles": 4}
# Things in the archive that are not a game's retail box.
SKIP = re.compile(r"\[Hack|hack\]|\[b\d*\]|\((Beta|Proto|Demo|Sample|Pirate|Aftermarket)|^(BIOS|Memory Dumps)|"
                  r"^Pokemon-e|-e \(|-e - |-e TCG|^Game Boy Advance Video", re.I)


# Mostly homebrew, demos and arcade ROM variants: only names with box art are worth carrying.
BOXES_ONLY = {"Commodore - 64", "Sinclair - ZX Spectrum", "MAME"}


def listing(system, work):
    repo = system.replace(" ", "_")
    target = work / repo
    git = ["git", "-c", "core.longpaths=true"]
    if not target.exists():
        r = subprocess.run(git + ["clone", "-q", "--depth", "1", "--filter=blob:none", "--no-checkout",
                                  f"https://github.com/libretro-thumbnails/{repo}.git", str(target)],
                           capture_output=True, text=True, env={**os.environ, "GIT_TERMINAL_PROMPT": "0"})
        if r.returncode:
            return system, None, r.stderr.strip()[-160:]
    r = subprocess.run(git + ["-C", str(target), "ls-tree", "-r", "-z", "--name-only", "HEAD"], capture_output=True)
    names = {}
    for path in r.stdout.decode("utf-8", "replace").split("\0"):
        folder, _, name = path.partition("/")
        if folder in FOLDERS and name.lower().endswith(".png") and not SKIP.search(name):
            names[name[:-4]] = names.get(name[:-4], 0) | FOLDERS[folder]
    if system in BOXES_ONLY:
        names = {n: f for n, f in names.items() if f & 1}
    return system, names, ""


def main():
    work = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(tempfile.mkdtemp(prefix="libretro-"))
    work.mkdir(parents=True, exist_ok=True)
    systems = sorted(set(re.findall(r'" to "([^"]+ - [^"]+|DOS|MAME)"', KOTLIN.read_text(encoding="utf-8"))))
    parts, total = [], 0
    with cf.ThreadPoolExecutor(6) as pool:
        for system, names, error in pool.map(lambda s: listing(s, work), systems):
            print(f"{system}: {len(names) if names else 'FAILED ' + error}")
            if names:
                total += len(names)
                parts.append("#" + system + "\n" + "".join(f"{names[n]}{n}\n" for n in sorted(names)))
    with open(OUT, "wb") as raw, gzip.GzipFile(filename="", mode="wb", fileobj=raw, mtime=0, compresslevel=9) as f:
        f.write("".join(parts).encode("utf-8"))
    print(total, "names,", OUT.stat().st_size, "bytes")


main()
