#!/usr/bin/env bash
# Run as the repository owner on a trusted computer. Never print the bundle.
set -euo pipefail
umask 077
repo=artkashin/ai-walking-guide
dir=${1:?Supply an absolute private backup directory outside the repository}
[[ "$dir" == /* ]]
keytool_bin=$(type -P keytool || true)
if [[ -z "$keytool_bin" && -n "${JAVA_HOME:-}" ]]; then
  java_home=$JAVA_HOME
  if command -v cygpath >/dev/null; then java_home=$(cygpath -u "$java_home"); fi
  for candidate in "$java_home"/bin/keytool{,.exe}; do
    if [[ -x "$candidate" ]]; then keytool_bin=$candidate; break; fi
  done
fi
if [[ -z "$keytool_bin" ]] && command -v cygpath >/dev/null; then
  programs=$(cygpath -u "${PROGRAMFILES:-C:/Program Files}")
  for candidate in "$programs"/{Eclipse\ Adoptium,Java,Microsoft}/jdk-*/bin/keytool.exe \
                   "$programs/Android/Android Studio/jbr/bin/keytool.exe"; do
    if [[ -x "$candidate" ]]; then keytool_bin=$candidate; break; fi
  done
fi
if [[ -z "$keytool_bin" ]]; then
  echo 'Missing keytool. Install JDK 17, then restart Git Bash.' >&2
  echo 'Windows: winget install --id EclipseAdoptium.Temurin.17.JDK -e' >&2
  exit 1
fi
mkdir -p "$dir"
cd "$dir"
if git rev-parse --git-dir >/dev/null 2>&1; then echo 'Choose a directory outside Git.' >&2; exit 1; fi
existing=$(gh secret list --repo "$repo" --json name --jq '.[].name' | tr -d '\r')
if grep -qx GUIDE_SIGNING_BUNDLE <<< "$existing"; then echo 'Signing secret already exists. Refusing to replace it.' >&2; exit 1; fi
if [[ ! -e guide.p12 && ! -e guide.pass ]]; then
  openssl rand -hex 32 | tr -d '\r' > guide.pass
fi
if [[ ! -f guide.pass ]] || ! grep -Eq '^[0-9a-fA-F]{64}$' guide.pass; then
  echo 'Missing or invalid guide.pass. Check your backup. Nothing uploaded.' >&2
  exit 1
fi
# Resume an interrupted first run without replacing the existing password.
if [[ ! -e guide.p12 ]]; then
  "$keytool_bin" -genkeypair -storetype PKCS12 -keystore guide.p12 -alias guide -keyalg RSA -keysize 3072 \
    -validity 12000 -dname 'CN=AI Walking Guide' -storepass:file guide.pass
fi
"$keytool_bin" -list -keystore guide.p12 -alias guide -storepass:file guide.pass
{ printf '%s.' "$(tr -d '\r\n' < guide.pass)"; base64 < guide.p12 | tr -d '\r\n'; } | gh secret set GUIDE_SIGNING_BUNDLE --repo "$repo"
echo 'Keep guide.p12 and guide.pass together in a secure backup.'
