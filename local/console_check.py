"""Exercise the admin console contract against the packaged service."""

import json

from support import ADMIN, call, sql, submit, wait_sql


def console(cloud):
    path = "/admin/topics"
    call(path, expected=401)
    catalog = call(path, token=ADMIN)["topics"]
    finance = next(item for item in catalog if item["topic_id"] == "finance")
    assert finance["member_count"] == 2 and finance["active_version"] == 1
    detail = call(path + "/finance", token=ADMIN)
    assert {m["user_id"] for m in detail["members"]} == {"alice", "bob"}
    assert (
        detail["configuration"]["resources"]["skills"][0]["files"]["SKILL.md"]
        == "核对发票"
    )
    policies = call("/admin/policies", token=ADMIN)
    assert policies["active_version"] == 2
    assert "invoice-mcp" in policies["versions"][0]["audiences"]
    sample = {"input": "", "output": "", "audience": "disabled"}
    assert not call("/admin/policies/1/test", sample, token=ADMIN)["target_allowed"]
    no_targets = {**policies["versions"][0], "version": 41, "audiences": []}
    call("/admin/policies", no_targets, token=ADMIN, expected=201)
    assert not call("/admin/policies/41/test", sample, token=ADMIN)["target_allowed"]
    assert call("/admin/policies", token=ADMIN)["versions"][0]["audiences"] == []
    print("PASS: authenticated topic catalog, current configuration, members, policies")

    topic = path + "/budget"
    cfg = detail["configuration"]
    cfg["name"] = "预算复核"
    resources = cfg["resources"]
    resources["skills"].append(
        {
            "name": "差异比对",
            "id": "match",
            "files": {"SKILL.md": "比对差异", "scripts/main.py": "print('mock')"},
        }
    )
    resources["helpers"] = [
        {
            "name": "企业换票",
            "id": "exchange",
            "filename": "token.py",
            "content": "# exchange",
        }
    ]
    server = {
        "name": "合同服务",
        "audience": "contract-mcp",
        "tools": ["read", "search"],
        "helper": "exchange",
        "endpoint": "mock://contract-mcp",
    }
    resources["servers"].append(server)
    payload = {"configuration": cfg}

    def admin(action="", body=None, expected=200):
        return call(topic + action, body, token=ADMIN, expected=expected)

    helper = resources["helpers"][0]
    program = helper["content"]
    helper["content"] = (
        "-----BEGIN PRIVATE KEY-----\nfixture\n-----END PRIVATE KEY-----"
    )
    objects = cloud.parent / "objects"
    admin("/draft", payload, 422)
    assert not any(
        b"-----BEGIN PRIVATE KEY-----" in p.read_bytes()
        for p in objects.glob("*")
        if len(p.name) == 64
    )
    helper["content"] = program
    resources["skills"][1]["files"]["नमस्ते.md"] = "目录文件"
    admin("/draft", payload)
    admin("/draft", payload, 409)
    saved = admin()
    assert saved["configuration"] == cfg and saved["topic"]["has_draft"]
    assert not saved["topic"]["enabled"] and saved["topic"]["active_version"] is None
    admin("/members", {"user_id": "alice", "enabled": True})
    call("/sessions", {"topic_id": "budget"}, expected=403)
    publish = {
        "revision": saved["topic"]["revision"],
        "enabled": True,
        "observe": False,
    }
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
    readonly = cloud / box / "resources"
    assert (readonly / "skills/match/scripts/main.py").read_text() == "print('mock')"
    assert (readonly / "skills/match/नमस्ते.md").read_text() == "目录文件"
    assert (readonly / "mcp/helpers/exchange/token.py").read_text() == "# exchange"
    assert (
        json.loads((readonly / "mcp/config.json").read_text())["servers"]
        == resources["servers"]
    )
    blocked = submit(session, "调用工具 contract-mcp delete")
    assert "run.failed" in call("/runs/" + blocked + "/events/stream")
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

    # A stale editor must not switch a newer effective version when changing observation.
    status = admin()["topic"]
    admin("/active", {"version": 1, "enabled": True, "revision": status["revision"]})
    admin(
        "/active", {"version": 2, "enabled": False, "revision": status["revision"]}, 409
    )
    restricted = {**no_targets, "version": 42, "audiences": ["invoice-mcp"]}
    call("/admin/policies", restricted, token=ADMIN, expected=201)
    active = "/admin/policies/active"
    call(active, {"version": 42, "expected_version": 2}, token=ADMIN)
    call(
        active,
        {"version": 2, "observe_version": 41, "expected_version": 2},
        token=ADMIN,
        expected=409,
    )
    print(
        "PASS: stale topic and global actions reject changes after a concurrent switch"
    )
    try:
        permitted = submit(session, "调用工具 invoice-mcp query")
        assert "run.completed" in call("/runs/" + permitted + "/events/stream")
        box = sql(f"select sandbox_id from orbit_run where run_id='{permitted}'")
        allowed = json.loads((cloud / box / "resources/mcp/config.json").read_text())
        assert [s["audience"] for s in allowed["servers"]] == ["invoice-mcp"]
        assert not allowed["helpers"]
        denied = submit(session, "调用工具 contract-mcp read")
        assert "run.failed" in call("/runs/" + denied + "/events/stream")
    finally:
        call(active, {"version": 2}, token=ADMIN)
    print("PASS: sandbox receives only the intersection of topic and enterprise grants")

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
    obj = cloud.parent / "objects" / key
    offline = obj.with_suffix(".offline")
    obj.rename(offline)
    try:
        cold = submit(session, "资源对象暂不可用")
        wait_sql(
            f"select issue from orbit_run where run_id='{cold}'", "STORAGE_FAILURE"
        )
    finally:
        offline.rename(obj)
    assert "run.completed" in call("/runs/" + cold + "/events/stream")
    print("PASS: unavailable published resources report a storage failure and resume")
