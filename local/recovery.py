"""Interrupt the Orbit process at durable boundaries, keeping the same mock cloud."""

from races import starts, wait_file
from support import call, sql, submit, wait_sql


def interrupted_delivery(root, restart):
    session = call("/sessions", {"topic_id": "finance"}, expected=201)["session_id"]
    split = root / "split"
    split.touch()
    try:
        run = submit(session, "分片到账")
        wait_sql(f"select internal_cursor from orbit_run where run_id='{run}'", "1")
        wait_file(root / ("split-read-" + run))
        assert call(f"/runs/{run}/events")["last_id"] == 1
        assert sql(f"select internal_cursor from orbit_run where run_id='{run}'") == "1"
        restart()
    finally:
        split.unlink()
    path = f"/runs/{run}/events/stream"
    live = call(path, **{"Last-Event-ID": "1"})
    replay = call(path)
    for events in (live, replay):
        assert "62220200" not in events and "00001234" not in events, events
        assert events.count("**** 1234") == events.count("run.completed") == 1, events
    assert "run.started" not in live and replay.count("run.started") == 1
    assert starts(root, run) == 1
    assert (
        sql(f"select status,internal_cursor from orbit_run where run_id='{run}'")
        == "COMPLETED|4"
    )
    print(
        "PASS: node lost after first sensitive fragment, cursor held, replay redacted exactly once"
    )


def delayed_tail(root):
    session = call("/sessions", {"topic_id": "finance"}, expected=201)["session_id"]
    delay = root / "delay-tail"
    delay.touch()
    try:
        run = submit(session, "延迟最后两条事件")
        wait_file(root / "tail-requested")
        wait_sql(f"select status from orbit_run where run_id='{run}'", "SAVING")
        wait_sql(
            f"select issue,missing_from from orbit_run where run_id='{run}'",
            "EVENT_GAP|11",
        )
        view = call("/runs/" + run)
        assert view["issue"] == "EVENT_GAP" and view["delivery"] == "PENDING", view
        assert call(f"/runs/{run}/events")["last_id"] == 1
        call(
            f"/sessions/{session}/runs", {"input": "仍在保存"}, key="save", expected=409
        )
        assert starts(root, run) == 1
    finally:
        delay.unlink()
    stream = call(f"/runs/{run}/events/stream")
    assert stream.count("run.completed") == stream.count("**** 1234") == 1, stream
    assert starts(root, run) == 1
    assert (
        sql(
            f"select status,internal_cursor,issue is null from orbit_run where run_id='{run}'"
        )
        == "COMPLETED|12|t"
    )
    print(
        "PASS: terminal state precedes events 11 and 12, gap pauses delivery without re-executing"
    )


def unknown_execution(root):
    pause = root / "pause"
    pause.touch()
    try:
        session = call("/sessions", {"topic_id": "finance"}, expected=201)["session_id"]
        run = submit(session, "核实外部业务操作")
        wait_sql(f"select status from orbit_run where run_id='{run}'", "RUNNING")
        box = sql(f"select sandbox_id from orbit_run where run_id='{run}'")
        (root / "unknown").touch()
        wait_sql(f"select state from orbit_binding where sandbox_id='{box}'", "UNKNOWN")
        info = call(f"/runs/{run}")
        assert (
            info.get("issue") == "EXECUTION_UNKNOWN" and info["status"] == "RUNNING"
        ), info
        call(
            f"/sessions/{session}/runs", {"input": "再次受理"}, key="next", expected=409
        )
        assert starts(root, run) == 1
    finally:
        (root / "unknown").unlink(missing_ok=True)
    wait_sql(f"select state from orbit_binding where sandbox_id='{box}'", "READY")
    pause.unlink()
    assert "run.completed" in call(f"/runs/{run}/events/stream")
    assert starts(root, run) == 1
    print(
        "PASS: indeterminate execution stops admission and resumes only by querying the original run"
    )


def failover(root, restart):
    session = call("/sessions", {"topic_id": "finance"}, expected=201)["session_id"]
    path = f"/sessions/{session}/runs"
    payload = {"input": "跨节点接手"}
    # The accepting node has dispatch disabled, so a kill cannot race the scanner.
    run = call(path, payload, key="lost-response", expected=202)["run_id"]
    assert sql(f"select status from orbit_run where run_id='{run}'") == "QUEUED"
    assert starts(root, run) == 0
    (root / "drop-receipt").touch()
    hold = root / "hold-query"
    hold.touch()
    pause = root / "pause"
    pause.touch()
    restart()
    try:
        wait_file(root / "query-held")
        assert starts(root, run) == 1
        assert call(path, payload, key="lost-response")["run_id"] == run
        assert sql(f"select status from orbit_run where run_id='{run}'") == "PREPARING"
        restart()
    finally:
        hold.unlink()
        pause.unlink()
    assert call(f"/runs/{run}/events/stream").count("run.completed") == 1
    assert starts(root, run) == 1
    print(
        "PASS: killed after admission and again after lost engine receipt, one start and one completion"
    )


def first_ticket(root):
    session = call("/sessions", {"topic_id": "finance"}, expected=201)["session_id"]
    # Force the verifier to arrive before Orbit receives the start acknowledgement.
    (root / "slow-receipt").touch()
    run = submit(session, "立即换票")
    assert "run.completed" in call(f"/runs/{run}/events/stream")
    assert (root / ("issued-" + run)).exists() and starts(root, run) == 1
    assert not (root / ("deferred-" + run)).exists()
    assert (
        sql(f"""select string_agg(action||':'||outcome,',' order by audit_id)
        from orbit_audit where run_id='{run}' and action in ('RUN_START','TICKET_VERIFY')""")
        == "RUN_START:SUCCESS,TICKET_VERIFY:REQUESTED,TICKET_VERIFY:ALLOWED"
    )
    for cancel in (True, False):
        hold = root / "hold-query"
        hold.touch()
        (root / "drop-receipt").touch()
        try:
            run = submit(session, "立即换票")
            wait_file(root / ("deferred-" + run))
            issued = root / ("issued-" + run)
            assert not issued.exists()
            if cancel:
                call(f"/runs/{run}/cancel", {})
                wait_sql(f"select status from orbit_run where run_id='{run}'", "SAVING")
        finally:
            hold.unlink()
        stream = call(f"/runs/{run}/events/stream")
        assert ("run.cancelled" if cancel else "run.completed") in stream, stream
        wait_sql(
            f"select status from orbit_run where run_id='{run}'",
            "CANCELLED" if cancel else "COMPLETED",
        )
        assert issued.exists() != cancel
        assert starts(root, run) == 1
    print("PASS: lost receipt defers first credential, cancellation prevents issuance")


def cancelled_text(root):
    session = call("/sessions", {"topic_id": "finance"}, expected=201)["session_id"]
    barrier = root / "split"
    barrier.touch()
    try:
        run = submit(session, "取消分段处理")
        wait_file(root / ("split-read-" + run))
        call(f"/runs/{run}/cancel", {})
        stream = call(f"/runs/{run}/events/stream")
        assert "run.cancelled" in stream and "62220200" not in stream, stream
        wait_sql(
            f"select archive_id is not null from orbit_run where run_id='{run}'", "t"
        )
        assert "62220200" not in str(call(f"/runs/{run}/events"))
        assert starts(root, run) == 1
    finally:
        barrier.unlink()
    print(
        "PASS: interrupted output never exposes partial sensitive text, including archived replay"
    )
