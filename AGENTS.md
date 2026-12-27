# Office Panel Kiosk — project instructions

## Mandatory release workflow (every version, including patch / smoke-test builds)

- Treat `version.properties` as the single source of truth. Increase versionCode monotonically and choose an appropriate versionName.
- **Always update README.md before building or delivering a new release.** Its current-version heading, APK filename, installation/update commands, feature descriptions, settings navigation, prerequisites, permissions, defaults, limitations and versionCode must accurately reflect the new build. Preserve explicitly historical version references where meaningful.
- Update CHANGELOG.md with a new entry at the top, BACKLOG.md where progress or acceptance changes, and affected docs (especially DEVICE_SETUP.md, RELEASING.md, TESTING.md and RECOVERY.md). Be concise; never claim a physical Android test from host tests.
- Run `./scripts/check-release-docs.sh` (also enforced by the ordinary APK build), applicable tests, and APK signature/package/version/alignment checks. If the documentation check fails, fix the documentation; do not bypass it.
- Commit source and documentation together before creating the source archive. Run the privacy gate before every public source push and APK publication; never publish personal names, private device details, raw diagnostics, internal paths, or real configuration. Keep deployment-specific notes outside Git. Keep the original signing key and password private and outside Git.
- **Publish every completed signed release to GitHub (standing user authorization, 2026-12-26).** Do not wait for a separate request; use available authorized access and verify release asset and source. If access is blocked, report the exact remaining action. Never upload signing material.
- Keep the GitHub repository source and README on the same version as the GitHub Release. Check the remote README and version.properties before calling a release published or synchronized. Publish only with authorization and available access; if remote publication/sync is blocked, disclose the local vs. remote versions and provide the exact remaining steps. Do not update only the remote README to advertise code that is not there.
- Use a stable tag `v<versionName>` and exact asset `OfficePanelKiosk-<versionName>.apk`; verify the uploaded asset SHA-256 and latest-release metadata. Do not reuse tags or versionCodes, silently install updates, or remove app data to update.

## Project constraints

- English in-app UI; use the requester’s preferred language for collaboration.
- HA owns automation decisions; the app renders the supplied dashboard and executes local control. Do not modify HA, MQTT credentials, Android ownership/launcher, or permissions without explicit approval.
- Retain the established application ID, signing identity, HA session and MQTT device identity on upgrades. Never distribute private keys, passwords or real device secrets.
- Keep changes focused, test regressions, record remaining physical acceptance in BACKLOG.md, and use small patches for small changes.
