#!/usr/bin/env bash
# Enforce documentation/version synchronization before building a regular APK.
set -euo pipefail
cd "$(dirname "$0")/.."
source version.properties
fail(){ printf 'Release documentation mismatch: %s (expected %s / build %s)\n' "$1" "$versionName" "$versionCode" >&2; exit 1; }
[[ "$(head -n 1 README.md)" == "# Office Panel Kiosk — $versionName" ]] || fail "README.md heading"
grep -Fq "OfficePanelKiosk-$versionName.apk" README.md || fail "README.md APK filename"
grep -Fq "versionCode $versionCode " README.md || fail "README.md installed build description"
[[ "$(grep -m1 '^## ' CHANGELOG.md)" == "## $versionName — "* ]] || fail "CHANGELOG.md newest entry"
[[ "$(head -n 1 docs/DEVICE_SETUP.md)" == "# Device setup — $versionName "* ]] || fail "DEVICE_SETUP.md heading"
[[ "$(head -n 1 docs/TESTING.md)" == "# Testing — $versionName — "* ]] || fail "TESTING.md heading"
[[ "$(head -n 1 docs/RECOVERY.md)" == "# Recovery / rollback — $versionName" ]] || fail "RECOVERY.md heading"
grep -Fq "$versionName is a signed validation candidate (versionCode $versionCode)" docs/RELEASING.md || fail "RELEASING.md release status"
grep -Fq "tag v$versionName, release title $versionName, attach the signed OfficePanelKiosk-$versionName.apk" docs/RELEASING.md || fail "RELEASING.md release tag/asset"
printf 'PASS release documentation matches %s (build %s)\n' "$versionName" "$versionCode"
