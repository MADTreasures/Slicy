#!/usr/bin/env python3
"""Runs slicy_cli (host) with the given commands and prints a compact view of every scene JSON."""
import json, subprocess, sys
S = '/tmp/claude-0/s/909065034985/scratchpad'
CLI = '/home/user/Slicy/native/.work/build/host/slicy_cli'
RES = '/home/user/Slicy/native/.work/resources'
subprocess.call(['rm', '-rf', S + '/data-host1'])
r = subprocess.run([CLI, '--resources', RES, '--data', S + '/data-host1', '--quiet', '--keep-going'] + sys.argv[1:], capture_output=True, text=True, cwd=S)
print('exit', r.returncode)
text = r.stdout
dec = json.JSONDecoder(); i = 0
while i < len(text):
    j = min([x for x in (text.find('{', i), text.find('[', i)) if x >= 0], default=-1)
    if j < 0: break
    try:
        d, end = dec.raw_decode(text, j); i = end
    except ValueError:
        i = j + 1; continue
    if isinstance(d, dict) and 'objects' in d and isinstance(d['objects'], list):
        print(f"scene: all_inside={d['all_inside']} used={d['filaments_used']} tower={'yes' if d['wipe_tower'] else 'no'}")
        for o in d['objects']:
            print(f"  [{o['index']}] {o['name']} fil={o['filament']} size={[round(x, 2) for x in (o.get('size') or [])]}")
            for inst in o['instances']:
                print(f"      #{inst['index']} offset={[round(x, 2) for x in inst['offset']]} rot={[round(x, 3) for x in inst['rotation']]} scale={[round(x, 3) for x in inst['scale']]} min={[round(x, 2) for x in inst['min']]} max={[round(x, 2) for x in inst['max']]} inside={inst['inside']}")
    else:
        print(json.dumps(d)[:400])
for line in r.stderr.splitlines():
    if line.startswith('error') or '[error]' in line and 'Invalid T command' not in line:
        print('  ERR:', line[:260])
