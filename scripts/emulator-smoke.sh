#!/usr/bin/env bash
# Destructive only to the selected fresh disposable emulator. NEVER point at physical hardware.
# Requires running API 30 emulator with root-capable Google APIs image and no accounts.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${APK:=$PWD/build/standalone/OfficePanelKiosk-0.2.1.apk}"
SERIAL="${SERIAL:-emulator-5554}"
[[ "$SERIAL" =~ ^emulator-[0-9]+$ ]] || { echo "Refusing non-emulator"; exit 1; }
ad(){ adb -s "$SERIAL" "$@"; }
[[ "$(ad shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]] || { echo "Refusing non-emulator"; exit 1; }
[[ "$(ad shell getprop ro.build.version.sdk | tr -d '\r')" == 30 ]] || { echo "API 30 required"; exit 1; }
ad shell wm size
ad shell wm density
ad install -r "$APK"
ad shell dpm set-device-owner com.officepanel.kiosk/.KioskAdmin
ad root
ad wait-for-device
ad shell am force-stop com.officepanel.kiosk
# Test-only credentials generated for the disposable emulator, never printed.
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"; ad forward --remove tcp:2324 >/dev/null 2>&1 || true; [[ -z "${fixture_pid:-}" ]] || kill "$fixture_pid" 2>/dev/null || true' EXIT
export TEST_TMP="$tmp"
python3 - <<'PY'
import os, secrets, hashlib, base64, xml.etree.ElementTree as ET
p=os.environ['TEST_TMP']
enc=lambda b:base64.urlsafe_b64encode(b).decode().rstrip('=')
salt=secrets.token_bytes(16); token=enc(secrets.token_bytes(32))
open(p+'/token','w').write(token)
root=ET.Element('map')
for n,v in {'url':'http://10.0.2.2:18080/','pin_salt':enc(salt),'pin_hash':enc(hashlib.pbkdf2_hmac('sha256',b'2468',salt,120000,32)),'token':token,'refresh':'04:30'}.items():ET.SubElement(root,'string',name=n).text=v
ET.SubElement(root,'int',name='port',value='2324')
for n,v in {'enabled':'true','desired':'true','managed':'false'}.items():ET.SubElement(root,'boolean',name=n,value=v)
ET.ElementTree(root).write(p+'/prefs.xml',encoding='utf-8',xml_declaration=True)
PY
uid=$(ad shell dumpsys package com.officepanel.kiosk | sed -n 's/.*userId=\([0-9]*\).*/\1/p' | head -1 | tr -d '\r')
[[ "$uid" =~ ^[0-9]+$ ]]
ad push "$tmp/prefs.xml" /data/local/tmp/kiosk-test-prefs.xml >/dev/null
ad shell "mkdir -p /data/user/0/com.officepanel.kiosk/shared_prefs; cp /data/local/tmp/kiosk-test-prefs.xml /data/user/0/com.officepanel.kiosk/shared_prefs/kiosk.xml; chown -R $uid:$uid /data/user/0/com.officepanel.kiosk/shared_prefs; chmod 700 /data/user/0/com.officepanel.kiosk/shared_prefs; chmod 600 /data/user/0/com.officepanel.kiosk/shared_prefs/kiosk.xml; restorecon -RF /data/user/0/com.officepanel.kiosk; rm /data/local/tmp/kiosk-test-prefs.xml"
python3 -u - <<'PY' > "$tmp/fixture.log" 2>&1 &
from http.server import HTTPServer,BaseHTTPRequestHandler
class H(BaseHTTPRequestHandler):
 def do_GET(self):
  if self.path.startswith('/event'):
   print(self.path,flush=True);self.send_response(204);self.end_headers();return
  self.send_response(200);self.send_header('Content-Type','text/html');self.end_headers()
  self.wfile.write(b'''<!doctype html><html><head><meta name="viewport" content="width=device-width"></head><body><h1>Local emulator test page</h1><script>localStorage.count=(Number(localStorage.count)||0)+1;fetch('/event?load='+localStorage.count);document.addEventListener('visibilitychange',()=>fetch('/event?visibility='+document.visibilityState));</script></body></html>''')
HTTPServer(('0.0.0.0',18080),H).serve_forever()
PY
fixture_pid=$!
ad shell dumpsys deviceidle whitelist +com.officepanel.kiosk
ad shell input keyevent KEYCODE_WAKEUP
ad shell wm dismiss-keyguard
ad shell am start -n com.officepanel.kiosk/.MainActivity
ad forward tcp:2324 tcp:2324
TOKEN=$(cat "$tmp/token")
api(){ curl --noproxy '*' -sS --max-time 12 -H "Authorization: Bearer $TOKEN" "$@"; }
base=http://127.0.0.1:2324/api/v1
for i in $(seq 1 30); do if api "$base/status" > "$tmp/status.json" && grep -q screen_on "$tmp/status.json"; then break; fi; sleep 2; done
echo "Initial status:"; cat "$tmp/status.json"; echo
# Open the same PIN-protected UI a person uses. Never print the captured UI hierarchy
# because even the fixture token is sensitive; keep it only in a temporary file.
tap_text(){
    local label="$1" xy
    ad shell uiautomator dump /sdcard/kiosk-test-ui.xml >/dev/null 2>&1 || return 1
    ad pull /sdcard/kiosk-test-ui.xml "$tmp/ui.xml" >/dev/null 2>&1 || return 1
    ad shell rm -f /sdcard/kiosk-test-ui.xml
    xy=$(python3 - "$tmp/ui.xml" "$label" <<'PYUI'
import re, sys, xml.etree.ElementTree as E
for n in E.parse(sys.argv[1]).iter('node'):
 if n.get('text') == sys.argv[2]:
  a=list(map(int,re.findall(r'\d+',n.get('bounds',''))))
  if len(a)==4:print((a[0]+a[2])//2,(a[1]+a[3])//2);break
PYUI
)
    [[ -n "$xy" ]] || return 1
    ad shell input tap $xy
}
open_settings(){
    ad shell 'input tap 1250 30; input tap 1250 30; input tap 1250 30; input tap 1250 30; input tap 1250 30'
    sleep 2
    ad shell input text 2468
    tap_text "Unlock"
    sleep 2
}
find_button(){
    local label="$1"
    for i in $(seq 1 8); do
        if tap_text "$label"; then return 0; fi
        ad shell input swipe 700 680 700 200 350; sleep 1
    done
    return 1
}
if open_settings && find_button "Activate full Device Owner kiosk" && tap_text "Activate"; then
    sleep 2
    echo "Post-activation status:"; api "$base/status"; echo
    ad shell input keyevent KEYCODE_HOME
    ad shell input keyevent KEYCODE_BACK
    ad shell input keyevent KEYCODE_APP_SWITCH
    echo "After navigation key attempt:"; api "$base/status"; echo
else
    echo "WARNING: Could not automate full activation through protected UI. No Lock Task claim."
    ad shell input keyevent KEYCODE_BACK
fi

echo "Unauthorized status: $(curl --noproxy '*' -s -o /dev/null -w '%{http_code}' "$base/status")"
echo "Wrong token status: $(curl --noproxy '*' -s -o /dev/null -w '%{http_code}' -H 'Authorization: Bearer invalid' "$base/status")"
echo "Invalid brightness status: $(api -o /dev/null -w '%{http_code}' -H 'Content-Type: application/json' -d '{"level":101}' "$base/brightness")"
# Network transport is adb forward; emulator network redir is tried separately.
if ad emu redir add tcp:2325:2324 >/dev/null 2>&1; then
 echo "Emulator network redirection status:"; api http://127.0.0.1:2325/api/v1/status || true; echo
fi
echo "Screen OFF:"; api -X POST "$base/screen/off"; echo
sleep 2
ad shell dumpsys power | grep -E 'mWakefulness=|Display Power' | head -6 || true
echo "Screen ON:"; time api -X POST "$base/screen/on"; echo
echo "Status:"; api "$base/status"; echo
echo "Fixture event counts:"; grep -oE '/event\?[^ ]+' "$tmp/fixture.log" | sort | uniq -c || true
# Attempt a forced-idle round trip with screen off; explicit idle state in log.
echo "Forced-idle test"; api -X POST "$base/screen/off"; echo
ad shell dumpsys battery unplug
ad shell dumpsys deviceidle force-idle
ad shell dumpsys deviceidle get deep
echo "Doze GET:"; api "$base/status"; echo
echo "Doze ON:"; time api -X POST "$base/screen/on"; echo
ad shell dumpsys deviceidle unforce
ad shell dumpsys battery reset
echo "After idle:"; api "$base/status"; echo
ad shell dumpsys activity activities | grep -E 'mResumedActivity|mLockTaskModeState' | head -10 || true

# Attempt documented normal release from PIN-protected settings on API 30.
if open_settings && find_button "Release kiosk / Device Owner" && tap_text "Release"; then
    sleep 2
    echo "Policy after release:"
    ad shell dumpsys device_policy | grep -E 'Device Owner|com.officepanel.kiosk' | head -15 || true
    echo "Home after release:"
    ad shell dumpsys activity activities | grep -E 'mResumedActivity|mLockTaskModeState' | head -10 || true
else
    echo "WARNING: Release UI automation unsuccessful. clearDeviceOwnerApp NOT established."
fi

