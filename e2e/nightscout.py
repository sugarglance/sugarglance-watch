#!/usr/bin/env python3
"""Fake Nightscout for the emulator tests: sample readings only, no real data.

Serves /api/v1/entries/sgv.json over HTTPS with the test certificate. The
newest reading is always "now", 112 mg/dL, Flat; older ones climb gently.
Only the token e2e-0123456789abcdef is accepted.

    python3 e2e/nightscout.py <cert.pem> <key.pem> [port]
"""
import json, ssl, sys, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

TOKEN = "e2e-0123456789abcdef"

class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        url = urlparse(self.path)
        q = parse_qs(url.query)
        if url.path != "/api/v1/entries/sgv.json":
            return self.reply(404, {"error": "not found"})
        if q.get("token", [""])[0] != TOKEN:
            return self.reply(401, {"status": 401, "message": "Unauthorized"})
        now = int(time.time() * 1000)
        count = int(q.get("count", ["24"])[0])
        entries = [{"type": "sgv", "sgv": 112 - i * 2, "date": now - i * 300_000, "direction": "Flat"}
                   for i in range(count)]
        self.reply(200, entries)

    def reply(self, code, body):
        data = json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

if __name__ == "__main__":
    cert, key = sys.argv[1], sys.argv[2]
    port = int(sys.argv[3]) if len(sys.argv) > 3 else 8443
    server = ThreadingHTTPServer(("0.0.0.0", port), Handler)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(cert, key)
    server.socket = ctx.wrap_socket(server.socket, server_side=True)
    print(f"fake Nightscout on https://0.0.0.0:{port}", flush=True)
    server.serve_forever()
