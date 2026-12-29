"""Exercise execution policies at the admin, admission and sandbox boundaries."""

import json

import demo
from support import ADMIN, CLOUD, call, sql, submit, wait_sql


def execution(root):
    topic = "/admin/topics/GuardedQA"
    writable = {
        "network_hosts": ["search.example.com", "reports.example.com"],
        "file_access": "READ_WRITE",
    }
    limits = dict(
        writable,
        network_hosts=["search.example.com", "private.example.com"],
        file_access="READ_ONLY",
    )
    for host in ["*", "https://search.example.com"]:
        call(
            "/admin/execution_test",
            {
                "execution": dict(limits, network_hosts=[host]),
                "probe": {"operation": "CONNECT", "target": host},
            },
            token=ADMIN,
            expected=422,
        )
    cfg = call("/admin/topics/finance", token=ADMIN)["configuration"]
    cfg.update(name="受控主题", execution=limits)
    cfg["resources"] = {"skills": [], "servers": [], "helpers": []}

    def publish(settings):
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
                "revision": draft["topic"]["revision"],
            },
            token=ADMIN,
        )

    def probe(operation, target=""):
        return call(
            "/admin/execution_test",
            {
                "execution": limits,
                "probe": {"operation": operation, "target": target},
            },
            token=ADMIN,
        )

    assert probe("CONNECT", "search.example.com") == {"allowed": True}
    for name in (
        "reports.example.com",
        "search.example.com.evil",
    ):
        assert not probe("CONNECT", name)["allowed"]
    assert probe("READ", "worktree/order.csv")["allowed"]
    assert not probe("READ", "worktree/../history/orbit.json")["allowed"]
    assert not probe("WRITE", "worktree/order.csv")["allowed"]
    print("PASS: execution policy validation, topic hosts and worktree access")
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
            if outcome == "cancelled":
                assert (
                    sql(f"""select string_agg(action,',' order by audit_id) from orbit_audit
                    where run_id='{task}' and (action='SANDBOX_STOP' or (action='EXECUTION_CHECK' and outcome='DENIED'))""")
                    == "EXECUTION_CHECK,SANDBOX_STOP"
                )
            return task

        task = run("访问域名 search.example.com")
        box = sql(f"select sandbox_id from orbit_run where run_id='{task}'")
        spec = json.loads((root / box / "instance.json").read_text())
        assert spec["execution"] == limits and "max_bytes" not in spec, spec
        run("读取文件 worktree/report.txt")
        for text in (
            "访问域名 reports.example.com",
            "写入文件 worktree/report.txt",
        ):
            denied = run(text, "cancelled")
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
        strict = dict(limits, network_hosts=[])
        publish(strict)
        run("访问域名 search.example.com", "cancelled")
        call(topic + "/active", {"version": 1, "enabled": True}, token=ADMIN)
        run("访问域名 search.example.com")
        pause.touch()
        current = submit(session, "执行中收紧规则")
        wait_sql(f"select status from orbit_run where run_id='{current}'", "RUNNING")
        publish(strict)
        wait_sql(f"select status from orbit_run where run_id='{current}'", "CANCELLED")
        print("PASS: audited stop, rollback and in-flight execution restriction")

        pause.unlink()
        publish(writable)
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
        assert set(before) == {
            "worktree/order.csv",
            "history/orbit.json",
            "history/turn-count",
        }
        cfg["resources"]["servers"] = [
            dict(demo.services(CLOUD)["invoice-mcp"], tools=["query", "list"])
        ]
        cfg["resources"]["helpers"] = [demo.PROGRAM]
        publish(writable)
        tool = run("调用工具 invoice-mcp query")
        assert denied_rule(run("调用工具 invoice-mcp delete", "cancelled")) == "MCP"
        assert (
            sql(f"""select detail->>'audience',detail->>'tool' from orbit_audit
            where run_id='{tool}' and action='EXECUTION_CHECK' and outcome='ALLOWED'""")
            == "invoice-mcp|query"
        )
    finally:
        pause.unlink(missing_ok=True)
