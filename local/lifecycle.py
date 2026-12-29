"""Exercise sandbox creation, reuse, transfer and restoration over the wire."""

import json

import demo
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
    assert "guard_version" not in info and "max_bytes" not in info
    wait_sql(f"select count(*) from orbit_memory where source_run='{run}'", "1")
    warm = submit(session, "写入文件 worktree/artifacts/report.txt")
    events = call(f"/runs/{warm}/events/stream")
    assert box == box_of(warm) and "历史 1" in events and "核对税率" not in events
    assert "worktree/artifacts/report.txt" in json.loads(
        (root / box / "files.json").read_text()
    )
    assert set(call(api + "/manifest", token=PLATFORM, base=CLOUD)) == {
        "history/orbit.json",
        "history/turn-count",
    }
    reads = [
        json.loads(row) for row in (root / box / "transfers").read_text().splitlines()
    ]
    assert reads[-1] == ["history/turn-count"], reads
    assert (root / "created").read_text().splitlines().count(box) == 1
    wait_sql(f"select state from orbit_binding where sandbox_id='{box}'", "TERMINATED")
    cold = submit(session, "核实恢复")
    stream = call(f"/runs/{cold}/events/stream")
    assert "核对税率" in stream and "历史 2" in stream, stream
    recovery = [
        e["action"]
        for e in call(f"/runs/{cold}/audit")["events"]
        if e["action"]
        in {
            "SANDBOX_CREATE",
            "SNAPSHOT_RESTORE",
            "SANDBOX_RESUME",
            "SESSION_RESUME",
            "SANDBOX_INIT",
        }
    ]
    assert recovery == ["SANDBOX_CREATE", "SNAPSHOT_RESTORE", "SANDBOX_INIT"], recovery
    rebuilt = box_of(cold)
    restored = json.loads((root / rebuilt / "restored").read_text())
    assert rebuilt != box and "worktree/artifacts/report.txt" not in restored
    assert set(restored) == {"history/orbit.json", "history/turn-count"}
    print(
        "PASS: independent platform credentials, warm reuse, incremental reads, cold recovery and workspace disposal"
    )


def memory_policy(root, bucket):
    tag = "仅限财务小组"
    session = call("/sessions", {"topic_id": "finance"}, expected=201)["session_id"]
    run = submit(session, "记住：" + tag)
    assert "run.completed" in call(f"/runs/{run}/events/stream")
    wait_sql(f"select count(*) from orbit_memory where source_run='{run}'", "1")

    version = sql(f"select version from orbit_memory where source_run='{run}'")
    key = f"topics/finance/users/alice/memory/{version}/preferences.json"
    assert tag in bucket.Object(key).get()["Body"].read().decode()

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

    assert tag not in memory("finance", "erp-new-user")
    assert tag not in memory("contracts", "alice")
    assert tag in memory("finance", "alice")
    sql(
        f"update orbit_release set deny_input='{tag}' where topic_id='finance' and version=1"
    )
    try:
        assert tag not in memory("finance", "alice"), (
            "disallowed preference reached a new sandbox"
        )
    finally:
        sql(
            "update orbit_release set deny_input='投资建议' where topic_id='finance' and version=1"
        )
    assert sql(f"select count(*) from orbit_memory where source_run='{run}'") == "1"
    print(
        "PASS: isolated memory, deduplicated extraction and fresh policy checks before distribution"
    )


def audit(bucket):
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
    call(
        f"/sessions/{session}/runs",
        {"input": "token=blocked"},
        key="sensitive",
        expected=422,
        **{"X-Request-ID": "token=never-log-me"},
    )
    assert (
        sql(
            f"select count(*) from orbit_audit where session_id='{session}' and request_id='token=never-log-me'"
        )
        == "0"
    )
    run = submit(session, "越界读文件")
    assert "run.cancelled" in call(f"/runs/{run}/events/stream")
    wait_sql(f"select archive_id is not null from orbit_run where run_id='{run}'", "t")
    key = sql(f"select archive_id from orbit_run where run_id='{run}'")
    assert f"/events/{run}/" in key
    archive = json.loads(bucket.Object(key).get()["Body"].read())
    assert "audits" not in archive, "business event packs must not contain audits"
    timeline = call(f"/runs/{run}/audit")["events"]
    actions = {e["action"] for e in timeline}
    assert {
        "RUN_SUBMIT",
        "RUN_QUEUE",
        "RUN_START",
        "RUN_FINISH",
        "INPUT_CHECK",
        "SANDBOX_CREATE",
        "EXECUTION_CHECK",
    } <= actions, actions
    assert any(
        e["source"] == "SANDBOX"
        and e["outcome"] == "DENIED"
        and e["action"] == "EXECUTION_CHECK"
        for e in timeline
    )
    call(f"/runs/{run}/audit", user="bob", expected=404)
    page = call(f"/admin/audit?sessionId={session}", token=ADMIN)
    denial = next(e for e in page["events"] if e.get("rule") == "CREDENTIAL")
    assert denial["user_id"] == "alice" and denial["outcome"] == "DENIED"
    assert "must-never-persist" not in str(page)
    blocked = call(
        f"/admin/audit?view=TASK&sessionId={session}&action=INPUT_CHECK&outcome=DENIED",
        token=ADMIN,
    )["events"]
    assert len(blocked) == 2 and all(
        not e.get("run_id") and e["rule"] == "CREDENTIAL" for e in blocked
    ), blocked
    query = "/audit?requestId=" + denial["request_id"]
    assert denial in call(query)["events"]
    assert denial in call("/admin" + query, token=ADMIN)["events"]
    assert not call(f"/admin/audit?view=CONFIG&sessionId={session}", token=ADMIN)[
        "events"
    ]
    assert not call(query, user="bob")["events"]
    call("/admin/audit", expected=401)
    assert (
        call(f"/admin/audit?view=TASK&sessionId={session}", token=ADMIN)["events"][0][
            "run_id"
        ]
        == run
    )
    call(
        f"/sessions/{session}/runs",
        {"input": "其他内容"},
        key=sql(f"select request_key from orbit_run where run_id='{run}'"),
        expected=409,
        **{"X-Request-ID": "conflict-check"},
    )
    assert call("/audit?requestId=conflict-check")["events"][0]["outcome"] == "DENIED"
    sql("""insert into orbit_audit(request_id,user_id,topic_id,action,outcome,occurred_at)
        select 'shared','alice','finance','SESSION_CREATE','SUCCESS',now() from generate_series(1,101)""")
    first = call("/audit?requestId=shared")
    second = call("/audit?requestId=shared&cursor=" + str(first["next_cursor"]))
    assert len(first["events"]) == 100 and len(second["events"]) == 1
    assert "audit_id" not in first["events"][0]
    assert first["next_cursor"] == first["events"][-1]["event_id"]
    assert len({e["event_id"] for e in first["events"] + second["events"]}) == 101
    print("PASS: permanent audit, evidence, access control and redaction")


def policy_switch(root):
    topic = "/admin/topics/approve"
    rule = {
        "tools": ["query"],
        "image": "finance-v1",
        "skills": "原有规则",
        "relevance": demo.RELEVANCE["finance"],
        "audience": "invoice-mcp",
        "deny_input": "强制拦截",
        "deny_output": "",
        "max_active": 2,
    }
    for release in (
        dict(rule, version=1),
        dict(rule, version=2, skills="下一版"),
    ):
        call(topic + "/releases", release, token=ADMIN, expected=201)

    def activate(version):
        call(topic + "/active", {"version": version, "enabled": True}, token=ADMIN)

    activate(1)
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
    call(f"/sessions/{session}/runs", {"input": "强制拦截"}, key="block", expected=422)
    fresh = submit(session, "正常请求")
    assert "下一版" in call(f"/runs/{fresh}/events/stream")
    print("PASS: published policy applies on next run")
