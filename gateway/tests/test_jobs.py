"""Tests for the job store, paid budget, cancellation and event fanout."""

from __future__ import annotations

import asyncio
import sqlite3
import threading
import time

import pytest

from opdgw.errors import GatewayError
from opdgw.jobs import SSE_QUEUE_SIZE, Jobs, sanitize_input


def wait_for_status(store, job_id, statuses, timeout=10.0):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        dto = store.get(job_id)
        if dto["status"] in statuses:
            return dto
        time.sleep(0.01)
    raise AssertionError(f"job {job_id} did not reach {sorted(statuses)}")


@pytest.fixture()
def store(tmp_path):
    jobs = Jobs(tmp_path, paid_per_day=5)
    try:
        yield jobs
    finally:
        jobs.close()


def test_sanitize_input_removes_credentials_and_bounds_size():
    data = {
        "prompt": "x" * 20_000,
        "apiKey": "secret",
        "secretKey": "secret",
        "maxTokens": 7,
        "nested": {"access_token": "secret", "ok": 1},
        "bad": object(),
        "nan": float("nan"),
        "items": list(range(100)),
    }
    cleaned = sanitize_input(data)
    assert "apiKey" not in cleaned
    assert "secretKey" not in cleaned
    assert "access_token" not in cleaned["nested"]
    assert cleaned["nested"]["ok"] == 1
    assert cleaned["maxTokens"] == 7
    assert "bad" not in cleaned
    assert cleaned["nan"] is None
    assert len(cleaned["prompt"]) <= 16_384
    assert cleaned["prompt"].endswith("…")
    assert len(cleaned["items"]) == 64


def test_submit_runs_work_and_cleans_workspace(store):
    observed = {}

    def work(job):
        observed["directory"] = job.directory
        observed["exists"] = job.directory.is_dir()
        job.progress("render", 0.5)
        job.provider("provider-task-1")
        job.attach("asset-1")
        return {"ok": True}

    created = store.submit("media.render", {"assetId": "abc"}, work)
    dto = wait_for_status(store, created["id"], {"succeeded"})
    assert observed["exists"] is True
    assert dto["result"] == {"ok": True}
    # A settled job reports no progress: the last phase is stale once the work has finished.
    assert dto["progress"] is None
    assert dto["providerTaskId"] == "provider-task-1"
    assert dto["assetIds"] == ["asset-1"]
    assert dto["input"] == {"assetId": "abc"}
    deadline = time.monotonic() + 5
    while observed["directory"].exists() and time.monotonic() < deadline:
        time.sleep(0.01)
    assert not observed["directory"].exists()


def test_failure_envelope_is_cleaned(store):
    def work(job):
        raise GatewayError(
            "upstream_error",
            "failed at /home/vgpnk/secret/path and /v1/assets",
            detail={"token": "secret", "path": "/home/vgpnk/x/y", "model": "m"},
        )

    dto = wait_for_status(store, store.submit("media.probe", {}, work)["id"], {"failed"})
    assert dto["error"]["code"] == "upstream_error"
    assert dto["error"]["retryable"] is False
    assert "/home/vgpnk" not in dto["error"]["message"]
    assert "[path]" in dto["error"]["message"]
    assert "/v1/assets" in dto["error"]["message"]
    assert "token" not in dto["error"]["detail"]
    assert dto["error"]["detail"]["path"] == "[path]"
    assert dto["error"]["detail"]["model"] == "m"


def test_unexpected_exception_is_not_exposed(store):
    def work(job):
        raise RuntimeError("secret at /home/vgpnk/private")

    dto = wait_for_status(store, store.submit("media.probe", {}, work)["id"], {"failed"})
    assert dto["error"]["code"] == "internal"
    assert "secret" not in dto["error"]["message"]
    assert "private" not in dto["error"]["message"]


def test_paid_cap_blocks_amr_image_and_video_only(tmp_path):
    store = Jobs(tmp_path, paid_per_day=1)
    try:
        first = store.submit("amr.image", {"prompt": "a"}, lambda job: {})
        with pytest.raises(GatewayError) as exc:
            store.submit("amr.video", {"prompt": "b"}, lambda job: {})
        assert exc.value.body["code"] == "budget_exceeded"
        assert exc.value.body["detail"] == {"paidPerDay": 1, "usedToday": 1}
        cover = store.submit("compose.cover", {}, lambda job: {})
        assert cover["kind"] == "compose.cover"
        assert store.budget() == {"paidPerDay": 1, "usedToday": 1}
        wait_for_status(store, first["id"], {"succeeded"})
    finally:
        store.close()


def test_paid_cap_is_atomic_across_threads(tmp_path):
    store = Jobs(tmp_path, paid_per_day=3)
    barrier = threading.Barrier(10)
    accepted = []
    rejected = []
    errors = []

    def attempt(index):
        try:
            barrier.wait(timeout=5)
            accepted.append(store.submit("amr.image", {"i": index}, lambda job: {})["id"])
        except GatewayError as exc:
            rejected.append(exc.body["code"])
        except Exception as exc:  # noqa: BLE001 - surfaced by the assertion below
            errors.append(exc)

    threads = [threading.Thread(target=attempt, args=(index,)) for index in range(10)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join(timeout=10)
    try:
        assert not any(thread.is_alive() for thread in threads)
        assert errors == []
        assert len(accepted) == 3
        assert rejected == ["budget_exceeded"] * 7
        assert store.budget() == {"paidPerDay": 3, "usedToday": 3}
    finally:
        store.close()


def test_paid_budget_resets_on_utc_day(monkeypatch, tmp_path):
    store = Jobs(tmp_path, paid_per_day=1)
    try:
        monkeypatch.setattr("opdgw.jobs._utc_day", lambda: "2031-01-01")
        store.submit("amr.image", {}, lambda job: {})
        with pytest.raises(GatewayError):
            store.submit("amr.image", {}, lambda job: {})
        monkeypatch.setattr("opdgw.jobs._utc_day", lambda: "2031-01-02")
        store.submit("amr.image", {}, lambda job: {})
        assert store.budget() == {"paidPerDay": 1, "usedToday": 1}
    finally:
        store.close()


def test_list_paginates_and_filters(store):
    ids = []
    probes = []
    for index in range(5):
        kind = "media.probe" if index % 2 == 0 else "media.plan"
        created = store.submit(kind, {"index": index}, lambda job: {})
        ids.append(created["id"])
        if kind == "media.probe":
            probes.append(created["id"])
    for job_id in ids:
        wait_for_status(store, job_id, {"succeeded"})

    seen = []
    cursor = None
    pages = 0
    while True:
        result = store.list(limit=2, cursor=cursor)
        seen.extend(item["id"] for item in result["items"])
        pages += 1
        cursor = result["nextCursor"]
        if cursor is None:
            break
    assert pages == 3
    assert sorted(seen) == sorted(ids)
    assert len(set(seen)) == 5

    filtered = store.list(kind="media.probe", limit=50)
    assert sorted(item["id"] for item in filtered["items"]) == sorted(probes)
    done = store.list(status="succeeded", limit=50)
    assert len(done["items"]) == 5
    with pytest.raises(GatewayError):
        store.list(status="bogus")
    with pytest.raises(GatewayError):
        store.list(cursor="not-a-cursor")


def test_cancel_running_stops_work_and_ignores_late_updates(store):
    started = threading.Event()
    stopped = threading.Event()

    def work(job):
        started.set()
        while not job.cancelled():
            time.sleep(0.005)
        stopped.set()
        job.progress("late", 0.99)
        return {"should": "not apply"}

    created = store.submit("media.render", {}, work)
    assert started.wait(5)
    canceled = store.cancel(created["id"])
    assert canceled["status"] == "canceled"
    assert canceled["providerTaskId"] is None
    assert stopped.wait(5)
    time.sleep(0.05)
    current = store.get(created["id"])
    assert current["status"] == "canceled"
    assert current["result"]["providerCanceled"] is False
    assert "not canceled" in current["result"]["cancelNote"]
    assert current["result"] == canceled["result"]
    assert current["progress"] is None


def test_cancel_queued_job_never_runs(tmp_path):
    store = Jobs(tmp_path, paid_per_day=0, max_workers=1)
    release = threading.Event()
    ran = threading.Event()

    def first_work(job):
        release.wait(10)
        return {}

    first = store.submit("media.probe", {}, first_work)
    second = store.submit("media.plan", {}, lambda job: ran.set() or {})
    try:
        canceled = store.cancel(second["id"])
        assert canceled["status"] == "canceled"
        release.set()
        wait_for_status(store, first["id"], {"succeeded"})
        time.sleep(0.1)
        assert not ran.is_set()
        assert store.get(second["id"])["status"] == "canceled"
    finally:
        release.set()
        store.close()


def test_recovery_will_not_clear_a_linked_directory(tmp_path):
    unrelated = tmp_path / "unrelated"
    unrelated.mkdir()
    important = unrelated / "important.txt"
    important.write_text("important")
    (tmp_path / "jobs").symlink_to(unrelated)
    with pytest.raises(ValueError, match="symlink"):
        Jobs(tmp_path)
    assert important.read_text() == "important"


def test_restart_fails_interrupted_jobs_and_clears_scratch(tmp_path):
    first = Jobs(tmp_path, paid_per_day=5)
    first.close()

    conn = sqlite3.connect(tmp_path / "gateway.db")
    try:
        conn.execute(
            "INSERT INTO jobs (id, kind, status, created_at, updated_at, input_json, "
            "asset_ids_json) VALUES (?, ?, ?, ?, ?, ?, ?)",
            (
                "crashed-job",
                "media.render",
                "running",
                "2026-01-01T00:00:00Z",
                "2026-01-01T00:00:00Z",
                "{}",
                "[]",
            ),
        )
        conn.commit()
    finally:
        conn.close()
    leftover = tmp_path / "jobs" / "crashed-job"
    leftover.mkdir(parents=True)
    (leftover / "partial.bin").write_bytes(b"x")

    second = Jobs(tmp_path, paid_per_day=5)
    try:
        dto = second.get("crashed-job")
        assert dto["status"] == "failed"
        assert dto["error"]["code"] == "internal"
        assert "restarted" in dto["error"]["message"]
        assert not leftover.exists()
    finally:
        second.close()


def test_event_stream_pings_and_bounds_queue(tmp_path):
    store = Jobs(tmp_path, paid_per_day=0)

    async def scenario():
        queue = store.open_stream()
        stream = store.stream(queue)
        assert (await anext(stream)).startswith("retry:")
        assert "event: ping" in await anext(stream)
        await asyncio.to_thread(store.emit, "asset", {"id": "asset-1"})
        first = await asyncio.wait_for(anext(stream), timeout=2)
        for index in range(SSE_QUEUE_SIZE + 50):
            store.emit("job", {"id": f"job-{index}"})
        await asyncio.sleep(0)
        overflow = await asyncio.wait_for(anext(stream), timeout=2)
        await stream.aclose()
        return first, overflow

    try:
        first, overflow = asyncio.run(scenario())
        assert first == 'event: asset\ndata: {"id":"asset-1"}\n\n'
        assert '"id":"job-50"' in overflow
    finally:
        store.close()


def test_routes_cover_jobs_and_events():
    from opdgw.jobs import routes

    methods = {route.path: set(route.methods or ()) for route in routes}
    assert "GET" in methods["/v1/events"]
    assert "GET" in methods["/v1/jobs"]
    assert "GET" in methods["/v1/jobs/{id}"]
    assert "POST" in methods["/v1/jobs/{id}/cancel"]
