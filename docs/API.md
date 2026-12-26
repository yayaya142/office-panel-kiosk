# Local HTTP API — v1 (contract for HA agent)

Base http://<tablet-lan-ip>:2324/api/v1 (configurable port). HA owns automation, presence and timing. The app executes commands only. Reserve tablet's LAN IP; HA must be on directly attached private subnet. Other VLAN/subnet may be refused. Loopback allowed for diagnostics. **HTTP plaintext: trusted LAN only, no port forwarding, reverse proxy or public exposure.**

Every request carries Authorization: Bearer <device-token>. 32 random bytes encoded base64url, 43 chars. View/rotate token in PIN-protected settings; old invalid immediately. Store in HA secrets (including Bearer prefix in header). No token via URL, cookie or query. One HTTP 1.0/1.1 request per connection (Host required for HTTP 1.1); no chunked transfer or Expect; JSON responses with Cache-Control no-store. Exact paths, no query/trailing slash. Empty body except brightness. Recommended timeout 12 seconds (3s transition check plus queue/main dispatch/network); status check then bounded retry on transient failure. Don't send simultaneous opposing commands. In v0.2.0, overlapping screen commands return 409 screen_command_busy instead of occupying workers. PIN-unlocked local settings temporarily pause remote mutations (5 min of inactivity maximum); poll status and retry after maintenance_remaining_seconds reaches zero. No desired-state change on a maintenance conflict.

| Method | Path relative to /api/v1 | Body | Success |
|---|---|---|---|
| GET | /status | none | 200 status snapshot |
| POST | /screen/on | none | 200 status, actual on, activity foreground, unlocked keyguard |
| POST | /screen/off | none | 200 status, actual display STATE_OFF and non-interactive |
| POST | /reload | none | 202 {"accepted":true}; accepted, not completed HA load |
| POST | /brightness | {"level":42}, application/json | 200 {"brightness":42} |

Brightness exactly one integer 0-100; no decimal, string, boolean, duplicate or extra fields. 0 maps to min physical 1% window brightness rather than screen off.

## Status snapshot example (illustrative values)
~~~json
{
  "screen_on": true,
  "desired_on": true,
  "dashboard_loaded": true,
  "battery_percent": 92,
  "charging": true,
  "device_owner": true,
  "lock_task_active": true,
  "version": "0.2.0",
  "uptime_seconds": 3600,
  "brightness": 70,
  "api_listening": true,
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
- dashboard_loaded Boolean: allowed finished main document including login, not proof of authenticated websocket.
- battery_percent integer 0–100 or null when unavailable. charging Boolean indicates external power.
- lock_task_active true only for actual LOCKED, never screen pinning.
- version string; uptime_seconds monotonic seconds since receiver started.
- brightness desired 0–100; api_listening and battery_exempt booleans. No URLs or secrets.
- Additional fields in 0.2.0 only (original keys preserved): display_state string (on/off/doze/other); dashboard_state string (idle/loading/ready/retrying/unavailable); maintenance_remaining_seconds and manual_grace_seconds nonnegative integers (the latter is the time to next automatic-off attempt, including retry backoff); screen_test_active, cpu_lock_held, wifi_lock_held, network_available and device_admin booleans. Network available describes Android default network, not HA reachability. Held locks do not prove OEM idle survival.
- Screen-specific 409/503 includes same state snapshot plus error when available; immediate busy can return error only. Use screen_on and display_state for actual state; API 200 for off requires physical STATE_OFF. No mutation when a request is rejected as maintenance/busy/test.

## Errors
| Code | Error field | Meaning |
|---|---|---|
| 400 | invalid_level, unexpected_body, incomplete_request, bad_line_ending, invalid_header, bad_request, unsupported_framing, invalid_length, incomplete_body, request_timeout, host_required, invalid_utf8 | malformed request |
| 401 | unauthorized | missing/incorrect token |
| 403 | local_network_only | peer not local private/on-link or loopback |
| 404 | not_found | unknown path |
| 405 | method_not_allowed | wrong method |
| 409 | device_admin_required, wake_failed, lock_failed, settings_open, screen_command_busy, maintenance_active, screen_test_active, control_disabled, reload_in_progress | OS prerequisite/action unavailable, temporary local maintenance, concurrent command or reload already loading |
| 413 | body_too_large | >1024 bytes |
| 415 | expected_application_json | brightness Content-Type missing/invalid |
| 431 | headers_too_large | >8KiB / too many headers |
| 503 | operation_failed, screen_transition_not_confirmed, dashboard_unavailable, persistence_failed, server_busy | OS/UI action not confirmed / Activity unavailable / persistence or bounded queue failure |

Example {"error":"unauthorized"}. Parser may reject malformed requests before auth; never executes a command before valid token. If connection closed/timeouts due overload/network/OS kill, don't assume success.

## Examples (dummy token)
~~~bash
BASE='http://192.168.1.50:2324/api/v1'
TOKEN='EXAMPLE_ONLY_REPLACE_WITH_DEVICE_TOKEN'
curl --fail-with-body -H "Authorization: Bearer $TOKEN" "$BASE/status"
curl --fail-with-body -X POST -H "Authorization: Bearer $TOKEN" "$BASE/screen/on"
curl --fail-with-body -X POST -H "Authorization: Bearer $TOKEN" "$BASE/screen/off"
curl --fail-with-body -X POST -H "Authorization: Bearer $TOKEN" "$BASE/reload"
curl --fail-with-body -X POST -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{"level":55}' "$BASE/brightness"
~~~

Illustrative HA rest_command for its agent (not installed or executed):
~~~yaml
rest_command:
  office_panel_on:
    url: "http://192.168.1.50:2324/api/v1/screen/on"
    method: POST
    headers:
      Authorization: !secret office_panel_bearer_header
    timeout: 12
  office_panel_off:
    url: "http://192.168.1.50:2324/api/v1/screen/off"
    method: POST
    headers:
      Authorization: !secret office_panel_bearer_header
    timeout: 12
~~~
Replace fake IP with reserved LAN IP; secret stores full Bearer header. HA agent decides status polling and retry, never logs token.
