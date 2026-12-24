"""Exercise Orbit via public APIs against disposable local services."""

import json
import os
import secrets
import subprocess
import tempfile
import time
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen

TOKEN = secrets.token_hex(32)
INTERNAL = secrets.token_hex(32)
IDENTITY = secrets.token_hex(32)
BASE = "http://127.0.0.1:18981"
CLOUD = "http://127.0.0.1:18982"


def call(
    path,
    payload=None,
    token=TOKEN,
    user="alice",
    key=None,
    base=BASE,
    expected=200,
    **headers,
):
    headers.update(
        {
            "X-User-Id": user,
            "Authorization": "Bearer " + token,
            "Content-Type": "application/json",
        }
    )
    if key:
        headers["Idempotency-Key"] = key
    request = Request(
        base + path,
        json.dumps(payload).encode() if payload is not None else None,
        headers,
    )
    try:
        response = urlopen(request, timeout=25)
    except HTTPError as error:
        response = error
    with response:
        body = response.read().decode()
        assert response.status == expected, (
            path,
            response.status,
            expected,
            body[:160],
        )
        return json.loads(body) if body.startswith("{") else body


def wait_for(url, process):
    for _ in range(150):
        if process.poll() is not None:
            raise RuntimeError("process exited, see service logs")
        try:
            with urlopen(url, timeout=2) as response:
                if response.status == 200:
                    return
        except OSError:
            time.sleep(0.2)
    raise TimeoutError(url)


def submit(session, text):
    return call(
        "/sessions/" + session + "/runs",
        {"input": text},
        key=secrets.token_hex(12),
        expected=202,
    )["run_id"]


SCHEMA = "orbit_check_" + secrets.token_hex(10)


def sql(statement):
    env = dict(
        os.environ,
        PGUSER=os.environ["ORBIT_DATABASE_USERNAME"],
        PGPASSWORD=os.environ["ORBIT_DATABASE_PASSWORD"],
        PGOPTIONS="-c search_path=" + SCHEMA,
    )
    return subprocess.check_output(
        [
            "psql",
            "-XqAt",
            "-v",
            "ON_ERROR_STOP=1",
            os.environ["ORBIT_DATABASE_URL"].removeprefix("jdbc:"),
        ],
        input=statement,
        env=env,
        text=True,
    ).strip()


def wait_sql(query, expected):
    for _ in range(80):
        if sql(query) == expected:
            return
        time.sleep(0.1)
    raise AssertionError(query)


def scenario(root, restart):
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
    report = "/runs/" + run + "/artifacts/report"
    assert "**** 1234" in call(report)
    call(report, user="bob", expected=404)
    call(
        "/internal/verify",
        {
            "user_id": "alice",
            "session_id": session,
            "run_id": run,
            "sandbox_id": "bad",
            "audience": "invoice-mcp",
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
    }
    call("/internal/verify", claim, token=IDENTITY, expected=403)
    wait_sql(
        f"select state from orbit_binding where sandbox_id='{first_box}'", "TERMINATED"
    )
    wait_sql(f"select archive_id is not null from orbit_run where run_id='{run}'", "t")
    assert sql(f"select count(*) from orbit_event where run_id='{run}'") == "0"
    tail = call(stream, **{"Last-Event-ID": "2"})
    assert "message.delta" not in tail and "id: 3" in tail and "run.completed" in tail
    second = submit(session, "继续核对")
    events = call("/runs/" + second + "/events/stream")
    assert "run.completed" in events and "偏好中文" in events and "历史 1" in events, (
        events
    )
    assert "run.completed" in call(stream)
    sql("update orbit_topic set block_output=true where topic_id='finance'")
    filtered = call(stream)
    assert (
        "**** 1234" not in filtered
        and "内容已拦截" in filtered
        and "run.completed" in filtered
    )
    call(report, expected=403)
    sql("update orbit_topic set block_output=false where topic_id='finance'")
    call(path, {"input": "投资建议"}, key="topic", expected=422)
    pause = Path(root, "cloud", "pause")
    pause.touch()
    active = submit(session, "测试取消")
    wait_sql(f"select status from orbit_run where run_id='{active}'", "RUNNING")
    box = sql(f"select sandbox_id from orbit_run where run_id='{active}'")
    wait_sql(f"select internal_cursor from orbit_run where run_id='{active}'", "1")
    assert first_box != box
    claim.update(run_id=active, sandbox_id=box)
    assert call("/internal/verify", claim, token=IDENTITY)["allowed"]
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
    sql(
        "begin; insert into orbit_release(topic_id,version,image,skills,audience) values('finance',2,'finance-v1','新技能','invoice-mcp');update orbit_topic set policy_version=2 where topic_id='finance';commit"
    )
    fresh = submit(session, "加载新版")
    assert "新技能" in call("/runs/" + fresh + "/events/stream")
    removed = submit(session, "删除报告")
    assert "run.completed" in call("/runs/" + removed + "/events/stream")
    call("/runs/" + removed + "/artifacts/report", expected=404)
    # A stale initialization cannot resurrect a removed file.
    box = sql(f"select sandbox_id from orbit_run where run_id='{removed}'")
    original = json.loads((cloud / box / "session.json").read_text())
    stale = {
        **original,
        "files": {"history/messages.json": "[]", "worktree/report.txt": "old"},
    }
    call(f"/boxes/{box}/sessions", stale, token=INTERNAL, base=CLOUD)
    assert "worktree/report.txt" not in call(
        f"/boxes/{box}/files", token=INTERNAL, base=CLOUD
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
        assert "run.failed" in call("/runs/" + denied + "/events/stream")
        assert (cloud / "audit" / denied).exists()
    # Resolve an irrecoverable tail only after explicit termination confirmation.
    gap.touch()
    lost = submit(other, "模拟尾部事件丢失")
    wait_sql(
        f"select state from orbit_binding where sandbox_id=(select sandbox_id from orbit_run where run_id='{lost}')",
        "UNKNOWN",
    )
    dead = sql(f"select sandbox_id from orbit_run where run_id='{lost}'")
    assert call(f"/boxes/{dead}/terminate", {}, token=INTERNAL, base=CLOUD)[
        "terminated"
    ]
    sql(
        f"call resolve_lost_run('{lost}','{dead}',3,'mock confirmed','no side effects')"
    )
    gap.unlink()
    assert "run.failed" in call("/runs/" + lost + "/events/stream")
    assert sql(f"select count(*) from orbit_resolution where run_id='{lost}'") == "1"
    sql(
        "begin; insert into orbit_release(topic_id,version,image,skills,audience) values('contracts',2,'unknown','示例','contract-mcp');update orbit_topic set policy_version=2 where topic_id='contracts';commit"
    )
    invalid = submit(other, "镜像未批准")
    assert "run.failed" in call("/runs/" + invalid + "/events/stream")
    assert sql(f"select dispatched from orbit_run where run_id='{invalid}'") == "f"
    print("PASS: HTTP, SSE, MCP, snapshots, memory, recycling and archive")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as root:
        env = dict(
            os.environ,
            ORBIT_OBJECT_ROOT=root + "/objects",
            ORBIT_MOCK_ROOT=root + "/cloud",
            ORBIT_SERVICE_TOKEN=TOKEN,
            ORBIT_IDENTITY_TOKEN=IDENTITY,
            ORBIT_AGENT_TOKEN=INTERNAL,
            ORBIT_AGENT_URL=CLOUD,
            ORBIT_URL=BASE,
            SERVER_ADDRESS="127.0.0.1",
            SERVER_PORT="18981",
            SPRING_PROFILES_ACTIVE="local",
            ORBIT_POLL_MS="100",
            ORBIT_IDLE_SECONDS="1",
            ORBIT_ARCHIVE_SECONDS="1",
        )
        env["SPRING_DATASOURCE_HIKARI_SCHEMA"] = SCHEMA
        sql("create schema " + SCHEMA)
        processes = []
        try:
            for file in ("001_orbit.sql", "002_lifecycle.sql", "local.sql"):
                sql(Path("sql", file).read_text())
            if Path("local/cloud.py").exists():
                processes.append(
                    subprocess.Popen(["python3", "local/cloud.py"], env=env)
                )
                wait_for(CLOUD + "/health", processes[-1])
            processes.append(
                subprocess.Popen(
                    ["java", "-jar", "backend/target/orbit-0.0.1-SNAPSHOT.jar"], env=env
                )
            )
            wait_for(BASE + "/actuator/health", processes[-1])

            def restart():
                previous = processes[-1]
                previous.kill()
                previous.wait(timeout=10)
                processes.append(subprocess.Popen(previous.args, env=env))
                wait_for(BASE + "/actuator/health", processes[-1])

            scenario(root, restart)
        finally:
            for process in processes:
                process.terminate()
                process.wait(timeout=10)
            sql("drop schema " + SCHEMA + " cascade")
