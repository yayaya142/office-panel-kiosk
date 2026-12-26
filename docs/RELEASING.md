# Releases and updates

Repository: https://github.com/yayaya142/office-panel-kiosk

## Release status
0.4.0 is a signed validation candidate (versionCode 5). No real SM-T290 or Android emulator acceptance test was completed; see [TESTING](TESTING.md). A compatibility rollback APK uses versionCode 6. Therefore the next upgrade must be at least versionCode 7, including after a rollback.

GitHub Releases is the planned update distribution path. 0.4.0 **does not** contain an in-app updater. Do not infer that opening the repository enables automatic updates.

## Maintainer checklist
1. Change versionName and versionCode in version.properties (strictly increasing; never reuse released codes).
2. Run host core and MQTT tests and record scope/results. Run Android verification on a disposable emulator/approved device before claiming Android compatibility. Keep CHANGELOG and affected docs current.
3. Build using scripts/build-apk.sh (see README). Sign locally using the original private signing key, kept outside Git. Never upload the keystore, password file, MQTT credentials, real HA URL, PIN, diagnostic token, or device ID. Never print secrets in CI.
4. Verify with apksigner verify --verbose --print-certs and compare signer SHA-256 against the established release certificate. Check application ID and versionCode; verify ZIP alignment.
5. Publish only the verified APK as a GitHub Release asset. Attach SHA-256 and accurate release notes (include tested/untested conditions). Use tag v<versionName>. Do not mark an unvalidated build as proven. A rollback build is a separate asset and must not be selected as the normal update.
6. Use the same package name and signing identity for all future versions. Do not uninstall existing installation just to update. Back up the signing key and password independently in secure storage.

## Planned in-app update (0.5.0 milestone)
- A manual Check for updates button in PIN-protected settings only.
- Public repository GitHub Releases over HTTPS, without embedded access token.
- Compare actual versionCode, not just display name. Reject non-increasing versions, incorrect application ID or signing certificate; validate asset size, hash and download limits before opening the installer. Reject draft/prerelease/rollback assets unless deliberately selected under a documented policy. Use exact intended release asset, not arbitrary executable links.
- Save update in app-private storage, use a bounded download and clean up stale/failed files. Do not download or install silently in background. User explicitly confirms via Android installer; Android 8+ may require Install unknown apps for Office Panel Kiosk (REQUEST_INSTALL_PACKAGES). No Device Owner or root required for user-confirmed installation.
- Preserve configuration and WebView login; service resumes after package replacement where OS permits. Do not change mode, screen state, MQTT or HA policy as part of checking for updates.
- Failure and offline operation must not affect the dashboard or MQTT. Test invalid APK, wrong signer, wrong package, stale/rollback version, network failure, permission denied and update cancellation, then real API30 upgrade preserving data.

For rollback/recovery see [RECOVERY](RECOVERY.md).
