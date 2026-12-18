#!/usr/bin/env bash
# JAR signature for an Android App Bundle. Never use apksigner on an AAB.
set -euo pipefail
umask 077
bundle=${1:?Unsigned AAB required}
dest=${2:?Output directory required}
expected=${3:?Expected SHA-256 certificate fingerprint required}
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
[[ "${GUIDE_SIGNING_BUNDLE:?Missing signing secret}" == *.* ]]
printf '%s' "${GUIDE_SIGNING_BUNDLE%%.*}" > "$tmp/pass"
printf '%s' "${GUIDE_SIGNING_BUNDLE#*.}" | base64 -d > "$tmp/key.p12"
unset GUIDE_SIGNING_BUNDLE
jarsigner -keystore "$tmp/key.p12" -storetype PKCS12 -storepass:file "$tmp/pass" \
  -signedjar "$tmp/guide.aab" "$bundle" guide
jarsigner -verify -strict -keystore "$tmp/key.p12" -storepass:file "$tmp/pass" "$tmp/guide.aab" guide
fingerprint=$(keytool -J-Duser.language=en -printcert -jarfile "$tmp/guide.aab" | awk '/SHA256:/{print $2}' | tr -d ':' | tr A-F a-f)
[[ "$fingerprint" == "$expected" && "$fingerprint" =~ ^[0-9a-f]{64}$ ]] || { echo 'Unexpected upload certificate' >&2; exit 1; }
mkdir -p "$dest"
mv "$tmp/guide.aab" "$dest/guide.aab"
printf '%s\n' "$fingerprint" > "$dest/CERTIFICATE.txt"
(cd "$dest" && sha256sum guide.aab > SHA256SUMS)
