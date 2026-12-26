#!/usr/bin/env python3
"""Authorized MQTT physical acceptance client. Only touches broker topics you specify.
Requires Python 3 + paho-mqtt >=2,<3. Does not change HA configuration or use ADB.
"""
import argparse
import datetime
import getpass
import re
import threading
import time
import uuid
import paho.mqtt.client as mqtt

p=argparse.ArgumentParser()
p.add_argument("broker",help="Trusted MQTT broker hostname (not the tablet IP)")
p.add_argument("device_id",help="32-hex device ID copied from protected settings")
p.add_argument("--port",type=int,default=1883)
p.add_argument("--tls",action="store_true")
p.add_argument("--cycles",type=int,default=0)
p.add_argument("--long-off-hours",type=float,default=0)
p.add_argument("--probe-on",action="store_true",help="Publish ON; can use for a post-reboot/network recovery probe")
p.add_argument("--expect-power",choices=["battery","charging"])
p.add_argument("--confirm-screen-control",action="store_true",required=True)
a=p.parse_args()
if not re.fullmatch(r"[a-f0-9]{32}",a.device_id) or not 1<=a.port<=65535 or a.cycles<0 or a.long_off_hours<0:
    p.error("Invalid device ID, port or test duration")
if (a.cycles==0 and a.long_off_hours==0 and not a.probe_on) or (a.probe_on and (a.cycles or a.long_off_hours)):
    p.error("Choose a test: --cycles, --long-off-hours or --probe-on")
root=f"office_panel/{a.device_id}"
condition=threading.Condition()
state={}
connected=False
def on_connect(client,userdata,flags,reason,properties):
    global connected
    with condition:
        connected=not reason.is_failure
        if connected: client.subscribe(root+"/#",qos=1)
        condition.notify_all()
def on_disconnect(client,userdata,flags,reason,properties):
    global connected
    with condition:
        connected=False;condition.notify_all()
def on_message(client,userdata,msg):
    if not msg.topic.startswith(root+"/") or len(msg.payload)>128:return
    name=msg.topic[len(root)+1:]
    if name.endswith("/set"):return
    try:value=msg.payload.decode("utf-8")
    except UnicodeDecodeError:return
    with condition:
        state[name]=(value,0 if msg.retain else time.monotonic());condition.notify_all()
def value(name):return state.get(name,("unknown",0))[0]
def stamp():return datetime.datetime.now(datetime.timezone.utc).isoformat(timespec="seconds")
def wait_for(predicate,timeout):
    end=time.monotonic()+timeout
    with condition:
        while not predicate():
            left=end-time.monotonic()
            if left<=0:return False
            condition.wait(left)
        return True
def power_ok():
    return not a.expect_power or value("charging/state")==("ON" if a.expect_power=="charging" else "OFF")
def command(on):
    expected="ON" if on else "OFF"
    begin=time.monotonic()
    pub=client.publish(root+"/screen/set",expected,qos=1,retain=True)
    if pub.rc!=mqtt.MQTT_ERR_SUCCESS:
        print(stamp(),"FAIL broker not available",flush=True);return False
    def confirmed():
        # Require new state from tablet, not cached retained values.
        return (value("availability")=="online" and value("screen/state")==expected and
                value("screen/desired")==expected and value("display/state")==("on" if on else "off") and
                all(state.get(k,("",0))[1]>=begin for k in ("screen/state","screen/desired","display/state","error/state")) and
                not value("error/state").startswith("screen:") and power_ok())
    ok=wait_for(confirmed,12)
    elapsed=time.monotonic()-begin
    pass_timing=ok and (not on or elapsed<=3)
    with condition:
        print(stamp(),"PASS" if pass_timing else "FAIL",expected,f"{elapsed:.3f}s",f"actual={value('screen/state')}",
            f"desired={value('screen/desired')}",f"display={value('display/state')}",f"battery={value('battery/state')}",
            f"charging={value('charging/state')}",f"dashboard={value('dashboard/state')}",f"error={value('error/state')}",flush=True)
    return pass_timing
client=mqtt.Client(mqtt.CallbackAPIVersion.VERSION2,client_id="opk-accept-"+uuid.uuid4().hex,protocol=mqtt.MQTTv311)
client.username_pw_set(input("Broker test username: "),getpass.getpass("Broker password (not logged): "))
if a.tls:client.tls_set()
client.on_connect=on_connect;client.on_disconnect=on_disconnect;client.on_message=on_message
client.connect(a.broker,a.port,20)
client.loop_start()
ok=False
try:
    if not wait_for(lambda:connected,12):raise SystemExit("Broker login/connection failed")
    if a.probe_on:
        ok=command(True)
    else:
        if not wait_for(lambda:value("availability")=="online" and value("screen/state") in ("ON","OFF") and power_ok(),12):
            raise SystemExit("Tablet unavailable / initial state or power source mismatch")
        ok=True
        for i in range(a.cycles):
            print(f"Cycle {i+1}/{a.cycles}",flush=True)
            if not command(False):ok=False;break
            time.sleep(1)
            if not command(True):ok=False;break
        if ok and a.long_off_hours:
            ok=command(False)
            if ok:
                print("Waiting without commands or polling; keep power source unchanged; MQTT subscription remains passive.",flush=True)
                time.sleep(a.long_off_hours*3600)
                ok=command(True)
finally:
    client.disconnect();client.loop_stop()
    print("Result:", "PASS" if ok else "FAIL",flush=True)
raise SystemExit(0 if ok else 1)
