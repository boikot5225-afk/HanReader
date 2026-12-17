"""First Amauta deployment target. Loopback only, no reader data."""
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
import os


class Health(BaseHTTPRequestHandler):
    timeout = 3

    def do_GET(self):
        if self.path != "/healthz":
            self.send_error(404)
            return
        data = json.dumps({"service": "amauta", "revision": os.environ["AMAUTA_REVISION"]}).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, *args):
        pass


if __name__ == "__main__":
    HTTPServer(("127.0.0.1", int(os.environ["AMAUTA_PORT"])), Health).serve_forever()
