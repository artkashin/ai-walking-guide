#!/usr/bin/env bash
set -euo pipefail
bundle=${1:?AAB required}
tool=${2:?Bundletool jar required}
java -jar "$tool" validate --bundle="$bundle"
java -jar "$tool" dump config --bundle="$bundle" | grep 'PAGE_ALIGNMENT_16K'
java -jar "$tool" dump manifest --bundle="$bundle" --module=base | python3 -c '
import sys, xml.etree.ElementTree as ET
root = ET.parse(sys.stdin).getroot()
a = "{http://schemas.android.com/apk/res/android}"
assert root.get("package") == "com.artkashin.aiwalkingguide"
assert int(root.get(a+"versionCode")) > 5
assert int(root.find("uses-sdk").get(a+"targetSdkVersion")) >= 36
assert root.find("application").get(a+"debuggable", "false") == "false"
print(root.get("package"),root.get(a+"versionName"),root.get(a+"versionCode"))
'
python3 - "$bundle" <<'PY'
import sys, zipfile, subprocess, tempfile
with zipfile.ZipFile(sys.argv[1]) as archive:
    libraries = [f for f in archive.namelist() if f.endswith(".so") and "/lib/" in f and f.split("/")[-2] in ("arm64-v8a","x86_64")]
    assert any("/arm64-v8a/" in f for f in libraries)
    for f in libraries:
        with tempfile.NamedTemporaryFile() as tmp:
            tmp.write(archive.read(f))
            tmp.flush()
            headers = subprocess.check_output(["readelf", "-lW", tmp.name], text=True)
            alignments = [int(line.split()[-1], 16) for line in headers.splitlines() if line.strip().startswith("LOAD ")]
            assert alignments and min(alignments) >= 16384, f
            print("16 KB aligned", f)
PY
