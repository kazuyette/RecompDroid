#!/usr/bin/env python3
"""Animated gallery thumbnail from rendered frames (any game).

Usage: make_thumbnail.py <frame files glob> <out.webp> [frame ms]
Frames: pictures of the attract mode rendered by the game's headless runner (Scud Race: tools/runtime_test,
SCUD_GL=1 SCUD_FROM=4800, every 4th frame up to 5490). Output: 320x240 animated WebP, looping, for
app/src/main/assets/thumbs/<module id>.webp. Thumbnails are pictures of the game: keep them out of any public repo.
"""
import glob, sys
from PIL import Image

files = sorted(glob.glob(sys.argv[1]))
ms = int(sys.argv[3]) if len(sys.argv) > 3 else 69
frames = [Image.open(f).convert("RGB").resize((320, 240), Image.LANCZOS) for f in files]
frames[0].save(sys.argv[2], save_all=True, append_images=frames[1:], duration=ms, loop=0, quality=72, method=6)
print(f"{len(frames)} frames -> {sys.argv[2]}")
