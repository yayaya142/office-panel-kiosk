# Office Panel Kiosk 0.3.0 — MQTT / Home Assistant contract
Status: validation candidate, not deployment-ready. No real tablet or HA connection performed. MQTT is the application control plane; HA owns automation. HTTP diagnostics are off by default and read-only when explicitly enabled.

## Setup (user/HA agent does this; no HA configuration altered by the app)
1. Use the existing Mosquitto broker in HA, with MQTT integration and default discovery prefix `homeassistant` plus default HA birth message `homeassistant/status = online`. Do not expose the broker to the internet. Create a dedicated least-privilege MQTT account in the broker setup, not an HA long-lived access token. The separate HA agent is responsible for making any authorized broker/HA changes.
2. In the app's PIN-protected settings, enable MQTT, set broker port (1883 default), enter dedicated username + password, save. Leave broker host empty for automatic HA discovery. Both credentials are required on initial setup/change; blank both keeps existing encrypted credentials. The username and password are encrypted together using AES-256-GCM with a random IV and a non-exportable AndroidKeyStore key; ciphertext in app-private preferences, no credentials in logs, API or source. Key invalidation requires reentering both values. Do not share exported app data or diagnostic secrets.
3. Auto mode scans Android NSD `_home-assistant._tcp.` for 5 s, then resolves the selected instance (max 5 s). Only a directly attached private address is accepted in auto mode. Ignores the HTTP port advertised by HA — MQTT port is configured separately. A Wi-Fi multicast lock is held only during scan/resolve. If exactly one HA instance is found it remembers its service name (identity is advisory, not cryptographic). On failure/naming ambiguity use the preferred service-name field or manually enter a trusted private host/IP. No automatic credential spray to multiple services. Discovery reruns on reconnect, resolving changed IP. If HA renames its advertisement, clear/change preferred name intentionally. Manual hostname DNS is resolved again on reconnect; a literal HA IP cannot follow HA IP changes. Auto discovery may fail across VLANs, multicast-blocked Wi-Fi, disabled Zeroconf, or scoped IPv6-only results.
4. Plain MQTT (default 1883) sends credentials and traffic unencrypted on the network. Encryption at rest is not transport security. mDNS announcements are not authenticated. Use only a trusted isolated LAN; if untrusted, enable TLS with a manually entered hostname (e.g. certificate name), proper broker TLS port and a trusted certificate. No insecure TLS option, no self-signed trust bypass. Hostname verification enabled. Private DNS/IP only for manual configuration, no public broker. TLS connection and Android Keystore still need device tests.
5. Verify the protected status shows MQTT online. HA will discover one device automatically under Settings > Devices & services > MQTT. The device ID is random 32 hex chars stored with app data; copied from settings. It survives signed update and reboot, not uninstall/clear/reset. Entity IDs are proposed by HA and can be renamed; rely on device/unique IDs, not hardcoded HA entity IDs. No tablet IP required.

## Exact topics and entities
Let `ID` be the 32-hex device ID; `T = office_panel/ID`. Discovery config per entity: `homeassistant/<component>/office_panel_ID/<key>/config`, QoS 1 retained. Shared device identifiers = `office_panel_ID`; unique IDs = `office_panel_ID_<key>`. Discovery initially publishes 10 entities, 7 requested and 3 diagnostics:
| HA entity (key) | Component | Command topic | state topic | Payload |
|---|---|---|---|---|
| Screen (screen) | switch | T/screen/set | T/screen/state | ON/OFF; None if physical state uncertain |
| Brightness (brightness) | number | T/brightness/set | T/brightness/state | integer 0–100, accepts 40.0, step 1 |
| Reload dashboard (reload) | button | T/reload/set | none | PRESS |
| Battery (battery) | sensor | none | T/battery/state | 0–100 or None |
| Charging (charging) | binary_sensor | none | T/charging/state | ON/OFF |
| Dashboard state (dashboard) | sensor | none | T/dashboard/state | idle/loading/ready/login_required/retrying/unavailable |
| Version (version) | sensor | none | T/version/state | installed app version |
| Desired screen (desired) | sensor | none | T/screen/desired | ON/OFF (accepted local desired) |
| Physical display state (display) | sensor | none | T/display/state | on/off/doze/other |
| Last command error (error) | sensor | none | T/error/state | none, invalid_command, or action:error |

The switch is **not optimistic**. Screen ON only if actual interactive display ON; OFF only when actual noninteractive STATE_OFF; otherwise None (unknown). A successful wake requires foreground dashboard/activity and unlocked keyguard; a wake may leave display ON but command fail, in which case actual switch state ON plus screen:screen_transition_not_confirmed are both reported. Brightness is the accepted per-window setting, not a measured backlight reading; 0 maps to min 1% physical. If no activity, saved brightness applies next time. Charging indicates external power, not battery current. dashboard_state ready is not proof of HA websocket authentication; see API.md.

## Delivery and synchronization
- HA publishes Screen and Brightness command topics with retain=true, QoS 1, as specified by discovery. Retained messages are the latest requested targets, replayed after reconnect. Local accepted desired/brightness persist synchronously; the device also publishes both retained state topics. Device never writes its own command topics, avoiding feedback loops. If broker lacks retained command (fresh broker, purge), local desired/settings remain authoritative until new command. Retained commands already persisted survive ordinary tablet reboot; retained command persistence across Mosquitto restart requires its own persistence configuration (HA agent verifies). Replaying unchanged retained OFF during an existing temporary manual grace leaves grace intact; actual screen and desired still reported separately.
- Reload is QoS 0, retain=false, transient. The subscriber ignores retained replay even if accidentally set on broker. MQTT 3.1.1 does not mark a live publication retained to existing subscribers, so a misconfigured external sender can still cause a single live reload; do not publish retained PRESS; clear stale retained button with zero-length retained message if needed. No queue of missed reloads, manual reload refers to currently running activity. Multiple rapid target updates coalesce to latest per control; reload coalesces to one pending request.
- QoS 1 means at-least-once, not exactly-once; screen/brightness commands are idempotent. While PIN maintenance or existing screen operation conflicts, target writes are retried with latest-value coalescing (no stale historical queue); reload is rejected, not deferred. If permission/OS action fails, publish observed state and error, not optimistic request. Failure retained in error/state until success for same action; examples screen:device_admin_required, screen:screen_transition_not_confirmed, brightness:persistence_failed, reload:reload_in_progress. User may need to correct permissions and retry. No secret/payload exception details. HTTP diagnostics do not mutate anything. HA owns presence/timing; offline delivery not a substitute for HA decision.
- Publish all discovery/config and snapshot on connect and on default HA birth online. Availability topic T/availability = retained online after setup; LWT retained offline at QoS 1 on abrupt client disconnect, graceful stop publishes offline before DISCONNECT. Broker-wide crash can temporarily leave stale retained online (broker cannot run Will while down); reconnect reannounces, don't assume availability means physical response. State changes sampled ~1 s, published on change, after command, and full every 60 s. Error/state and actual observed states immediately after each command attempt (same-state acknowledgments republished).
- MQTT 3.1.1, clean session, in-memory Paho persistence, keepalive 20 s, connect timeout 6 s, action/publish waits bounded. Retry 2,4,8,16,32,60 s capped; new network/config can accelerate; fresh connect resolves endpoint again. No server or push cloud needed. Existing foreground service/wake locks remain. Android background/Doze restrictions still apply; MQTT cannot wake a tablet whose process/network is suspended by Android.
- HTTP GET /api/v1/status retained for optional Bearer-authenticated diagnosis only (read-only; writes return 405 diagnostics_read_only). Both MQTT and HTTP disabled until opt-in on fresh install; upgrading from 0.2.x intentionally disables HTTP if no new flag stored. Do not point HA automation at old HTTP endpoint.

## Example ACL (illustrative, not applied)
For a dedicated account with device ID substituted, grant:
```text
topic read homeassistant/status
topic write homeassistant/+/office_panel_ID/+/config
topic read office_panel/ID/screen/set
topic read office_panel/ID/brightness/set
topic read office_panel/ID/reload/set
topic write office_panel/ID/screen/state
topic write office_panel/ID/screen/desired
topic write office_panel/ID/brightness/state
topic write office_panel/ID/battery/state
topic write office_panel/ID/charging/state
topic write office_panel/ID/dashboard/state
topic write office_panel/ID/version/state
topic write office_panel/ID/display/state
topic write office_panel/ID/error/state
topic write office_panel/ID/availability
```
HA/controller needs appropriate independent access; exact Mosquitto addon ACL mechanism is configuration-dependent. Never use admin credentials. For two devices use separate account and ID. Use the normal discovered switch/number/button services in HA (not HTTP IP). Do not override broker config unless authorized.

## Physical acceptance (separate approval, no test result implied)
Run host tests: `./scripts/test-core.sh`, `./scripts/test-mqtt.sh` (requires Mosquitto and mosquitto_passwd; starts its own local authenticated broker). For real tablet use authorized network client that can publish/subscribe this device's topics (not the app's write-only ACL). Install optional Python client locally: `python3 -m pip install 'paho-mqtt>=2,<3'`. Use trusted broker and a test account:
```bash
python3 scripts/mqtt-acceptance.py BROKER ID --cycles 50 --confirm-screen-control
python3 scripts/mqtt-acceptance.py BROKER ID --long-off-hours 8 --expect-power charging --confirm-screen-control
python3 scripts/mqtt-acceptance.py BROKER ID --long-off-hours 8 --expect-power battery --confirm-screen-control
python3 scripts/mqtt-acceptance.py BROKER ID --probe-on --confirm-screen-control
```
No command polling during the 8h wait; observe telemetry passively. Command latency from controller publish to fresh actual/desired/display confirmation; require <=3 s wake and confirm visually. Power source verified start/end; keep unchanged throughout. If offline the retained ON can be queued; measure full recovery delay separately. Disconnect/reconnect Wi-Fi, change tablet DHCP IP (not HA configuration), change broker IP on disposable test network / controlled physical HA only with separate approval, restart HA MQTT integration/broker, reboot tablet (separate approvals). Record availability, time to reappear, same IDs, last retained desired/brightness, no repeated reload, command success/actual state and login. Test wrong creds / multi-HA / TLS invalid certificate / manual fallback on disposable environment first. No physical SM-T290, HA, encryption/NSD on Android or 8-hour result available yet.

## References
- https://contributors.home-assistant.io/core/internals/instance-discovery/
- https://www.home-assistant.io/integrations/mqtt/
- https://www.home-assistant.io/integrations/switch.mqtt/
- https://www.home-assistant.io/integrations/number.mqtt/
- https://www.home-assistant.io/integrations/button.mqtt/
- https://developer.android.com/develop/connectivity/wifi/use-nsd
- https://developer.android.com/privacy-and-security/keystore
- https://github.com/eclipse-paho/paho.mqtt.java (Paho Java client 1.2.5; official artifact checksum pinned in scripts/mqtt-dependency.sh)
