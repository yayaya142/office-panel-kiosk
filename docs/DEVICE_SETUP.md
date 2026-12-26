# SM-T290 Android 11 (API 30): device preparation

No action on real tablet has been authorized or performed; instructions are not permission. First test disposable API 30 emulator 1280×800.

| Action | Impact |
|---|---|
| APK install | Adds only app and private data; Tasker, Companion, photo app, HA unchanged. |
| Device Admin | Force-lock capability; deactivate before uninstall. |
| Battery exemption / Never sleeping | Receiver runs when screen off; higher battery use. |
| Remove system lock credential | Device lacks Android PIN/pattern/password. Kiosk PIN protects settings only. |
| Device Owner | Whole-device management; no conflicting owner/profile/accounts; may require account removal/reset. |
| Activate kiosk | Persistent HOME + package allowlist, disables home/back/recents escape and notification shade, keyguard and global actions menu. Other apps remain installed; Tasker background jobs may still run subject to OS, Companion UI and photo app inaccessible while locked. |
| Factory reset | Deletes all tablet data, accounts, Tasker and Companion local config, photo files, kiosk token/session. No reset unless explicitly approved. |

## Non-owner trial (separate approval to connect and install)
1. Back up Tasker exports, Companion server config, local photos/files, verify account recovery, Wi-Fi and HA login. Charge tablet. Enable developer options, USB debugging and authorize your own PC only if approved; confirm specific serial with adb devices -l.
2. Verify APK SHA-256, then adb -s <serial> install OfficePanelKiosk-0.1.0.apk. Open app, configure exact dashboard URL, PIN, log into HA in WebView.
3. Five taps top-right + PIN. Enable Device Admin and battery exemption in settings; notification permission on API 33+. Screen lock None only if separately approved; secure lock prevents remote direct wake. Test five-second off/on button. Non-owner = fullscreen only, no real kiosk lock.
4. Samsung One UI Android 11 (menu names vary): Settings > Battery and device care > Battery > Background usage limits; remove kiosk from Sleeping/Deep sleeping apps, add Never sleeping apps if offered. Settings > Apps > Office Panel Kiosk > Battery: allow background activity/unrestricted if offered. Settings > Apps > Special access > Optimize battery usage: disable optimization for kiosk. Do not change other apps.
5. Reserve LAN IP, securely pass token to HA agent; run acceptance cycles and prolonged tests.

## Full Device Owner (separate explicit approval)
Read-only checks:
~~~bash
adb -s <serial> shell dpm list-owners
adb -s <serial> shell dumpsys device_policy
~~~
Older systems may lack list-owners; dumpsys device_policy works. Never share raw identifying data.
Owner provisioning (official ADB test method, only after approval):
~~~bash
adb -s <serial> shell dpm set-device-owner com.officepanel.kiosk/.KioskAdmin
~~~
If it fails, stop and report the exact error. No deleting accounts, changing setup flags, or resetting by automation. Already provisioned tablet, Google/Samsung accounts, work profile, secondary user or previous owner can block it. If a reset is later explicitly approved, back up first, fresh setup without accounts, install and provision.

Before activation, verify no secure screen credential, PIN, authorized ADB and recovery on emulator (especially clearDeviceOwnerApp); backup signing files. Settings > Activate full Device Owner kiosk. Verify active owner + actual Lock Task. Reboot and acceptance testing only after user authorizes. If release or 8-hour test fails do not deploy permanently.
