#!/usr/bin/env python3
"""LEGACY 0.2.x HTTP acceptance runner (0.3.0 uses scripts/mqtt-acceptance.py).
Authorized LAN acceptance runner; no ADB and no HA modification.
Only execute after the owner has approved physical screen cycling.
Prompts for the token without echo. Reports timing and actual desired/physical status.
"""
import argparse, datetime, getpass, json, time, urllib.request, urllib.error, urllib.parse
p=argparse.ArgumentParser()
p.add_argument("base",help="Tablet base e.g. http://192.168.1.50:2324")
p.add_argument("--cycles",type=int,default=50)
p.add_argument("--off-seconds",type=float,default=1.0)
p.add_argument("--long-off-hours",type=float,default=0)
p.add_argument("--probe-on",action="store_true",help="First request is ON; for approved reboot/Wi-Fi reconnection tests; use --cycles 0")
p.add_argument("--expect-power",choices=["charging","battery"],help="Verify external power state before/after test")
p.add_argument("--confirm-screen-control",action="store_true",required=True)
a=p.parse_args()
if a.cycles<0 or a.off_seconds<0 or a.long_off_hours<0: p.error("Nonnegative values required")
if a.probe_on and (a.cycles or a.long_off_hours): p.error("--probe-on requires --cycles 0 and no long-off test")
parsed=urllib.parse.urlsplit(a.base)
if parsed.scheme!='http' or not parsed.hostname or parsed.username or parsed.password or parsed.query or parsed.fragment or parsed.path not in ('','/'):
    p.error("Use only the tablet's trusted LAN http://host:port address (no path)")
base=a.base.rstrip('/')+'/api/v1'
class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None
# Never follow a redirect or route a local secret through environment proxy settings.
opener=urllib.request.build_opener(urllib.request.ProxyHandler({}),NoRedirect())
token=getpass.getpass("Device API token (not logged): ")
def request(path,method="GET"):
    req=urllib.request.Request(base+path,method=method,headers={"Authorization":"Bearer "+token})
    begin=time.monotonic()
    try:
        with opener.open(req,timeout=12) as r:
            obj=json.loads(r.read()); return r.status,obj,time.monotonic()-begin
    except urllib.error.HTTPError as e:
        try: obj=json.loads(e.read())
        except Exception: obj={}
        return e.code,obj,time.monotonic()-begin
    except Exception as e: return 0,{"error":type(e).__name__},time.monotonic()-begin
def power_ok(data):
    return not a.expect_power or data.get("charging") is (a.expect_power=="charging")
def stamp():
    return datetime.datetime.now(datetime.timezone.utc).isoformat(timespec="seconds")
def command(on):
    code, data, elapsed=request("/screen/"+("on" if on else "off"),"POST")
    good=code==200 and data.get("screen_on") is on and data.get("desired_on") is on and data.get("display_state")==("on" if on else "off") and (not on or elapsed<=3) and power_ok(data)
    print(f"{stamp()} {'PASS' if good else 'FAIL'} {'on' if on else 'off'} {elapsed:.3f}s code={code} actual={data.get('screen_on')} desired={data.get('desired_on')} display={data.get('display_state')} charging={data.get('charging')} battery={data.get('battery_percent')} uptime={data.get('uptime_seconds')} dashboard={data.get('dashboard_state')} error={data.get('error','-')}",flush=True)
    return good
def status():
    code,obj,_=request("/status")
    print(f"{stamp()} Status code={code} actual={obj.get('screen_on')} desired={obj.get('desired_on')} charging={obj.get('charging')} battery={obj.get('battery_percent')} uptime={obj.get('uptime_seconds')} owner={obj.get('device_owner')} admin={obj.get('device_admin')} dashboard={obj.get('dashboard_state')} brightness={obj.get('brightness')}",flush=True)
    return code==200 and isinstance(obj.get("screen_on"),bool) and isinstance(obj.get("desired_on"),bool) and power_ok(obj)
ok=True
try:
    if a.probe_on:
        ok=command(True)
    elif not status():
        ok=False;raise SystemExit("No valid initial status / power source mismatch")
    for i in range(a.cycles):
        print(f"Cycle {i+1}/{a.cycles}",flush=True)
        if not command(False): ok=False;break
        time.sleep(a.off_seconds)
        if not command(True): ok=False;break
    if ok and a.long_off_hours:
        ok=command(False)
        if ok:
            print("Waiting without polling; do not touch tablet.",flush=True)
            time.sleep(a.long_off_hours*3600)
            ok=command(True)
    if not status():ok=False
finally:
    # Don't issue an unexpected extra ON if successful. On failure, leave physical state visible in output.
    print("Result:", "PASS" if ok else "FAIL",flush=True)
raise SystemExit(0 if ok else 1)
