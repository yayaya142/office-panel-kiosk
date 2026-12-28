# MQTT contract — 1.0.2

MQTT is the remote control plane. HA owns all schedules, presence, alarm, guests and charger automation. This app does not change HA. Use an existing private Mosquitto broker. No tablet IP is needed. Leave broker host blank for Android NSD discovery of `_home-assistant._tcp`, which remembers a unique HA service name; specify a private hostname/IP manually when needed. TLS requires a manual hostname and a trusted certificate (no bypass). Port defaults to 1883; plaintext includes credentials on the wire. Do not expose broker/diagnostics to the internet. Use dedicated credentials per tablet and a trusted LAN. Credentials are entered in local settings (PIN if enabled), encrypted with AndroidKeyStore; password field is blank on subsequent opens, never revealed in logs/settings.

## Connection test and diagnostics (0.7.2)
Test MQTT connection checks the entered endpoint and credentials (or saved credentials if both fields blank) with a unique temporary MQTT client. It sends CONNECT/DISCONNECT only: no subscriptions, publishes, device discovery, HA actions, credential storage or resume. Login success is not topic ACL verification. Reconnect saved MQTT triggers the active receiver using committed settings; a paused kiosk stays paused. Status refreshes automatically. Diagnostics exports bounded timestamped logs and safe failure codes such as authentication_failed, broker_resolution_failed, tls_failed, connection_timeout and retained_sync_failed.

## Device identity and migration
One package `com.officepanel.kiosk`, one installed instance per Android user. Name each installation (e.g. Office Panel / Photo Frame). Device name is a label, not ID. On upgrade the existing persisted 32-hex MQTT ID stays unchanged. New installations derive a 32-hex ID from a namespaced SHA-256 digest of Android's app-signing/user/device-scoped ANDROID_ID, falling back to random persisted UUID if unavailable. Stable across usual updates/IP changes and same-key reinstall with unchanged Android ID. OS reset, different user/signature or Android ID change may change ID; an old pre-0.4 random ID will not be derivable after uninstall. Copy MQTT device ID from protected settings before reinstall; import that ID on **first setup only**, before service starts. Keep the two IDs distinct. Do not reuse another tablet's ID. This preserves HA entity unique IDs; a registry display name manually overridden in HA may need manual renaming. Reinstall still loses local settings, credentials and WebView login. No cloud identity.

Let `R = office_panel/<32 lowercase hexadecimal ID>`. Discovery unique ID is `office_panel_<ID>_<key>`; device identifier `office_panel_<ID>`. MQTT client ID is per-device, no IP dependency. Use example values only. Every table topic beginning `R/` expands literally as above.

## Commands (HA -> tablet)
| Topic | Payload (case-sensitive UTF-8) | Retain | QoS |
|---|---|---|---|
| R/mode/set | Panel or Photos | yes | 1 |
| R/screen/set | ON or OFF | yes | 1 |
| R/brightness/auto/set | ON/OFF | yes | 1 |
| R/kiosk/enter | PRESS | no | 0 |
| R/brightness/set | integer 0–100 (also decimal with all-zero fractional part, e.g. 50.0) | yes | 1 |
| R/kiosk/exit | PRESS | **no** | 0 (Discovery); 1 also accepted |
| R/reload/set | PRESS | **no** | 0 (Discovery); 1 also accepted |
| homeassistant/status | online | HA birth convention | HA-controlled |
| R/sync | random 32-hex nonce | **no** | 1 |

Never send a retained exit, reload or sync. Retained exit and reload replay are ignored; MQTT 3.1.1 does not expose publisher retain flag on live delivery, so a live incorrectly retained PRESS can still execute once. Set all three desired targets retained. Invalid commands are rejected without acting; `error/state` = invalid_command. Commands are bounded/coalesced to latest target, not a historical queue. A reload requires existing panel WebView; it may be deferred while screen off, and never launches Panel as a side effect. An accepted reload is not proof the page finished loading; observe dashboard/state.

## State/status (tablet -> HA)
All below published retained QoS 1 on connect, HA birth, changes, and ~60-second full refresh. 1.0.0 sends only changed state after commands, pipelines at most eight QoS 1 publications and waits for each acknowledgment before updating the sent-state cache. The ten-second keepalive and one-to-thirty-second reconnect backoff use the foreground receiver; actual timing depends on Android/network. Known preferred HA discovery stops scanning at the matching service, without caching an IP. Actual state is sampled, not the command echoed. `None` is the literal unknown payload for number/switch/select/binary sensor. On disconnect, availability becomes offline; do not treat stale retained state as live.

| Topic | Payload |
|---|---|
| R/kiosk/paused | ON / OFF (persisted local pause) |
| R/availability | online / offline (offline Last Will, retained QoS 1; graceful disconnect also publishes offline) |
| R/mode/select_state | Panel / Photos / None (HA select actual state) |
| R/mode/state | Panel / Photos / unknown (actual mode sensor) |
| R/mode/desired | Panel / Photos (stored target) |
| R/mode/reason | none / screen_off / keyguard_locked / usage_access_required / usage_events_unavailable / foreground_unverified / other_app_or_settings |
| R/screen/state | ON / OFF / None (interactive + physical display state; ambiguous incl. Doze = None) |
| R/screen/desired | ON / OFF (stored target) |
| R/display/state | on / off / doze / other (Android display observation) |
| R/brightness/auto/state | ON/OFF (actual; None if unavailable) |
| R/brightness/auto/desired | ON/OFF (saved) |
| R/brightness/state | 0–100 integer read back from Android manual global setting; None if not verifiable (permission/adaptive brightness/error) |
| R/battery/state | integer percent 0–100 / None |
| R/charging/state | ON / OFF (external power attached, not charge current) |
| R/dashboard/state | current WebView state, see API.md; includes login_required and not_configured; unavailable when a configured dashboard has no Activity |
| R/version/state | installed app version |
| R/error/state | none or semicolon-separated safe error codes, e.g. screen:device_admin_required; mode:activity_not_confirmed; brightness:write_settings_required; power:mqtt_sync_timeout |

Brightness 0 maps to minimum nonzero setting (not power off); rounding can yield 1% readback. The global setting is **not** a physical light measurement or guarantee that a photo app hasn't overridden it. Panel can use a local window brightness fallback, but the MQTT value is unknown without system-setting access. Choose adaptive or manual brightness in the Display settings. Manual MQTT commands do not override adaptive mode. The photo mode is verified using UsageEvents; it confirms the selected app's reported resumed activity, not slideshow content, nor foreground when the display is off, keyguard is locked or evidence is absent. Panel needs own resumed/focused activity; a PIN/settings or other app is unknown. For unknown inspect mode/reason, not mode/desired. Error codes are sanitized; no URLs/passwords.

## Discovery (tablet publishes; retain yes, QoS 1)
Exact path: `homeassistant/<component>/office_panel_<ID>/<key>/config`. All configs link to R/availability and same device.

| component | key | HA entity | state | command |
|---|---|---|---|---|
| select | mode | Mode (Panel / Photos) | mode/select_state | mode/set |
| sensor | actual_mode | Actual mode | mode/state | — |
| switch | screen | Screen | screen/state | screen/set |
| number | brightness | Brightness (%) | brightness/state | brightness/set |
| switch | auto_brightness | Automatic brightness | brightness/auto/state | brightness/auto/set |
| button | enter | Enter kiosk | — | kiosk/enter |
| button | exit | Exit kiosk | — | kiosk/exit |
| binary_sensor | kiosk_paused | Kiosk paused | kiosk/paused | — |
| button | reload | Reload dashboard | — | reload/set |
| sensor | battery | Battery (%) | battery/state | — |
| binary_sensor | charging | Charging | charging/state | — |
| sensor | dashboard | Dashboard state | dashboard/state | — |
| sensor | version | Version | version/state | — |
| sensor | desired | Desired screen | screen/desired | — |
| sensor | display | Physical display state | display/state | — |
| sensor | error | Last command error | error/state | — |

Names and unique IDs are generated; HA entity IDs depend on registry and prior user names. Select/switch/number are not optimistic. Existing twelve discovery unique IDs preserved, two new entities. Availability is integrated into each entity, not a separate sensor. Rediscovery on HA birth `online`. No HA automations are installed by the app.

## Synchronization and power
On reconnect subscribe to command topics, birth and own sync topic. Publish fresh random marker on own sync topic and wait up to six seconds for its non-retained echo before consuming replayed targets (tested on local Mosquitto; MQTT itself has no universal end-of-retained signal). The broker account needs read AND write on R/sync. On replay, retained command wins over persisted target; missing retained mode/brightness fall back to saved target. For normal reconnect missing retained screen may fall back to saved target, except power guard below. Apply OFF before mode/brightness and ON after, to avoid a mode request waking a dark display. Later commands process independently. OFF uses Device Admin lockNow; ON requests blank wake activity and legacy pulse on API 28–32, blank wake Activity on API 33+ (background launch permission may be required); verify physical result up to 5s, then report actual and error. ON does not directly select Panel. Changes to mode when off/locked save the target and defer launch until interactive and unlocked (unknown + reason), preserving screen independence. When interactive, start target Activity and verify up to 4s; may fail if background launch blocked. An already confirmed target is not relaunched. HA can retry mode after error; no household policy.

On charger connection force new MQTT session and generation; reject old sync/old OFF. Block automatic OFF and wait up to 60 seconds for current screen command. Never use saved OFF on this guarded reconnect, including startup while plugged in. If no correct screen command comes, keep guard blocked; no app-initiated OFF; report power:retained_screen_missing or power:mqtt_sync_timeout once connected. A fresh valid screen command releases guard, even after timeout; timeout error remains visible for that power cycle. Android or external app can still time out/power off itself, and if screen never woke this logic does not force a wake. Charge toggling is HA policy; no app timer performs it. Keep screen awake in Fotoo's own settings, and configure no secure keyguard only if acceptable. No 120-second manual grace/automatic OFF in Photos or unknown mode. In verified Panel only, legacy automatic sleep after locally observed manual interaction (120 seconds), power wake (15 seconds) is gated by desired OFF and synchronization. External-app touch is not monitored. The app no longer has daily reload schedule.

## ACL example (configure yourself; not applied)
For each dedicated tablet account, grant read/write to its own R/# for simplicity, or narrow read to command topics + sync and write to state/availability + sync. Grant read homeassistant/status and write to its exact discovery paths `homeassistant/+/office_panel_<ID>/+/config`. HA account separately reads discovery/state and writes desired commands/birth. Never give one tablet credentials for another's topics. For first-install ACL use copied ID. Avoid wildcard publish rights if possible. If using example ID, replace it with the tablet's actual copied ID.

Example HA actions in YAML (replace placeholder entity IDs):
```yaml
- action: select.select_option
  target:
    entity_id: select.photo_frame_mode
  data:
    option: Photos
- action: switch.turn_on
  target:
    entity_id: switch.photo_frame_screen
```
Mode alone doesn't turn the screen on; command ON explicitly when needed. To observe result subscribe to actual mode, screen and error, with availability. For retained replay tests use isolated broker (see TESTING). No HA changes were made.

## Local pause and emergency exit
Enabled MQTT keeps telemetry and discovery live even when kiosk is paused. Exit kiosk PRESS persists pause before attempting to release UI lock; normal commands are rejected while paused, resume locally or explicit Enter kiosk. Retained EXIT is ignored on replay and never retried. MQTT 3.1.1 does not expose publisher retain flag on live delivery, so always publish with retain=false. Do not treat an online receiver as proof of active kiosk. ACL must allow subscribing to R/kiosk/exit and publishing R/kiosk/paused and the two new discovery configs.

0.7.2: an active kiosk attempts automatic saved-mode restoration on wake and user-present events, with bounded retries; no restore while paused, locked or in maintenance.

0.7.3: existing ON/OFF topics and discovery are unchanged. Older Android ON gets one activity fallback within the existing five-second confirmation window. No new MQTT topic or automatic wake loop; screen hold is released on OFF/Exit.

0.8.0: subscribe to R/kiosk/enter and R/brightness/auto/set, publish auto state/desired, two new discovery configs. Both kiosk buttons must use retain=false and QoS 0; retained replay ignored, no retries. Enter resumes explicitly and re-syncs targets; Exit wins if both arrive in one batch. Adaptive command precedes numeric brightness on replay; manual target never overrides adaptive ON.

## Security maintenance (1.0.1)
Existing MQTT settings are preserved. Prefer TLS with a trusted certificate and matching manual hostname; automatic NSD discovery and plaintext transport do not authenticate the broker. Use a dedicated per-tablet account and topic ACLs; isolate unencrypted MQTT on a trusted network. The optional secure-lock Panel input guard does not affect MQTT commands.

## External Photos over secure keyguard (1.0.2)
A compatible selected external photo app may be launched while locked after first unlock, with existing bounded attempts and background-launch permission. Actual Photos requires lit display and latest UsageEvents RESUMED for the selected package; PAUSED/STOPPED or a different resumed app invalidates the observation. Without Usage Access, report unknown/usage_access_required; without confirmed foreground while locked, unknown/keyguard_locked. Android and the external app control lock-screen visibility; no secure keyguard dismissal, Panel behavior unchanged. A confirmed requested mode clears recoverable mode errors, including deferred screen/lock errors, without clearing unrelated errors.
