#!/usr/bin/env python3
"""Copy the blobs listed in proprietary-files.txt from our own stock extract
(a directory laid out as <partition>/..., e.g. system/system, system_ext, product, vendor,
extracted from your own phone's stock images) into proprietary/ next to this file.
Laptop only; touches nothing on the phone."""
import os, shutil, sys

here = os.path.dirname(os.path.abspath(__file__))
if len(sys.argv) < 2:
    sys.exit("usage: extract-files.py <path to extracted stock partitions>")
src_root = os.path.expanduser(sys.argv[1])
dst_root = os.path.join(here, "proprietary")

def stock_path(rel):
    # The extract keeps the system partition at system/system/...
    if rel.startswith("system/"):
        return os.path.join(src_root, "system", rel)
    return os.path.join(src_root, rel)

missing = 0
with open(os.path.join(here, "proprietary-files.txt")) as f:
    lines = f.readlines()
for line in lines:
    rel = line.split("#")[0].strip()
    if not rel:
        continue
    src = os.path.realpath(stock_path(rel))
    dst = os.path.join(dst_root, rel)
    if not os.path.isfile(src):
        print("MISSING", rel); missing += 1; continue
    os.makedirs(os.path.dirname(dst), exist_ok=True)
    shutil.copyfile(src, dst)
    print("ok", rel)
sys.exit(1 if missing else 0)
