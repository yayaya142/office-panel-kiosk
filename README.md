# Office Panel Kiosk — 0.2.0

Private dedicated Android kiosk for a single Home Assistant dashboard. English UI. No HA modifications, presence logic, cloud, paid service, ads, analytics, camera, or accounts. Package: com.officepanel.kiosk.

**Validation candidate, not a production Samsung deployment.** Read TESTING and RECOVERY before enabling Device Owner.

## Build
Kotlin 2.1.20, Android Gradle Plugin 8.10.1, compile/target SDK 36, minimum API 28. JDK 17+ with Android SDK platform 36, build tools 36.0.0. Target 36 intentionally avoids opting into untested newer platform/network behavior. Standard IDE project, or build locally with official SDK command tools; delivered APK uses the standalone path:

~~~bash
gradle :app:assembleRelease # unsigned release, optional IDE workflow
export ANDROID_SDK_ROOT=/path/to/android-sdk
export KOTLIN_HOME=/path/to/kotlinc
export KIOSK_KEYSTORE=/private/path/OfficePanelKiosk-signing.p12
export KIOSK_KEY_PASSWORD_FILE=/private/path/OfficePanelKiosk-signing-password.txt
./scripts/test-core.sh
./scripts/build-apk.sh
~~~
Result: build/standalone/OfficePanelKiosk-0.2.0.apk. If SDK extracted manually, set ANDROID_BUILD_TOOLS to actual folder. Script uses aapt2, kotlinc, d8, zipalign and apksigner; runtime only Kotlin stdlib and Android.

Keep encrypted PKCS12 key (alias officepanel) and passphrase independently backed up, outside Git. Put password in password manager. Both are needed for future signing. Anyone possessing both can sign updates, so never publicly share.

## Install/configure
First test disposable Android 11 / API 30 emulator, 1280x800. Only after explicit approval of a physical device:
~~~bash
adb devices
adb -s <approved-serial> install OfficePanelKiosk-0.2.0.apk
~~~
1. Enter exact HA dashboard URL (not hardcoded), create/confirm PIN, save; log in yourself in WebView.
2. Tap upper-right corner 5 times quickly, enter PIN to open settings. Normal dashboard taps pass through.
3. Protected settings have live permission status, 5-minute idle timeout and maintenance protection (remote mutations return 409), masked token with explicit reveal/copy, local API address, brightness slider, optional daily refresh, reload and safe diagnostics.
4. Grant Device Admin for screen-off, battery optimization exemption and notification permission on API 33+; check statuses. Without owner this is immersive but NOT locked.
5. For full management, consult DEVICE_SETUP and RECOVERY. Do not activate until release is proven on emulator.
6. Copy per-device Bearer token to HA secret storage. Provide HA agent docs/API.md. Use reserved tablet LAN IP, don't expose port.

## Updates
Keep package ID and signing certificate. Increment versionCode/versionName in version.properties and update CHANGELOG; Gradle and standalone build read the same version, and API reports installed package version. Use adb install -r (not uninstall) to preserve data. v0.2.0 uses the original 0.1.0 certificate, same application ID, incremented versionCode=2, and unchanged SharedPreferences and WebView data paths. Update behavior on Android still requires runtime testing. Device Owner HOME and package replacement receiver restore control where OS permits. No auto-updater. Force-stopping explicitly disables background restart until launch.

## Documentation
- [Architecture](docs/ARCHITECTURE.md)
- [API](docs/API.md)
- [Device setup](docs/DEVICE_SETUP.md)
- [Recovery](docs/RECOVERY.md)
- [Testing](docs/TESTING.md)
- [Changelog](CHANGELOG.md)
