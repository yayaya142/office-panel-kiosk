# Testing record — v0.2.1 — 2026-12-26

## Status: validation candidate, NOT acceptance complete
No connection to physical Samsung SM-T290; no HA modifications, real dashboard access, app installation, account removal or reset. Host tests for v0.2.1 and prior disposable cloud emulator attempt for v0.1.0.

### Results observed
| Check | Environment | Result |
|---|---|---|
| Kotlin compilation, aapt2 link, D8, zipalign | Android SDK 36, Kotlin 2.1.20, cloud Linux Java 21 runtime | PASS; normal signed APK built (versionCode 3) |
| APK signature / manifest inspection | apksigner verify --min-sdk-version 28; aapt2 dump badging | PASS, v3 signature, same certificate as 0.1.0, application ID com.officepanel.kiosk, min 28 target 36 |
| Emergency variant compile/sign | same SDK/keystore | PASS compile/sign; actual release behavior NOT validated |
| JVM automated groups | Kotlin/JVM, cloud Linux | PASS 27/27 groups |
| Acceptance client | Three Python loopback fake-server tests; not Android | PASS 3/3: first request ON, no polling during shortened mock wait, power mismatch prevents command |
| HTTP loopback socket | JVM host, actual TCP request | PASS HTTP 200, 401, 400; 30 concurrent-request host exercises, listener bind/close recovery, bounded overload and recovery |
| 50 simulated state cycles, charger 15s, manual wake/touch 120s | pure ScreenPolicy, virtual monotonic time | PASS; not physical cycles |
| Unauthorized/invalid body/method/framing/origin/public peers | pure router/codec and loopback | PASS |
| API30 emulator 1280x800 | v0.1.0 official API 30 image attempted with forced TCG, boot not confirmed; v0.2.1 environment still lacks /dev/kvm, so no new Android runtime test | BLOCKED; app installation/runtime tests not started |
| Real tablet boot/login persistence, keyguard, lock task, visibilitychange, charger handling, HA/Wi-Fi reconnect | Samsung | NOT TESTED |
| 50 physical cycles & <=3s wake | Android device | NOT TESTED |
| Forced Doze local network and 8h off battery/charger | Android device | NOT TESTED |
| Release Device Owner (clearDeviceOwnerApp), signed emergency recovery actual behavior | API30 | NOT TESTED — DO NOT enable Device Owner yet |
| 24h memory/crash | physical tablet | NOT TESTED |
| Gradle IDE build | standard project provided; standalone compiler used | NOT RUN |

Cloud environment has no hardware virtualization /dev/kvm. Modern emulator refuses -accel off unless ANDROID_I_WANT_MY_TCG=yes; software TCG boot attempted on v0.1.0, emulator configured 1280x800 but no successful boot/app runtime proof. No /dev/kvm in this pass either. Must use a functioning hardware-accelerated API30 emulator for next validation. Do not equate host/JVM state simulations to physical checks.

## Reproduce automatic tests
Set KOTLIN_HOME to official Kotlin compiler 2.1.20 and run:
~~~bash
./scripts/test-core.sh
~~~
Regression groups cover token randomness/digest/rotation, PIN hashing, invalid auth, routes/methods/JSON/framing/UTF-8, settings validation, origin, charger-event order and touch, backoff, 50 simulated desired transitions, timed maintenance, command gate overlap, daily refresh and dashboard state, public peers, real TCP listener bind/replace/close and concurrent requests. Test requires JDK runtime and no Android hardware. A transient host listener rebind failure was observed during development; teardown now has a bounded await and the test verifies rebind with a bounded retry. Five consecutive 0.2.0 runs passed; 0.2.1 adds three groups for login and boot/grace.
Run `python3 tests/test_acceptance.py` for host-only fake-server checks of the acceptance client. See test-results/core-tests.txt and test-results/apk-verification.txt in source tree.

## Disposable API30 emulator smoke (next gate)
Create 1280x800 landscape Google APIs x86_64 image with hardware acceleration; confirm boot completed, no accounts and no existing owner. Use only a disposable emulator with root-capable engineering/Google APIs image.
~~~bash
adb devices
adb -s emulator-5554 shell getprop sys.boot_completed
APK=build/standalone/OfficePanelKiosk-0.2.1.apk SERIAL=emulator-5554 ./scripts/emulator-smoke.sh
~~~
Script refuses non-emulator/API other than 30; sets owner on emulator, seeds dummy preferences via root for testing, starts a local HTML fixture logging native visibilitychange, tests HTTP error codes, tries PIN-protected UI lock activation and release, on/off and forced idle, and logs status. Tests via adb forward exercise receiver TCP; emulator console redirection attempted separately; neither proves real Wi-Fi/Doze. Fixture does not access HA. UI automation may need manual intervention if slow/emulator layout differs; validate release explicitly. No physical device actions from this script.

Manually verify first settings setup and PIN wrong/correct; slow/fast taps pass through except settings trigger, no external navigation (including redirect), SSL rejected, keyboard login, drag/longpress, no zoom/native selection. Verify allowed sample page actual visibilitychange hidden/visible using fixture event log. Check actual screen with dumpsys power and status. Configure Device Owner and confirm actual LOCKED state, HOME/back/recent/notification swipe cannot escape. Release via settings, confirm owner absent, lock task NONE, normal Home; separately build and exercise emergency recovery variant with signed same-key update. Test reboot and 0.1.0 or 0.2.0 -> 0.2.1 signed upgrade retaining fixture localStorage, PIN/token/settings. Verify new maintenance conflict, close-on-idle, ports occupied/rollback, token hidden, screen test active, retry button, and API29+ renderer unresponsive recovery. Exercise a top-level same-origin /auth/authorize fixture and return to normal page, as well as a real HA login once authorized; ensure dashboard_state login_required then ready and no automatic reload on login. Confirm no real token in safe log.

## Physical SM-T290 results (2026-12-26)
No connection or install was attempted; timings not measured. None of the following has a PASS claim.

| Test | Measured response | Result |
|---|---|---|
| First screen/on after >=8h dark on charger; no polling | — | NOT TESTED |
| First screen/on after >=8h dark on battery; no polling | — | NOT TESTED |
| First screen/on after real reboot, no manual relaunch (test desired off and on, brightness persistence) | — | NOT TESTED |
| First screen/on after Wi-Fi loss and restoration, without stopping service | — | NOT TESTED |
| Actual HA login -> login_required -> successful continuation ready | — | NOT TESTED |

For each record OS/API, app version, owner/admin status, system lock setting (no credentials), power source, initial/final battery, receiver uptime, actual/desired/display, dashboard state, request response code, elapsed monotonic response latency, visible screen confirmation and time to dashboard. Wi-Fi test targets restored connectivity, not while offline. Reboot test separately records time from boot/network readiness until receiver available; a network timeout is a failure for that attempt, not a latency measurement. First request after 8h must be ON, not status; no ADB/USB while testing battery or natural Doze. Start and end power checked by script; user must keep the power source unchanged throughout. Do not use forced-idle as substitute. No real password/token or server address in records.

## Real tablet acceptance (only after explicit approval and emulator release proof)
1. Install non-owner first. Verify charging/physical wake and direct LAN API; grant battery exclusion and Samsung Never sleeping. Confirm device admin and owner prerequisites; do not remove accounts or reset without explicit separate authorization.
2. 50 consecutive physical cycles; each actual screen/on <=3s measured wall time (includes LAN roundtrip), no failures. Verify duplicate on/off doesn't reload. Run the included acceptance client only after permission:
~~~bash
python3 scripts/acceptance.py http://192.168.1.50:2324 --cycles 50 --confirm-screen-control
~~~
It prompts for token privately, checks actual/desired status and timing, stops on failure. IP above is illustrative, not user server.
3. Eight-hour screen-off no polling, once unplugged and once charging, test on first request and verify actual wake and service uptime:
~~~bash
python3 scripts/acceptance.py http://192.168.1.50:2324 --cycles 0 --long-off-hours 8 --expect-power charging --confirm-screen-control
# Repeat unplugged with --expect-power battery
~~~
Repeat under other power source. Forced idle via authorized ADB in addition, never substitute for long run; restore battery/idle after test. Test charger insertion when desired off; no touch -> off ~15s; physical wake/touch -> off ~120s after final touch.
4. Reboot; verify dashboard loads, existing HA login persists. Test HA restart, Wi-Fi loss/reconnect and WebView renderer death only with separate approval. For an authorized reboot or Wi-Fi restoration test, first request is ON: `python3 scripts/acceptance.py http://192.168.1.50:2324 --cycles 0 --probe-on --confirm-screen-control`. Check initial desired/brightness via a separate status-only reboot run; ensure reconnect without unnecessary reload; recover errored main document.
5. Verify actual HA visibilitychange greeting without page reload. Daily refresh only while off, at most daily. Validate permission UI, brightness endpoints, rotate token rejects old secret.
6. 24h soak. Sample adb shell dumpsys meminfo com.officepanel.kiosk (RSS/PSS plus WebView renderer); record every hour and after cycles, check for persistent upward trend and crashes using logcat with sensitive URLs removed. No fabricated soak result.
7. Confirm approved Device Owner activation and release; original launcher restored, no policy leftovers, app data preserved, Tasker/Companion/photo app unmodified. If any required criterion fails, report and fix before permanent deployment.

## Known limitations that must be resolved/accepted
- OEM background restrictions/Doze, user power wake cause heuristic, clearDeviceOwnerApp, real page visibilitychange, automated recovery after crash, daily refresh and HA session not verified on Android runtime.
- Target SDK 36 selected rather than newer untested behaviors; test new Android devices before claiming compatibility.
- Renderer unresponsive callback on API29+ but no generic SPA health heuristic beyond renderer/main document timeout/error; avoids reloading HA after short websocket loss. Manual reload available.
- PIN cooldown uses system clock; intended for dedicated physically controlled device, not adversarial rooted environment.
- HTTP plaintext; no off-link routing or public exposure. ADB rescue requires authorized host and signing files; factory reset last resort.
