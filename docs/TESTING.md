# Testing — 0.4.0 — 2026-12-26
Validation candidate. No physical tablet, HA instance, user's broker, install, reset, accounts or permissions touched. Host-only tests below; no real Android runtime evidence. See test-results/ logs.

| Check | Environment | Result |
|---|---|---|
| Kotlin compile, APK assemble/sign/verify, same signer as 0.3.0 | Linux, Android SDK 36 | PASS (build/static; not install) |
| Core automated tests (34 groups incl. 50 simulated screen cycles, authentication/HTTP, stable identity, mode/screen independence, charger guard & stale generation) | JVM host | PASS |
| MQTT auth, discovery, retained replay barrier, independent mode/screen, errors, LWT, HA birth, broker restart and changed endpoint, two isolated roots | Real local Mosquitto + JVM mock tablet adapter, no HA | PASS (9 groups) |
| API30 emulator 1280x800 | Prior environment unable to boot (no /dev/kvm) | NOT TESTED; no emulated Android behavior verified |
| Actual HA integration, TLS/mDNS, AndroidKeyStore, update/login preservation, manual permissions, foreground launch/UsageEvents, brightness, physical screen | Android/HA | NOT TESTED |
| All real tablet checks below | SM-T290 | NOT TESTED (no timings) |

Core tests are not Android screen transitions; MQTT test exercises real transport and broker with synthetic credentials/adapter, not real Wi-Fi or HA. Changed endpoint = 127.0.0.1 -> 127.0.0.2, not DHCP/mDNS. Boot, charger broadcast, Doze and Samsung process survival remain unproven. No claims of 8h or 24h reliability.

Reproduce: `./scripts/test-core.sh` and `./scripts/test-mqtt.sh` (local Mosquitto and synthetic credentials). Build as README. Legacy HTTP acceptance helper was for older HTTP control and should not be used; optional HTTP is now read-only. First run disposable API30 with fake HA, test Android permissions and update from 0.3.0 then signed rollback; do not provision owner. Manual test on real tablet follows only with user approval.

## SM-T290 physical acceptance plan (Device Admin only, resolution 1280x800)
Record device/firmware, APK SHA, date, permission settings, mode/target and actual, command timestamp, actual fresh state and visual screen result. Observe passive MQTT (no polling to wake tablet, no USB during idle). For wake target <=3 seconds from publish to confirmed display; log network delay and visual observation separately. Availability alone does not prove screen changed.

| Scenario / expected result | Result, device |
|---|---|
| Install -r over 0.3.0, login/config/device ID persist; launcher remains original, no second instance on repeated launch | NOT TESTED — SM-T290 |
| Two installations on independent physical devices: distinct stable IDs, names, no accidental cross-talk; IP change doesn't add device; fresh same-key reinstall with recorded recovery ID (disposable test only) | NOT TESTED — SM-T290 + second tablet |
| Panel -> Photos -> Panel while awake: expected foreground actual; neither command changes screen. Screen ON/OFF in both modes; no Panel flash from ON in Photos. Unknown/reason with off, denied Usage Access or locked screen | NOT TESTED — SM-T290 |
| Mode request while off, verify no wake and persisted desired, then ON -> correct mode after unlocked; background and long-idle mode switch | NOT TESTED — SM-T290 |
| Photos: desired OFF then manually wake/use slideshow; no app automatic 120s OFF. Panel: 120s grace and 15s power wake only when desired OFF and synchronized | NOT TESTED — SM-T290 |
| Brightness readback at 0/25/50/100, adaptive enabled, denied write permission; check if Fotoo overrides global setting | NOT TESTED — SM-T290 |
| Screen OFF for 8 continuous hours on battery, first MQTT ON <=3s; both mode transitions after idle | NOT TESTED — SM-T290 |
| Screen OFF for 8 continuous hours on charger, first MQTT ON <=3s, mode transition | NOT TESTED — SM-T290 |
| 50 physical OFF/ON cycles (both modes), count failures, worst response time | NOT TESTED — SM-T290 |
| Charger disconnect/reconnect with retained ON while saved OFF (fresh ON wins); fresh retained OFF locks only after sync; broker unreachable >60s (no stale app lock, error on reconnect); remove retained screen test (guard remains) | NOT TESTED — SM-T290 |
| Wi-Fi off/on, IP change, broker restart, HA restart/birth; offline LWT, auto reconnect, latest retained targets, no duplicated device, no retained reload | NOT TESTED — SM-T290 + actual HA |
| Reboot with desired ON/OFF and each mode, power connected/disconnected; before and after first unlock, MQTT unavailable then restored. Confirm no keyguard bypass | NOT TESTED — SM-T290 |
| WebView login_required, reconnect/reload panel without interrupting Photos, login persistence | NOT TESTED — SM-T290 |
| 24h soak both modes, real switches, CPU/RAM trend (sample at 0/4/8/12/24h), no crash or increasing memory | NOT TESTED — SM-T290 |
| Signed rollback -r without uninstall, remove admin/special access and resume Fotoo, Tasker unaffected | NOT TESTED — SM-T290 |

Stop trial and recover if display cannot be woken, keyguard blocks unattended mode, service disappears, user changes other settings unexpectedly, or unique ID collision. Do not reset or change launcher. If permissions are denied, report failure/unknown; do not automatically grant or use accessibility/root.
