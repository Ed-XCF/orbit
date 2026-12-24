"""Force request order at the transport boundary; never infer ordering from a sleep."""

import threading
import time
from concurrent.futures import ThreadPoolExecutor
from urllib.request import Request, urlopen

from support import ADMIN, BASE, CLOUD, INTERNAL, TOKEN, call, sql, submit, wait_sql


def wait_file(path):
    deadline = time.monotonic() + 10
    while not path.exists():
        if time.monotonic() > deadline:
            raise AssertionError(path.name)
        time.sleep(0.03)


def starts(root, run):
    counter = root / "starts"
    return counter.read_text().splitlines().count(run) if counter.exists() else 0


def cancellation_in_flight(root):
    session = call("/sessions", {"topic_id": "finance"}, expected=201)["session_id"]
    delay = root / "delay-submit"
    delay.touch()
    try:
        run = submit(session, "竞态取消")
        wait_file(root / "submit-waiting")
        call(f"/runs/{run}/cancel", {})
        wait_sql(f"select status from orbit_run where run_id='{run}'", "CANCELLED")
    finally:
        delay.unlink()
    wait_file(root / "submit-returned")
    assert starts(root, run) == 0
    assert "run.cancelled" in call(f"/runs/{run}/events/stream")
    print("PASS: cancellation tombstone precedes delayed engine submission")


def simultaneous_nodes(root, peer):
    session = call("/sessions", {"topic_id": "finance"}, expected=201)["session_id"]
    path = f"/sessions/{session}/runs"
    barrier = threading.Barrier(2)

    def compete(node, key):
        barrier.wait(timeout=5)
        return call(
            path, {"input": "同一会话"}, base=node, key=key, expected=(202, 409)
        )

    pause = root / "pause"
    pause.touch()
    try:
        with ThreadPoolExecutor(max_workers=2) as pool:
            responses = list(pool.map(compete, [BASE, peer], ["one", "two"]))
        assert sum("run_id" in r for r in responses) == 1, responses
        slot = next(i for i, r in enumerate(responses) if "run_id" in r)
        run = responses[slot]["run_id"]
        wait_sql(f"select status from orbit_run where run_id='{run}'", "RUNNING")
        assert (
            call(
                path,
                {"input": "同一会话"},
                base=[peer, BASE][slot],
                key=["one", "two"][slot],
            )["run_id"]
            == run
        )
        another = call("/sessions", {"topic_id": "finance"}, base=peer, expected=201)[
            "session_id"
        ]
        sibling = submit(another, "另一会话")
        wait_sql(f"select status from orbit_run where run_id='{sibling}'", "RUNNING")
        assert (
            sql(
                f"select count(distinct sandbox_id) from orbit_run where run_id in ('{run}','{sibling}')"
            )
            == "2"
        )
        assert starts(root, run) == starts(root, sibling) == 1
        first = sql(f"select sandbox_id from orbit_run where run_id='{run}'")
        second = sql(f"select sandbox_id from orbit_run where run_id='{sibling}'")
        # Internal requests cannot cross the two sandbox/session bindings.
        call(
            f"/boxes/{second}/sessions/{session}/runs",
            {"input": "错配", "run_id": run},
            base=CLOUD,
            token=INTERNAL,
            expected=404,
        )
        call(f"/boxes/{first}/runs/{sibling}", base=CLOUD, token=INTERNAL, expected=404)
        call("/runs/" + run + "/cancel", {}, base=peer)
        wait_sql(f"select status from orbit_run where run_id='{run}'", "CANCELLED")
        newer = submit(session, "下一条")
        wait_sql(f"select status from orbit_run where run_id='{newer}'", "RUNNING")
        assert call("/runs/" + run + "/cancel", {})["status"] == "CANCELLED"
        assert (
            call(f"/boxes/{first}/runs/{run}/cancel", {}, base=CLOUD, token=INTERNAL)[
                "result"
            ]
            == "CANCELLED"
        )
        assert call("/runs/" + newer, base=peer)["status"] == "RUNNING"
        call(path, {"input": "仍然占用"}, key="next", expected=409)
        assert starts(root, newer) == 1
    finally:
        pause.unlink()
    for id_ in (sibling, newer):
        stream = call("/runs/" + id_ + "/events/stream", base=peer)
        assert stream.count("run.completed") == stream.count("run.started") == 1, stream
        assert starts(root, id_) == 1
    print(
        "PASS: two live nodes, single winner, parallel sessions, stale cancellation, exact starts"
    )


def disable_topic_while_running(root, peer):
    topic = "/admin/topics/finance"
    version = call(topic, token=ADMIN)["topic"]["active_version"]
    session = call("/sessions", {"topic_id": "finance"}, expected=201)["session_id"]
    pause = root / "pause"
    pause.touch()
    try:
        run = submit(session, "停用主题")
        wait_sql(f"select status from orbit_run where run_id='{run}'", "RUNNING")
        stream = f"/runs/{run}/events/stream"
        with urlopen(
            Request(
                BASE + stream,
                headers={"Authorization": "Bearer " + TOKEN, "X-User-Id": "alice"},
            ),
            timeout=5,
        ) as response:
            assert response.readline() == b"id: 1\n"
            call(
                topic + "/active",
                {"version": version, "enabled": False},
                base=peer,
                token=ADMIN,
            )
            assert b"message.delta" not in response.read()
        call(stream, expected=403)
        call(f"/runs/{run}/artifacts/report", expected=403)
        wait_sql(f"select status from orbit_run where run_id='{run}'", "CANCELLED")
        assert starts(root, run) == 1
    finally:
        pause.unlink()
        call(topic + "/active", {"version": version, "enabled": True}, token=ADMIN)
    print("PASS: disabling topic stops live subscription, downloads and active task")


def stale_preparation(root, peer):
    delay = root / "delay-first-create"
    delay.touch()
    try:
        session = call("/sessions", {"topic_id": "finance"}, base=peer, expected=201)[
            "session_id"
        ]
        run = submit(session, "并发初始化")
        wait_file(root / "create-waiting")
        events = call(f"/runs/{run}/events/stream", base=peer)
        assert "run.completed" in events
        box = sql(f"select sandbox_id from orbit_run where run_id='{run}'")
        files = root / box / "files.json"
        before = files.read_bytes()
        assert b"report.txt" in before
    finally:
        delay.unlink()
    wait_file(root / "create-returned")
    assert files.read_bytes() == before and starts(root, run) == 1
    assert (root / "created").read_text().splitlines().count(box) == 1
    print(
        "PASS: stale node initialization cannot overwrite the winner's history or worktree"
    )
