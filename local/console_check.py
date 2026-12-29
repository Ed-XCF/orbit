"""Exercise the admin console contract against the packaged service."""

import json

import demo
from support import ADMIN, CLOUD, call, sql, submit, wait_sql


def console(cloud, bucket):
    path = "/admin/topics"
    call(path, expected=401)
    listing = call(path, token=ADMIN)
    assert listing["images"] == demo.IMAGES
    catalog = listing["topics"]
    finance = next(item for item in catalog if item["topic_id"] == "finance")
    assert finance["active_version"] == 1 and "member_count" not in finance
    detail = call(path + "/finance", token=ADMIN)
    assert "members" not in detail and detail["topic"] == finance
    call(path + "/finance/members", {}, token=ADMIN, expected=404)
    assert (
        detail["configuration"]["resources"]["skills"][0]["files"]["SKILL.md"]
        == "核对发票"
    )
    limits = call("/admin/capacity", token=ADMIN)
    assert limits["max_active"] == 32 and limits["max_per_user"] == 4
    call("/admin/capacity", limits, expected=401)
    call("/admin/capacity", dict(limits, max_active=0), token=ADMIN, expected=422)
    call("/admin/capacity", dict(limits, max_per_user=2), token=ADMIN)
    call("/admin/capacity", limits, token=ADMIN, expected=409)
    updated = call("/admin/capacity", token=ADMIN)
    assert updated["max_per_user"] == 2
    call("/admin/capacity", dict(limits, revision=updated["revision"]), token=ADMIN)
    print("PASS: independent capacity limits, validation and stale edits")

    topic = path + "/budget"
    cfg = detail["configuration"]
    call(
        topic + "/draft",
        {"configuration": dict(cfg, image="not-configured")},
        token=ADMIN,
        expected=422,
    )
    cfg["name"] = "预算复核"
    resources = cfg["resources"]
    resources["templates"] = {"财务/模板.xlsx": "AP8="}
    resources["skills"].append(
        {
            "name": "差异比对",
            "id": "match",
            "files": {"SKILL.md": "比对差异", "scripts/main.py": "print('mock')"},
        }
    )
    resources["helpers"].append(dict(demo.PROGRAM, id="exchange", filename="token.py"))
    endpoint = demo.services(CLOUD)["contract-mcp"]["endpoint"]
    server = {
        "name": "合同服务",
        "audience": "contract-mcp",
        "tools": ["read", "search"],
        "helper": "exchange",
        "endpoint": endpoint,
    }
    call("/admin/mcp", expected=401)
    call(
        "/admin/mcp/tools",
        {"audience": "kefu-mcp", "endpoint": endpoint},
        expected=401,
    )
    call(
        "/admin/mcp/tools",
        {"audience": "unknown", "endpoint": "https://unregistered.invalid/mcp"},
        token=ADMIN,
        expected=403,
    )
    registry = call("/admin/mcp", token=ADMIN)
    catalog = registry["resources"]
    catalog["templates"] = {"invoice.xlsx": "AP8="}
    call("/admin/mcp", registry, token=ADMIN, expected=422)
    del catalog["templates"]
    catalog["servers"] = [
        s for s in catalog["servers"] if s["audience"] != "contract-mcp"
    ] + [server]
    catalog["helpers"] = resources["helpers"]
    for value in ["", "missing"]:
        server["helper"] = value
        call("/admin/mcp", registry, token=ADMIN, expected=422)
    server["helper"] = "exchange"
    for invalid in ["", "mock://contract-mcp"]:
        server["endpoint"] = invalid
        call("/admin/mcp", registry, token=ADMIN, expected=422)
    server["endpoint"] = endpoint
    call(
        "/admin/mcp/tools",
        {"audience": server["audience"], "endpoint": ""},
        token=ADMIN,
        expected=422,
    )
    call("/admin/mcp", registry, token=ADMIN)
    call("/admin/mcp", registry, token=ADMIN, expected=409)
    resources["servers"].append(server)
    payload = {"configuration": cfg}

    def admin(action="", body=None, expected=200):
        return call(topic + action, body, token=ADMIN, expected=expected)

    git = {"url": "https://git.example.com/team/docs.git", "branch": "release/v1"}
    resources["git"] = git
    admin("/draft", payload, 422)
    initial = resources.pop("templates")
    for invalid in [
        dict(git, url="https://user@git.example.com/a"),
        dict(git, url="http://git.example.com/a"),
        dict(git, url=git["url"] + "?secret"),
        dict(git, branch="-b"),
        dict(git, branch="a..b"),
    ]:
        resources["git"] = invalid
        admin("/draft", payload, 422)
    del resources["git"]
    for invalid in ({"../escape": "AA=="}, {"bad": "!"}, {"a": "", "a/b": ""}):
        resources["templates"] = invalid
        admin("/draft", payload, 422)
    resources["templates"] = initial
    server["endpoint"] = "https://wrong.example.com/mcp"
    admin("/draft", payload, 422)
    server["endpoint"] = endpoint
    server["tools"].append("delete")
    admin("/draft", payload, 422)
    server["tools"].pop()
    helper = resources["helpers"][-1]
    program = helper["content"]
    helper["content"] = (
        "-----BEGIN PRIVATE KEY-----\nfixture\n-----END PRIVATE KEY-----"
    )
    admin("/draft", payload, 422)
    assert not any(
        b"-----BEGIN PRIVATE KEY-----" in p.get()["Body"].read()
        for p in bucket.objects.all()
        if "/resources/" in p.key
    )
    helper["content"] = program
    resources["skills"][1]["files"]["नमस्ते.md"] = "目录文件"
    admin("/draft", payload)
    admin("/draft", payload, 409)
    saved = admin()
    assert saved["configuration"] == cfg and saved["topic"]["has_draft"]
    assert not saved["topic"]["enabled"] and saved["topic"]["active_version"] is None
    call("/sessions", {"topic_id": "budget"}, expected=403)
    publish = {
        "revision": saved["topic"]["revision"],
        "enabled": True,
    }
    admin("/publish", {**publish, "observe": True}, 422)
    admin("/publish", publish)
    admin("/publish", publish, 409)
    current = admin()
    assert current["topic"]["active_version"] == 1 and not current["topic"]["has_draft"]
    assert admin("/releases/1") == cfg
    revision = current["topic"]["revision"]
    payload["revision"] = revision
    resources["skills"][1]["files"]["../escape"] = "bad"
    admin("/draft", payload, 422)
    del resources["skills"][1]["files"]["../escape"]
    server["helper"] = "missing"
    admin("/draft", payload, 422)
    server["helper"] = "exchange"
    cfg["name"] = "待确认变更"
    admin("/draft", payload)
    admin("/draft", payload, 409)
    assert admin("/releases/1")["name"] == "预算复核"
    admin("/discard", {"revision": admin()["topic"]["revision"]})
    assert admin()["configuration"]["name"] == "预算复核"
    print("PASS: drafts, concurrent edits, validation, immutable release and discard")

    session = call("/sessions", {"topic_id": "budget"}, expected=201)["session_id"]
    run = submit(session, "调用工具 contract-mcp read")
    result = call("/runs/" + run + "/events/stream")
    assert "run.completed" in result and "差异比对" in result, result
    box = sql(f"select sandbox_id from orbit_run where run_id='{run}'")
    assert (
        json.loads((cloud / box / "files.json").read_text())[
            "worktree/templates/财务/模板.xlsx"
        ]
        == "AP8="
    )
    readonly = cloud / box / "resources"
    assert (readonly / "skills/match/scripts/main.py").read_text() == "print('mock')"
    assert (readonly / "skills/match/नमस्ते.md").read_text() == "目录文件"
    assert (readonly / "mcp/helpers/exchange/token.py").read_text() == demo.PROGRAM[
        "content"
    ]
    assert (
        json.loads((readonly / "mcp/config.json").read_text())["servers"]
        == resources["servers"]
    )
    blocked = submit(session, "调用工具 contract-mcp delete")
    assert "run.cancelled" in call("/runs/" + blocked + "/events/stream")
    payload["revision"] = admin()["topic"]["revision"]
    resources["servers"] = []
    resources["helpers"] = []
    resources["skills"] = []
    admin("/draft", payload)
    publish["revision"] = admin()["topic"]["revision"]
    admin("/publish", publish)
    fresh = submit(session, "新配置")
    assert "run.completed" in call("/runs/" + fresh + "/events/stream")
    admin("/active", {"version": 1, "enabled": True})
    again = submit(session, "调用工具 contract-mcp search")
    assert "差异比对" in call("/runs/" + again + "/events/stream")
    print(
        "PASS: resource delivery, secondary MCP grant, denied tool, removal and rollback"
    )

    # A stale editor must not switch a newer effective version.
    status = admin()["topic"]
    admin("/active", {"version": 1, "enabled": True, "revision": status["revision"]})
    admin(
        "/active", {"version": 2, "enabled": False, "revision": status["revision"]}, 409
    )
    print("PASS: stale topic edits rejected")

    pause = cloud / "pause"
    pause.touch()
    try:
        pending = submit(session, "调用工具 contract-mcp read")
        wait_sql(f"select status from orbit_run where run_id='{pending}'", "RUNNING")
        old = admin()
        old["configuration"]["resources"]["servers"][0]["name"] = "发票查询新名称"
        admin(
            "/draft",
            {
                "revision": old["topic"]["revision"],
                "configuration": old["configuration"],
            },
        )
        admin("/publish", {**publish, "revision": admin()["topic"]["revision"]})
    finally:
        pause.unlink()
    assert "run.completed" in call("/runs/" + pending + "/events/stream")
    print("PASS: display label changes preserve a running task")

    current = admin()["topic"]["active_version"]
    key = sql(
        f"select resources_id from orbit_release where topic_id='budget' and version={current}"
    )
    obj = bucket.Object(f"topics/budget/resources/{current}/mcp/{key}")
    original = obj.get()["Body"].read()
    obj.delete()
    try:
        cold = submit(session, "资源对象暂不可用")
        wait_sql(
            f"select issue from orbit_run where run_id='{cold}'", "STORAGE_FAILURE"
        )
    finally:
        obj.put(Body=original)
    assert "run.completed" in call("/runs/" + cold + "/events/stream")
    print("PASS: unavailable published resources report a storage failure and resume")
