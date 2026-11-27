#!/usr/bin/env python3
"""Send a .rdpack to RecompDroid over the local network (same as the kit launcher's "Send to the phone").

Usage: send_rdpack.py "Scud Race.rdpack" [--phone 192.168.1.42]
On the phone: RecompDroid > Add a game > Receive from the PC, then accept. Protocol: see PackReceiver.kt.
"""
import argparse, os, socket, sys

PORT = 47820
a = argparse.ArgumentParser()
a.add_argument("pack"); a.add_argument("--phone", help="phone IP address (default: found by broadcast)")
o = a.parse_args()

u = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); u.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1); u.settimeout(0.4)
found = None
for _ in range(8):
    u.sendto(b"RDPACK?\n", (o.phone or "255.255.255.255", PORT))
    try:
        data, (ip, _p) = u.recvfrom(256)
        f = data.decode("utf-8", "replace").split()
        if len(f) >= 2 and f[0] == "RDPACK!": found = (ip, int(f[1]), f[2].replace("_", " ") if len(f) > 2 else ip); break
    except socket.timeout:
        pass
if not found: sys.exit("No phone found: RecompDroid > Add a game > Receive from the PC, same network.")
ip, port, name = found
print("phone:", name, ip)

size = os.path.getsize(o.pack)
title = os.path.splitext(os.path.basename(o.pack))[0]
s = socket.create_connection((ip, port), timeout=10)
r = s.makefile("rb")
line = lambda: r.readline().decode("utf-8", "replace").strip()
s.sendall(f"RDPACK1 {size} {socket.gethostname()}\t{title}\n".encode())
if line() != "ASK": sys.exit("unexpected answer")
print("accept on the phone...")
s.settimeout(180)
ans = line()
if ans != "GO": sys.exit("refused" if ans == "NO" else ans)
done = 0
with open(o.pack, "rb") as f:
    while chunk := f.read(1 << 20):
        s.sendall(chunk); done += len(chunk); print(f"\r{done * 100 // size} %", end="", flush=True)
print()
s.settimeout(300)
print(line())
