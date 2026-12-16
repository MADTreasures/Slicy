import json, sys

def shape(v, depth, maxdepth, indent=""):
    if isinstance(v, dict):
        for k, x in v.items():
            if isinstance(x, (dict, list)) and depth < maxdepth:
                print(f"{indent}{k}: {'{' if isinstance(x, dict) else '['}")
                shape(x, depth + 1, maxdepth, indent + "  ")
            else:
                s = json.dumps(x)
                print(f"{indent}{k}: {s[:110]}")
    elif isinstance(v, list):
        for i, x in enumerate(v[:2]):
            if isinstance(x, (dict, list)) and depth < maxdepth:
                print(f"{indent}[{i}]")
                shape(x, depth + 1, maxdepth, indent + "  ")
            else:
                print(f"{indent}[{i}] {json.dumps(x)[:110]}")
        if len(v) > 2:
            print(f"{indent}... {len(v)} items")

data = json.load(open(sys.argv[1]))
shape(data, 0, int(sys.argv[2]) if len(sys.argv) > 2 else 4)
