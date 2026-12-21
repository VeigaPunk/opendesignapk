"""Large daemon JSON leaves the event loop; long NDJSON records survive any chunking."""

from __future__ import annotations

import asyncio
import json
import threading

import httpx

from opdgw import od


def _render(payload):
    client = od.OpenDesign("http://127.0.0.1:7456", "secret-token-value")
    seen = []

    def transform(value):
        seen.append(threading.current_thread() is threading.main_thread())
        return od._scrub(value, client.daemon_url, client._secrets)

    data = json.dumps(payload).encode()
    response = asyncio.run(od._render_json(client, 200, httpx.Headers(), data, transform=transform))
    return json.loads(response.body), seen


def test_large_bodies_are_scrubbed_on_a_worker_thread():
    row = {"path": "/home/person/file", "apiKey": "k", "note": "token secret-token-value"}
    scrubbed = {"path": "[redacted]", "apiKey": "[redacted]", "note": "token [redacted]"}
    assert _render({"rows": [row]}) == ({"rows": [scrubbed]}, [True])
    count = od._INLINE_JSON_BYTES // len(json.dumps(row)) + 1
    assert _render({"rows": [row] * count}) == ({"rows": [scrubbed] * count}, [False])


def test_lines_split_the_same_for_every_chunk_size():
    body = b'{"a":1}\n\n' + b"x" * 50 + b"\ntail"

    async def split(size):
        async def chunks():
            for start in range(0, len(body), size):
                yield body[start : start + size]

        return [line async for line in od._bounded_lines(chunks())]

    for size in (1, 2, 7, 64, 1000):
        assert asyncio.run(split(size)) == [b'{"a":1}', b"", b"x" * 50, b"tail"]
