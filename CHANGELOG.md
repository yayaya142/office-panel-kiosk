# Changelog

## 0.4.0 — 2026-12-26
- Two independent named MQTT tablets, stable scoped identity for fresh installs and legacy ID migration.
- Panel/Photos target with selected installed launcher app, actual verification and unknown reasons. No Device Owner needed for attempted background launch, manual overlay/usage access required.
- Independent wake/lock and mode; defer off-screen mode launch, suppress legacy auto-off outside verified Panel.
- Charger synchronization generation/60-second timeout, retained replay barrier, no stale OFF fallback; remove local refresh schedule.
- Global manual brightness readback, new permissions, updated MQTT contract and physical acceptance plan.
- Signed update and compatibility rollback; host tests only, physical validation pending.


## 0.3.0 — 2026-12-26 — outgoing MQTT control
- Eclipse Paho Java, bounded MQTT worker, authenticated auto HA NSD/manual private host, optional TLS, encrypted AndroidKeyStore credentials, durable device ID.
- HA Discovery (one device / 10 entities), actual-screen/error confirmations, retained target commands and telemetry, transient reload, birth/will availability, reconnect with rediscovery and network transitions.
- HTTP now opt-in read-only diagnostics, including upgrades. HA no longer needs tablet IP. Documented exact MQTT topics and tests using isolated Mosquitto.
- Physical Samsung / HA runtime tests remain not run.

## 0.2.1 — 2026-12-26 — API clarification and login detection
- Add login_required dashboard_state for same-origin top-level HA authorization route; preserve legacy dashboard_loaded semantics, skip automatic daily refresh on login.
- Confirm brightness disk commit before returning HTTP success; preserve state across normal reboot/update where OS allows.
- Document manual_grace_seconds (including startup/charger/retry), boot behavior and Device Admin-only capabilities and constraints.
- Add route/lifecycle/grace regressions and acceptance client first-request ON probe and power checks. Physical SM-T290 tests remain not run.

## 0.2.0 — 2026-12-26 — stability / QOL candidate
- Same package, signing certificate and preference keys; versionCode 2, centralized release version.
- Serialize screen actions with bounded conflict instead of worker backlog; confirm physical OFF; cancel wake pulse promptly; fix duplicate power broadcasts and back off failed auto-off.
- Self-healing API listener, bounded socket queue, absolute read deadline, Host/UTF-8/header validation; prepare replacement port before saving settings.
- Atomic settings commit, PIN hashing/cookie flush off UI thread, idle PIN-protected maintenance session, masked/reveal/copy token, LAN endpoint, slider, optional daily refresh, reload and diagnostics.
- WebView load state machine, stale callback protection, retry now, reconnect only if failed, retry deferred during sleep, hung renderer watchdog (API29+) and crash backoff.
- Shared owner release cleanup, report unconfirmed lock, service-owned screen test; additive status fields and explicit 409 conflicts.
- Expanded JVM + live TCP regression tests; real Android / Samsung acceptance still outstanding.

## 0.1.0 — 2026-12-26 — validation candidate
- Single-dashboard immersive WebView, browser storage, origin allowlist and TLS rejection.
- Device Admin physical-off and foreground wake; Device Owner Lock Task / HOME and protected release.
- Authenticated local v1 HTTP API, bounded parser, private on-link peers, desired and actual state, brightness/reload.
- Persistent receiver, power grace policy, off-screen refresh, renderer recreation and retry backoff.
- English settings, hashed PIN/cooldown, token rotation, permission status, non-sensitive log.
- Gradle project and standalone signed build, optional separately signed emergency recovery variant, JVM and disposable emulator tests.
- Real Samsung and prolonged acceptance tests remain gates.
