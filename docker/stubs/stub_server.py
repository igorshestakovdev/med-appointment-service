#!/usr/bin/env python3
"""Lightweight HTTP stub for external calendar and room reservation contracts."""

import json
import os
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

STORE = {}
FAIL_MODE = False


class StubHandler(BaseHTTPRequestHandler):
    def do_PUT(self):
        global FAIL_MODE
        if FAIL_MODE:
            self._send_json(503, {"error": "Simulated downstream outage"})
            return

        raw, error = self._read_request_body()
        if error is not None:
            self._send_json(400, {"error": error})
            return

        try:
            payload = json.loads(raw.decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError):
            self._send_json(400, {"error": "Invalid JSON"})
            return

        if not isinstance(payload, dict) or not payload:
            self._send_json(400, {"error": "Request body must be a non-empty JSON object"})
            return

        path = urlparse(self.path).path
        STORE[path] = payload
        self._send_json(200, payload)

    def _read_request_body(self):
        transfer_encoding = self.headers.get("Transfer-Encoding", "")
        if "chunked" in transfer_encoding.lower():
            return self._read_chunked_body()

        content_length = self.headers.get("Content-Length")
        if content_length is None:
            return None, "Missing Content-Length or Transfer-Encoding: chunked"

        try:
            length = int(content_length)
        except ValueError:
            return None, "Invalid Content-Length header"

        if length <= 0:
            return None, "Request body must not be empty"

        raw = self.rfile.read(length)
        if len(raw) != length:
            return None, "Incomplete request body"
        return raw, None

    def _read_chunked_body(self):
        chunks = []
        while True:
            line = self.rfile.readline()
            if not line:
                return None, "Malformed chunked body: unexpected EOF"
            size_part = line.split(b";", 1)[0].strip()
            try:
                chunk_size = int(size_part, 16)
            except ValueError:
                return None, "Malformed chunked body: invalid chunk size"

            if chunk_size < 0:
                return None, "Malformed chunked body: negative chunk size"

            if chunk_size == 0:
                while True:
                    trailer = self.rfile.readline()
                    if not trailer or trailer in (b"\r\n", b"\n"):
                        break
                break

            data = self.rfile.read(chunk_size)
            if len(data) != chunk_size:
                return None, "Malformed chunked body: incomplete chunk"
            chunks.append(data)

            crlf = self.rfile.readline()
            if crlf not in (b"\r\n", b"\n"):
                return None, "Malformed chunked body: missing CRLF after chunk"

        raw = b"".join(chunks)
        if not raw.strip():
            return None, "Request body must not be empty"
        return raw, None

    def do_GET(self):
        path = urlparse(self.path).path
        if path in STORE:
            self._send_json(200, STORE[path])
            return
        prefix = path.rstrip("/") + "/"
        items = [v for k, v in STORE.items() if k.startswith(prefix)]
        self._send_json(200, {"items": items, "count": len(items)})

    def do_POST(self):
        global FAIL_MODE
        parsed = urlparse(self.path)
        if parsed.path == "/__admin/fail":
            qs = parse_qs(parsed.query)
            FAIL_MODE = qs.get("enabled", ["false"])[0].lower() == "true"
            self._send_json(200, {"failMode": FAIL_MODE})
            return
        self._send_json(404, {"error": "Not found"})

    def _send_json(self, status, body):
        data = json.dumps(body).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, format, *args):
        sys.stdout.write(f"[stub] {self.client_address[0]} - {format % args}\n")
        sys.stdout.flush()


if __name__ == "__main__":
    port = int(os.environ.get("STUB_PORT", "8081"))
    ThreadingHTTPServer.request_queue_size = 128
    server = ThreadingHTTPServer(("0.0.0.0", port), StubHandler)
    print(f"Stub server listening on port {port}", flush=True)
    server.serve_forever()
