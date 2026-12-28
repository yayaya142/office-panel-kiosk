# Testing — 1.0.2 — 2026-12-28
Validation candidate. Host-only automated tests do not prove physical Android or Home Assistant behavior. No physical tablet or deployed broker was accessed by the maintainer; anonymized operator-reported partial field acceptance is recorded below.

| Check | Environment | Result |
|---|---|---|
| Kotlin compile, APK assemble/sign/verify, same signer as 0.3.0 | Linux, Android SDK 36 | PASS (build/static; not install) |
| Core automated tests (57 groups incl. manual launcher classification, startup countdown, PIN guard and local pause predicate; 50 simulated screen cycles, authentication/HTTP, stable identity, mode/screen independence, charger guard & stale generation) | JVM host | PASS |
| MQTT auth, discovery, retained replay barrier, independent mode/screen, errors, LWT, HA birth, broker restart and changed endpoint, two isolated roots | Real local Mosquitto + JVM mock tablet adapter, no HA | PASS (17 groups, including mock pause and exit with real broker) |
| API30 emulator 1280x800 | Prior environment unable to boot (no /dev/kvm) | NOT TESTED; no emulated Android behavior verified |
| Actual external Photos launch, wake and mode/error telemetry | Android/HA operator report | PARTIAL FIELD PASS; see 1.0.2 acceptance below |
| TLS/mDNS, AndroidKeyStore, update/login preservation, manual permissions, general foreground launch/UsageEvents, brightness and other physical cases | Android/HA | NOT TESTED by maintainer |
| All real tablet checks below | Android 11 test tablet | NOT TESTED (no timings) |

Core tests are not Android screen transitions; MQTT test exercises real transport and broker with synthetic credentials/adapter, not real Wi-Fi or HA. Changed endpoint = 127.0.0.1 -> 127.0.0.2, not DHCP/mDNS. Boot, charger broadcast, Doze and Samsung process survival remain unproven. No claims of 8h or 24h reliability.

Reproduce: `./scripts/test-core.sh` and `./scripts/test-mqtt.sh` (local Mosquitto and synthetic credentials). Build as README. Legacy HTTP acceptance helper was for older HTTP control and should not be used; optional HTTP is now read-only. First run disposable API30 with fake HA, test Android permissions and update from 0.3.0 then signed rollback; do not provision owner. Manual test on real tablet follows only with user approval.

## 0.8.0 HA controls, boot, older wake
- Host tests: adaptive switch actual/desired, strict payload, retained ordering, nonretained/replay-safe Enter, simultaneous Exit priority, boot policy and non-secure keyguard gate; live Mosquitto fixture covers Enter and adaptive state with manual brightness blocked while adaptive. No physical implementation proof.
- Physical required: on both devices verify HA switches, Enter/Exit while paused, active vs paused reboot, HA OFF not forced ON, at least 10 wake cycles, held screen over old timeout, API30/33 background launch and keyguard, update with HA login preserved. Export new logs after any failure.
- Prior OPK-001–012: existing code and regression coverage reviewed; physical PIN/UI/Android permission/HA login/MQTT/updates/Photos and dashboard acceptance still open. No emulator acceleration available in current environment.

## 0.7.3 older tablet wake and timeout
- Regression case: intermittent screen wake failure on Android 11 after successful OFF. Distinguish an active receiver from local pause and physical display timeout.
- Host core: 64 hold eligibility combinations; legacy wake fallback window and API/action matrix. Physical acceptance pending: 10 OFF/ON cycles on each tablet; check logs for fallback/confirmed display; at least 10 minutes on a confirmed mode with HA target ON (longer than previous timeout), then HA OFF and local/HA Exit; verify hold released during maintenance and test, no secure-keyguard bypass, and settings/login unchanged.

## 0.7.2 paused screen test
- Regression case: explicit paused screen test with the required permissions and the receiver active; preserve HA target and pause.

## 0.7.1 wake restore
- Host policy: waits for interactive display, unlock, no maintenance or busy command; retries bounded and cancel on pause. Physical pending: first setup permission checklist and actual wake-to-mode restore, unlock, HA exit then screen wake, and Samsung background delivery.

## 0.7.0 remote exit / receiver continuity / wake / brightness
- Host core: receiver lifetime predicate, nonretained exit, no retry, exit ordering; real local broker regression and discovery.
- Physical pending: Android 13+ wake in both modes, no keyguard bypass, local/HA exit while active or settings open, paused telemetry across reconnect/boot, disabled MQTT, permission cards and automatic brightness; no device behavior claimed.

## 0.6.3 diagnostic attachments
- Physical pending: share a full .txt attachment to a receiving app, verify filename/content and read-only URI grant, save/copy, retention across restart/update, and redaction. Test after Resume kiosk for receiver milestones and HA availability.

## 0.6.2 settings save / MQTT diagnostics
- Host real Mosquitto: isolated probe accepts valid login, rejects invalid credentials, neither publishes availability nor disrupts existing live control client. Existing broker regression groups rerun.
- Physical Android pending: Save on Connections/Display/other tab retains scroll and shows saved time; first setup stays in settings; do not launch requested mode before explicit return. Test while paused, invalid host/port/credentials, auto discovery, successful login, live status and reconnect. Verify copy/share/document-picker exports and persistence after app restarts; inspect redaction before sharing.
- Test login is not proof of topic ACL or actual HA integration.

## 0.6.1 Photos-only setup
- Host: blank URL with selected photo app accepted; neither destination or malformed URL rejected; unavailable mode rejected by policy; choose available mode if previous mode unavailable and retain previous when both configured.
- Android pending: password eye buttons (default masked, reveal/hide, preserve typed content, PIN unlock), fresh setup with Photos only, no WebView/login, save and launch, reopen settings via launcher recovery, reboot, MQTT screen/brightness and invalid Panel/reload commands, add/remove URL while preserving credentials. Verify photo app actually launches and permissions are sufficient.

## 0.6.0 tablet UI, optional PIN and dashboard care
| Scenario | Result |
|---|---|
| Dashboard care eligibility matrix, pixel offset cycle, explicit disconnect sampling and cooldown | PASS host policy (see core-tests.txt) |
| MQTT transport including heartbeat implementation and reconnect paths | Host Mosquitto regression tests; real tablet not tested |
| Fresh PIN-less setup, existing PIN authenticated then removed, re-enable PIN, reopen/boot/upgrade and startup pause | NOT TESTED — Android |
| Landscape navigation, draft retained across tabs, Save and validation jumps, keyboard, controls and touch target layout | NOT TESTED — Android; no device screenshots |
| Pixel shift while idle Panel; inactive Photos, settings, screen off, paused; no page reload | NOT TESTED — Android |
| HA actual frontend connection-state detection, idle recovery, preserve login | NOT TESTED — Android/HA |

## 0.5.4 wireless smoke test
- On 0.5.3, open first setup or PIN-protected settings, choose Check for updates, and install 0.5.4 from the published stable GitHub Release.
- Reopen and verify "App updates — 0.5.4" and "Installed version: 0.5.4 (build 11)". Check again for the current-version message.
- Android runtime, release availability, permission/installation flow and persistence are not verified by the maintainer.

## 0.5.3 first-setup update acceptance
| Scenario | Result |
|---|---|
| Local updater authorization gate: first setup without PIN; existing PIN requires authenticated maintenance; blocked during background/closed settings/pending save (32 combinations) | PASS — JVM pure policy |
| Fresh installation, no HA URL/PIN/MQTT: App updates shown above all configuration fields, check/download/verify current release | NOT TESTED — Android 11 test tablet |
| Unknown-app installation permission, return, install a newer signed APK; reopen directly into still-unconfigured first setup | NOT TESTED — Android 11 test tablet |
| Configured installation: updater only through PIN-unlocked settings; no settings or HA session lost | NOT TESTED — Android 11 test tablet |

## 0.5.2 temporary exit / startup recovery
| Scenario | Result |
|---|---|
| Manual launcher classification, 5-second deadline, PIN phase stops timer, cancellation, persisted-pause control predicate | PASS — JVM pure policy, not Android UI |
| Fresh configured launcher open: offer visible for 5 seconds; wait; start kiosk and service | NOT TESTED — Android 11 test tablet |
| Tap offer before expiry, enter PIN after 5 seconds, incorrect PIN rejected, valid PIN pauses control; cancel returns to kiosk | NOT TESTED — Android 11 test tablet |
| Five taps or hold top-right 2.2s: open PIN; Exit Kiosk returns to Android Home and normal bars, service stops, permissions and login unchanged | NOT TESTED — Android 11 test tablet |
| HA wake/mode switch, screen off/on, boot, notification open: no recovery prompt unless manual launcher | NOT TESTED — Android 11 test tablet |
| Across local pause: no MQTT screen/mode changes including retained commands; reboot while paused; explicit resume reconnects and uses latest retained state | NOT TESTED — Android 11 test tablet/HA |
| Reload, reopen, URL path change (same origin), in-place upgrade, and reboot preserve valid HA login | NOT TESTED — Android 11 test tablet/HA |
| Temporary exit with Android Screen Pinning or explicitly Device Owner-managed HOME | NOT TESTED — do not provision owner for current trial |

Physical field report: 0.5.0 initial HA login worked; previously suggested exit did not work. Actual failure mode (gesture, pinning, or release) was not identified. No device was reset or accessed by the maintainer.

## 0.5.0 updater acceptance
| Check | Result |
|---|---|
| Pure update policy tests (exact release asset, stable tag, digest syntax, size limits, redirect restrictions, identity and build-code checks) | PASS — host JVM; not Android archive parsing |
| APK verification, matching original signer | See test-results/apk-verification-0.5.0.txt — static only |
| Check latest public release, no release and offline/rate-limit behavior | NOT TESTED — Android 11 test tablet |
| Download tampered/wrong APK, signer/package/version rejection on Android | NOT TESTED — Android 11 test tablet |
| Allow unknown apps, deny, cancel installer, then successful install over 0.5.0 preserving MQTT ID, preferences, WebView login and normal launcher | NOT TESTED — Android 11 test tablet |
| MQTT/HA recovery and existing mode after Android package replacement | NOT TESTED — Android 11 test tablet |

Test a later signed update (higher versionCode and a fresh stable tag) on an approved test device before relying on this workflow. No silent updates.

## Android 11 test tablet physical acceptance plan (Device Admin only, resolution 1280x800)
Record device/firmware, APK SHA, date, permission settings, mode/target and actual, command timestamp, actual fresh state and visual screen result. Observe passive MQTT (no polling to wake tablet, no USB during idle). For wake target <=3 seconds from publish to confirmed display; log network delay and visual observation separately. Availability alone does not prove screen changed.

| Scenario / expected result | Result, device |
|---|---|
| Install -r over 0.3.0, login/config/device ID persist; launcher remains original, no second instance on repeated launch | NOT TESTED — Android 11 test tablet |
| Two installations on independent physical devices: distinct stable IDs, names, no accidental cross-talk; IP change doesn't add device; fresh same-key reinstall with recorded recovery ID (disposable test only) | NOT TESTED — Android 11 test tablet + second tablet |
| Panel -> Photos -> Panel while awake: expected foreground actual; neither command changes screen. Screen ON/OFF in both modes; no Panel flash from ON in Photos. Unknown/reason with off, denied Usage Access or locked screen | NOT TESTED — Android 11 test tablet |
| Mode request while off, verify no wake and persisted desired, then ON -> correct mode after unlocked; background and long-idle mode switch | NOT TESTED — Android 11 test tablet |
| Photos: desired OFF then manually wake/use slideshow; no app automatic 120s OFF. Panel: 120s grace and 15s power wake only when desired OFF and synchronized | NOT TESTED — Android 11 test tablet |
| Brightness readback at 0/25/50/100, adaptive enabled, denied write permission; check if Fotoo overrides global setting | NOT TESTED — Android 11 test tablet |
| Screen OFF for 8 continuous hours on battery, first MQTT ON <=3s; both mode transitions after idle | NOT TESTED — Android 11 test tablet |
| Screen OFF for 8 continuous hours on charger, first MQTT ON <=3s, mode transition | NOT TESTED — Android 11 test tablet |
| 50 physical OFF/ON cycles (both modes), count failures, worst response time | NOT TESTED — Android 11 test tablet |
| Charger disconnect/reconnect with retained ON while saved OFF (fresh ON wins); fresh retained OFF locks only after sync; broker unreachable >60s (no stale app lock, error on reconnect); remove retained screen test (guard remains) | NOT TESTED — Android 11 test tablet |
| Wi-Fi off/on, IP change, broker restart, HA restart/birth; offline LWT, auto reconnect, latest retained targets, no duplicated device, no retained reload | NOT TESTED — Android 11 test tablet + actual HA |
| Reboot with desired ON/OFF and each mode, power connected/disconnected; before and after first unlock, MQTT unavailable then restored. Confirm no keyguard bypass | NOT TESTED — Android 11 test tablet |
| WebView login_required, reconnect/reload panel without interrupting Photos, login persistence | NOT TESTED — Android 11 test tablet |
| 24h soak both modes, real switches, CPU/RAM trend (sample at 0/4/8/12/24h), no crash or increasing memory | NOT TESTED — Android 11 test tablet |
| Signed rollback -r without uninstall, remove admin/special access and resume Fotoo, Tasker unaffected | NOT TESTED — Android 11 test tablet |

Stop trial and recover if display cannot be woken, keyguard blocks unattended mode, service disappears, user changes other settings unexpectedly, or unique ID collision. Do not reset or change launcher. If permissions are denied, report failure/unknown; do not automatically grant or use accessibility/root.

## 0.9.0 physical lock-screen acceptance (PARTIAL FIELD CONFIRMATION)
Field testing reported Panel visible over secure lock on Android 11 test tablet; remaining cases below not yet verified.
- Enable an Android PIN and opt in. After first unlock, lock with HA OFF, wake with HA ON; Panel visible but Android still locked. Corner settings request unlock; cancel and verify no settings. Remote Exit returns lock screen, Enter restores.
- Choose multiple images in built-in frame, save and switch HA mode. Confirm slideshow advances and remains visible above lock; revoke image access and verify graceful failure. Historical 0.9.0 expectation: external apps deferred until unlock; 1.0.2 changes this only for compatible external apps.
- Reboot with secure lock; unlock once, verify saved credentials, URI access, mode and pause. Repeat on both Samsung tablets.

## 0.9.1 first-unlock startup (PARTIAL FIELD CONFIRMATION)
Field testing reported startup much better after 0.9.1; exact time and remaining scenarios were not measured.
- With saved HA ON and kiosk active, reboot, enter PIN once and time to visible Panel (do not turn screen off/on a second time). Repeat with delayed Wi-Fi and built-in frame, and on both tablets.
- Confirm no forced wake on saved OFF, no launch while paused/maintenance, no secure unlock bypass, and HA retained OFF/ON still wins.
- Logs record boot broadcast uptime, launch requests and foreground confirmation; separate Android broadcast latency from app restore time.

## 1.0.0 performance and reconnect
- Host real Mosquitto: assert one changed publication per brightness change, one full state after retained replay, full HA birth rediscovery, local event-driven telemetry, capped retry/backoff with network wake, half-open TCP failure detection, broker restart, LWT and all existing command safety. Record mock round-trip timing; not physical wake latency.
- Physical NOT TESTED: compare boot after first PIN unlock, twenty HA screen/brightness/mode changes, overnight MQTT availability, Wi-Fi/broker outage, local Photos startup, lock-screen auth and HA session persistence; check logs and Android battery/CPU.

## 1.0.1 security acceptance
- Host: exhaustive input guard policy and gesture continuation regression; privacy gate synthetic positive/negative cases.
- Physical NOT TESTED: update 1.0.0 with existing saved settings and verify unchanged behavior. With secure Android PIN, enable both lock-screen display and input protection; touch/keyboard/accessibility cannot operate HA when locked; tap opens Android authentication; cancel stays protected; unlock then new tap works. Verify screen wake, MQTT, Photos, settings, session retention and no lock bypass.

## 1.0.2 external Photos acceptance
- Host: exhaustive launch gating, external UsageEvents lifecycle/reason policy, five simulated transitions, Home/other resumed, access denied, error recovery and existing Panel/boot guards. Live broker mock: deferred error clears on independent later confirmation and stays cleared when leaving Photos. Not actual Android UsageEvents timing.
- Partial field acceptance (operator-reported, based on HA history; not independently reproduced). Android secure PIN retained. No raw logs, private timestamps, package identifiers or configuration published.

| Scenario | Result | Evidence / remaining work |
|---|---|---|
| OFF → Photos → ON | PASS, 5/5 | Screen ON and actual Photos within approximately three seconds, including different OFF durations. One cycle manually interrupted only after Photos was confirmed. |
| Deferred mode error | PASS | Transient `mode:screen_off_deferred` cleared to `none` after each wake. |
| Leave Photos | PARTIAL | Actual changed to unknown with screen ON after manual interaction; explicit Home not verified. |
| Panel → Photos while locked | NOT TESTED | Test without dismissing secure keyguard. |
| Brief charger reconnect | PASS | Photos confirmed after short connect/disconnect pulses; sustained charging not tested. |
| Reboot and first PIN unlock | PASS (operator report) | Successful restore reported; no timing measurements. |
| Overnight charging/availability | NOT TESTED | Pending extended soak. |
| Unsupported app, Usage Access revoked, secure settings gate | NOT TESTED | Verify no false Photos and no settings/keyguard bypass. |

A transient screen-off-deferred mode error is expected when a mode command precedes wake; only successful observed mode confirmation should clear it. Preserve existing Panel and secure-lock behavior.
