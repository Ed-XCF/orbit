"""Exercise sandbox creation, reuse, transfer and restoration over the wire."""

import json

from support import (
    ADMIN,
    CLOUD,
    IDENTITY,
    INTERNAL,
    PLATFORM,
    call,
    sql,
    submit,
    wait_sql,
)


def box_of(run):
    return sql(f"select sandbox_id from orbit_run where run_id='{run}'")


def platform(root):
    session = call("/sessions", {"topic_id": "finance"}, expected=201)["session_id"]
    run = submit(session, "记住：核对税率")
    assert "run.completed" in call(f"/runs/{run}/events/stream")
    box = box_of(run)
    api = "/boxes/" + box
    call(api + "/manifest", token=INTERNAL, base=CLOUD, expected=401)
    call(api + "/manifest?version=1", token=INTERNAL, base=CLOUD, expected=401)
    call(api + "/terminate", {}, token=INTERNAL, base=CLOUD, expected=401)
    call(api + "/ping", token=PLATFORM, base=CLOUD, expected=401)
    info = call(api + "/instance", token=PLATFORM, base=CLOUD)
    assert info["session_id"] == session and info["sandbox_id"] == box
    assert info["guard_version"] == 2 and info["max_bytes"] == 8388608
    wait_sql(f"select count(*) from orbit_memory where source_run='{run}'", "1")
    warm = submit(session, "删除报告")
    events = call(f"/runs/{warm}/events/stream")
    assert box == box_of(warm) and "历史 1" in events and "核对税率" not in events
    reads = [
        json.loads(row) for row in (root / box / "transfers").read_text().splitlines()
    ]
    assert reads[-1] == ["history/messages.json"], reads
    assert (root / "created").read_text().splitlines().count(box) == 1
    wait_sql(f"select state from orbit_binding where sandbox_id='{box}'", "TERMINATED")
    cold = submit(session, "核实恢复")
    stream = call(f"/runs/{cold}/events/stream")
    assert "核对税率" in stream and "历史 2" in stream, stream
    rebuilt = box_of(cold)
    restored = json.loads((root / rebuilt / "restored").read_text())
    assert rebuilt != box and "worktree/report.txt" not in restored
    assert "worktree/财务/发票明细.txt" in restored
    print(
        "PASS: independent platform credentials, warm reuse, incremental reads, cold recovery and deletions"
    )


def memory_policy(root):
    tag = "仅限财务小组"
    session = call("/sessions", {"topic_id": "finance"}, expected=201)["session_id"]
    run = submit(session, "记住：" + tag)
    assert "run.completed" in call(f"/runs/{run}/events/stream")
    wait_sql(f"select count(*) from orbit_memory where source_run='{run}'", "1")

    def memory(topic, user):
        sid = call("/sessions", {"topic_id": topic}, expected=201, user=user)[
            "session_id"
        ]
        task = call(
            f"/sessions/{sid}/runs",
            {"input": "核验记忆"},
            key="memory",
            user=user,
            expected=202,
        )["run_id"]
        assert "run.completed" in call(f"/runs/{task}/events/stream", user=user)
        return json.loads((root / box_of(task) / "session.json").read_text())["memory"]

    assert tag not in memory("finance", "bob")
    assert tag not in memory("contracts", "alice")
    assert tag in memory("finance", "alice")
    sql(
        f"begin; insert into orbit_rule(version,deny_input,audiences) values(8,'{tag}','invoice-mcp');update orbit_guard set active_version=8;commit"
    )
    try:
        assert tag not in memory("finance", "alice"), (
            "disallowed preference reached a new sandbox"
        )
    finally:
        sql("update orbit_guard set active_version=2")
    assert sql(f"select count(*) from orbit_memory where source_run='{run}'") == "1"
    print(
        "PASS: isolated memory, deduplicated extraction and fresh policy checks before distribution"
    )


def audit(root):
    session = call("/sessions", {"topic_id": "finance"}, expected=201)["session_id"]
    call(
        f"/sessions/{session}/runs",
        {"input": "token=must-never-persist"},
        key="reject",
        expected=422,
    )
    assert sql(f"select count(*) from orbit_run where session_id='{session}'") == "0"
    assert (
        sql(f"select count(*) from orbit_binding where session_id='{session}'") == "0"
    )
    run = submit(session, "越界读文件")
    assert "run.failed" in call(f"/runs/{run}/events/stream")
    wait_sql(f"select archive_id is not null from orbit_run where run_id='{run}'", "t")
    key = sql(f"select archive_id from orbit_run where run_id='{run}'")
    objects = root.parent / "objects"
    archive = json.loads((objects / key).read_text())
    assert any(
        row["action"] == "EXECUTION_DENIED"
        and row["user_id"] == "alice"
        and row["actor"] == "SANDBOX"
        for row in archive["audits"]
    ), archive["audits"]
    wait_sql(
        f"select count(*) from orbit_audit_archive where session_id='{session}'", "1"
    )
    index = sql(
        f"select object_id from orbit_audit_archive where session_id='{session}'"
    )
    event = json.loads((objects / index).read_text())
    assert (
        event["request_id"]
        and event["topic_id"] == "finance"
        and event["action"] == "INPUT_BLOCKED"
    )
    assert event.get("rule") == "CREDENTIAL" and event["stage"] == "INPUT", event
    assert "must-never-persist" not in str(event)
    assert sql(f"select count(*) from orbit_audit where session_id='{session}'") == "0"
    print(
        "PASS: request-level and execution audit archives retain attribution without blocked input"
    )


def policy_switch(root):
    topic = "/admin/topics/approve"
    rule = {
        "image": "finance-v1",
        "skills": "原有规则",
        "audience": "invoice-mcp",
        "deny_input": "强制拦截",
        "deny_output": "",
        "max_active": 2,
        "max_bytes": 32768,
    }
    for release in (
        dict(rule, version=1),
        dict(rule, version=2, skills="下一版"),
        dict(rule, version=3, observe=True, deny_input="只观察"),
    ):
        call(topic + "/releases", release, token=ADMIN, expected=201)

    def activate(version):
        call(topic + "/active", {"version": version, "enabled": True}, token=ADMIN)

    activate(1)
    call(topic + "/members", {"user_id": "alice", "enabled": True}, token=ADMIN)
    session = call("/sessions", {"topic_id": "approve"}, expected=201)["session_id"]
    pause = root / "pause"
    pause.touch()
    try:
        run = submit(session, "继续运行")
        wait_sql(f"select status from orbit_run where run_id='{run}'", "RUNNING")
        activate(2)
        claim = {
            "session_id": session,
            "user_id": "alice",
            "run_id": run,
            "sandbox_id": box_of(run),
            "audience": "invoice-mcp",
        }
        assert call("/internal/verify", claim, token=IDENTITY)["allowed"]
    finally:
        pause.unlink()
    assert "原有规则" in call(f"/runs/{run}/events/stream")
    activate(3)
    call(f"/sessions/{session}/runs", {"input": "强制拦截"}, key="block", expected=422)
    fresh = submit(session, "只观察")
    assert "下一版" in call(f"/runs/{fresh}/events/stream")
    assert (
        sql(
            f"select policy_version from orbit_audit where run_id='{fresh}' and action='INPUT_OBSERVED'"
        )
        == "3"
    )
    print(
        "PASS: ordinary release waits for next run, candidate cannot relax active policy"
    )
