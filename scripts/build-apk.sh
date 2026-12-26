#!/usr/bin/env bash
# Standalone reproducible build without Gradle dependency resolution. Requires official Android SDK,
# Kotlin compiler 2.1.20, and JDK 17+. Pass signing credentials via external files/environment.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SDK_ROOT:?Set ANDROID_SDK_ROOT}"
: "${KOTLIN_HOME:?Set KOTLIN_HOME}"
: "${KIOSK_KEYSTORE:?Set KIOSK_KEYSTORE to the external PKCS12 file}"
: "${KIOSK_KEY_PASSWORD_FILE:?Set KIOSK_KEY_PASSWORD_FILE to external password file}"
BT="${ANDROID_BUILD_TOOLS:-$ANDROID_SDK_ROOT/build-tools/36.0.0}"
PL="$ANDROID_SDK_ROOT/platforms/android-36/android.jar"
source version.properties
OUT="$PWD/build/standalone"
MANIFEST=app/src/main/AndroidManifest.xml
EXTRA=()
NAME="OfficePanelKiosk-${versionName}.apk"
if [[ "${RECOVERY:-0}" == 1 ]]; then
    OUT="$PWD/build/recovery"; NAME="OfficePanelKiosk-${versionName}-recovery.apk"
    EXTRA=(recovery/RecoveryActivity.kt)
fi
rm -rf "$OUT"; mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"
sed "s|<manifest |<manifest package=\"com.officepanel.kiosk\" android:versionCode=\"$versionCode\" android:versionName=\"$versionName\" |" "$MANIFEST" > "$OUT/AndroidManifest.xml"
MANIFEST="$OUT/AndroidManifest.xml"
if [[ "${RECOVERY:-0}" == 1 ]]; then
    sed -i 's|</application>|<activity android:name=".RecoveryActivity" android:exported="true"/></application>|' "$MANIFEST"
fi
"$BT/aapt2" compile --dir app/src/main/res -o "$OUT/resources.zip"
"$BT/aapt2" link -I "$PL" --manifest "$MANIFEST" --java "$OUT/gen" -o "$OUT/base.apk" "$OUT/resources.zip"
# R is generated as Java, but its IDs can be consumed by Kotlin via a generated Kotlin object.
python3 - "$OUT/gen/com/officepanel/kiosk/R.java" "$OUT/gen/R.kt" <<'PY'
import re,sys
s=open(sys.argv[1]).read()
out=['package com.officepanel.kiosk','object R {']
for name,block in re.findall(r'public static final class (\w+) \{(.*?)\n  \}',s,re.S):
    out.append('  object '+name+' {')
    for key,val in re.findall(r'public static final int (\w+)=(0x[0-9a-f]+);',block):
        out.append('    const val '+key+' = '+val)
    out.append('  }')
out.append('}')
open(sys.argv[2],'w').write('\n'.join(out))
PY
"$KOTLIN_HOME/bin/kotlinc" app/src/main/java "${EXTRA[@]}" "$OUT/gen/R.kt" -classpath "$PL" -jvm-target 1.8 -d "$OUT/classes"
(cd "$OUT/classes" && zip -qr "$OUT/classes.jar" .)
"$BT/d8" --release --min-api 28 --lib "$PL" --output "$OUT/dex" "$OUT/classes.jar" "$KOTLIN_HOME/lib/kotlin-stdlib.jar"
cp "$OUT/base.apk" "$OUT/unaligned.apk"
(cd "$OUT/dex" && zip -q "$OUT/unaligned.apk" classes*.dex)
"$BT/zipalign" -f -p 4 "$OUT/unaligned.apk" "$OUT/aligned.apk"
"$BT/apksigner" sign --ks "$KIOSK_KEYSTORE" --ks-key-alias officepanel --ks-pass "file:$KIOSK_KEY_PASSWORD_FILE" --out "$OUT/$NAME" "$OUT/aligned.apk"
"$BT/apksigner" verify --verbose --print-certs "$OUT/$NAME"
sha256sum "$OUT/$NAME"
