#!/usr/bin/env python3
"""Reads scene.py output on stdin; per scene prints instance count, inside count, overlapping bbox pairs."""
import sys, re
def flush(insts):
    if not insts: return
    boxes = []
    for l in insts:
        mn = eval(re.search(r'min=(\[[^\]]*\])', l).group(1)); mx = eval(re.search(r'max=(\[[^\]]*\])', l).group(1)); boxes.append((mn, mx))
    ov = 0
    for a in range(len(boxes)):
        for b in range(a + 1, len(boxes)):
            (amn, amx), (bmn, bmx) = boxes[a], boxes[b]
            if amn[0] < bmx[0] - 1e-6 and bmn[0] < amx[0] - 1e-6 and amn[1] < bmx[1] - 1e-6 and bmn[1] < amx[1] - 1e-6: ov += 1
    print('   -> instances', len(insts), 'inside', sum('inside=True' in l for l in insts), 'overlapping pairs', ov,
          '| x', min(b[0][0] for b in boxes), max(b[1][0] for b in boxes), 'y', min(b[0][1] for b in boxes), max(b[1][1] for b in boxes))
insts = []
verbose = '-v' in sys.argv
for l in sys.stdin.read().splitlines():
    if l.strip().startswith('#'):
        insts.append(l)
        if verbose: print(l)
    elif l.strip().startswith('['):
        print(l)
    else:
        flush(insts); insts = []
        print(l[:220])
flush(insts)
