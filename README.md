# Office Panel Kiosk — 1.0.2

One Android APK for Office Panel and Photo Frame; HA decides, MQTT executes. Panel = the configured dashboard WebView, Photos = an installed, user-selected Android app (e.g. Fotoo) or the built-in selected-image slideshow. English UI. No ads, cloud account, household policy, Tasker dependency or Google Photos client. Package com.officepanel.kiosk; minSdk 28, target 36. First target Android 11 test tablet, Device Admin only; **do not make this app HOME or Device Owner** for the trial.

**External photo mode lock-screen fix; partial physical acceptance of 1.0.2 reported.** Five wake cycles and reboot after first PIN unlock passed in operator-reported HA tests; locked Panel-to-Photos, explicit Home exit and sustained charging remain open. Existing settings, PIN and Panel security behavior are preserved. Android does not permit guaranteed background launch or unattended secure-lock-screen dismissal; an off-screen mode request is saved and launched upon wake/unlock rather than waking the screen. See DEVICE_SETUP and TESTING.

## Build and reproduce
Follow [AGENTS.md](AGENTS.md) and the release documentation check on every version. The check validates version metadata; review feature descriptions and instructions manually. GitHub release and source synchronization are separate steps.

JDK 17+, Kotlin 2.1.20, Android SDK 36 / build tools 36.0.0, Paho Java 1.2.5 (pinned hash). Gradle project provided; standalone signed build used for release.
```bash
export ANDROID_SDK_ROOT=/path/to/android-sdk
export KOTLIN_HOME=/path/to/kotlinc
export KIOSK_KEYSTORE=/private/path/OfficePanelKiosk-signing.p12
export KIOSK_KEY_PASSWORD_FILE=/private/path/OfficePanelKiosk-signing-password.txt
./scripts/check-release-docs.sh
python3 scripts/check-privacy.py
./scripts/test-core.sh
./scripts/test-updater.sh
./scripts/test-mqtt.sh # local Mosquitto and mosquitto_passwd
./scripts/build-apk.sh
```
Output build/standalone/OfficePanelKiosk-1.0.2.apk. Keep original signing key and passphrase separately outside git and back up securely; neither included. Gradle and standalone read version.properties.

## Install / update (after approval)
Do not uninstall existing app. Copy its MQTT device ID from local settings as a safety measure. Save existing global brightness/adaptive mode and photo app settings.
```bash
adb -s <approved-serial> install -r OfficePanelKiosk-1.0.2.apk
```
Same package/signature, versionCode 25 > 24 (and rollback code 6), no deliberate settings migration or cookie reset; upgrade persistence requires Android runtime verification. For new devices choose a dashboard URL, photo app, or both; a dashboard URL is optional for Photos-only tablets. Choose an optional PIN and unique name; enable MQTT and enter dedicated credentials if remote control is needed. Existing credentials stay when both fields are blank. No changes to HA or tablet have been made. See DEVICE_SETUP for manually granted permissions and Samsung settings. Notification opens settings (PIN if enabled); five quick corner taps in Panel also work. Android launcher remains the original. Launching kiosk brings requested mode back when possible.

## Exit and restore without clearing data (0.5.2)
- Open Office Panel Kiosk using its Android launcher icon. A temporary five-second recovery offer appears. Choose Open settings / skip kiosk and enter the existing PIN if enabled to pause control and open settings with normal Android system bars. Start kiosk now or wait to enter the kiosk. HA wake, mode switch, boot and settings notification do not show this offer.
- While viewing the panel, tap top-right five times (within 800 ms between taps), hold that corner about 2.2 seconds, or use the settings notification. Unlock if PIN is enabled; select Exit Kiosk / Android Home to pause and leave. No uninstall, clear data, permission removal, MQTT ID change, desired mode change or HA logout. If MQTT is enabled, the foreground receiver keeps reporting battery, display and availability while paused; screen, brightness, mode and reload commands are blocked. Manual launcher entry can resume after five seconds. In paused settings, Resume kiosk restores control explicitly.
- If still Android-screen-pinned, use Android's system unpin gesture. For a device explicitly managed as Device Owner, the HOME alias may still be this app; temporary exit stops lock task where allowed and permits Android settings, without changing the default launcher. Normal HOME escape is intended for the non-owner trial. Do not provision Device Owner just for this experiment.
- Existing WebView cookies and DOM storage are retained on reload and normal package replacement; verify real HA login persistence. Reload dashboard is in Overview and also exposed via MQTT when active.

## In-app updates (after the first 0.5.0 installation)
On a fresh installation, App updates → Check for updates is at the top of the first setup screen, before entering any HA URL, MQTT credentials or PIN (from 0.5.3). On configured installations, open local settings (PIN if enabled) → App updates → Check for updates. The app checks the public GitHub stable release, downloads and verifies the exact APK asset, and shows Install update. Grant Office Panel Kiosk permission to install unknown apps when prompted, return and tap Install update again. Confirm the Android installer. No cable, token, account, root, Device Owner or silent install required. No automatic background download. Until a valid GitHub Release is published, the button reports no published stable update. See [Releasing](docs/RELEASING.md).

## Tablet settings (0.6.0)
- Overview: updates, local exit/resume, dashboard reload. Display: device name, photo app, HA URL, brightness, optional pixel shift and dashboard reconnect watchdog. Connections: MQTT; Diagnostics: read-only HTTP API; Security: optional PIN; Permissions: status, Android permissions, screen test and recent events.
- To remove the current PIN, unlock settings one final time, turn off Require settings PIN under Security, and Save settings. Future physical settings access does not prompt. The eye icon reveals/hides typed MQTT passwords and PIN fields (including PIN unlock); all start masked. HA login UI belongs to Home Assistant. PIN-less devices are intentionally accessible to anyone with physical access. HA login and MQTT authentication still apply. New setup has no mandatory PIN.
- Display protection is opt-in; shifts a few pixels approximately once a minute while idle in Panel, not Photos or when asleep. Pixel shifting may reduce temporary image persistence but cannot prevent all burn-in. Use lower brightness and HA screen-off scheduling as appropriate.
- Reconnect watchdog is on by default. Only if the HA frontend exposes an explicit disconnected state twice consecutively, while the dashboard is ready, idle, visible and not being configured, does it reload. Unknown connection state is ignored. Five-minute minimum reload gap. No changes to HA configuration. The watchdog checks every 30 seconds while eligible (two explicitly disconnected samples and five-minute reload cooldown); one-minute pixel shift remains independent. MQTT uses a 10-second keepalive, CPU/Wi-Fi locks, foreground service and capped reconnect backoff; full availability/state heartbeat every minute. Android/Samsung power restrictions and physical behavior still require testing.

## Photos-only setup (0.6.1)
Under Display, select a photo/slideshow app and leave Home Assistant dashboard URL blank. Save settings. The app selects Photos automatically when no dashboard is configured. No blank/fake HA URL, WebView or HA login is required. MQTT screen/brightness control remains independent. Panel and dashboard reload requests return `dashboard_not_configured` until a valid URL is saved; dashboard state is `not_configured`. If both destinations exist, the existing requested mode is retained. Android background launching, Usage Access and screen wake restrictions still apply.

## Settings save and MQTT troubleshooting (0.7.2)
- Save settings commits the full draft but retains the current tab and scroll position, with a timestamped success indicator. Normal HA actuation remains blocked while maintenance is open; emergency Exit kiosk remains available. Exit with Return to requested mode, or Resume kiosk if paused.
- Connections: use the broker's private IP/hostname (usually HA IP if Mosquitto is on HA), port 1883 on trusted LAN, and dedicated MQTT credentials. Test MQTT connection tests the entered values, or stored credentials if both fields are blank, without saving, publishing/subscribing, or resuming a paused kiosk. Success verifies broker login only, not discovery/topic ACL. Reconnect saved MQTT uses committed values, and does not unpause the kiosk. Live status updates approximately every two seconds; distinguishes paused, disabled, setup unsaved, absent receiver, connecting and errors.
- Diagnostics → Share diagnostic log file attaches a timestamped UTF-8 .txt file via Android’s share sheet, with a temporary read-only grant. Save log file and Copy diagnostic logs remain available. Export includes all retained events (up to 1,000), network transport, safe configuration flags, screen/permission status, MQTT test timing and receiver stages. No usernames, passwords, addresses, URLs, API tokens, device ID or MQTT payloads. This is not full Android logcat. Share attachment delivery still requires physical Android testing.

## Continuous MQTT, remote exit and adaptive brightness (0.7.2)
- Enabled MQTT remains connected and reports live telemetry during local pause and remote Exit kiosk; Android foreground service restarts where OS permits. Explicitly disabling MQTT or releasing the device stops MQTT. Force-stop, OEM kills, lost Wi-Fi or broker outages can still interrupt it.
- Home Assistant MQTT Discovery adds **Exit kiosk** (non-retained PRESS; Enter kiosk added in 0.8.0) and **Kiosk paused** status. Exit persists pause and prevents automatic control/lock re-entry; attempts to exit Android lock task and return to ordinary Home if the kiosk Activity is foreground. Managed HOME/lock policy may limit exit; no Device Owner changes. Resume locally or with HA Enter kiosk. Other commands are rejected while paused. Retained targets may be replayed on explicit resume.
- Display → Automatic brightness (Android adaptive) → Save. Requires Change system settings permission and supported Android hardware. HA manual brightness commands are rejected while adaptive is enabled; manual slider disabled in adaptive mode.
- Permissions shows live per-permission status, rationale, and a grant button; no automatic granting. Screen wake on Android 13+ now tries an internal short-lived blank wake activity in Panel and Photos, requiring background app switching permission when not foreground. No secure-lock bypass. Confirm physical wake on Android 13 test tablet and Android 11 test tablet; use hardware power button if it fails.
- Emergency Exit kiosk cannot work if the receiver is offline or the OS prevents exit. Keep the local startup escape and corner gesture.

## Wake restore and permission checklist (0.7.2)
- Overview shows permission count and actual restore status; Permissions is available even during first setup. Each permission has a live green GRANTED or red MISSING badge and a grant button only when missing. No permissions are granted automatically; Device Owner not required.
- Active kiosk restores the saved Panel or Photos mode on display ON, after Android unlock if necessary, with up to three bounded launch attempts per wake or explicit restore request. Requires background switching permission when not foreground. Logs show restore attempts. Local or HA Exit kiosk persists independent pause and prevents wake restore until explicitly resumed locally or through HA Enter kiosk; MQTT telemetry remains enabled.
- Emergency Exit kiosk remains a non-retained MQTT button; no bypass of Android secure lock. Physical Android 13 test tablet/Android 11 test tablet tests needed.

## Local screen test (0.7.2)
Permissions → Test screen off for 5 seconds, then on now works while locally paused if the receiver is running (e.g. MQTT enabled), without resuming HA actuation or changing the persisted screen target. Requires Device Admin and, on Android 13+ without Device Owner, background switching permission. If wake fails, use hardware power. Physical Android 13 test tablet test pending.

## Screen wake and keep-awake (0.7.3)
- Android 11 / API 30 field log on 0.7.0: OFF confirmed, ON intermittently failed despite MQTT online and granted permissions. On API 28–32, a legacy wake pulse now falls back once to the internal blank wake Activity if not confirmed after about 1.2s; the total confirmation window is 5s. On API 33+ the existing Activity path remains primary. Background switching permission enables the fallback; Android secure lock is not bypassed.
- The foreground service holds an already-on display while the requested Panel or Photos mode is confirmed, kiosk is active, and HA target is ON. Releases on OFF, pause/Exit, maintenance, local test, mode switch, screen-off or service stop. No system timeout change or automatic wake loop; Android may still override the lock. Photos apps' own explicit screen-off behavior is outside app control.
- Diagnostics record the wake path, physical confirmation, and display hold. If kiosk is paused, normal HA commands are intentionally rejected; Resume kiosk locally first. Actual Samsung wake/timeout regression tests remain pending.

## 1.0.0 — responsiveness and reliability

- MQTT keepalive 10s (was 20s); half-open socket detection verified on a host proxy. Reconnect starts at 1s and caps at 30s (was 2–60s); real network recovery interrupts backoff, telemetry events do not.
- Bounded asynchronous QoS 1 publication batches (up to eight in flight, all tokens acknowledged); after each command send only changed state. Full state/discovery on reconnect/HA birth and full state/availability every 60s remain. Retained replay, screen confirmation, pause and device identity are unchanged. Local UI/display state changes wake telemetry immediately, with the existing one-second fallback poll.
- Known HA NSD instance resolves as soon as the matching service appears; first-time scan still checks for ambiguity. No cached IP or credential change.
- Photo-mode cold startup defers building the dashboard WebView until Panel is requested, preserving existing cookies and explicit reload. Repeated no-op lock-window changes are suppressed. Healthy WebViews are not periodically reloaded; recovery checks every 30s while visible and idle, with two explicit disconnected observations and the existing 5-minute cooldown.
- Host benchmark: 20 brightness changes each emitted exactly one changed state publication rather than all 16; timing is measured on the host, not a guarantee for Android or physical screen wake. Retained discovery, synchronization and actual-state semantics remain unchanged.

## Faster first-unlock startup (0.9.1)

After a secure reboot, Android still requires the first manual device unlock. On BOOT_COMPLETED, if the saved target is ON, kiosk is active and the screen is already on, start our Panel or built-in slideshow immediately when background app switching permission is granted. Do not wait for MQTT before rendering; the receiver connects in parallel. Retained screen/mode commands still reconcile authoritative HA targets. The boot-only restore path retries up to ten times with widening intervals; ordinary screen-wake behavior remains bounded to three attempts. Pause, maintenance, secure lock restrictions, HA OFF, and missing permissions are respected. No new permissions or credential storage changes. Android/Samsung may delay BOOT_COMPLETED itself or prohibit background starts; do not promise a fixed boot time. Logs now record monotonic boot time, restore request/confirmation, and failure.

## Security maintenance (1.0.1)

Privacy checks inspect tracked source and packaged APK contents before publication; they are heuristic, not proof of absence of every secret. Existing MQTT endpoints and TLS settings remain unchanged; the Connections page explains certificate validation and unencrypted auto-discovery risk.

## External lock-screen photos (1.0.2)

Choose an external photo app under Display. If it supports Android lock-screen display, the existing bounded restore attempts may launch it while locked, with no new permissions or keyguard changes. Actual Photos is reported only when the selected app is observed RESUMED on a lit display; leaving the app, screen off, and missing Usage Access remain distinct. Confirmed mode clears recoverable mode errors.

## Optional lock-screen display (0.9.0)

Enable **Security → Show kiosk over Android lock screen**, save, and resume kiosk. Android PIN/password remains active. Panel and the built-in photo frame remain visible above the keyguard; settings require Android unlock first. Optional in 1.0.1: **Require Android unlock to interact with dashboard** blocks local touch, keyboard and accessibility navigation of the Panel while securely locked; tap requests Android unlock. Default OFF for unchanged upgrades. MQTT and dashboard refresh remain independent. This is not HA authorization or redaction: use a dedicated local-only non-admin HA account, avoid sensitive controls, and disable lock-screen display for confidential data. Exit/pause removes our lock-screen surface. No secure keyguard dismissal or Device Owner changes.

For photos while locked, under Display choose **Built-in photo frame (selected images)**, select up to 200 images via Android's document picker, and save. The frame advances every 15 seconds, with downsampled decoding off the UI thread. URI access is read-only and retained across ordinary restarts. Starting in 1.0.2, the configured external photo app may also be launched while Android is locked, after first unlock since boot. It must itself support display above the lock screen; the kiosk does not change or dismiss the secure lock. Usage Access is required to confirm external Photos from the most recent Activity lifecycle events, not from the desired mode. An app that cannot appear above the lock screen may still require manual unlock. After reboot with a secure lock, unlock once before Android makes credential-protected settings/HA login available. Background wake permissions and physical Samsung behavior still require testing.

## HA controls, boot and older Android wake (0.8.0)
- HA MQTT discovery adds **Automatic brightness** (switch; requested target retained, actual system mode reported, manual brightness rejected while adaptive) and **Enter kiosk** (non-retained button). The latter explicitly resumes a configured, enabled paused kiosk, reconciles saved/retained targets, never bypasses Android secure lock or active settings maintenance, and does not change ownership. Exit wins simultaneous Enter/Exit. Other commands remain blocked while paused.
- Boot/package replacement starts the foreground receiver and arms bounded restoration of the configured mode even without Device Owner. It does not force display ON if HA target is OFF; when MQTT is enabled wait for retained synchronization before wake. Without MQTT, saved ON can request wake. Existing background switching permission is required; non-secure keyguard dismissal is attempted once, secure keyguard must be unlocked manually; Samsung may restrict startup. No launcher change, root or account reset.
- API 28–32 first requests the internal blank wake Activity (if allowed), also requests legacy wake pulse, and retries the pulse once if the physical screen remains off. Modern path remains the Activity. Confirmation is bounded, no infinite waking, and secure lock never bypassed. Expanded logs identify Activity creation/resume and physical result. The older tablet still requires physical validation; a successful command request alone is not a pass.
- Existing recovery UI, persistent HA login, photo-only settings, optional PIN, updates, diagnostics and MQTT receiver behavior retained. Review physical acceptance checklist in TESTING.

## Rollback
The previously supplied 0.3.0 rollback APK (code 6) cannot downgrade 1.0.2 (code 25). If needed, build the desired older source with a new, strictly higher versionCode and the original private signing key; label it as rollback and never publish it as the normal update asset. See RECOVERY.

## Documents
- [MQTT](docs/MQTT.md) — exact contract, topics, Discovery, permissions/ACL, power sync.
- [Device setup](docs/DEVICE_SETUP.md) — physical trial, manual permissions, Samsung.
- [Architecture](docs/ARCHITECTURE.md) — independence and limitations.
- [HTTP diagnostics](docs/API.md) — opt-in, GET only.
- [Recovery](docs/RECOVERY.md) — revert/uninstall.
- [Testing](docs/TESTING.md) — results and physical plan.
- [Changelog](CHANGELOG.md).

- [Releasing and in-app updates](docs/RELEASING.md) — safe release workflow, signing, update requirements.
- [Security](SECURITY.md) — private credentials, local network and signing precautions.
