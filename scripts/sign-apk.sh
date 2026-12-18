#!/usr/bin/env bash
set -euo pipefail
umask 077
apk=${1:?APK path required}
signer=${APKSIGNER:-"${ANDROID_HOME:?}/build-tools/35.0.0/apksigner"}
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
[[ "${GUIDE_SIGNING_BUNDLE:?}" == *.* ]]
printf '%s' "${GUIDE_SIGNING_BUNDLE%%.*}" > "$tmp/pass"
printf '%s' "${GUIDE_SIGNING_BUNDLE#*.}" | base64 -d > "$tmp/guide.p12"
unset GUIDE_SIGNING_BUNDLE
"$signer" sign --ks "$tmp/guide.p12" --ks-key-alias guide --ks-pass "file:$tmp/pass" \
  --v4-signing-enabled false --out "$tmp/signed.apk" "$apk"
"$signer" verify --print-certs "$tmp/signed.apk" > "$tmp/cert"
grep '^Signer #1 certificate SHA-256 digest:' "$tmp/cert" | tee "$(dirname "$apk")/CERTIFICATE.txt"
mv "$tmp/signed.apk" "$apk"
