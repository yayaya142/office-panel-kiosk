# Local HTTP diagnostic API — v1 (0.8.0)
**MQTT is the only remote control plane. See [MQTT.md](MQTT.md).** HTTP is explicitly opt-in, disabled by default even when upgrading an old installation without the new flag. No reserved tablet IP is needed for HA. When enabled the API accepts only directly attached private LAN or loopback; no port forwarding, reverse proxy or public internet exposure. HTTP remains plaintext.

Base `http://<tablet-lan-ip>:2324/api/v1` (configurable port). Every request requires `Authorization: Bearer <device-token>` (43-char random base64url token, view/rotate within PIN settings; no token in URL or logs). HTTP 1.1 Host required; one request per connection, strict parser, no chunked framing. Only GET /status with empty body returns 200. Former POST screen/on, screen/off, reload, brightness routes return 405 diagnostics_read_only for authorized callers. Use MQTT for all control.
~~~bash
# illustrative local diagnosis only; never put real token in a command log
curl --fail-with-body -H "Authorization: Bearer $DIAGNOSTIC_TOKEN" http://192.168.1.50:2324/api/v1/status
~~~

## Status snapshot example (illustrative values)
~~~json
{
  "screen_on": true,
  "desired_on": true,
  "dashboard_loaded": true,
  "battery_percent": 92,
  "charging": true,
  "device_owner": false,
  "lock_task_active": false,
  "version": "0.4.0",
  "uptime_seconds": 3600,
  "brightness": 70,
  "brightness_actual": "70",
  "brightness_error": "none",
  "actual_mode": "Panel",
  "desired_mode": "Panel",
  "mode_error": "none",
  "mode_reason": "none",
  "power_error": "none",
  "api_listening": true,
  "http_enabled": true,
  "mqtt_state": "online",
  "battery_exempt": true,
  "display_state": "on",
  "dashboard_state": "ready",
  "maintenance_remaining_seconds": 0,
  "manual_grace_seconds": 0,
  "screen_test_active": false,
  "cpu_lock_held": true,
  "wifi_lock_held": true,
  "network_available": true,
  "device_admin": true
}
~~~
- screen_on actual AND interactive/display on; desired_on persisted user/HA request. Both Boolean.
- dashboard_loaded Boolean (legacy compatibility): allowed finished main document including the HA authorization page, not proof of authenticated websocket. Use dashboard_state == "ready" instead of this boolean when distinguishing a loaded dashboard from login.
- battery_percent integer 0–100 or null when unavailable. charging Boolean indicates external power.
- lock_task_active true only for actual LOCKED, never screen pinning.
- version string; uptime_seconds monotonic seconds since receiver started.
- brightness desired 0–100; api_listening and battery_exempt booleans. No URLs or secrets.
- Additional fields introduced in 0.2.0 (original keys preserved): display_state string (on/off/doze/other); dashboard_state string (idle/loading/ready/login_required/retrying/not_configured/unavailable; login_required added in 0.2.1); maintenance_remaining_seconds and manual_grace_seconds nonnegative integers (see below); screen_test_active, cpu_lock_held, wifi_lock_held, network_available and device_admin booleans. Network available describes Android default network, not HA reachability. Held locks do not prove OEM idle survival.
- New fields: http_enabled Boolean and mqtt_state string (disabled, discovering, connecting, online, reconnecting, or safe failure reason). No broker names, IPs, credentials or topics containing secrets. Screen commands are now reported by MQTT state/error; actual off requires physical STATE_OFF. No mutation on diagnostic HTTP requests.

## Dashboard state (0.2.1)
- idle: Activity initialized but no load started.
- loading: main document navigation in progress.
- ready: an allowed main document finished and is not the recognized HA authorization route. This is not proof of HA WebSocket/authentication health or that cards rendered.
- login_required: the allowed top-level HA authorization document finished on the exact same-origin path /auth/authorize (optional trailing slash; query/fragment ignored). Also updated for same-document history changes after a settled navigation. Standard HA uses this route to sign in; transient OAuth redirects may briefly report it. The app does not inspect credentials, localStorage, tokens, DOM or iframe login pages; custom SSO/error pages or changed HA routes are not guaranteed to be detected. Normal login redirects back to the dashboard and status updates to loading then ready.
- retrying: main document or renderer failure; a retry is scheduled or deferred until screen wakes.
- unavailable: no Activity, e.g. receiver-only after non-owner boot.

For backward compatibility dashboard_loaded can be true while login_required. API clients should distinguish by dashboard_state. Notify the user (if sustained) rather than repeatedly sending reload. Daily refresh is now controlled by HA. Manual reload remains available. Real HA login flow still needs Android runtime testing.

## Manual grace / physical power policy
manual_grace_seconds is the ceiling of remaining monotonic time until the **next automatic-off attempt**, not necessarily time since manual touch. Only used when desired_on=false and an actual on/wake or failed off needs correction. No deadline or expired deadline yields 0; it cannot prove actual off.
- Startup/service restart observes an already-on screen with desired off: 15 s from observation. A screen-on transition associated with ACTION_POWER_CONNECTED within 5 s before or after wake: 15 s from wake, unless the app has received touch since wake. Other observed wake (including physical power button): 120 s. Cause is heuristic; Android does not supply the exact wake cause to this app.
- Touch DOWN/MOVE/UP delivered to MainActivity with actual on and desired off resets to 120 s from the last touch. Touch outside the app and hardware button events are not observed directly. Duplicate screen broadcasts do not extend it. Touch takes precedence over charger association.
- Explicit accepted MQTT OFF cancels grace and tries lockNow immediately; it does not wait 15/120 s. Malformed or maintenance-rejected commands do not change desired; a valid command may persist its target even when the OS action fails. MQTT ON sets desired on, clears the deadline; automatic off stops. Actual screen off clears deadline. If an off attempt fails or actual off is not observed, retries after 10, 20, 40 then up to 60 s (time included in this field).
- Watchdog checks every ~1 s on / ~2 s off when scheduled; no real-time guarantee. Automatic off waits while a command, screen test, or PIN maintenance is active. Timer can be 0 while maintenance suspends action. Maintenance is independent: max 300 s from last settings interaction; see maintenance_remaining_seconds. Active Device Admin, running service and working OS are required for physical off.

## Persistence and boot
Accepted desired_on, desired_mode and brightness are synchronously persisted before OS action (defaults ON, Panel, 70). They survive normal reboot/update in the same app data, not uninstall/clear/reset. MQTT retained commands override saved fallback at replay. Brightness uses the manual global setting with WRITE_SETTINGS and verifies readback; Panel window fallback does not verify global brightness. See MQTT.md for charger guard and mode/screen independence.
BootReceiver requests service after BOOT_COMPLETED (credential-encrypted storage, first unlock may be required). No owner or HOME change for 0.4.0 trial. Android may block background launch or secure keyguard dismissal. If display is off, mode launch is deferred; if charger is connected guard prevents saved OFF before a fresh screen command. MQTT actual/availability and error report outcome. No physical boot or Doze proof yet.

## Diagnostics errors
| Code | Meaning |
|---|---|
| 400 | malformed request / body / framing / Host |
| 401 | missing or wrong Bearer token |
| 403 | peer not on directly attached private network |
| 404 | unknown route |
| 405 | invalid method or diagnostics_read_only on former write routes |
| 413 | oversized body |
| 431 | oversized headers |
| 503 | unavailable / bounded queue overload |
When disabled, no listening socket; no HTTP response. See MQTT.md for remote command errors. No real addresses, credentials or tokens are stored here.

## 0.4.0 fields
brightness is the saved target; brightness_actual is a string with manual setting readback or None. actual_mode, desired_mode, mode_reason, mode_error and power_error have the same semantics as MQTT.md. No third-party mode claim while screen off. Starting in 1.0.2 a selected external photo app may be confirmed while locked, only by foreground UsageEvents evidence as described in MQTT.md. Legacy manual grace counter is informational in Photos/unknown; automatic OFF is disabled in those modes. Daily reload scheduling is removed; use HA. MQTT screen actual combines screen_on and display_state, including unknown.

0.7.2 adds kiosk_paused and auto_brightness boolean status. MQTT stays online while paused; manual brightness unknown in adaptive mode.

0.7.3 adds boolean screen_hold_active to diagnostic status (service display wake-lock held); this is not physical proof of indefinite screen-on.

0.8.0 adds auto_brightness_actual boolean (or null if not verifiable) beside the saved auto_brightness target. Control remains MQTT; HTTP remains read-only.
