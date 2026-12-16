#!/usr/bin/env python3
import json, sys
S = '/tmp/claude-0/s/909065034985/scratchpad'
name = sys.argv[1]
objs = [json.loads(l) for l in open(f'{S}/out/{name}.out').read().splitlines() if l.startswith('{')]
for r in objs:
    if 'time_s' in r:
        print('SLICE:', {k: r[k] for k in ('time_s', 'prepare_time_s', 'layers', 'height', 'weight_g', 'length_m', 'filament_changes', 'printable', 'size', 'support_used', 'wipe_tower', 'filament_map')})
        print('  errors:', r['errors']); print('  warnings:', r['warnings'])
        print('  filaments:', [(f['index'], f['preset'], f['color'], f['extruder'], round(f['used_g'], 2)) for f in r['filaments']])
        print('  roles:', [(x['id'], x['name'], round(x['time_s'])) for x in r['roles']])
    elif 'strips' in r:
        print('TOOLPATHS:', r)
    elif 'objects' in r and 'bed' in r:
        print('SCENE: objects', len(r['objects']), 'all_inside', r['all_inside'], 'filaments_used', r['filaments_used'], 'wipe_tower', r['wipe_tower'])
        for o in r['objects']:
            print('   ', o['index'], o['name'], 'size', [round(v, 2) for v in o['size']], 'fil', o['filaments'], 'inst', [(i['inside'], [round(v, 1) for v in i['offset']]) for i in o['instances']])
    else:
        print('OTHER:', json.dumps(r)[:600])
