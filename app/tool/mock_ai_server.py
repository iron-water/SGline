"""Mock OpenAI-compatible chat-completions endpoint for local end-to-end tests.

Streams a fixed LaTeX transcription as SSE so the app's real network stack,
endpoint resolution, stream decoding and insert flow are exercised without a
paid API key. Test-only helper; not part of the app.
"""

import json
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

TRANSCRIPTION = r"""$$\begin{aligned} x^2 + y^2 &= r^2 \\ \sin^2\theta + \cos^2\theta &= 1 \end{aligned}$$"""


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def do_POST(self):  # noqa: N802 (stdlib naming)
        length = int(self.headers.get("content-length", "0"))
        body = json.loads(self.rfile.read(length) or b"{}")
        if not self.path.endswith("/chat/completions"):
            self.send_json(404, {"error": {"message": "unknown path"}})
            return
        auth = self.headers.get("authorization", "")
        if not auth.startswith("Bearer ") or len(auth) < 12:
            self.send_json(401, {"error": {"message": "missing key"}})
            return
        stream = body.get("stream", False)
        if not stream:
            self.send_json(200, {
                "choices": [{"message": {"content": TRANSCRIPTION}, "finish_reason": "stop"}]
            })
            return

        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.send_header("Cache-Control", "no-cache")
        self.send_header("Connection", "close")
        self.end_headers()
        # Split mid-token to prove the decoder reassembles partial frames.
        chunks = [TRANSCRIPTION[i:i + 17] for i in range(0, len(TRANSCRIPTION), 17)]
        for chunk in chunks:
            payload = {"choices": [{"delta": {"content": chunk}}]}
            self.wfile.write(f"data: {json.dumps(payload)}\n\n".encode())
            self.wfile.flush()
            time.sleep(0.02)
        self.wfile.write(b"data: [DONE]\n\n")
        self.wfile.flush()

    def send_json(self, status, payload):
        data = json.dumps(payload).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, fmt, *args):
        print("mock-ai:", fmt % args, flush=True)


if __name__ == "__main__":
    ThreadingHTTPServer(("0.0.0.0", 8765), Handler).serve_forever()
