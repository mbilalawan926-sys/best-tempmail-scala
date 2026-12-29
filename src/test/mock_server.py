#!/usr/bin/env python3
"""Mock best-tempmail API for SDK tests. Python standard library only.

Every SDK repo carries an identical copy, so all of them are tested against the
same behaviour. Tests drive it over HTTP, in whatever language they are written:

  POST /__mock/reset     body: {"routes": [ROUTE, ...]}  clears the request log
  GET  /__mock/requests  the requests received since the last reset

ROUTE = {"method": "GET", "path_suffix": "/wait", "responses": [RESP, ...]}
  The first route whose method matches (or is "*") and whose path ends with
  path_suffix wins, so list specific suffixes before general ones. Each call
  takes the next response from "responses"; the last one repeats.
RESP  = {"status": 200, "json": {...}}  or  {"status": 500, "text": "..."}
        optional "headers": {"Retry-After": "30"}

Unmatched requests get 599, which no SDK treats as success.

Run:  python3 mock_server.py [port]      (default 8765; prints READY port)
"""
import json
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qsl, urlsplit

STATE = {"routes": [], "log": [], "calls": {}}
LOCK = threading.Lock()


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):  # quiet
        pass

    def _send(self, status, body, ctype="application/json", headers=None):
        data = body.encode("utf-8") if isinstance(body, str) else body
        self.send_response(status)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Connection", "close")
        for k, v in (headers or {}).items():
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(data)
        self.close_connection = True

    def _handle(self):
        length = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(length) if length else b""
        parts = urlsplit(self.path)
        path = parts.path

        if path == "/__mock/reset":
            spec = json.loads(raw or b"{}")
            with LOCK:
                STATE["routes"] = spec.get("routes", [])
                STATE["log"] = []
                STATE["calls"] = {}
            return self._send(200, '{"ok":true}')
        if path == "/__mock/requests":
            with LOCK:
                body = json.dumps(STATE["log"])
            return self._send(200, body)

        entry = {
            "method": self.command,
            "path": path,
            "raw_path": self.path.split("?")[0],
            "query": dict(parse_qsl(parts.query, keep_blank_values=True)),
            "headers": {k.lower(): v for k, v in self.headers.items()},
            "body": raw.decode("utf-8", "replace"),
        }
        with LOCK:
            STATE["log"].append(entry)
            route = None
            for i, r in enumerate(STATE["routes"]):
                if r.get("method", "*") in ("*", self.command) and path.endswith(r.get("path_suffix", "")):
                    route = (i, r)
                    break
            if route is None:
                resp = {"status": 599, "text": "mock: no route for " + self.command + " " + path}
            else:
                i, r = route
                n = STATE["calls"].get(i, 0)
                STATE["calls"][i] = n + 1
                seq = r.get("responses") or [{"status": 200, "json": {}}]
                resp = seq[min(n, len(seq) - 1)]
        if "json" in resp:
            self._send(resp.get("status", 200), json.dumps(resp["json"]), headers=resp.get("headers"))
        elif "bytes_text" in resp:
            self._send(resp.get("status", 200), resp["bytes_text"], resp.get("content_type", "application/octet-stream"), resp.get("headers"))
        else:
            self._send(resp.get("status", 200), resp.get("text", ""), "text/plain", resp.get("headers"))

    do_GET = do_POST = do_DELETE = do_PUT = do_PATCH = _handle


def main():
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 8765
    srv = ThreadingHTTPServer(("127.0.0.1", port), Handler)
    print("READY", srv.server_address[1], flush=True)
    srv.serve_forever()


if __name__ == "__main__":
    main()
