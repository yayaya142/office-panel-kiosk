# Recovery

No hidden API release, default PIN or ordinary APK emergency backdoor. Backup signing key and password separately and preserve access to previously authorized ADB computer before Device Owner activation.

## Normal exit / release
Tap top-right 5 times quickly, enter PIN, press Release kiosk / Device Owner, confirm. App stops Lock Task and service, persists disabled/unmanaged, clears persistent HOME, allowlist, keyguard, calls clearDeviceOwnerApp if owner, removes remaining Device Admin and disables HOME alias, goes to normal launcher. Config and login retained. Verify:
~~~bash
adb -s <serial> shell dumpsys device_policy
adb -s <serial> shell dumpsys activity activities
~~~
ClearDeviceOwnerApp API 26 deprecated (official testing-only; cleanup best effort); must demonstrate on disposable API 30 emulator. In 0.2.0 the normal/emergency paths use the same cleanup helper and leave owner intact if an explicit cleanup step fails, enabling a retry. Verify original launcher; if chooser pick original. If release incomplete, retain app, retry or emergency variant. Saving settings after release restarts control service; owner provisioning is separate.

## Forgotten PIN / stuck managed tablet
Don't clear app data blindly; policies could remain while PIN/token/URL erased. Unmanaged: remove Device Admin from Android settings, clear app data with approval if required; reconfigure (login and token lost).
For managed, authorized ADB may inspect state/wake:
~~~bash
adb -s <serial> shell input keyevent KEYCODE_WAKEUP
adb -s <serial> shell dumpsys device_policy
adb -s <serial> shell dumpsys activity activities
~~~
ADB dpm remove-active-admin only succeeds with test-only admin; release APK deliberately not testOnly. Not guaranteed recovery. Never use privilege exploits.

Proposed signed emergency variant (not included in standard APK): possession of signing key, password, and authorized ADB required. Build same signature and same or greater versionCode with RECOVERY=1. Exposes a separate explicit confirmation activity only in special APK; install only for recovery.
~~~bash
# Export SDK/key/password settings as README first.
RECOVERY=1 ./scripts/build-apk.sh
adb -s <serial> install -r build/recovery/OfficePanelKiosk-0.2.0-recovery.apk
adb -s <serial> shell am start -n com.officepanel.kiosk/.RecoveryActivity
# Confirm Release in UI, verify policies and launcher.
# Immediately replace with normal signed version (same or higher versionCode).
adb -s <serial> install -r build/standalone/OfficePanelKiosk-0.2.0.apk
~~~
Recovery variant proposed until explicitly tested; firmware may refuse update/launch while locked. Key+password must be protected. No recovery APK published by default.

## Uninstall (after approved release)
Verify no owner/admin and launcher restored.
~~~bash
adb -s <serial> uninstall com.officepanel.kiosk
~~~
Removes only kiosk data/token/WebView session. Optionally remove battery exception and disable USB debugging; disabling debugging can prevent ADB rescue. Updates use install -r, not uninstall.

## Factory reset, last resort
Deletes ALL tablet apps, accounts, local files, Tasker profiles, Companion config and kiosk data. Back up and verify account/FRP recovery. Only after explicit approval; not performed by this app.
