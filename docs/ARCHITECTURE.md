# Architecture

- MainActivity: one fullscreen landscape activity, same-origin WebView, native settings gated by PIN. Corner touches observed after normal dispatch. No JS bridge or web debugging. Cookies/DOM storage remain private to Android WebView; no native HA password/token handling. Normal browser login persists subject to HA session expiry.
- Config: private SharedPreferences store URL, port, refresh, brightness, desired state, per-install 256-bit random API secret. PIN PBKDF2-HMAC-SHA256 (120,000 iterations, 128-bit random salt), constant-time digest comparison, 30-s cooldown after five failed attempts. Token is private app data, not encrypted against root/compromised OS; Android backups disabled, FLAG_SECURE prevents screenshots, token only shown in protected settings.
- KioskService: sticky foreground service, persistent notification, partial CPU WakeLock and Wi-Fi high-performance lock while listening, released on shutdown; API 34+ specialUse FGS type. Costs battery; OEM behavior needs testing. Battery optimization exemption necessary for local HTTP without cloud. Service dispatches OS actions to main thread and serializes concurrent screen commands.
- LocalServer: bounded small HTTP 1.0/1.1 parser, no runtime dependencies. One request/connection, 3 workers, 8 queued sockets, socket read timeout, 8 KiB headers, 1 KiB body, rejects duplicate headers, transfer encoding and Expect. Loopback or directly connected private/link-local peers only; trusts actual peer not forwarded headers. Wildcard bind handles IP changes. No requests, URLs, tokens, PINs, addresses logged. HTTP plaintext; isolate trusted LAN, never port forward. New port bind failure retains old server.
- ApiRouter, ScreenPolicy, HttpCodec, Origin: pure Kotlin/JVM logic, tested without Android.
- KioskAdmin (force-lock policy), BootReceiver (boot/package replacement), HOME alias enabled only when full owner kiosk activated; exact allowlisted lock mode, no screen pinning as fallback. Clear explicit policies before deprecated clearDeviceOwnerApp. No factory reset call. Optional signed recovery variant built separately, excluded from normal APK.

## Screen state
Actual state = PowerManager.isInteractive AND Display.STATE_ON. Desired state stored independently. Screen/on: persist desired on, short bright wake lock (API 28-32) and Activity setTurnScreenOn, bring dashboard foreground; verify no locked keyguard. Device Owner background activity start exemption. Screen/off: active Device Admin required; lockNow, not black image. Missing admin refuses before persistence. OS action failure after persistence still exposes actual/desired separately; wait up to 3s for transition after dispatch. Duplicates don't call lockNow/wake if already achieved; don't reload WebView. Remote off cancels grace.
- Desired off + charger-related screen wake: 15s (5s association window between broadcasts).
- Other wake, including physical power-button: 120s; exact physical origin not generally exposed by Android, therefore heuristic.
- Touch during temporary wake: 120s from latest touch, then sleep again. Manual power button off while desired on is respected until a new HA on command. KEEP_SCREEN_ON prevents ordinary inactivity timeout.
- Brightness 0 maps to min 1% window brightness to avoid blacking out screen; not global setting.

## WebView
Only exact configured scheme/host/port allowed for navigation; main-frame request interception + redirect checks. Subresources follow WebView behavior (external cards may load); mixed content blocked, TLS errors cancel, file/content access disabled. External SSO not supported. Native text selection/action mode/zoom disabled, CSS suppresses callout; normal tap, drag, long-press delivered to web page; shadow DOM behavior may differ. Dashboard loaded means allowed HTML finished, not authenticated or healthy HA websocket.

Display off: visibility INVISIBLE and onPause; on wake visible/onResume without reload. Native document visibilitychange is expected, but must validate against actual Chromium/HA; no fake event or visibilityState override. Main document error/timeout (35s) triggers Connecting to Home Assistant surface and 2,4,8,16,32,60s backoff; onRenderProcessGone detaches/destroys old view and recreates, as official docs require. Short websocket outages left to HA; reliable generic post-load SPA hung detection isn't available without HA-specific instrumentation. Explicit reload provided.
Daily refresh at preset time (default 04:30), first off-screen moment after time, at most once per calendar date. If Activity absent, queue until off-screen Activity exists; transiently resume hidden WebView to load, pause on completion/failure. No intentional screen wake. Best effort if OS kills process.

## Official references
- https://developer.android.com/work/dpc/dedicated-devices/lock-task-mode
- https://developer.android.com/reference/android/app/admin/DevicePolicyManager — lockNow force-lock policy; setKeyguardDisabled API 23; setLockTaskFeatures API 28; clearDeviceOwnerApp API 21 deprecated API 26 (testing-only and best-effort).
- https://developer.android.com/reference/android/app/Activity — setTurnScreenOn/setShowWhenLocked API 27.
- https://developer.android.com/guide/components/activities/background-starts — Device Owner DPC exemption.
- https://developer.android.com/training/monitoring-device-state/doze-standby — exempted apps may use network and partial locks during idle; OEM varies.
- https://developer.android.com/develop/background-work/services/fgs/service-types — specialUse FGS + permission API 34.
- https://developer.android.com/develop/ui/views/notifications/notification-permission — API 33+.
- https://developer.android.com/reference/android/webkit/WebView and https://developer.android.com/reference/android/webkit/WebViewClient
- https://developer.android.com/develop/ui/views/layout/webapps/handle-termination
- https://developer.android.com/about/versions/16/setup-sdk — compile/target 36.

## Limits
Non-owner cannot guarantee lock nor background wake. Secure system credential blocks unattended unlock. Force-stop, powered-off tablet, network loss, OEM deep sleep, revoked permissions or OS restrictions may prevent command reception. API 30 emulator does not prove Samsung. See TESTING for precise results. No access to real HA or physical device performed.
