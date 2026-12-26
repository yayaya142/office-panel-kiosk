# Office Panel Kiosk — 0.4.0

One Android APK for Office Panel and Photo Frame; HA decides, MQTT executes. Panel = the configured dashboard WebView, Photos = an installed, user-selected Android app (e.g. Fotoo). English UI. No ads, cloud account, household policy, Tasker dependency or Google Photos client. Package com.officepanel.kiosk; minSdk 28, target 36. First target SM-T290 Android 11, Device Admin only; **do not make this app HOME or Device Owner** for the trial.

**Signed validation candidate, not yet proven on Samsung.** Android does not permit guaranteed background launch or unattended secure-lock-screen dismissal; an off-screen mode request is saved and launched upon wake/unlock rather than waking the screen. See DEVICE_SETUP and TESTING.

## Build and reproduce
JDK 17+, Kotlin 2.1.20, Android SDK 36 / build tools 36.0.0, Paho Java 1.2.5 (pinned hash). Gradle project provided; standalone signed build used for release.
```bash
export ANDROID_SDK_ROOT=/path/to/android-sdk
export KOTLIN_HOME=/path/to/kotlinc
export KIOSK_KEYSTORE=/private/path/OfficePanelKiosk-signing.p12
export KIOSK_KEY_PASSWORD_FILE=/private/path/OfficePanelKiosk-signing-password.txt
./scripts/test-core.sh
./scripts/test-mqtt.sh # local Mosquitto and mosquitto_passwd
./scripts/build-apk.sh
```
Output build/standalone/OfficePanelKiosk-0.4.0.apk. Keep original signing key and passphrase separately outside git and back up securely; neither included. Gradle and standalone read version.properties.

## Install / update (after approval)
Do not uninstall existing app. Copy its MQTT device ID from protected settings as a safety measure. Save existing global brightness/adaptive mode and photo app settings.
```bash
adb -s <approved-serial> install -r OfficePanelKiosk-0.4.0.apk
```
Same package/signature, versionCode 5 > 4, no deliberate settings migration or cookie reset; upgrade persistence requires Android runtime verification. For new devices choose dashboard URL, PIN, unique name, photo app, enable MQTT and enter dedicated credentials in encrypted settings. Existing credentials stay when both fields are blank. No changes to HA or tablet have been made. See DEVICE_SETUP for manually granted permissions and Samsung settings. Notification opens PIN settings; five quick corner taps in Panel also work. Android launcher remains the original. Launching kiosk brings requested mode back when possible.

## Rollback
Use separately signed OfficePanelKiosk-0.3.0-rollback.apk (code 6, original 0.3.0 app logic). Normal release APK cannot downgrade versionCode with install -r. The rollback package has same signing certificate and package; retains data in principle, untested on Android. 0.3.0 ignores the new mode preferences, brings Panel back on wake and has old grace behavior. See RECOVERY for cleanup and later update version numbering.

## Documents
- [MQTT](docs/MQTT.md) — exact contract, topics, Discovery, permissions/ACL, power sync.
- [Device setup](docs/DEVICE_SETUP.md) — physical trial, manual permissions, Samsung.
- [Architecture](docs/ARCHITECTURE.md) — independence and limitations.
- [HTTP diagnostics](docs/API.md) — opt-in, GET only.
- [Recovery](docs/RECOVERY.md) — revert/uninstall.
- [Testing](docs/TESTING.md) — results and physical plan.
- [Changelog](CHANGELOG.md).

- [Releasing and planned in-app updates](docs/RELEASING.md) — safe release workflow, signing, update requirements.
- [Security](SECURITY.md) — private credentials, local network and signing precautions.
