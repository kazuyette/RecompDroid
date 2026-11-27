#!/usr/bin/env python3
"""Make a RecompDroid game pack (.rdpack): the single file copied to the phone and opened with "Add a game".

Usage: make_rdpack.py --id scudrace --name "Scud Race" --version 0.1.75 --lib librd_scudrace.so
                      [--thumb thumb.webp] [--system-icon system.png] [--image scud.zip] --out "Scud Race.rdpack"
The game image is stored as is (no extraction). Same layout as written by the kit launcher's
"Generate the Android version" button (see app/src/main/java/org/recompdroid/app/PackManager.kt).
"""
import argparse, os, zipfile

FORMAT, ABI = 1, 2
a = argparse.ArgumentParser()
for k in ("id", "name", "version", "lib", "out"): a.add_argument("--" + k, required=True)
a.add_argument("--thumb"); a.add_argument("--image"); a.add_argument("--system-icon"); a.add_argument("--min-host", help="lowest RecompDroid version the module needs")
o = a.parse_args()
sysname = "system_icon" + (os.path.splitext(o.system_icon)[1] or ".png") if o.system_icon else None
lines = ["[pack]", f"format={FORMAT}", f"id={o.id}", f"name={o.name}", f"version={o.version}", f"abi={ABI}",
         f"lib={os.path.basename(o.lib)}"]
if o.thumb: lines.append("thumb=thumb.webp")
if sysname: lines.append(f"system_icon={sysname}")
if o.min_host: lines.append(f"min_host={o.min_host}")
if o.image: lines.append(f"image={os.path.basename(o.image)}")
with zipfile.ZipFile(o.out, "w", zipfile.ZIP_STORED, allowZip64=True) as z:
    z.writestr("manifest.ini", "\n".join(lines) + "\n")
    z.write(o.lib, os.path.basename(o.lib))
    if o.thumb: z.write(o.thumb, "thumb.webp")
    if sysname: z.write(o.system_icon, sysname)
    if o.image: z.write(o.image, os.path.basename(o.image))
print(o.out, os.path.getsize(o.out) // 1024, "KB")
