#!/usr/bin/env python3
"""Runs slicy_cli with the given arguments, stores stdout/stderr and prints time and peak memory."""
import json, os, resource, subprocess, sys, time
S = '/tmp/claude-0/s/909065034985/scratchpad'
CLI = '/home/user/Slicy/native/.work/build/host/slicy_cli'
RES = os.environ.get('SLICY_RES', '/home/user/Slicy/native/.work/src/BambuStudio/resources')
name = sys.argv[1]
args = sys.argv[2:]
pre = []
while args and args[0].startswith('--'):
    n = 1 if args[0] in ('--quiet', '--keep-going') else 2
    pre += args[:n]; args = args[n:]
t0 = time.time()
with open(f'{S}/out/{name}.out', 'w') as out, open(f'{S}/out/{name}.err', 'w') as err:
    rc = subprocess.call([CLI, '--resources', RES, '--data', f'{S}/data'] + pre + args, stdout=out, stderr=err, cwd=S)
dt = time.time() - t0
rss = resource.getrusage(resource.RUSAGE_CHILDREN).ru_maxrss / 1024
print(f'exit={rc} wall={dt:.1f}s peak_rss={rss:.0f}MB')
for line in open(f'{S}/out/{name}.err'):
    if 'Invalid T command' in line or line.startswith('[') and '%]' in line[:7]:
        continue
    if line.startswith('[') and line.rstrip().endswith('s]'):
        print('  ' + line.rstrip())
    elif ('error' in line.lower() or 'warn' in line.lower()) and 'default-preset' not in line:
        print('  ' + line.rstrip()[:300])
