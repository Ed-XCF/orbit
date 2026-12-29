"""Run against a disposable schema and isolated service processes."""

import argparse
import json
import os
import subprocess
import sys
import tempfile
from pathlib import Path

import demo
from console_check import console
from execution_check import execution
from lifecycle import audit, memory_policy, platform, policy_switch
from object_layout import check_references
from races import (
    cancellation_in_flight,
    disable_topic_while_running,
    simultaneous_nodes,
    stale_preparation,
)
from recovery import (
    cancelled_text,
    delayed_tail,
    failover,
    first_ticket,
    interrupted_delivery,
    unknown_execution,
)
from seaweed import seaweed
from support import (
    ADMIN,
    BASE,
    CLOUD,
    IDENTITY,
    INTERNAL,
    PLATFORM,
    SCHEMA,
    TOKEN,
    call,
    sql,
    submit,
    wait_for,
    wait_sql,
)


def administration():
    topic = "/admin/topics/review"
    call("/admin/policies", token=ADMIN, expected=404)
    call("/admin/policies/1/test", {}, token=ADMIN, expected=404)
    release = {
        "version": 1,
        "audience": "invoice-mcp",
        "tools": ["query"],
        "image": "finance-v1",
        "skills": "测试主题",
        "deny_input": "主题禁止",
        "deny_output": "",
        "max_active": 1,
    }
    call(topic + "/releases", {**release, "observe": True}, token=ADMIN, expected=422)
    call(topic + "/releases", release, token=ADMIN, expected=422)
    release["relevance"] = demo.RELEVANCE["finance"]
    call(topic + "/releases", release, token=ADMIN, expected=201)
    call(topic + "/active", {"version": 1, "enabled": True}, token=ADMIN)
    session = call("/sessions", {"topic_id": "review"}, expected=201)["session_id"]
    path = "/sessions/" + session + "/runs"
    call(path, {"input": "主题禁止"}, key="topic", expected=422)
    run = submit(session, "核对发票")
    stream = "/runs/" + run + "/events/stream"
    assert "**** 1234" in call(stream)
    assert (
        sql(
            f"select count(*) from orbit_audit where run_id='{run}' and policy_version=1 and action in ('INPUT_CHECK','OUTPUT_CHECK')"
        )
        == "2"
    )
    assert (
        sql(
            f"select count(*) from orbit_audit where run_id='{run}' and action='OUTPUT_RECHECK'"
        )
        == "0"
    )
    assert (
        sql(
            f"select policy_version,detail->>'delivery' from orbit_audit where run_id='{run}' and action='OUTPUT_DELIVER' order by audit_id desc limit 1"
        )
        == "1|REDACTED"
    )
    call(topic + "/active", {"version": 1, "enabled": False}, token=ADMIN)
    call("/sessions", {"topic_id": "review"}, user="new-user", expected=403)
    call(stream, expected=403)
    print(
        "PASS: admin credentials, immutable releases, topic checks, publish, disabled topic"
    )


def clone_resources(bucket, topic):
    prefix = f"topics/{topic}/resources/1/"
    for obj in bucket.objects.filter(Prefix=prefix):
        bucket.Object(obj.key.replace("/resources/1/", "/resources/2/")).put(
            Body=obj.get()["Body"].read(), IfNoneMatch="*"
        )


def scenario(root, restart, bucket):
    session = call("/sessions", {"topic_id": "finance"}, expected=201)["session_id"]
    path = "/sessions/" + session + "/runs"
    call(path, {"input": "password=no"}, key="blocked", expected=422)
    run = submit(session, "记住：偏好中文")
    stream = "/runs/" + run + "/events/stream"
    events = call(stream)
    assert (
        "run.completed" in events and "**** 1234" in events and "62220200" not in events
    ), events
    tail = call(stream, **{"Last-Event-ID": "2"})
    assert "message.delta" not in tail and "id: 3" in tail and "run.completed" in tail
    for suffix in ("/artifacts", "/artifacts/report"):
        call("/runs/" + run + suffix, expected=404)
    assert (
        sql("select to_regclass(current_schema() || '.orbit_artifact') is null") == "t"
    )
    assert sql("select count(*) from orbit_audit where action like 'ARTIFACT_%'") == "0"
    history = "/runs/" + run + "/events"
    for resource, body in (
        (history, None),
        ("/runs/" + run, None),
        ("/runs/" + run + "/cancel", {}),
        (stream, None),
    ):
        call(resource, body, user="bob", expected=404)
    page = call(history + "?after=1&limit=1")
    assert page["events"][0]["id"] == 2 and page["last_id"] == 3 and page["has_more"]
    assert "**** 1234" in str(page) and "62220200" not in str(page)
    call(history + "?after=4", expected=409)
    call(
        "/internal/verify",
        {
            "user_id": "alice",
            "session_id": session,
            "run_id": run,
            "sandbox_id": "bad",
            "audience": "invoice-mcp",
            "tools": ["query"],
        },
        token=TOKEN,
        expected=401,
    )
    first_box = sql(f"select sandbox_id from orbit_run where run_id='{run}'")
    claim = {
        "user_id": "alice",
        "session_id": session,
        "run_id": run,
        "sandbox_id": first_box,
        "audience": "invoice-mcp",
        "tools": ["query"],
    }
    call("/internal/verify", claim, token=IDENTITY, expected=403)
    wait_sql(
        f"select state from orbit_binding where sandbox_id='{first_box}'", "TERMINATED"
    )
    wait_sql(f"select archive_id is not null from orbit_run where run_id='{run}'", "t")
    assert sql(f"select count(*) from orbit_event where run_id='{run}'") == "0"
    tail = call(stream, **{"Last-Event-ID": "2"})
    assert "message.delta" not in tail and "id: 3" in tail and "run.completed" in tail
    archived = call(history + "?after=2")
    assert (
        archived["archived"]
        and archived["first_id"] == 1
        and archived["events"] == [{"id": 3, "kind": "run.completed", "text": None}]
    ), archived
    second = submit(session, "继续核对")
    events = call("/runs/" + second + "/events/stream")
    assert "run.completed" in events and "偏好中文" in events and "历史 1" in events, (
        events
    )
    assert "run.completed" in call(stream)
    sql("update orbit_topic set block_output=true where topic_id='finance'")
    assert "**** 1234" in call(stream)
    assert "**** 1234" in str(call(history))
    sql("update orbit_topic set block_output=false where topic_id='finance'")
    call(path, {"input": "投资建议"}, key="topic", expected=422)
    pause = Path(root, "cloud", "pause")
    pause.touch()
    active = submit(session, "测试取消")
    wait_sql(f"select status from orbit_run where run_id='{active}'", "RUNNING")
    box = sql(f"select sandbox_id from orbit_run where run_id='{active}'")
    wait_sql(f"select internal_cursor from orbit_run where run_id='{active}'", "1")
    assert first_box != box
    init = {"session_id": session, "agent_session_id": session, "mode": "RESUME"}
    for payload in (init, dict(init, sandbox_id=first_box)):
        call(
            f"/boxes/{box}/sessions", payload, token=INTERNAL, base=CLOUD, expected=409
        )
    claim.update(run_id=active, sandbox_id=box)
    assert call("/internal/verify", claim, token=IDENTITY)["allowed"]
    assert any(
        e["action"] == "TICKET_VERIFY"
        and e["outcome"] == "ALLOWED"
        and e["detail"]["audience"] == "invoice-mcp"
        for e in call(f"/runs/{active}/audit")["events"]
    )
    for field, value in {
        "user_id": "bob",
        "session_id": "none",
        "sandbox_id": first_box,
        "audience": "contract-mcp",
        "run_id": run,
    }.items():
        call(
            "/internal/verify",
            {**claim, field: value},
            token=IDENTITY,
            expected=404 if field in ("session_id", "user_id") else 403,
        )
    checks = call(f"/admin/audit?runId={active}&action=TICKET_VERIFY", token=ADMIN)[
        "events"
    ]
    assert any(e["outcome"] == "DENIED" and e.get("user_id") is None for e in checks)
    assert any(e["detail"]["phase"] == "REQUEST" for e in checks)
    assert all(
        e.get("user_id") == "alice" for e in call(f"/runs/{active}/audit")["events"]
    )
    wait_sql(f"select count(*) from orbit_checkpoint where run_id='{active}'", "1")
    outage = Path(root, "cloud", "offline")
    outage.touch()
    wait_sql(f"select state from orbit_binding where sandbox_id='{box}'", "UNKNOWN")
    call("/internal/verify", claim, token=IDENTITY, expected=403)
    call(path, {"input": "忙"}, key="busy", expected=409)
    outage.unlink()
    wait_sql(f"select state from orbit_binding where sandbox_id='{box}'", "READY")
    call("/runs/" + active + "/cancel", {})
    call("/internal/verify", claim, token=IDENTITY, expected=403)
    assert "run.cancelled" in call("/runs/" + active + "/events/stream")
    pause.unlink()
    cloud = Path(root, "cloud")
    # Lose the acknowledgement and truncate the internal event stream.
    (cloud / "drop-receipt").touch()
    gap = cloud / "gap"
    gap.touch()
    interrupted = submit(session, "断线补发")
    wait_sql(
        f"select state from orbit_binding where sandbox_id=(select sandbox_id from orbit_run where run_id='{interrupted}')",
        "UNKNOWN",
    )
    wait_sql(
        f"select count(*) from orbit_event where run_id='{interrupted}' and kind='RUN_STARTED'",
        "1",
    )
    wait_sql(
        f"select state from orbit_binding where sandbox_id=(select sandbox_id from orbit_run where run_id='{interrupted}')",
        "UNKNOWN",
    )
    assert sql(f"select count(*) from orbit_event where run_id='{interrupted}'") == "1"
    gap.unlink()
    replay = call("/runs/" + interrupted + "/events/stream")
    assert replay.count("run.completed") == 1 and "62220200" not in replay, replay
    assert not (cloud / "drop-receipt").exists()
    # Test immutable release changes while a box is still warm.
    clone_resources(bucket, "finance")
    sql(
        "begin; insert into orbit_release(topic_id,version,image,skills,audience,resources_id,mcp_grants,relevance_json) select topic_id,2,image,'新技能',audience,resources_id,mcp_grants,relevance_json from orbit_release where topic_id='finance' and version=1;update orbit_topic set policy_version=2 where topic_id='finance';commit"
    )
    fresh = submit(session, "加载新版")
    assert "新技能" in call("/runs/" + fresh + "/events/stream")
    # A stale initialization cannot reintroduce an export.
    box = sql(f"select sandbox_id from orbit_run where run_id='{fresh}'")
    original = json.loads((cloud / box / "session.json").read_text())
    stale = {
        "instance": json.loads((cloud / box / "instance.json").read_text()),
        "skills": original["skills"],
        "memory": original["memory"],
        "files": {"history/orbit.json": "{}", "artifacts/report.txt": "b2xk"},
    }
    call(f"/boxes/{box}/provision", stale, token=PLATFORM, base=CLOUD)
    assert "artifacts/report.txt" not in call(
        f"/boxes/{box}/manifest", token=PLATFORM, base=CLOUD
    )
    # A second Orbit process must pick up a live run using its existing cursor.
    pause.touch()
    live = submit(session, "记住：偏好人民币")
    wait_sql(f"select internal_cursor from orbit_run where run_id='{live}'", "1")
    restart()
    pause.unlink()
    resumed = call("/runs/" + live + "/events/stream")
    assert resumed.count("run.started") == 1 and resumed.count("run.completed") == 1, (
        resumed
    )
    wait_sql(
        f"select sandbox_id is null from orbit_session where session_id='{session}'",
        "t",
    )
    combined = submit(session, "验证记忆")
    merged = call("/runs/" + combined + "/events/stream")
    assert "偏好人民币" in merged and "偏好中文" in merged, merged
    # Cancellation during an indeterminate initialization cannot unblock admission.
    other = call("/sessions", {"topic_id": "contracts"}, expected=201)["session_id"]
    outage.touch()
    pending = submit(other, "等待创建")
    wait_sql(f"select state from orbit_binding where session_id='{other}'", "UNKNOWN")
    call("/runs/" + pending + "/cancel", {})
    call(
        "/sessions/" + other + "/runs", {"input": "等待恢复"}, key="next", expected=409
    )
    outage.unlink()
    wait_sql(
        f"select sandbox_id is null from orbit_session where session_id='{other}'", "t"
    )
    for operation in ("越界读文件", "读取工作负载凭据", "访问未授权网络"):
        denied = submit(other, operation)
        assert "run.cancelled" in call("/runs/" + denied + "/events/stream")
        assert (
            sql(
                f"select count(*) from orbit_audit where run_id='{denied}' and action='EXECUTION_CHECK' and outcome='DENIED' and source='SANDBOX'"
            )
            == "1"
        )
    # Resolve an irrecoverable tail only after explicit termination confirmation.
    gap.touch()
    lost = submit(other, "模拟尾部事件丢失")
    wait_sql(
        f"select state from orbit_binding where sandbox_id=(select sandbox_id from orbit_run where run_id='{lost}')",
        "UNKNOWN",
    )
    dead = sql(f"select sandbox_id from orbit_run where run_id='{lost}'")
    assert call(f"/boxes/{dead}/terminate", {}, token=PLATFORM, base=CLOUD)[
        "terminated"
    ]
    sql(
        f"call resolve_lost_run('{lost}','{dead}',3,'mock confirmed','no side effects')"
    )
    gap.unlink()
    assert "run.failed" in call("/runs/" + lost + "/events/stream")
    assert sql(f"select count(*) from orbit_resolution where run_id='{lost}'") == "1"
    clone_resources(bucket, "contracts")
    sql(
        "begin; insert into orbit_release(topic_id,version,image,skills,audience,resources_id,mcp_grants,relevance_json) select topic_id,2,'unknown','示例',audience,resources_id,mcp_grants,relevance_json from orbit_release where topic_id='contracts' and version=1;update orbit_topic set policy_version=2 where topic_id='contracts';commit"
    )
    invalid = submit(other, "镜像未批准")
    assert "run.failed" in call("/runs/" + invalid + "/events/stream")
    assert sql(f"select dispatched from orbit_run where run_id='{invalid}'") == "f"
    print("PASS: HTTP, SSE, MCP, snapshots, memory, recycling and archive")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--only",
        choices=[
            "handoff",
            "memory",
            "audit",
            "partial",
            "policy",
            "unknown",
            "tail",
            "restart",
            "platform",
            "cancel",
            "console",
            "execution",
            "browser",
            "admin",
            "scenario",
            "edvabe",
            "races",
            "relevance",
        ],
    )
    only = parser.parse_args().only
    if only == "edvabe":
        os.environ["ORBIT_OFFLINE_MODEL"] = "1"
    with tempfile.TemporaryDirectory() as root, seaweed() as (bucket, s3):
        env = dict(
            os.environ,
            **s3,
            ORBIT_MOCK_ROOT=root + "/cloud",
            ORBIT_SERVICE_TOKEN=TOKEN,
            ORBIT_ADMIN_TOKEN=ADMIN,
            ORBIT_IDENTITY_TOKEN=IDENTITY,
            ORBIT_AGENT_TOKEN=INTERNAL,
            ORBIT_PLATFORM_TOKEN=PLATFORM,
            ORBIT_AGENT_URL=CLOUD,
            ORBIT_SANDBOX_IMAGES=",".join(demo.IMAGES),
            ORBIT_MCP_DISCOVERY_ENDPOINTS=demo.endpoints(CLOUD),
            ORBIT_PLATFORM_URL=CLOUD,
            ORBIT_URL=BASE,
            SERVER_ADDRESS="127.0.0.1",
            SERVER_PORT="18981",
            SPRING_PROFILES_ACTIVE="local",
            ORBIT_POLL_MS="100",
            ORBIT_IDLE_SECONDS="5" if only == "edvabe" else "1",
            ORBIT_ARCHIVE_SECONDS="1",
        )
        env["ORBIT_SANDBOX"] = "edvabe" if only == "edvabe" else "mock"
        env["SPRING_DATASOURCE_HIKARI_SCHEMA"] = SCHEMA
        sql("create schema " + SCHEMA)
        processes = []
        try:
            for file in (
                "001_orbit.sql",
                "002_lifecycle.sql",
                "003_guardrails.sql",
                "004_admin.sql",
                "006_execution.sql",
                "007_audit.sql",
                "008_enforced_policies.sql",
                "009_mcp.sql",
                "010_topic_guardrails.sql",
                "012_topic_relevance.sql",
            ):
                sql(Path("sql", file).read_text())
            import relevance_check

            decision = relevance_check.start(env)
            decision.score = 0.95
            if Path("local/cloud.py").exists():
                processes.append(
                    subprocess.Popen(
                        [
                            sys.executable,
                            "local/edvabe_check.py"
                            if only == "edvabe"
                            else "local/cloud.py",
                        ],
                        env={
                            k: v
                            for k, v in env.items()
                            if k not in s3 and not k.startswith("ORBIT_DECISION_")
                        },
                    )
                )
                wait_for(CLOUD + "/health", processes[-1])
            processes.append(
                subprocess.Popen(
                    [
                        "java",
                        "-XX:TieredStopAtLevel=1",
                        "-jar",
                        "backend/target/orbit-0.0.1-SNAPSHOT.jar",
                    ],
                    env=dict(env, ORBIT_WORKER_ENABLED="false")
                    if only in (None, "handoff")
                    else env,
                )
            )
            wait_for(BASE + "/actuator/health", processes[-1])

            demo.seed(BASE, CLOUD, ADMIN)

            def restart():
                previous = processes[-1]
                previous.kill()
                previous.wait(timeout=10)
                processes.append(subprocess.Popen(previous.args, env=env))
                wait_for(BASE + "/actuator/health", processes[-1])

            cloud = Path(root, "cloud")
            if only == "relevance":
                relevance_check.verify(decision)
            if only == "edvabe":
                from edvabe_check import edvabe

                edvabe(root)
            if only in (None, "handoff"):
                failover(cloud, restart)
                first_ticket(cloud)
            if only in (None, "memory"):
                memory_policy(cloud, bucket)
            if only in (None, "audit"):
                audit(bucket)
            if only in (None, "partial"):
                cancelled_text(cloud)
            if only in (None, "policy"):
                policy_switch(cloud)
            if only in (None, "unknown"):
                unknown_execution(cloud)
            if only in (None, "tail"):
                delayed_tail(cloud)
            if only in (None, "restart"):
                interrupted_delivery(cloud, restart)
            if only in (None, "platform"):
                platform(cloud)
            if only in (None, "cancel"):
                cancellation_in_flight(cloud)
            if only == "browser":
                session = call("/sessions", {"topic_id": "finance"}, expected=201)[
                    "session_id"
                ]
                call(
                    f"/sessions/{session}/runs",
                    {"input": "token=blocked"},
                    key="reject",
                    expected=422,
                    **{"X-Request-ID": "rejected-demo"},
                )
                sql("""insert into orbit_audit(request_id,user_id,topic_id,run_id,session_id,action,outcome,detail,policy_version,rule,occurred_at)
                    select req,'alice','finance','r_blocked','s_blocked',act,result,data::jsonb,5,case when act='OUTPUT_CHECK' then 'TOPIC' end,now()
                    from (values
                      ('ticket-a','TICKET_VERIFY','REQUESTED','{"phase":"REQUEST"}'),
                      ('ticket-b','TICKET_VERIFY','REQUESTED','{"phase":"REQUEST"}'),
                      ('root','TICKET_VERIFY','ALLOWED','{"phase":"DECISION","subrequest_id":"ticket-a","audience":"kefu-mcp"}'),
                      ('ticket-b','TICKET_VERIFY','DENIED','{"phase":"DECISION"}'),
                      ('root','OUTPUT_CHECK','DENIED','{}'),
                      ('root','RUN_FINISH','SUCCESS','{"status":"COMPLETED","delivery":"BLOCKED"}'),
                      ('root','OUTPUT_DELIVER','SUCCESS','{"delivery":"BLOCKED","channel":"SSE"}')
                    ) v(req,act,result,data)""")
                sql("""insert into orbit_audit(request_id,user_id,topic_id,run_id,session_id,sandbox_id,action,outcome,occurred_at)
                    select 'page-'||n,'alice','finance','r_browser','s_browser','box_browser','OUTPUT_CHECK','ALLOWED',now() from generate_series(1,101) n""")
                subprocess.run(
                    ["node", "admin/test/browser.mjs"],
                    env=dict(
                        os.environ,
                        ORBIT_URL=BASE,
                        ORBIT_ADMIN_TOKEN=ADMIN,
                        INVOICE_URL=demo.services(CLOUD)["invoice-mcp"]["endpoint"],
                        CUSTOMER_URL=demo.services(CLOUD)["contract-mcp"]["endpoint"],
                    ),
                    check=True,
                )
            if only in (None, "console"):
                console(cloud, bucket)
            if only in (None, "admin"):
                administration()
            if only in (None, "scenario"):
                scenario(root, restart, bucket)
            if only in (None, "execution"):
                execution(cloud)
            if only in (None, "races"):
                peer = "http://127.0.0.1:18983"
                processes.append(
                    subprocess.Popen(
                        processes[-1].args, env=dict(env, SERVER_PORT="18983")
                    )
                )
                wait_for(peer + "/actuator/health", processes[-1])
                stale_preparation(cloud, peer)
                simultaneous_nodes(cloud, peer)
                disable_topic_while_running(cloud, peer)
            check_references(bucket)
        finally:
            for process in reversed(processes):
                if process.poll() is None:
                    process.terminate()
                    try:
                        process.wait(timeout=10)
                    except subprocess.TimeoutExpired:
                        process.kill()
                        process.wait(timeout=5)
            sql("drop schema " + SCHEMA + " cascade")
            if only == "edvabe":
                from edvabe import terminate

                for binding in Path(root, "cloud").glob("box_*/e2b.json"):
                    terminate(json.loads(binding.read_text()))
