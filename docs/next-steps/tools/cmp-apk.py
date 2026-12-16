#!/usr/bin/env python3
"""Compares the contents of two APKs entry by entry (CRC and size), apart from the signature."""
import sys, zipfile
a, b = (zipfile.ZipFile(p) for p in sys.argv[1:3])
ea = {i.filename: (i.CRC, i.file_size) for i in a.infolist()}
eb = {i.filename: (i.CRC, i.file_size) for i in b.infolist()}
skip = lambda n: n.startswith("META-INF/") and n.rsplit(".", 1)[-1] in ("SF", "RSA", "MF", "DSA", "EC")
names = sorted(n for n in set(ea) | set(eb) if not skip(n))
same = [n for n in names if ea.get(n) == eb.get(n)]
print(f"{len(names)} entries compared, {len(same)} identical")
for n in names:
    if ea.get(n) != eb.get(n):
        print("  differs:", n, ea.get(n), eb.get(n))
