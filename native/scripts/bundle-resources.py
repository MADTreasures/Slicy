#!/usr/bin/env python3
"""Collects the data files the slicing engine needs at run time and packs them for the app.

From the "resources" directory of Bambu Studio only these parts are taken:

  * the printer, process and filament profiles of the Bambu Lab printer models, together with
    everything they inherit from or include. By default that is every model of the vendor
    file; --model restricts the bundle to the named model(s)
  * the small data tables in info/, flush/ and filament_mixing/
  * the translations of the setting names and messages
  * from the printer descriptions in printers/, the ids and serial number prefixes under which
    printers of each bundled model show up in the network, as printer_ids.json:
    {"<model>": {"model_ids": [...], "serial_prefixes": [...]}}

Pictures and 3D models of the desktop application (covers, bed models) are left out.

Usage:
    bundle-resources.py <Bambu Studio resources dir> <output dir> [--zip <file>] [--model <name>]...

The output directory gets the file tree (usable as resources directory of the engine, e.g. for
the command line tool). With --zip the tree is also written as a ZIP archive for the app's
assets, and next to it a file "<zip>.version" with a checksum of the contents: the app
unpacks the archive again whenever that checksum changes.
"""
import argparse
import hashlib
import json
import shutil
import sys
import zipfile
from pathlib import Path

LANGUAGES = ["de", "en"]
SECTIONS = ["machine_list", "process_list", "filament_list"]
EXTRA_PROFILE_FILES = ["filament/filament_name_map.json", "filament/support_recommended_params.json"]
DATA_DIRS = ["info", "flush", "filament_mixing"]


def load_json(path: Path):
    with open(path, encoding="utf-8") as handle:
        return json.load(handle)


def names_of(value):
    """'inherits' is a name, 'include' a list of names (sometimes stored as a JSON string)."""
    if value is None or value == "":
        return []
    if isinstance(value, str):
        text = value.strip()
        if text.startswith("["):
            try:
                return [str(item) for item in json.loads(text)]
            except ValueError:
                pass
        return [text]
    return [str(item) for item in value]


def printer_ids(source: Path, vendor_dir: Path, vendor, models):
    """The ids under which printers of each model show up, from the printer descriptions of Bambu Studio.

    A description belongs to a model if it has the model_id of the model's profile, or if no profile has its
    model_id and it carries the model's name (an earlier id of the same printer). Besides the model_id the
    description gives the printer_type (the X1 models announce "3DPrinter-X1..."), the subseries (later
    revisions, e.g. "O1D-V2") and the first three characters of the serial numbers.
    """
    directory = source / "printers"
    if not directory.is_dir():
        raise SystemExit(f"error: {directory} not found")
    descriptions = []
    for path in sorted(directory.glob("*.json")):
        block = load_json(path).get("00.00.00.00")
        if isinstance(block, dict) and block.get("model_id"):
            descriptions.append(block)
    profile_ids = {}
    for entry in vendor["machine_model_list"]:
        profile_ids[entry["name"]] = load_json(vendor_dir / entry["sub_path"]).get("model_id", "")
    known = set(profile_ids.values())

    result = {}
    for model in models:
        own = profile_ids[model]
        ids, prefixes = [own] if own else [], []
        matches = [d for d in descriptions if d["model_id"] == own]
        matches += [d for d in descriptions if d["model_id"] not in known and d.get("display_name") == model]
        for description in matches:
            for value in [description["model_id"], description.get("printer_type", "")] + list(description.get("subseries", [])):
                if value and value not in ids:
                    ids.append(value)
            prefix = description.get("sn_prefix", "")
            if prefix and prefix not in prefixes:
                prefixes.append(prefix)
        if not matches:
            print(f"note: no printer description for {model}", file=sys.stderr)
        result[model] = {"model_ids": ids, "serial_prefixes": prefixes}
    return result


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("resources", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--zip", type=Path)
    parser.add_argument("--model", action="append", help="printer model to include (default: every model of the vendor file)")
    args = parser.parse_args()

    source = args.resources
    vendor_file = source / "profiles" / "BBL.json"
    if not vendor_file.is_file():
        print(f"error: {vendor_file} not found", file=sys.stderr)
        return 1
    vendor = load_json(vendor_file)
    vendor_dir = source / "profiles" / "BBL"

    # every preset of the vendor, by section and name
    presets = {}
    for section in SECTIONS:
        table = {}
        for entry in vendor[section]:
            table[entry["name"]] = (entry["sub_path"], load_json(vendor_dir / entry["sub_path"]))
        presets[section] = table

    def closure(section, start):
        """The given presets plus everything they inherit from or include."""
        table = presets[section]
        keep, todo = set(), list(start)
        while todo:
            name = todo.pop()
            if name in keep:
                continue
            if name not in table:
                raise SystemExit(f"error: {section}: preset '{name}' is referenced but not listed")
            keep.add(name)
            data = table[name][1]
            todo += names_of(data.get("inherits")) + names_of(data.get("include"))
        return keep

    known_models = [entry["name"] for entry in vendor["machine_model_list"]]
    models = args.model or known_models
    for model in models:
        if model not in known_models:
            raise SystemExit(f"error: unknown printer model '{model}' (known: {', '.join(known_models)})")

    machines = {name for name, (_, data) in presets["machine_list"].items() if data.get("printer_model") in models}
    if not machines:
        raise SystemExit("error: no printer presets found for " + ", ".join(models))

    def compatible(section):
        return {
            name
            for name, (_, data) in presets[section].items()
            if machines.intersection(names_of(data.get("compatible_printers")))
        }

    keep = {
        "machine_list": closure("machine_list", machines),
        "process_list": closure("process_list", compatible("process_list")),
        "filament_list": closure("filament_list", compatible("filament_list")),
    }

    # --- write the tree
    out = args.output
    if out.exists():
        shutil.rmtree(out)
    out_vendor = out / "profiles" / "BBL"
    out_vendor.mkdir(parents=True)

    pruned = dict(vendor)
    pruned["machine_model_list"] = [entry for entry in vendor["machine_model_list"] if entry["name"] in models]
    for section in SECTIONS:
        pruned[section] = [entry for entry in vendor[section] if entry["name"] in keep[section]]
    with open(out / "profiles" / "BBL.json", "w", encoding="utf-8") as handle:
        json.dump(pruned, handle, indent=1, ensure_ascii=False)

    def copy(relative, base_in=vendor_dir, base_out=out_vendor):
        target = base_out / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(base_in / relative, target)

    for entry in pruned["machine_model_list"]:
        copy(entry["sub_path"])
    for section in SECTIONS:
        for entry in pruned[section]:
            copy(entry["sub_path"])
    for relative in EXTRA_PROFILE_FILES:
        copy(relative)
    for directory in DATA_DIRS:
        shutil.copytree(source / directory, out / directory)
    ids = printer_ids(source, vendor_dir, vendor, models)
    with open(out / "printer_ids.json", "w", encoding="utf-8") as handle:
        json.dump(ids, handle, indent=1, ensure_ascii=False)
    for language in LANGUAGES:
        copy(Path("i18n") / language / "BambuStudio.mo", source, out)

    files = sorted(path for path in out.rglob("*") if path.is_file())
    digest = hashlib.sha256()
    total = 0
    for path in files:
        data = path.read_bytes()
        total += len(data)
        digest.update(path.relative_to(out).as_posix().encode("utf-8") + b"\0")
        digest.update(hashlib.sha256(data).digest())
    version = digest.hexdigest()[:16]

    print(f"models:    {', '.join(models)}")
    print(f"printers:  {len(machines)} ({len(keep['machine_list'])} files with their bases)")
    print(f"processes: {len(keep['process_list'])} of {len(presets['process_list'])}")
    print(f"filaments: {len(keep['filament_list'])} of {len(presets['filament_list'])}")
    print(f"files:     {len(files)}, {total / 1e6:.1f} MB, version {version}")

    if args.zip:
        args.zip.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(args.zip, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as archive:
            for path in files:
                # fixed time stamps: the same input gives the same archive
                info = zipfile.ZipInfo(path.relative_to(out).as_posix(), date_time=(2020, 1, 1, 0, 0, 0))
                info.compress_type = zipfile.ZIP_DEFLATED
                info.external_attr = 0o644 << 16
                archive.writestr(info, path.read_bytes())
        version_file = args.zip.with_name(args.zip.name + ".version")
        version_file.write_text(version + "\n", encoding="ascii")
        print(f"archive:   {args.zip} ({args.zip.stat().st_size / 1e6:.2f} MB), {version_file.name}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
