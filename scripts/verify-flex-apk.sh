#!/usr/bin/env bash
# SPDX-License-Identifier: LGPL-2.1-only
# Verify a signed RADE Connect distribution independently of the upstream signer.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
apk="${1:?Pass the signed RADE Connect APK as the first argument}"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$sdk" && -f "$root/local.properties" ]]; then
  sdk="$(sed -n 's/^sdk\.dir=//p' "$root/local.properties" | tr -d '\r')"
fi
if [[ -z "${APKSIGNER:-}" ]]; then
  for signer in "$sdk"/build-tools/*/apksigner; do
    if [[ -x "$signer" ]]; then APKSIGNER="$signer"; fi
  done
fi
tools="$(dirname "${APKSIGNER:?Set ANDROID_HOME or APKSIGNER to locate SDK Build Tools}")"
expected="$(tr -d '[:space:]' < "$root/docs/signing/flex-certificate.sha256")"
report="$("$APKSIGNER" verify --verbose --print-certs "$apk")"
actual="$(sed -nE 's/^(Signer #[0-9]+|V[0-9.]+ Signer):? certificate SHA-256 digest: ([[:xdigit:]]+)$/\2/p' <<< "$report" | tr '[:upper:]' '[:lower:]' | sort -u)"
if [[ ${#expected} -ne 64 || "$actual" != "$expected" ]] || ! grep -qx 'Number of signers: 1' <<< "$report"; then
  echo "Unexpected signing identity for RADE Connect." >&2
  exit 1
fi
for version in 2 3; do
  grep -Eq "^Verified using v$version scheme .*: true$" <<< "$report" || {
    echo "Missing APK signature scheme v$version." >&2
    exit 1
  }
done
badging="$("$tools/aapt2" dump badging "$apk")"
label="RADE Connect"
# The initial release shares this certificate and application ID.
if [[ "$badging" == *"versionCode='10000' versionName='1.0.0'"* ]]; then
  label="RADE Flex"
fi
if [[ "$badging" != "package: name='io.github.rjairam.radeflex' "* ]] ||
    grep -q '^application-debuggable' <<< "$badging" ||
    ! grep -qx "application-label:'$label'" <<< "$badging"; then
  echo "Unexpected app identity or debuggable APK." >&2
  exit 1
fi
echo "Verified $label release package, v2/v3 signatures and signing certificate."
