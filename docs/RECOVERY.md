# Recovery / rollback — 0.4.0

For the no-owner trial use normal Android Home/Recents; app does not replace launcher. From persistent notification tap for protected PIN settings (or 5 corner taps in Panel). Release kiosk / Device Owner stops service and removes admin/management where present; with no owner, simply stops control and releases admin. PIN-protected settings and HA login kept. If setup is lost, disable Device Admin in Android Settings > Security > Device admin apps before uninstall.

## Return to 0.3.0 without deliberate data deletion
Stop HA commands/automations targeting this tablet (user/HA agent only), open kiosk settings and temporarily disable MQTT if needed. Do not clear data or uninstall. Use signed compatibility rollback, old release source rebuilt with versionCode 6 (0.4.0 is 5).
```bash
adb -s <approved-serial> install -r OfficePanelKiosk-0.3.0-rollback.apk
```
Original 0.3.0 APK code 4 is **not** a normal downgrade from code 5. The rollback APK has same package and certificate; expected to retain existing config and login, not physically tested. New preferences ignored by old code. 0.3.0 returns to Panel behavior, old 120s grace, no Photos mode; ensure screen commands are safe. Reenable MQTT if disabled. If user/HA agent cleans obsolete 0.4 discovery, clear ONLY retained `homeassistant/select/office_panel_<ID>/mode/config` and `homeassistant/sensor/office_panel_<ID>/actual_mode/config` with zero-length retained messages, plus obsolete mode-specific retained topics under this ID if desired. Do not clear other tablet's IDs/commands. Old device name may be restored. Future update must be code >=7 after rollback.

## Remove trial completely (only with approval)
Release from protected settings, then Android settings remove Device Admin and revoke Appear on top, Usage access, Change system settings, battery optimization exemption and notification access. Restore recorded adaptive/brightness, battery and secure-lock settings. Remove kiosk from Never sleeping apps if added. Uninstall kiosk only (deletes its own data/credentials/WebView login); revoke unknown-source permission and USB debugging if newly granted. Resume the original Fotoo via normal launcher; restore any manually paused Tasker profiles. No changes to HA Companion, Fotoo, Tasker, accounts or home required. HA agent may remove kiosk discovery for that ID if desired; app will publish offline on graceful disconnect or LWT timeout. Never delete photo app data.

If previously owner-managed, do not blindly remove/clear data. Older release uses deprecated clearDeviceOwnerApp and cleanup best effort; not proven on API30 in this environment. Legacy signed emergency build RECOVERY=1 from source offers explicit release activity for authorized ADB; not tested. Factory reset deletes all apps/accounts/files; last resort only with explicit approval after backups. No reset is needed for this trial.
