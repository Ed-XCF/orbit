"""Exercise execution policies at the admin, admission and sandbox boundaries."""

import json

from support import ADMIN, call, sql, submit, wait_sql


def execution(root):
    policies = "/admin/policies"
    topic = "/admin/topics/GuardedQA"
    base = call(policies, token=ADMIN)
    active = base["active_version"]
    previous = next(p for p in base["versions"] if p["version"] == active)
    assert previous["execution"]["network_hosts"] == []
    global_limits = {
        "network_hosts": ["search.example.com", "reports.example.com"],
        "file_access": "READ_WRITE",
        "cpu_cores": 3,
        "memory_mib": 1024,
        "max_processes": 24,
        "max_files": 16,
        "violation_action": "DENY",
    }
    limits = dict(
        global_limits,
        network_hosts=["search.example.com", "private.example.com"],
        file_access="READ_ONLY",
        cpu_cores=2,
        memory_mib=4096,
        max_files=12,
    )
    effective = dict(limits, network_hosts=["search.example.com"], memory_mib=1024)
    rule = dict(previous, version=61, execution=global_limits)
    for bad in [
        {"network_hosts": ["*"]},
        {"network_hosts": ["https://search.example.com"]},
        {"max_processes": 0},
        {"memory_mib": -1},
        {"cpu_cores": 0},
    ]:
        call(
            policies,
            dict(rule, execution={**global_limits, **bad}),
            token=ADMIN,
            expected=422,
        )
    call(policies, rule, token=ADMIN, expected=201)
    cfg = call("/admin/topics/finance", token=ADMIN)["configuration"]
    cfg.update(name="受控主题", execution=limits, max_bytes=32768)
    cfg["resources"] = {"skills": [], "servers": [], "helpers": []}

    def publish(settings, observe=False):
        body = {"configuration": dict(cfg, execution=settings)}
        if sql("select count(*) from orbit_topic where topic_id='GuardedQA'") == "1":
            body["revision"] = call(topic, token=ADMIN)["topic"]["revision"]
        call(topic + "/draft", body, token=ADMIN)
        draft = call(topic, token=ADMIN)
        assert draft["configuration"]["execution"] == settings
        call(
            topic + "/publish",
            {
                "enabled": True,
                "observe": observe,
                "revision": draft["topic"]["revision"],
            },
            token=ADMIN,
        )

    def activate(version, observe_version=None):
        call(
            policies + "/active",
            {"version": version, "observe_version": observe_version},
            token=ADMIN,
        )

    def probe(operation, target="", amount=0):
        return call(
            policies + "/61/execution_test",
            {
                "execution": limits,
                "max_bytes": 32768,
                "probe": {"operation": operation, "target": target, "amount": amount},
            },
            token=ADMIN,
        )

    assert probe("CONNECT", "search.example.com")["allowed"]
    for name in (
        "reports.example.com",
        "private.example.com",
        "search.example.com.evil",
    ):
        assert not probe("CONNECT", name)["allowed"]
    assert probe("READ", "worktree/order.csv")["allowed"]
    assert not probe("READ", "worktree/../history/messages.json")["allowed"]
    assert not probe("WRITE", "worktree/order.csv")["allowed"]
    for name, maximum in [
        ("CPU", 2),
        ("MEMORY", 1024),
        ("PROCESSES", 24),
        ("FILES", 12),
        ("STORAGE", 32768),
    ]:
        assert probe(name, amount=maximum)["allowed"]
        assert not probe(name, amount=maximum + 1)["allowed"]
    print(
        "PASS: execution policy validation, host intersection, worktree access and limit probes"
    )
    activate(61)
    pause = root / "pause"
    try:
        publish(limits)
        assert call(topic + "/releases/1", token=ADMIN)["execution"] == limits
        session = call("/sessions", {"topic_id": "GuardedQA"}, expected=201)[
            "session_id"
        ]

        def run(text, outcome="completed"):
            task = submit(session, text)
            result = call(f"/runs/{task}/events/stream")
            assert f"run.{outcome}" in result, (text, result)
            return task

        task = run("访问域名 search.example.com")
        box = sql(f"select sandbox_id from orbit_run where run_id='{task}'")
        spec = json.loads((root / box / "instance.json").read_text())
        assert spec["execution"] == effective and spec["max_bytes"] == 32768, spec
        run("读取文件 worktree/report.txt")
        for text in (
            "访问域名 reports.example.com",
            "写入文件 worktree/report.txt",
            "模拟用量 CPU 3",
            "模拟用量 MEMORY 1025",
            "模拟用量 PROCESSES 25",
            "模拟用量 FILES 13",
            "模拟用量 STORAGE 32769",
        ):
            denied = run(text, "failed")
            assert (
                sql(
                    f"select count(*) from orbit_audit where run_id='{denied}' and action='EXECUTION_CHECK' and outcome='DENIED' and source='SANDBOX'"
                )
                == "1"
            )
        assert "worktree/report.txt" not in json.loads(
            (root / box / "files.json").read_text()
        )
        print(
            "PASS: sandbox enforces the published effective policy, denied operations leave no files"
        )
        strict = dict(limits, network_hosts=[], violation_action="STOP")
        publish(strict, observe=True)
        candidate = dict(
            rule,
            version=62,
            audiences=[],
            execution=dict(global_limits, network_hosts=[]),
        )
        call(policies, candidate, token=ADMIN, expected=201)
        activate(61, 62)
        observed = run("访问域名 search.example.com")
        rows = sql(
            f"select policy_version,guard_version,detail->>'expected',rule from orbit_audit where action='EXECUTION_CHECK' and outcome='OBSERVED' and run_id='{observed}' order by policy_version"
        )
        assert rows.splitlines() == [
            "1|62|DENY|CONNECT",
            "2|61|STOP|CONNECT",
        ], rows
        activate(61)
        publish(strict)
        stopped = run("访问域名 search.example.com", "cancelled")
        assert (
            sql(
                f"select count(*) from orbit_audit where action='EXECUTION_CHECK' and source='SANDBOX' and outcome='DENIED' and run_id='{stopped}'"
            )
            == "1"
        )
        assert (
            sql(
                f"select string_agg(action,',' order by audit_id) from orbit_audit where run_id='{stopped}' and (action='SANDBOX_STOP' or (action='EXECUTION_CHECK' and outcome='DENIED'))"
            )
            == "EXECUTION_CHECK,SANDBOX_STOP"
        )
        call(topic + "/active", {"version": 1, "enabled": True}, token=ADMIN)
        run("访问域名 search.example.com")
        pause.touch()
        current = submit(session, "执行中收紧规则")
        wait_sql(f"select status from orbit_run where run_id='{current}'", "RUNNING")
        activate(62)
        wait_sql(f"select status from orbit_run where run_id='{current}'", "CANCELLED")
        print(
            "PASS: observation, audited stop, rollback and in-flight execution restriction"
        )

        pause.unlink()
        activate(61)
        publish(dict(global_limits, max_files=1))
        session = call("/sessions", {"topic_id": "GuardedQA"}, expected=201)[
            "session_id"
        ]

        def saved(task):
            name = sql(f"select sandbox_id from orbit_run where run_id='{task}'")
            return json.loads((root / name / "files.json").read_text())

        def denied_rule(task):
            return sql(
                f"select rule from orbit_audit where action='EXECUTION_CHECK' and outcome='DENIED' and run_id='{task}'"
            )

        first = saved(run("写入文件 worktree/order.csv"))
        before = saved(run("读取文件 worktree/order.csv"))
        assert before["worktree/order.csv"] == first["worktree/order.csv"]
        assert set(before) == {"worktree/order.csv", "history/messages.json"}
        second = run("写入文件 worktree/new.csv", "failed")
        assert denied_rule(second) == "FILES" and saved(second) == before
        cfg["max_bytes"] = sum(len(value.encode()) for value in before.values()) + 1
        publish(global_limits)
        too_large = run("写入文件 worktree/new.csv", "failed")
        assert denied_rule(too_large) == "STORAGE" and saved(too_large) == before
        print(
            "PASS: reading at capacity preserves files, additional files and history enforce cumulative limits"
        )

        cfg["max_bytes"] = 32768
        cfg["resources"]["servers"] = [
            {
                "name": "发票查询",
                "audience": "invoice-mcp",
                "endpoint": "mock://invoice-mcp",
                "tools": ["query", "list"],
                "helper": "",
            }
        ]
        publish(global_limits)
        cfg["resources"]["servers"][0]["tools"] = ["list"]
        publish(dict(strict, max_files=1), observe=True)
        activate(61, 62)
        snapshot = run("写入文件 worktree/second.csv")
        hits = sql(
            f"select rule from orbit_audit where action='EXECUTION_CHECK' and outcome='OBSERVED' and detail->>'expected'='STOP' and run_id='{snapshot}' order by rule"
        )
        assert hits.splitlines() == ["FILES", "WRITE"], hits
        tool = run("调用工具 invoice-mcp query")
        assert (
            sql(
                f"select count(*) from orbit_audit where action='EXECUTION_CHECK' and outcome='OBSERVED' and rule='MCP' and run_id='{tool}'"
            )
            == "2"
        )
        assert denied_rule(run("调用工具 invoice-mcp delete", "failed")) == "MCP"
        current_view = call(topic, token=ADMIN)
        watch = current_view["topic"]["observe_version"]
        url = "/admin/execution_observations?version="
        call(url + "62", expected=401)
        global_hits = call(url + "62", token=ADMIN)["hits"]
        local_hits = call(url + str(watch) + "&topic_id=GuardedQA", token=ADMIN)["hits"]
        assert {(h["rule"], h["action"]) for h in global_hits} == {
            ("CONNECT", "DENY"),
            ("MCP", "DENY"),
        }
        assert {(h["rule"], h["action"]) for h in local_hits} == {
            ("WRITE", "STOP"),
            ("FILES", "STOP"),
            ("MCP", "STOP"),
        }
        print(
            "PASS: versioned observation summary separates multiple rules, MCP target, tool and expected action"
        )

        activate(61)
        pause.touch()
        terminal = submit(session, "读取文件 worktree/order.csv")
        wait_sql(f"select status from orbit_run where run_id='{terminal}'", "RUNNING")
        sql("update orbit_guard set available=false")
        try:
            pause.unlink()
            wait_sql(
                f"select status from orbit_run where run_id='{terminal}'", "SAVING"
            )
        finally:
            sql("update orbit_guard set available=true")
        wait_sql(f"select status from orbit_run where run_id='{terminal}'", "COMPLETED")
        print(
            "PASS: terminal receipt persists before observation and blocked delivery resumes"
        )
    finally:
        pause.unlink(missing_ok=True)
        activate(active)
