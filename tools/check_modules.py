#!/usr/bin/env python3
"""Is RecompDroid up to date with the games? Run it at the start of any RecompDroid session, or whenever.

For every game module (app/src/main/cpp/modules/<id>/CMakeLists.txt) it finds the source files the module is built
from (game project + decomp kit), and compares their newest change with the module delivered in the game's
release/Android/ (librd_<id>.so) and with the .rdpack files there. It does the same for the app itself (host
sources against the newest release/RecompDroid-*.apk) and prints the CHANGELOG's "Unreleased" section: changes
made by other sessions that still wait for a build.

Usage: python tools/check_modules.py [--decomp <decomp folder>]   (default: the "decomp" folder next to recompdroid)
Exit code 1 when something is out of date.
"""
import argparse, glob, os, re, sys, time

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
a = argparse.ArgumentParser()
a.add_argument("--decomp", default=os.path.join(os.path.dirname(ROOT), "decomp"))
o = a.parse_args()
DEC = o.decomp

# gradle property -> folder (as passed by the builds); generated or third-party folders are not checked
DIRS = {
    "SCUD_DIR": "Scud Race", "DT2_DIR": "Daytona USA 2", "LM24_DIR": "Le Mans 24", "VF3_DIR": "Virtua Fighter 3", "VR_DIR": "VirtuaRacing", "HNG64_DIR": "HNG64",
    "SENJIN_DIR": "Senjin Aleste/github/senjin-aleste-native", "KIT_DIR": "_kit",
}
# module id -> game project folder holding release/Android (when it is not the module's main *_DIR)
RELEASE = {"senjin": "Senjin Aleste"}
SRC_EXT = (".c", ".cpp", ".cc", ".h", ".hpp", ".inc")
GENERATED = ("version.h", "version.rc")      # rewritten by gen_version.py after a build: not a source change
SLACK = 300                                  # seconds: a build delivered right after its last edit

def stamp(t):
    return time.strftime("%Y-%m-%d %H:%M", time.localtime(t)) if t else "-"

def module_sources(cm):
    """Source files of a module CMakeLists: explicit paths and GLOBs over the known folders, plus the headers next to them."""
    text = open(cm, encoding="utf-8").read()
    var = {k: os.path.join(DEC, v) for k, v in DIRS.items()}
    for m in re.finditer(r'set\((\w+)\s+"([^"]+)"\)', text):                     # set(S "${SCUD_DIR}/src")
        v = m.group(2)
        for k, p in var.items(): v = v.replace("${%s}" % k, p)
        if "${" not in v: var[m.group(1)] = v
    m = re.search(r'get_filename_component\(KIT_DIR\s+"([^"]+)"', text)
    if m and "KIT_DIR" not in var: var["KIT_DIR"] = os.path.join(DEC, "_kit")
    files, main = set(), None
    for tok in re.findall(r'"?(\$\{\w+\}[^\s")]*)"?', text):
        names = re.findall(r'\$\{(\w+)\}', tok)
        if not names or any(n not in var for n in names): continue                # generated / third-party: skipped
        p = tok
        for n in names: p = p.replace("${%s}" % n, var[n])
        if main is None and names[0] in DIRS and names[0] != "KIT_DIR": main = var[names[0]]
        for f in (glob.glob(p) if any(c in p for c in "*?") else [p]):
            if os.path.isfile(f) and f.endswith(SRC_EXT) and os.path.basename(f) not in GENERATED: files.add(os.path.normpath(f))
    for d in {os.path.dirname(f) for f in files}:                                 # headers beside the sources
        for h in glob.glob(os.path.join(d, "*.h")) + glob.glob(os.path.join(d, "*.hpp")):
            if os.path.basename(h) not in GENERATED: files.add(os.path.normpath(h))
    if main is None:
        for k in DIRS:
            if k != "KIT_DIR" and "${%s}" % k in text: main = var[k]; break
    return sorted(files), main

def newest(paths):
    best = (0, None)
    for p in paths:
        try: t = os.path.getmtime(p)
        except OSError: continue
        if t > best[0]: best = (t, p)
    return best

late = 0
print(f"RecompDroid {open(os.path.join(ROOT, 'VERSION')).read().strip()} - decomp: {DEC}\n")

# 1. the app
host_src = [f for f in glob.glob(os.path.join(ROOT, "app", "src", "main", "**", "*"), recursive=True)
            if os.path.isfile(f) and "/modules/" not in f.replace("\\", "/")]
host_ver = open(os.path.join(ROOT, "VERSION")).read().strip()
hs, hf = newest(host_src + [os.path.join(ROOT, "VERSION")])
apk = newest(glob.glob(os.path.join(ROOT, "release", "RecompDroid-*.apk")))
ok = apk[0] + SLACK >= hs and apk[1] is not None and f"RecompDroid-{host_ver}.apk" in apk[1]
late += not ok
print(f"{'OK ' if ok else 'OLD'} app       sources {stamp(hs)}  apk {stamp(apk[0])} {os.path.basename(apk[1] or '-')}"
      + ("" if ok else f"\n    newer: {os.path.relpath(hf, ROOT)} -> build a new APK"))

# 2. the game modules
for cm in sorted(glob.glob(os.path.join(ROOT, "app", "src", "main", "cpp", "modules", "*", "CMakeLists.txt"))):
    mid = os.path.basename(os.path.dirname(cm))
    files, main = module_sources(cm)
    if not files or not main:
        print(f"?   {mid:<10} sources not found under {DEC}"); continue
    proj = os.path.join(DEC, RELEASE[mid]) if mid in RELEASE else main
    ver = open(os.path.join(main, "VERSION")).read().strip() if os.path.exists(os.path.join(main, "VERSION")) else "?"
    st, sf = newest(files + [cm])
    so = os.path.join(proj, "release", "Android", f"librd_{mid}.so")
    so_t = os.path.getmtime(so) if os.path.exists(so) else 0
    packs = glob.glob(os.path.join(proj, "release", "Android", "*.rdpack"))
    pk_t = min((os.path.getmtime(p) for p in packs), default=0)
    msg = []
    if not so_t: msg.append(f"no module in {os.path.relpath(os.path.dirname(so), DEC)}")
    elif ver != "?" and ver.encode() not in open(so, "rb").read():
        msg.append(f"the module is not version {ver} of the game -> rebuild librd_{mid}.so")
    elif st > so_t + SLACK: msg.append(f"sources newer than the module ({os.path.relpath(sf, DEC)}, {stamp(st)}) -> rebuild librd_{mid}.so")
    if so_t and packs and pk_t < so_t: msg.append("a .rdpack is older than the module -> regenerate it (launcher)")
    late += bool(msg)
    print(f"{'OLD' if msg else 'OK '} {mid:<10} {ver:<8} sources {stamp(st)}  module {stamp(so_t)}  packs {len(packs)}")
    for m in msg: print("    " + m)

# 3. waiting changes
cl = open(os.path.join(ROOT, "CHANGELOG.md"), encoding="utf-8").read()
m = re.search(r"^## Unreleased.*?\n(.*?)(?=^## )", cl, re.S | re.M)
pending = m.group(1).strip() if m else ""
if pending:
    late += 1
    print("\nCHANGELOG, Unreleased (waiting for a build):\n" + pending)
print("\n" + ("Everything is up to date." if not late else "Something is out of date (see above)."))
sys.exit(1 if late else 0)
