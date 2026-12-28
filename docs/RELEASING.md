# Releases and updates

Repository: https://github.com/yayaya142/office-panel-kiosk

## Release status
1.0.2 is a signed validation candidate (versionCode 25) for the external lock-screen Photos fix. Partial physical field acceptance was subsequently reported by the operator; the maintainer did not independently run Android device/emulator acceptance. See [TESTING](TESTING.md). A compatibility rollback APK uses versionCode 6. The next ordinary upgrade must be at least versionCode 26 (higher if a recovery build reserved that code).

GitHub Releases is the distribution path. 0.5.0 includes the in-app updater; publishing a valid non-draft, non-prerelease GitHub Release is still necessary. The repository is public; no token is embedded in the APK.

## Maintainer checklist
1. Change versionName and versionCode in version.properties (strictly increasing; never reuse released codes).
2. Follow AGENTS.md: update README.md, CHANGELOG.md, BACKLOG.md and affected documentation. Run scripts/check-release-docs.sh (also called by the ordinary APK build). Keep the remote source/README aligned with the published release, and disclose any blocked remote sync. Run python3 scripts/check-privacy.py before source push, and with --apk <signed-apk> before release asset publication. Run host core and MQTT tests and record scope/results. Run Android verification on a disposable emulator/approved device before claiming Android compatibility. Keep CHANGELOG and affected docs current.
3. Build using scripts/build-apk.sh (see README). Sign locally using the original private signing key, kept outside Git. Never upload the keystore, password file, MQTT credentials, real HA URL, PIN, diagnostic token, or device ID. Never print secrets in CI.
4. Verify with apksigner verify --verbose --print-certs and compare signer SHA-256 against the established release certificate. Check application ID and versionCode; verify ZIP alignment.
5. Publish only the verified APK as a GitHub Release asset. Name the single ordinary APK asset exactly OfficePanelKiosk-<versionName>.apk. The GitHub asset API must expose its sha256 digest; it is mandatory for the updater. Attach SHA-256 in release notes for human verification, and include accurate release notes (include tested/untested conditions). Use tag v<versionName>. Do not mark an unvalidated build as proven. A rollback build is a separate asset and must not be selected as the normal update.
6. Use the same package name and signing identity for all future versions. Do not uninstall existing installation just to update. Back up the signing key and password independently in secure storage.

## In-app update (0.5.0+, first setup support from 0.5.3)
- A manual Check for updates button at the top of first setup before any HA or PIN configuration (0.5.3+), and in local settings for configured devices (PIN if enabled); automatically downloads and verifies a newer tagged release, then shows Install update.
- Public repository GitHub Releases over HTTPS, without embedded access token.
- The same immutable release tag is reported as current. An APK with a different tag must have an actual versionCode greater than the installed versionCode before install; the APK must have the versionName of the tag. Reject non-increasing versions, incorrect application ID or signing certificate; validate asset size, hash and download limits before opening the installer. Reject draft/prerelease/rollback assets unless deliberately selected under a documented policy. Use exact intended release asset, not arbitrary executable links.
- Save update in app-private storage, use a bounded download and clean up failed downloads and cache files older than 24 hours on the next check. Do not download or install silently in background. User explicitly confirms via Android installer; Android 8+ may require Install unknown apps for Office Panel Kiosk (REQUEST_INSTALL_PACKAGES). No Device Owner or root required for field-confirmed installation.
- Preserve configuration and WebView login; service resumes after package replacement where OS permits. Do not change mode, screen state, MQTT or HA policy as part of checking for updates.
- Failure and offline operation must not affect the dashboard or MQTT. Host tests cover release/asset/redirect/archive acceptance predicates. Invalid APK parsing, real signature verification, permission denial, installer cancellation, update transport, and API30 upgrade preserving data must still be verified on Android. See TESTING.

For rollback/recovery see [RECOVERY](RECOVERY.md).


## First publication
1. The repository must have an initial commit. Push the reviewed source without private keys, credentials or APKs.
2. Open https://github.com/yayaya142/office-panel-kiosk/releases/new; tag v1.0.2, release title 1.0.2, attach the signed OfficePanelKiosk-1.0.2.apk. Do not mark draft/prerelease if you want the stable updater to see it. Label the release as a validation candidate and include the test scope and its SHA-256.
3. Confirm the latest-release API returns the expected uploaded asset with its SHA-256 digest: https://api.github.com/repos/yayaya142/office-panel-kiosk/releases/latest
4. For the next version (e.g. 0.8.1), raise versionCode to at least 21, rebuild with the same signer, create a new immutable stable tag and asset. Do not replace an existing version asset.

## Connector-only publication
When direct release asset upload is unavailable, sync the reviewed source to main by a fast-forward commit. Stage only the locally signed APK and a narrowly scoped one-version workflow on a separate release-assets/v<versionName> branch. The GitHub Actions workflow verifies the APK SHA-256, creates the immutable tag targeting the main source commit, publishes the exact APK with the built-in repository token (contents: write), downloads the published asset to verify its bytes and checks latest-release metadata. Never upload signing keys, passwords, logs or local data. Verify workflow success, tag/asset digest and main version before announcing publication; no browser or credentials required.

After verified publication, delete the isolated temporary branch with an expected-head lease; verify main remains unchanged. Do not merge the temporary APK/workflow branch.
