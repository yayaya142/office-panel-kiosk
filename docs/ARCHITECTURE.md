# Architecture — 0.7.3

- MainActivity: singleTask landscape immersive WebView, same package/data/cookie paths, local settings (PIN optional) and notification entry. WebView origin restriction, no TLS bypass, page recovery, login_required detection. MainActivity is not the default launcher in unmanaged mode.
- KioskService: foreground lifecycle, CPU partial and Wi-Fi locks, display polling/broadcasts, connectivity callbacks, status, actual confirmation, screen/mode coordination. Legacy owner support exists but mode launch rejects managed configuration; not part of this trial. No schedule/presence logic.
- Config: SharedPreferences persist desired screen, mode, brightness, name, selected photo package, stable ID. Existing MQTT ID retained; Android-scoped identity for fresh installs. Credentials encrypted using AndroidKeyStore. No Android backup.
- MqttSupervisor / MqttLink: single worker, bounded coalescing queue, Paho MQTT 3.1.1; secure credentials kept out of logs; reconnect/backoff and endpoint rediscovery, subscribe and nonce echo before applying replay; HA birth/discovery/LWT.
- ModePolicy/PowerSync: pure reconcile and auto-off gate; generation-based guard after charger event, timeout retained until next charger/restart.
- ModeObserver/PhotoApps: launcher intent scoped to locally selected app; verify own activity focus and Android UsageEvents for third-party mode, never claim slide content. DeviceBrightness manual global setting permission/readback; window fallback only Panel.
- HTTP ApiRouter/LocalServer: optional authenticated read-only diagnostics on LAN; no remote HTTP commands.

- SettingsScreen: native two-pane layout, Save reconstructs committed settings under the same maintenance session, preserving page and scroll. Diagnostics: shared private 1,000-event safe ring, independent MQTT login-only probe, explicit full text export via Android file picker/clipboard or private read-only attachment URI.
- Photos-only setup requires no WebView or dashboard URL; unavailable Panel and reload requests fail safely.

## Independent targets and actual state
Two persisted independent desired state variables (Panel/Photos and ON/OFF). Brightness separately persisted. Commands verify physical screen within 5s, mode within 4s when interactive; report unknown rather than invent result. Mode while screen off/locked persists and marks pending; launch is deferred until wake/unlock. It never intentionally wakes the screen. Screen ON on API 28–32 uses a bounded legacy wake pulse, then one blank wake Activity fallback when unconfirmed after 1.2s. API 33+ uses the blank wake Activity directly. Both require allowed background launch for the Activity path. OFF lockNow requires Admin. Android secure keyguard prevents unattended visual switch; no bypass. Photo mode actual unknown when screen off, locked, usage access not granted or other activity observed. Panel manual grace only with verified Panel, desired OFF and unblocked power guard. Service hold applies while the confirmed requested mode is lit and HA target ON; Photos apps can still explicitly turn off independently. No daily reload automation, HA handles policy.

On charger connected require a fresh retained screen command after reconnect (nonce marker tested with Mosquitto). While guard active never auto-lock based on saved OFF. At 60s log/report timeout once MQTT available; with missing fresh screen target do not close guard. Fresh valid command may apply even after deadline. The service releases its display hold on pause, OFF, maintenance, test, mode loss and stop; system timeout is not changed. If Android does not wake when power connected, no forced wake from this guard. On normal reconnect replay latest targets, missing ones fall back to locally saved target except guarded screen. Boot only after credential access; force-stop/OS/OEM restrictions may prevent service launch or wake. No promise of long-idle reliability without physical evidence.

## Privacy and limits
LAN broker only, TLS with trusted cert optional; no passwords in logs/UI readback, only masked entry. Usage events read locally, no usage history published. No device management provisioning for this trial. SingleTask plus unchanged package/signing key permits updates without deliberate data loss; verify on Android. MQTT discovery/status exact contract in MQTT.md. HTTP only status.

- Foreground receiver lifetime independent of local pause when MQTT enabled; exit command persists pause and attempts UI exit, local resume re-syncs retained targets. API 33+ blank internal wake activity; permission cards and Android adaptive/manual brightness.

- WakeRestore: bounded per wake/unlock or explicit request; cancel on pause or confirmed target. Permission checklist available before setup and live thereafter.
