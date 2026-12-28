# Office Panel Kiosk — Backlog

Last updated: 2026-12-28
Current release: 1.0.2 (build 25). Partial external Photos field acceptance recorded; other secure-lock guard, upgrade and reliability acceptance remains open. Historical issues below describe generic regression cases.

- [ ] **OPK-021 (1.0.2): External lock-screen Photos — partial field acceptance.** Anonymized operator report based on HA history; not independently reproduced by the maintainer.
  - [x] Five OFF → Photos → ON cycles: 5/5, screen ON and actual Photos within approximately three seconds; transient `mode:screen_off_deferred` clears to `none`.
  - [ ] Leaving Photos: actual became unknown while screen remained ON after manual interaction; explicit Home action not verified.
  - [ ] Panel → Photos while securely locked: not yet tested.
  - [x] Brief charger reconnect: Photos confirmed after short connect/disconnect pulses.
  - [ ] Sustained charging / overnight operation: pending.
  - [x] Reboot followed by first Android PIN unlock: operator reported working.
  - [ ] Remaining negative and security cases: unsupported external app, Usage Access revoked, no false Photos, settings stay protected.

- [ ] **OPK-020 (1.0.1): Secure-lock input protection.** Verify opt-in locked Panel blocks touch, keyboard and accessibility navigation; tap opens Android authentication, cancel stays locked; after unlock fresh gestures work; default-off upgrade, Photos and MQTT unchanged. Physical testing pending.

## P0 — Usability and reliable device control

- [ ] **OPK-019 (1.0.0): Performance and keepalive hardening.** Shorter keepalive/backoff, delta-only acknowledged state batches, preferred NSD fast path, immediate telemetry and lazy first Panel WebView in Photos. Host tests verify state traffic, silent TCP failure and recovery; measure physical HA command-to-screen response, startup, overnight connectivity, Wi-Fi/broker restart, and compare Android battery/CPU behavior. No ownership/permission/credential changes. Field testing reported 0.9.1 boot works much better.

- [ ] **OPK-018 (0.9.1): Slow first-unlock startup.** Field testing reported 0.9.0 auto-restored on second screen wake, delayed first startup; subsequently reported 0.9.1 works much better. New boot broadcast fast path (already lit own surface, saved ON, permission), immediate event-driven restore, bounded ten-attempt boot retries and nonblocking retained MODE during boot. Verify time from first PIN unlock to visible kiosk and MQTT ready, with Wi-Fi normal/delayed and saved OFF/paused cases. Export logs if slow; Android broadcast latency remains outside app control.

- [ ] **OPK-017 (0.9.0): Optional lock-screen display.** Panel and built-in local slideshow above secure Android keyguard; settings require Android unlock. Verify with PIN on both tablets: HA ON/OFF, mode switches, Exit/Enter, settings auth cancellation, restart (first manual unlock), external photo app deferral, and persistence of selected photos/session. Field testing confirmed Panel over secure lock on Android 11 test tablet with 0.9.0; other cases remain unverified. Visible dashboard remains interactive; no claim that local-only access alone guarantees security.

### 0.8.0 — implemented; physical acceptance pending

- [ ] **OPK-013: HA automatic brightness control.** Implemented MQTT switch with observed and requested state, acknowledgments/errors, reconnect behavior, and system-settings permission handling. Manual brightness must not silently override adaptive mode. Verify both tablets.
- [ ] **OPK-014: Android 11 test tablet wake remains unreliable after 0.7.3.** 0.8.0 tries blank Activity first, then legacy pulse and a bounded repeat; collect fresh 0.8.0 logs immediately after a failed ON; distinguish legacy pulse, wake Activity, actual display state, secure lock and Samsung power/background restrictions. Verify 10 consecutive HA OFF/ON cycles on the old tablet and regressions on the newer one. Do not label previous fallback as physically successful.
- [ ] **OPK-015: Enter kiosk from HA.** Implemented a non-retained MQTT Discovery button (paired with Exit kiosk) that explicitly resumes a locally paused, configured device via the still-running receiver, reconciles saved desired screen/mode, and reports result. Reject retained/replayed button events; respect secure Android lock and permission limits, preserve local escape and avoid silent Device Owner changes.
- [ ] **OPK-016: Automatically restore kiosk after reboot.** Boot/package receiver now explicitly arms service restore even without managed Device Owner. Test the non-owner background launch path on Android 11 and 13 using existing granted permissions; restore previously active kiosk without manual launcher countdown, respecting explicit persistent pause, HA desired OFF, boot/unlock and OS restrictions. Verify actual device restart, MQTT reconnection and restoration of Panel/Photos. Do not provision Device Owner, alter launcher, or reset accounts without explicit authorization.


- [ ] **OPK-001: Temporary Exit Kiosk (without destructive release).**
  - **Implemented in 0.5.2; awaiting physical acceptance.** Five-second recovery offer on manual launcher entry; choose Open settings / skip kiosk and enter PIN, or wait to enter. Top-right hold (~2.2s) and more forgiving 5-tap gesture. Exit Kiosk and Resume kiosk in protected settings, not a permanent dashboard overlay.
  - Return to Android Home for normal use, temporarily suspend automatic foreground/mode restoration and kiosk screen-control actions; maintain MQTT telemetry while enabled; keep persisted desired state, configuration, HA session, MQTT identity and existing permissions.
  - Re-enter kiosk via manual launcher countdown, explicit Resume kiosk or HA Enter kiosk. Notifications open protected settings; automatic HA wake/boot/mode events do not show countdown or override persistent local pause. Keep full `Release kiosk / Device Owner` separate with its existing warning.
  - Acceptance: leave and re-enter repeatedly without uninstall, clear data, regrant permissions, or losing HA login. Verify both ordinary fullscreen and explicitly authorized managed lock-task behavior; do not provision Device Owner for the current trial.
  - Normal Android bars in paused/maintenance state. Full Release remains separate. Screen pinning / Device Owner HOME constraints may require OS-specific intervention. No reset or new owner setup.

- [ ] **OPK-002: Complete wireless APK update acceptance.**
  - Field testing reported unsupported release tag; verified GitHub release tag was 0.5.4 without the mandatory v prefix. APK digest matched the signed build. 0.5.3 introduced first-setup update access.
  - Publish exact signed asset `OfficePanelKiosk-1.0.2.apk` under stable tag `v1.0.2` with GitHub SHA-256 digest. Do not distribute the private signing key, credentials, real HA URL or device IDs. Public source sync is separate from release-asset publication.
  - Test older 0.5.x -> 0.6.0 stable release over Wi-Fi without cable/uninstall. 0.5.2 is available for in-place cable installation if the older updater is not ready. Verify versionCode, same signer, settings, MQTT ID and retained HA session. Capture actionable status on no release, permission denied, invalid asset, network/digest/installer failure.

## P1 — HA session and dashboard behavior

- [ ] **OPK-003: Verify persistent HA login end-to-end.**
  - Existing implementation: embedded Android WebView, JavaScript, DOM storage, first-party cookies and cookie flush; no manual storage of HA username/password, no deliberate clearing of WebView data on reload or normal update.
  - Acceptance: sign in once with the desired HA user. Reload; close/reopen; switch Panel/Photos; change dashboard content and reload; reboot tablet; then install same-signed patch. Verify dashboard uses the same HA user and does not request login again when HA session is valid and origin remains unchanged.
  - Treat explicit HA logout/revocation/expiry, changed scheme/host/port, uninstall or Clear app data as exceptions. Do not circumvent HA authentication; display `login_required` on real login page and allow normal HA reauthentication.
  - 0.5.2 flushes cookies on exit, teardown, and URL changes without clearing WebView storage. Initial login on physical tablet reported working; persistence across all listed cases remains unverified.

- [ ] **OPK-004: Seamless dashboard refresh after HA edits.**
  - Keep dashboard rendering as HA's responsibility. Do not edit or rebuild the dashboard.
  - 0.5.2 moves PIN-protected `Reload dashboard` to the top of settings. Non-retained MQTT reload button still available while active. Current code has no always-on reload timer.
  - Acceptance: edit the existing dashboard in HA; if live frontend update is insufficient, refresh via one action or HA automation/MQTT without losing login or interrupting Photos mode. Evaluate whether a user-controlled automatic reload is needed, avoiding aggressive polling and redundant logins.

## P2 — Design and dashboard care

- [ ] **OPK-005: Redesign the app's English settings UI.**
  - **Implemented in 0.6.0; physical feedback pending.** Two-pane native settings with persistent navigation, grouped content, switches and fixed Save. No persistent dashboard chrome.
  - Modern, clear tablet-friendly layout: readable typography, spacing, grouped sections, meaningful status, accessible buttons, update/exit controls easy to find after PIN unlock.
  - Preserve all existing functionality. No decorative controls, no editing the HA dashboard, no unrelated features.

- [ ] **OPK-006: Optional PIN and dashboard care acceptance (0.6.0).**
  - Verify PIN removal / creation, PIN-less first setup, exit and startup recovery, and in-place upgrade retaining all HA/MQTT data.
  - Verify optional one-minute pixel shift in visible idle Panel only; Photos and sleep unaffected. Verify explicit disconnected frontend watchdog, unknown-state fail-safe and cooldown, and MQTT availability heartbeat after idle.
  - Physical acceptance: test both tablets, including Samsung background process survival; visual layout check on actual tablet.

- [ ] **OPK-007: Photos-only setup acceptance (0.6.1).**
  - Field testing reported the dashboard URL was required despite selecting a photo application. Now either valid dashboard URL or selected photo app suffices; photo-only selects Photos, skips dashboard load and rejects Panel/reload until configured.
  - Test setup, reopen, restart, MQTT commands and add a dashboard later on both tablets. Check password reveal/hide icons for typed MQTT password and PIN fields.

- [ ] **OPK-008: Save stays on current tab and actionable MQTT diagnostics (0.6.2–0.6.3).**
  - Field testing reported Save returns to Overview and Refresh MQTT shows unavailable. Implemented preserved selected page/scroll, save timestamp, automatic status, paused/disabled messaging, independent login test, reconnect and log file/copy/share.
  - Verify on both tablets, including paused startup, first setup, valid/invalid credentials, actual HA control and log persistence/export. Android 13 field report on 0.6.2 confirms successful auto/manual broker login while locally paused; live receiver and HA topics not verified. 0.6.3 shares a complete timestamped .txt attachment; verify recipient can open it, old logs survive upgrade, and new phase/timing logs omit secrets.

- [ ] **OPK-009: Continuous MQTT, emergency exit, wake and adaptive brightness (0.7.2).**
  - Field reports screen OFF works but ON may fail. Previous Android 13 Photos path returned false without attempting wake. New blank wake Activity attempts both modes with overlay permission; verify on actual Android 13 test tablet and Android 11 test tablet, secure screen lock and app switching.
  - Verify MQTT remains online during pause/exit, reboot and update; disabled MQTT/release stops receiver; other control blocked while paused. HA Exit kiosk nonretained, no replay on reconnect, local resume and lock task behavior; test with settings/PIN open, Photos foreground and display OFF.
  - Verify permissions card states refresh after system dialogs; adaptive/manual system brightness change, no manual HA override while adaptive. Samsung battery restrictions remain manual.

- [ ] **OPK-010: Permission checklist and wake restore (0.7.1).**
  - UI now shows permission counts on Overview, red/green status cards, first-setup access, and restore status. User requests publishing every finished version to GitHub.
  - Wake and user-present events arm bounded re-entry, respecting paused/maintenance and secure lock. Verify wake from launcher/Photos/Panel, new permission grants, HA Exit kiosk keeping pause after power-cycle, and manual resume.

- [ ] **OPK-011: Local screen test while paused (0.7.2).**
  - Regression: explicit local OFF/ON test should be available while paused if the receiver and required permissions are active. Preserve HA target/pause; show accurate missing prerequisites.

- [ ] **OPK-012: Intermittent older Android wake and display timeout (0.7.3; GitHub #1).**
  - Regression: intermittent wake failures after successful OFF on older Android. Confirm legacy wake fallback, screen hold and explicit pause separately.
  - Add bounded legacy-to-Activity fallback; confirmed mode display hold only while active and desired ON. Verify 10 consecutive OFF/ON cycles and at least 10 minutes over the prior timeout on Panel and Photos; pause, OFF, maintenance and physical lock must release hold. Preserve HA session, MQTT and settings; current physical test pending.

## Acceptance status
- OPK-001–012: implementation review completed. Existing host core and MQTT/updater regression suite covers relevant policy, transport and input validation. The remaining tasks are device acceptance (not claimed complete); see TESTING. Dashboard changes remain HA-owned and no aggressive periodic reload is added.
- OPK-013–016: code implemented in 0.8.0 with host coverage and release verification; actual Samsung screen, permission, reboot, HA Discovery and update/login tests need physical access. No device reset, ownership or launcher changes performed.

## Notes / operating rules

- Prioritize P0/P1 over visual polish. Patch releases for small changes.
- Preserve original package name and signing identity, HA session, MQTT identity and settings across updates.
- Do not change HA automations, device ownership, Android launcher, permissions or installed apps without approval.
- After verified GitHub release and correct tag/asset digest, delete only the temporary release-assets branch (with an expected-head lease); verify main and release are unchanged. Do not merge staging APK/workflow branches into main. GitHub recent-push banners may still be visible after deletion.
- Never call a host/static test a physical tablet pass. Record device, version and result for each acceptance check.
