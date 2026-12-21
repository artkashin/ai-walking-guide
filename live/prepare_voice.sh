#!/usr/bin/env bash
# Run from the repository root before assembling the personal Live APK.
set -euo pipefail
target=app/src/main/assets/live-ru.zip
hash=961d5ff98a17f4aa6de69864d0aa71fa5bac682301d2b5d17a3f24c5c99a46d4
if echo "$hash  $target" | sha256sum --check --status; then exit 0; fi
temp=$(mktemp)
trap 'rm -f "$temp"' EXIT
curl -fsS --proto '=https' --retry 3 https://alphacephei.com/vosk/models/vosk-model-small-ru-0.22.zip -o "$temp"
echo "$hash  $temp" | sha256sum --check
mv "$temp" "$target"
