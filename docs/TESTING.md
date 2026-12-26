# Testing record — 0.3.0 — 2026-12-26
**Validation candidate, not acceptance-complete.** No connection to physical Samsung SM-T290, no HA/Mosquitto user service connection, no install, permissions or device changes, no accounts removed/reset. Isolated Mosquitto on cloud host with synthetic credentials and mock screen adapter. No user secrets or actual HA URL in tests.

## Observed results
| Check | Environment | Result |
|---|---|---|
| Kotlin compile, aapt2, D8, APK sign/verify | Android SDK 36, Kotlin 2.1.20, Linux JVM | PASS normal and emergency variants, same original certificate, versionCode 4, minSdk 28 / target 36 |
| Kotlin automated groups | JVM host, no Android | PASS 30/30 incl. 50 simulated screen cycles, auth, HTTP socket/overload, login/grace, MQTT config, topics, discovery, mailbox, read-only diagnostics |
| Auth and actual TCP MQTT | Local Mosquitto 2.0.21 with Paho Java 1.2.5, synthetic account | PASS wrong password rejected |
| Discovery and retained commands | Same | PASS 10 retained config messages one ID; retained ON/brightness, retained reload ignored |
| Actual/error confirmation | Mock screen adapter, real MQTT transport | PASS failed wake reports actual OFF, desired ON, screen:wake_failed; later success clears |
| HA birth | Simulated homeassistant/status online | PASS config republished; no actual HA |
| LWT | Abrupt kill of actual linked JVM child | PASS broker delivers offline |
| Graceful disconnect/reconnect | Real broker, mock device process | PASS offline availability and retained updates while disconnected |
| Broker restart and changed endpoint | Restart real broker with saved persistence, from 127.0.0.1 to 127.0.0.2; dynamically resolving fixture | PASS re-resolved endpoint, retained state and new command |
| Actual Wi-Fi/Android NSD, AndroidKeyStore, TLS trust/HA entity schema runtime | Android/real network | NOT TESTED; compile + documentation and host transport only |
| API 30 emulator 1280x800 | Earlier cloud attempt unable to boot without /dev/kvm | BLOCKED, no new Android runtime evidence |
| Real Samsung 8h charger and battery, Wi-Fi unlink/relink, DHCP IP change, reboot, 50 actual screen cycles, HA restart, 24h soak, owner release | SM-T290 and actual HA | NOT TESTED, no timings |

See test-results/core-tests.txt, mqtt-tests.txt and apk-verification.txt. Host broker tests exercise the same Paho transport/supervisor with fixture snapshots; not physical display confirmations. A real Mosquitto broker was used locally, not a fake MQTT server. The changed loopback IP tests endpoint-provider retry, **not** Android mDNS/NSD or tablet DHCP. Real HA Discovery creation not proven until actual HA/development integration is tested. Do not infer Samsung Doze survival from host tests.

## Reproduce on development machine
```bash
export KOTLIN_HOME=/path/to/kotlinc
./scripts/test-core.sh
# Local mosquitto and mosquitto_passwd required; bind only loopback, synthetic account.
./scripts/test-mqtt.sh
```
Both test suites are host-only. The dependency downloader pins the official Paho artifact SHA-256; standalone APK includes its ResourceBundle files and ServiceLoader descriptors (required at runtime). No external HA or tablet required. Test broker fixture uses two loopback IPs. The legacy HTTP acceptance helper is for 0.2.x only; 0.3.0 HTTP writes intentionally fail.

## Disposable API30 emulator (next gate)
Create hardware-accelerated API30 emulator, fresh/no real accounts, 1280x800 landscape. Use `scripts/emulator-smoke.sh` for diagnostic GET, auth rejection, former writes rejected, protected local screen test and provisional owner release. Script refuses non-emulator/API30; no real HA. Test MQTT separately with a disposable broker exposed to emulator host (10.0.2.2), synthetic account entered via PIN settings; manually test encryption persisted after reboot, manual and auto NSD with test HA advertisement (explicitly choose correct instance; multi-instance refused), changing endpoint, TLS trusted/invalid cert, login_required, real visibilitychange, renderer recovery, signed 0.2.x update preserving app settings. Verify lock task/release (normal and signed recovery) before any physical Device Owner. Emulated Wi-Fi/Doze not proof of Samsung.

## SM-T290 physical acceptance — explicit approval required
| Scenario | Timings | Result |
|---|---|---|
| First MQTT ON after 8h screen off, on charger | — | NOT TESTED |
| First MQTT ON after 8h screen off, battery | — | NOT TESTED |
| Tablet reboot (desired ON and OFF, stored brightness, retained commands, stable ID) | — | NOT TESTED |
| Wi-Fi disconnect and restoration, tablet DHCP IP changed | — | NOT TESTED |
| HA/Mosquitto reboot, HA IP changed, discovery/birth refreshed | — | NOT TESTED |
| 50 physical screen cycles, <=3s ON | — | NOT TESTED |
| No crash / unbounded memory 24h, Samsung Doze | — | NOT TESTED |
| Device Owner release, no policy leftovers | — | NOT TESTED |

First validate Device Admin-only without reset, after approval and emulator gate (or explicitly approved non-owner exception). No changes to existing Tasker, Companion or photo app. Use MQTT acceptance commands in MQTT.md. During 8h test, no polling/commands or USB; passive MQTT subscription normal; power state checked start/end; maintain source throughout. Measure from publish to fresh physical confirmation state, also verify visually and note actual dashboard availability. Use network reconnect and reboot probe; record offline duration/time to online and command latency separately. Confirm device ID stable without tablet IP. Verify retained screen/brightness not retained reload, manual grace, charger behavior, dashboard reconnect/error/login, battery saver exemptions and physical boot. An availability message alone is not proof of successful physical command. Need actual 24h testing before permanent deployment. Manufacturer background restrictions remain the central risk.
