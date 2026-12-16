"""One-off probe: does the local gateway accept an inline PNG and stream SSE?

Scratch check, not a test. Run from the app directory:
    python tool/probe_gateway_vision.py
"""

import base64
import json
import os
import struct
import zlib
import urllib.request

BASE = os.environ.get("SGLINE_GATEWAY_URL", "http://127.0.0.1:8080/v1/chat/completions")
MODEL = os.environ.get("SGLINE_PROBE_MODEL", "vision-model")


def tiny_png(width=48, height=48, rgb=(210, 40, 40)):
    """A real, valid PNG so the gateway's image decoder is actually exercised."""

    def chunk(kind, data):
        return (
            struct.pack(">I", len(data))
            + kind
            + data
            + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)
        )

    raw = b"".join(b"\x00" + bytes(rgb) * width for _ in range(height))
    return (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
        + chunk(b"IDAT", zlib.compress(raw))
        + chunk(b"IEND", b"")
    )


def post(body):
    request = urllib.request.Request(
        BASE,
        data=json.dumps(body).encode(),
        headers={
            "Content-Type": "application/json",
            "Accept": "text/event-stream",
            "Authorization": "Bearer local-device-probe",
        },
    )
    with urllib.request.urlopen(request, timeout=120) as response:
        return response.headers.get("content-type", ""), response.read()


def main():
    png = base64.b64encode(tiny_png()).decode()
    body = {
        "model": MODEL,
        "stream": True,
        "max_tokens": 4096,
        "messages": [
            {"role": "system", "content": "You are terse. Answer in one line."},
            {
                "role": "user",
                "content": [
                    {
                        "type": "image_url",
                        "image_url": {"url": f"data:image/png;base64,{png}"},
                    },
                    {"type": "text", "text": "What colour is this image? One word."},
                ],
            },
        ],
    }
    content_type, payload = post(body)
    print("content-type:", content_type)
    text = payload.decode("utf-8", "replace")
    print("bytes:", len(payload))
    print("head:", text[:300].replace("\n", "\\n"))
    print("tail:", text[-900:].replace("\n", "\\n"))
    reasoning = []
    deltas = []
    for line in text.splitlines():
        if not line.startswith("data: "):
            continue
        chunk = line[6:].strip()
        if chunk == "[DONE]":
            break
        try:
            parsed = json.loads(chunk)
        except json.JSONDecodeError:
            continue
        choice = (parsed.get("choices") or [{}])[0]
        delta = choice.get("delta") or {}
        if delta.get("content"):
            deltas.append(delta["content"])
        if delta.get("reasoning_content"):
            reasoning.append(delta["reasoning_content"])
    print("streamed content:", "".join(deltas).strip()[:200])
    print("reasoning chars:", len("".join(reasoning)))


if __name__ == "__main__":
    main()
