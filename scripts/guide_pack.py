"""Build a portable guide pack from a folder. Uses only Python's standard library."""
import argparse
import csv
import json
import math
import os
from pathlib import Path
import re
import shutil
import tempfile
from urllib.parse import urlsplit
import uuid
import zipfile

AUDIO = {"mp3", "wav", "flac", "m4a", "aac", "ogg", "opus"}
VIDEO = {"mp4", "webm"}
MIB = 1024 * 1024


def check(ok, message):
    if not ok:
        raise ValueError(message)


def unique_pairs(items):
    result = {}
    for key, value in items:
        check(key not in result, f"Duplicate JSON key: {key}")
        result[key] = value
    return result


def fields(obj, allowed):
    check(isinstance(obj, dict) and not set(obj).difference(allowed.split()), f"Expected fields: {allowed}")


def valid_id(value):
    return str(uuid.UUID(value)) == value


def validate(data):
    fields(data, "format schemaVersion objects")
    check(data["format"] == "ai-walking-guide.pack" and type(data["schemaVersion"]) is int and data["schemaVersion"] == 1, "Unsupported format")
    rows = data["objects"]
    check(isinstance(rows, list) and 1 <= len(rows) <= 500, "Expected 1..500 objects")
    files, keys = set(), set()
    for obj in rows:
        fields(obj, "id location links xrefs locales")
        uid = obj["id"]
        check(valid_id(uid), "Invalid UUID")
        pos = obj.get("location")
        if pos is not None:
            fields(pos, "lat lon")
            for k, limit in (("lat", 90), ("lon", 180)):
                check(type(pos[k]) in (int, float) and math.isfinite(pos[k]) and abs(pos[k]) <= limit, f"Invalid {k} in {uid}")
        for key in ("links", "xrefs"):
            values = obj.get(key)
            check(values is None or isinstance(values, list) and len(values) <= 500, key)
        for link in obj.get("links") or []:
            url = urlsplit(link)
            check(link.startswith("https://") and url.hostname and url.username is None and len(link) <= 2048 and not re.search(r"\s", link), "Invalid URL")
        refs = set(obj.get("xrefs") or []) | {"awg:" + uid}
        for ref in refs:
            check(valid_id(ref[4:]) if ref.startswith("awg:") else re.fullmatch(r"wd:Q[1-9][0-9]{0,17}|wiki:[a-z][a-z0-9-]{0,19}:[1-9][0-9]{0,17}|odensezoo:[a-z0-9-]{1,100}", ref), f"Invalid reference: {ref}")
        check(sum(k.startswith("wd:") for k in refs) <= 1, f"Several Wikidata IDs: {uid}")
        check(not keys.intersection(refs), f"Repeated object: {uid}")
        keys.update(refs)
        locales = obj.get("locales")
        check(locales is None or isinstance(locales, dict), "Invalid locales")
        langs = set()
        for tag, tr in (locales or {}).items():
            check(len(tag) <= 48 and re.fullmatch(r"[a-zA-Z]{2,3}(-[a-zA-Z0-9]{2,8})*", tag) and tag.lower() not in langs, f"Invalid language: {tag}")
            langs.add(tag.lower())
            fields(tr, "title text audio video")
            for key, limit in (("title", 240), ("text", 100000)):
                value = tr.get(key)
                check(value is None or isinstance(value, str) and len(value.encode("utf-16-le")) <= 2 * limit, f"Invalid {key} in {uid}")
            for key, exts in (("audio", AUDIO), ("video", VIDEO)):
                path = tr.get(key)
                if path is None or path == "":
                    continue
                check(re.fullmatch(r"media/[A-Za-z0-9_-]{1,120}[.][a-z0-9]+", path) and path.split(".")[-1] in exts, f"Invalid {key} in {uid}")
                files.add(path)
    check(len(files) <= 1000, "Too many files")
    return files


def attach(root, data, folder):
    # The number is just a lookup key in this particular edition, never an identity.
    by_id = {obj["id"]: obj for obj in data["objects"]}
    with (root / "names.csv").open(encoding="utf-8-sig", newline="") as src:
        codes = {}
        for row in csv.DictReader(src):
            check(row["number"] not in codes, "Duplicate file number")
            codes[row["number"]] = row["id"]
    seen = set()
    for file in sorted(folder.iterdir()):
        ext = file.suffix[1:].lower()
        if not file.is_file() or ext not in AUDIO:
            continue
        match = re.match(r"^([0-9]{3})(?:[-_ .]|$)", file.stem)
        check(match and match[1] in codes, f"Unknown file number: {file.name}")
        uid = codes[match[1]]
        check(uid not in seen, f"Duplicate recording: {file.name}")
        seen.add(uid)
        tr = by_id[uid]["locales"]["ru"]
        name = f"media/{uid}.{ext}"
        dest = root / name
        check(not dest.is_symlink() and dest.resolve().parent == root / "media", "Unsafe media directory")
        check(not tr.get("audio") or tr["audio"] == name, f"Existing recording: {uid}")
        if dest.exists():
            import filecmp
            check(filecmp.cmp(dest, file, shallow=False), f"Conflicting audio: {file.name}")
        else:
            with file.open("rb") as src, dest.open("xb") as dst:
                shutil.copyfileobj(src, dst)
        tr["audio"] = name
    check(seen, "No audio files")
    print(f"Matched {len(seen)} recordings")


def build(folder, output, audio=None):
    root = folder.resolve()
    manifest = root / "manifest.json"
    check(output.resolve() != manifest and output.suffix.lower() == ".zip", "Output must be a ZIP")
    check(not (root / "media").is_symlink(), "Unsafe media directory")
    (root / "media").mkdir(exist_ok=True)
    data = json.loads(manifest.read_text(encoding="utf-8-sig"), object_pairs_hook=unique_pairs)
    changed = False
    for obj in data["objects"]:
        if obj.get("id") in (None, ""):
            obj["id"] = str(uuid.uuid4())
            changed = True
    validate(data)
    if audio:
        attach(root, data, audio)
    files = validate(data)
    payload = (json.dumps(data, ensure_ascii=False, indent=2, allow_nan=False) + "\n").encode()
    check(len(payload) <= 4*MIB, "Manifest exceeds 4 MiB")
    total = 0
    for path in files:
        src = root / path
        check(src.is_file() and not src.is_symlink() and 0 < src.stat().st_size <= 512*MIB, f"Missing or invalid media: {path}")
        total += src.stat().st_size
    check(total <= 1024*MIB, "Media exceed 1 GiB")
    with tempfile.TemporaryDirectory(dir=output.parent) as tmp:
        target = Path(tmp) / "pack.zip"
        with zipfile.ZipFile(target, "w") as archive:
            archive.writestr("manifest.json", payload, zipfile.ZIP_DEFLATED)
            for path in sorted(files):
                archive.write(root / path, path)
        if changed or audio:
            with tempfile.NamedTemporaryFile(dir=root, delete=False) as pending:
                pending.write(payload)
            os.replace(pending.name, manifest)
        os.replace(target, output)
    print(f"{output}: {len(data['objects'])} objects, {len(files)} media")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--audio", type=Path, help="Match 001*.wav etc via names.csv to Russian cards")
    args = parser.parse_args()
    try:
        build(args.folder, args.output, args.audio)
    except (OSError, ValueError, TypeError, KeyError, AttributeError) as error:
        parser.error(str(error))
