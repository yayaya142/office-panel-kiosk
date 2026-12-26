"""Host-only regression test for the acceptance client; loopback fake, no Android/HA."""
import contextlib
import io
import json
import runpy
import sys
import threading
import unittest
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from unittest.mock import patch

SCRIPT = Path(__file__).resolve().parents[1] / "scripts" / "acceptance.py"

class AcceptanceClientTests(unittest.TestCase):
    def check_client(self, args, expected, charging=True, expected_exit=0):
        received = []
        state = True
        class Fake(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass
            def handle_request(self):
                nonlocal state
                received.append((self.command, self.path))
                if self.headers.get("Authorization") != "Bearer dummy-fixture":
                    self.send_error(401)
                    return
                if self.path.endswith("/screen/on"):
                    state = True
                elif self.path.endswith("/screen/off"):
                    state = False
                data = {"screen_on": state, "desired_on": state,
                        "display_state": "on" if state else "off", "charging": charging,
                        "battery_percent": 75, "dashboard_state": "ready",
                        "device_admin": True, "device_owner": False, "uptime_seconds": 30,
                        "brightness": 70}
                body = json.dumps(data).encode()
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
            do_GET = do_POST = handle_request
        with HTTPServer(("127.0.0.1",0), Fake) as server:
            worker=threading.Thread(target=server.serve_forever,daemon=True)
            worker.start()
            try:
                base=f"http://127.0.0.1:{server.server_port}"
                output=io.StringIO()
                with patch.object(sys,"argv",[str(SCRIPT),base,"--confirm-screen-control",*args]),                      patch("getpass.getpass",return_value="dummy-fixture"), contextlib.redirect_stdout(output):
                    with self.assertRaises(SystemExit) as result:
                        runpy.run_path(str(SCRIPT),run_name="__main__")
                self.assertEqual(result.exception.code,expected_exit)
                self.assertEqual(received,expected)
                self.assertNotIn("dummy-fixture",output.getvalue())
            finally:
                server.shutdown()
                worker.join(2)
    def test_first_on(self):
        self.check_client(["--cycles","0","--probe-on"],
                          [("POST","/api/v1/screen/on"),("GET","/api/v1/status")])
    def test_long_off_no_poll_and_power_check(self):
        self.check_client(["--cycles","0","--long-off-hours","0.000001","--expect-power","battery"],
                          [("GET","/api/v1/status"),("POST","/api/v1/screen/off"),("POST","/api/v1/screen/on"),("GET","/api/v1/status")],charging=False)
    def test_mismatched_power_no_screen_command(self):
        self.check_client(["--cycles","0","--long-off-hours","0.000001","--expect-power","battery"],
                          [("GET","/api/v1/status")],charging=True,expected_exit="No valid initial status / power source mismatch")
if __name__=="__main__":
    unittest.main(verbosity=2)
