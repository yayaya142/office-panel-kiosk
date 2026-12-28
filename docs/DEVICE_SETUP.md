# Device setup — 1.0.2 (Android 11 test tablet, Android 11, no Device Owner)
No factory reset, accounts removed, device owner provisioning, launcher replacement, Tasker/HA Companion/Fotoo modification or tablet connection performed. Apply only with user's approval. For first trial leave existing apps installed and keep ordinary HOME. No kiosk lock in this mode; Home/Recents/notification shade are available. If previous install was managed, release it before trying multi-mode (do not provision it just for this trial).

## Before trial
Record current launcher, secure-lock settings, system brightness/adaptive setting, screen timeout, existing Samsung sleep list and Fotoo keep-screen-on behavior. Record the existing MQTT ID if installed. Don't run existing Tasker automation that issues conflicting screen/app commands during tests; temporarily pause those profiles only if you approve. Keep Tasker and Companion installed.

1. Install same-signature 1.0.2 over the previous release, without uninstalling. From ADB use `adb -s <approved-serial> install -r OfficePanelKiosk-1.0.2.apk`; or directly open APK in a trusted file manager. Grant Install unknown apps to that installer only if prompted; optionally revoke after install. ADB USB debugging authorization is optional, only needed for ADB test/install.
2. Launch kiosk. If existing configured, dashboard/login should still be present (not tested on Android); 5 fast upper-right taps, enter PIN. Notification also opens protected settings. Initial setup asks for dashboard URL and PIN.
3. Name Office Panel or Photo Frame, choose installed photo app (e.g. Fotoo) from launchable apps, enable MQTT, broker host blank for unique HA NSD or manual private hostname, dedicated username/password, port 1883; save. Both credentials blank keeps existing. Set Fotoo to keep screen awake/continue slideshow on launch as supported by Fotoo itself. The app cannot force another app to keep its window awake or start its internal slideshow beyond opening its normal launcher.
4. Grant permissions below via settings links. Check the protected status panel. Avoid granting Device Owner or changing default launcher. The Android screen lock is a separate choice; a secure PIN/pattern/password after lockNow or reboot cannot be bypassed. If accepting unattended operation, manually set a nonsecure/no keyguard *only after deciding security implications*, verify wake behavior. No OS lock setting is changed by this app in non-owner mode.
5. Verify HA discovers just the intended two devices and correct IDs; send isolated commands according to MQTT.md. Do not expose MQTT HTTP ports publicly.

## Photos-only tablet
In Display, select your slideshow app and leave the dashboard URL blank. Save; Photos becomes the requested mode without HA login. Optional MQTT control is configured separately. For remote switching, allow background app switching and Usage Access as applicable. Save a valid dashboard URL later if Panel is needed.

## Test MQTT and save diagnostic logs
Save settings stays on the current tab. In Connections, use Test MQTT connection to test the entered host/credentials safely even while control is paused; it does not start the control receiver. Use Reconnect saved MQTT for a running receiver. For a paused kiosk, Resume kiosk explicitly to receive HA commands. Use Diagnostics → Share diagnostic log file (attached .txt), Save log file or Copy diagnostic logs to send the local redacted events.

## Temporary exit — no reset
After configuration, opening the app from Android's launcher shows a five-second recovery window. Tap Open settings / skip kiosk before it expires and enter PIN; local actuation stops while enabled MQTT stays online and settings open with normal system bars. Tap Exit Kiosk / Android Home from PIN-protected settings for ordinary launcher use. No permission is revoked; keep app data. To re-enter tap the app icon and wait five seconds or press Start kiosk now; while paused in settings, press Resume kiosk. Automatic MQTT mode changes, wake, boot and notification settings entry skip the countdown. Hidden escape: hold the top-right corner 2.2 seconds, or tap it five times. Full Device Owner release is different; avoid using it for everyday exit.

## Manual permissions / special access
| Permission / setting | Why / if absent |
|---|---|
| Device Admin, force-lock policy only | Required for real OFF via lockNow. No owner, account removal or reset. If absent OFF rejects. It may trigger secure keyguard. |
| Appear on top / Draw over other apps (SYSTEM_ALERT_WINDOW) | Android 11 background-start exception for launching selected app/Panel from FGS. No overlay is drawn. A foreground service alone is not enough. System/OEM may still block. |
| Usage data access (PACKAGE_USAGE_STATS) | Observe selected app's resumed/paused events for actual mode; events examined locally, no app list or usage history sent. Without it Photos is unknown. |
| Change system settings (WRITE_SETTINGS) | Apply and read manual global brightness across apps. Choose automatic or manual brightness in Display settings; system/photo app overrides possible. Without access global brightness unknown. |
| Ignore battery optimizations / Unrestricted battery | Necessary best effort for long-idle MQTT; FGS and partial CPU/Wi-Fi locks do not guarantee Samsung survival. |
| Install unknown apps (REQUEST_INSTALL_PACKAGES) | Optional for in-app updates only. Tap Install update, grant Allow from this source to Office Panel Kiosk, return and tap again. No silent installation or extra role; revoke via Android special app access if desired. |
| Notifications | Android 11 notification channel normally enabled; Android 13+ POST_NOTIFICATIONS runtime permission if applicable. Tap notification for PIN settings in Photos. |

Normal manifest permissions install with the app: INTERNET, ACCESS_NETWORK_STATE, ACCESS_WIFI_STATE, CHANGE_WIFI_MULTICAST_STATE (NSD), WAKE_LOCK, RECEIVE_BOOT_COMPLETED, FOREGROUND_SERVICE, FOREGROUND_SERVICE_SPECIAL_USE (newer OS only). Receiver uses system BIND_DEVICE_ADMIN permission, not a user-granted app runtime permission. No Accessibility, root, media/photo storage, camera, location, accounts or Google Photos access. The special access entries and package-launch query are deliberately scoped. No hidden API.

## Future updates without cable
From Panel, tap the top right five times and unlock settings. Under App updates, tap Check for updates; a newer published stable APK is downloaded, verified and staged. Tap Install update and follow Android confirmation. If the first permission prompt is shown, allow only Office Panel Kiosk, return and tap Install update once again. Never uninstall or clear data just to update. If no release has been published, if offline, or if verification fails, the dashboard configuration is unchanged.

## Samsung battery settings (names may differ by One UI build)
Settings > Battery and device care (or Device care) > Battery > Background usage limits: remove kiosk from Sleeping apps / Deep sleeping apps, add to Never sleeping apps if present. Settings > Apps > Office Panel Kiosk > Battery: Allow background activity, Unrestricted/Not optimized where available. Settings > Apps > Special access > Optimize battery usage: All apps, exclude kiosk. Disable system Power saving for acceptance tests, keep Wi-Fi available during sleep where option exists, allow notifications. If Fotoo is separately killed, review its own battery policy; do not silently grant it permissions. Recheck after OS updates. These settings are manual choices, not enforced; record values to restore.

## Boot, screen and launcher limits
Boot/package replaced receiver requests FGS after normal boot/unlock if configured and enabled. No direct-boot secret storage, no automatic first unlock, no bypass of secure lock, no forced task launch on locked screen. With overlay access, mode restore is attempted once display is interactive/unlocked; screen wake API on Android 11 may work from service but must be tested. Force-stop and OEM process kills may suppress boot/restart until user manually starts app. If display was OFF, mode target is stored and not launched until wake; actual mode unknown meanwhile. Device remains ordinary launcher, so user may exit either app. Android 13+ uses a blank internal wake activity with background launch permission for both Photos and Panel; secure lock may still prevent display restoration. Verify physical wake; no guarantee.

## Permission cards and emergency exit
Permissions shows per-permission status and a Grant permission button. In HA select the MQTT device → Exit kiosk. Kiosk paused becomes ON; telemetry stays online, normal actuation stops until local resume or HA Enter kiosk. With no MQTT connectivity use the local escape.

0.7.2: Open permission checklist from Overview at first setup or later; red MISSING / green GRANTED and live progress. Wake restore waits for unlock and retries up to three attempts. Explicit Exit kiosk prevents wake restore; Resume kiosk locally to re-enable.

0.7.2: local screen test also works while paused with running MQTT receiver; no HA target or pause change.

0.7.3: on older Android wake tries legacy pulse with one blank Activity fallback if still off, using already-granted background switching permission. While active and HA target ON, service holds a confirmed Panel/Photos display awake. Resume kiosk locally after pause; OFF and exit release the hold. Test ten cycles and wait beyond previous timeout; physical result pending.

0.8.0: HA device has Automatic brightness and Enter kiosk. Test Enter after Exit, both adaptive directions, manual brightness rejection while adaptive, and reboot from active versus paused. Boot restore is best-effort with background switching granted; secure keyguard and Samsung restrictions still apply. Test older wake after multiple OFF/ON cycles and export fresh logs if any fail.

## Optional secure Android lock screen
Opt in to **Security → Require Android unlock to interact with dashboard** to block local input while a secure lock is active. A tap requests system authentication; the dashboard remains visible. This toggle defaults off, and does not change MQTT, Photos, HA authentication or existing Android permissions.
Set a PIN/password in Android settings manually. Enable Security → Show kiosk over Android lock screen, save and resume. Test the Panel or the built-in selected-image photo frame. External photo apps may appear while locked only when they support it themselves. Choose the app and grant Usage Access to verify its actual foreground state. Existing background launch permission applies. After a restart unlock once. Settings require Android authentication, and Exit must reveal the lock screen when still locked.

## 0.9.1 first-unlock startup
After reboot enter Android PIN once, leave the screen lit, and wait for automatic kiosk foreground. Grant existing Screen wake & app switching and exclude the kiosk app from Samsung sleeping/deep sleeping apps manually if needed. No automatic permission changes. Test HA saved ON and OFF independently; the dashboard may render before MQTT connects. Export logs for boot broadcast and foreground confirmation timings if slow.

## 1.0.0 performance acceptance
Use existing permissions and MQTT settings. After update verify HA entity IDs and session, test ON/OFF, brightness, Panel/Photos, secure lock, reconnect after Wi-Fi and broker outage, and check availability after an overnight run. Compare physical response (including hardware wake) and startup time; logs report MQTT startup and slow command execution.
