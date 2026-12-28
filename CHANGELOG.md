# Changelog

## 1.0.2 — 2026-12-28
- Permit bounded launches of the selected external Photos app above keyguard after the first Android unlock; keep Panel, secure keyguard and maintenance rules unchanged.
- Observe external Photos lifecycle events even while locked; never use the desired mode as evidence. Refresh observation on wake/lock transitions; report missing Usage Access explicitly.
- Clear stale recoverable MQTT mode errors on actual confirmation. Build 25; physical acceptance pending.

## 1.0.1 — 2026-12-27
- Optional secure-lock Panel input protection, off by default; tap requests Android authentication without opening settings.
- Clarify MQTT TLS/auto-discovery risks without changing existing connections.
- Anonymize public documentation and add source/APK privacy gate.
- Build 24; Android runtime acceptance pending.

## 1.0.0 — 2026-12-27
- First major release: 10s MQTT keepalive, 1–30s reconnect backoff, fast preferred HA discovery and immediate local-state telemetry.
- Bounded acknowledged QoS 1 batches and delta-only command status; preserve complete initial/HA birth/periodic state, LWT and all entity IDs.
- Defer unnecessary WebView creation in Photos, reduce no-op window updates, faster safe dashboard recovery checks.
- Build 23; 0.9.1 startup improvement field-confirmed; 1.0.0 physical performance acceptance pending.

## 0.9.1 — 2026-12-27
- Faster kiosk after first unlock: launch already-lit own surface on boot broadcast, immediate service restore, independent MQTT connection, bounded ten-attempt startup retries with shorter first retry.
- Preserve secure lock, saved/HA OFF, pause and permissions; add boot elapsed diagnostics.
- Build 22; field testing confirmed 0.9.0 lock-screen display on Android 11 test tablet, reported delayed first boot. Physical startup timing pending.

## 0.9.0 — 2026-12-27
- Optional lock-screen kiosk surface for Panel and built-in local photo slideshow; Android unlock required for settings. Secure device password is not bypassed.
- Read-only selected-image slideshow, 15 seconds per image, existing external app mode preserved (requires unlock).
- Build 21; physical locked display, wake, exit and first unlock acceptance pending.

## 0.8.0 — 2026-12-26
- HA MQTT Discovery: Automatic brightness switch (actual and requested states) and non-retained Enter kiosk button. Exit wins simultaneous commands.
- Boot/package replacement arms kiosk restore on non-owner devices; respect pause, HA OFF, permissions and secure lock.
- Older Android wake: Activity-first plus legacy pulse and one bounded retry; expanded safe diagnostics.
- Review remaining backlog; build 20; physical Samsung/HA acceptance pending.

## 0.7.3 — 2026-12-26
- Legacy Android wake pulse now has one bounded Activity fallback if display stays off; physical confirmation still required.
- Confirmed mode stays awake while active and HA target ON; release on OFF, pause, maintenance, test or service stop. Diagnostic hold and path logs.
- Build 19; physical Samsung wake/timeout acceptance pending.

## 0.7.2 — 2026-12-26
- Explicit local screen test while kiosk paused with receiver running; preserve HA target and local pause; identify missing Device Admin, overlay or receiver individually.
- Build 18, original signer; physical wake acceptance pending.

## 0.7.1 — 2026-12-26
- Clear live permission checklist, green granted/red missing badges, count and direct navigation on Overview, including first setup.
- Active kiosk arms bounded display-mode restoration on screen wake and user-present/unlock; retry confirmation, status and safe logs; respects explicit local/HA pause and maintenance.
- Build 17; original signer; device wake and UI require physical validation.

## 0.7.0 — 2026-12-26
- Keep enabled MQTT receiver online while locally paused; stop normal kiosk actuation, add HA Exit kiosk button and Kiosk paused sensor. Local resume re-syncs; exit is non-retained and not retried.
- Android adaptive brightness setting; manual commands blocked in adaptive mode. Live permission cards with direct Android grant actions.
- Android 13+ blank wake Activity attempts physical screen-on in Panel and Photos; no secure-lock bypass. Physical validation pending.
- Build 16, original signer.

## 0.6.3 — 2026-12-26
- Share diagnostic log file attaches a timestamped UTF-8 text file rather than inline text; private read-only URI grant and bounded attachment cache.
- Retain up to 1,000 events with millisecond timestamps, MQTT probe timings, actual receiver connection stages and safe configuration/permission snapshot. No credentials, addresses, device IDs or MQTT payloads.
- Build 15; original signer; Android attachment delivery requires physical validation.

## 0.6.2 — 2026-12-26
- Saving settings now keeps the selected page and scroll position, reopens the committed draft in maintenance without mode restore, and displays saved time. Explicit Resume kiosk or Return to requested mode leaves settings.
- Connections: status refreshes automatically, distinguishes paused/disabled/not saved/receiver absent, and reports bounded diagnostic codes. Test MQTT connection uses entered or stored credentials via isolated CONNECT/DISCONNECT without publishing/subscribing; Reconnect saved MQTT uses running service only (no silent resume).
- Diagnostics: local 300-event persistent ring with timestamps, safe MQTT errors, save/launch events, copy/share and Android document-picker text export (no credentials, token, URLs or device ID).
- Build 14; original signer. Host tests and static build only; Android UI, log export and live HA acceptance pending.

## 0.6.1 — 2026-12-26
- Photo-only tablet setup: a selected photo application permits a blank HA dashboard URL. At least one valid display destination is required; malformed nonempty URLs are rejected.
- Persist a valid requested mode atomically when settings are saved. Reject Panel/reload commands without a dashboard, report not_configured and avoid creating/reloading a WebView. MQTT/device identity and existing HA cookies remain unchanged.
- Reveal/hide icons for typed MQTT password, PIN creation/confirmation and settings unlock. Passwords masked by default; HA login page unchanged.
- Build 13; same signer. Android physical acceptance pending.

## 0.6.0 — 2026-12-26
- Native tablet settings: persistent navigation for Overview, Display, Connections, Diagnostics, Security, Permissions; grouped cards, switches, labeled fields, fixed Save action. Updates appear in Overview even during first setup.
- Settings PIN optional. Existing PIN retained unless explicitly switched off and saved; remove stored PIN hash/salt and cooldown atomically, without clearing other settings. Fresh setup may omit PIN. Local settings access and startup escape work without PIN when disabled.
- Optional minute-scale pixel shift only for visible idle Panel; Photos untouched. It cannot guarantee burn-in protection. No periodic blind HA refresh.
- Optional dashboard disconnect watchdog: two explicit disconnected samples, idle foreground Panel only, minimum five minutes between automatic reloads; unknown state never reloads. Existing HA credentials/cookies remain; heartbeat republishes MQTT availability once per minute. Existing CPU/Wi-Fi locks and MQTT reconnect retained.
- Build 12, same signing identity. Physical runtime and UI validation pending.

## 0.5.4 — 2026-12-26
- Wireless update smoke-test build: show the 0.5.4 marker in the App updates heading.
- Build 11, original signer; no changes to HA, MQTT, kiosk control or the updater logic.

## 0.5.3 — 2026-12-26
- Show App updates and installed version at the top of first setup, without requiring a dashboard URL, MQTT credentials, PIN creation, or saving settings.
- The first-setup updater is allowed only before a PIN exists, on the current foreground screen, and not during a pending settings save. Configured devices still require authenticated maintenance; explicit Android installer confirmation and all APK identity/checksum checks are unchanged.
- Build 10, original package and signer. No changes to HA dashboard, MQTT or kiosk control. Android updater acceptance pending.

## 0.5.2 — 2026-12-26
- Manual launcher entry presents a 5-second recovery countdown. Open settings before the countdown expires, then authenticate using the kiosk PIN; the countdown stops while the PIN is entered. Automatic HA, service, boot, HOME alias and notification entry do not show the countdown.
- Add non-destructive Exit Kiosk / Android Home and Resume kiosk in protected settings. Local pause persists through restart, stops control/MQTT, preserves target state, credentials, device ID and existing Android privileges; manual launcher reentry can resume after countdown. Normal bars restored in pause/settings.
- Add hidden top-right hold gesture and more forgiving five-tap gesture. Full Device Owner release remains separate; owner-managed HOME is not changed by temporary exit.
- Move Reload dashboard to top of settings and flush existing WebView cookies around teardown/origin changes. No credential reset or dashboard modifications.
- Remove 0.5.1 test marker. Build 9, same app ID and signer. Physical tablet acceptance pending.

## 0.5.1 — 2026-12-26
- Add a visible wireless-update test marker in PIN-protected App updates settings.
- Patch release, build 8, same package and signing identity. No changes to MQTT, HA, or screen control.

## 0.5.0 — 2026-12-26
- PIN-protected App updates section: installed version, Check for updates, verified download, explicit Install update.
- Fixed public GitHub Releases endpoint; stable tags and exact versioned APK name, HTTPS redirects restricted, bounded metadata and APK, mandatory SHA-256 digest, package/version/signing certificate checks, strictly increasing installed build before installer launch.
- APK held in private cache; non-exported read-only content provider grants the Android package installer temporary access. No background download, silent install or new HA/MQTT behavior.
- Android install-unknown-apps permission is optional and manually granted to this app on first in-app install. Original signer retained; code 7 exceeds the prior rollback code 6.
- Host tests and static signing verification only; real Android updater and persistence acceptance pending.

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
- Add route/lifecycle/grace regressions and acceptance client first-request ON probe and power checks. Physical Android 11 test tablet tests remain not run.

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
