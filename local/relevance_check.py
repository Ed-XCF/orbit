"""Isolated System One protocol fixture and Orbit admission checks."""

import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from threading import Thread

from support import ADMIN, BASE, call, sql


def start(env):
    requests = []

    class Handler(BaseHTTPRequestHandler):
        def do_POST(self):
            assert self.path == "/v1/systemone"
            assert self.headers["Authorization"] == "Bearer isolated"
            body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            assert body["model"] == "decision-test"
            assert body["questions"]["relevance"]["type"] == "noul"
            requests.append(body)
            if self.server.switch:
                self.server.switch()
                self.server.switch = None
            score = self.server.score
            if isinstance(score, list):
                score = score.pop(0)
            data = json.dumps({"answers": {"relevance": {"noul": score}}}).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(data)

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    server.requests = requests
    server.switch = None
    server.score = 0
    Thread(target=server.serve_forever, daemon=True).start()
    env.update(
        ORBIT_DECISION_URL=f"http://127.0.0.1:{server.server_port}/v1/systemone",
        ORBIT_DECISION_TOKEN="isolated",
        ORBIT_DECISION_MODEL="decision-test",
    )
    return server


def verify(server):
    path = "/admin/topics/finance"

    def admin(suffix="", payload=None, status=200):
        return call(path + suffix, payload, token=ADMIN, expected=status)

    detail = admin()
    cfg = detail["configuration"]
    policies = json.loads(Path("local/fixtures/topic-relevance.json").read_text())
    policy = policies["finance"]

    def save(rule, status):
        cfg["relevance"] = rule
        admin(
            "/draft",
            {"configuration": cfg, "revision": admin()["topic"]["revision"]},
            status,
        )

    save(None, 200)
    admin("/publish", {"revision": admin()["topic"]["revision"], "enabled": True}, 422)
    assert admin()["topic"]["has_draft"]
    save(dict(policy, allow_min=0.3), 422)
    save(dict(policy, scope="  "), 422)
    save(dict(policy, allow_min=1.2), 422)
    cfg["deny_input"] = "本地禁止"
    save(policy, 200)
    admin("/publish", {"revision": admin()["topic"]["revision"], "enabled": True})
    assert admin()["configuration"]["relevance"] == policy
    sid = call("/sessions", {"topic_id": "finance"}, expected=201)["session_id"]

    def ask(key, text, status):
        return call(f"/sessions/{sid}/runs", {"input": text}, key=key, expected=status)

    ask("block", "本地禁止", 422)
    ask("cred", "password=private", 422)
    assert not server.requests
    for score, status, decision in [
        (0.3, 422, "CLARIFY"),
        (0.79, 422, "CLARIFY"),
        (1.1, 503, "UNAVAILABLE"),
        ("0.99", 503, "UNAVAILABLE"),
        (None, 503, "UNAVAILABLE"),
        (0.29, 422, "DENY"),
    ]:
        server.score = score
        res = ask(str(score), "现在几点", status)
        assert res["decision"] == decision and res["detail"], res
    assert sql(f"select count(*) from orbit_run where session_id='{sid}'") == "0"
    assert sql(f"select count(*) from orbit_binding where session_id='{sid}'") == "0"
    assert (
        sql(
            f"select count(*) from orbit_audit where session_id='{sid}' and rule='RELEVANCE' and detail->>'decision'='CLARIFY'"
        )
        == "2"
    )
    rows = call(f"/admin/audit?view=TASK&sessionId={sid}", token=ADMIN)["events"]
    assert len(rows) == 8 and "现在几点" not in str(rows)
    assert {r["detail"]["decision"] for r in rows if r["rule"] == "RELEVANCE"} == {
        "DENY",
        "CLARIFY",
        "UNAVAILABLE",
    }
    server.score = 0.8
    run = ask("ok", "核对发票", 202)["run_id"]
    assert "run.completed" in call(f"/runs/{run}/events/stream")
    n = len(server.requests)
    assert ask("ok", "核对发票", 200)["run_id"] == run and len(server.requests) == n
    next_run = ask("next", "第二张呢", 202)["run_id"]
    assert "run.completed" in call(f"/runs/{next_run}/events/stream")
    sent = server.requests[-1]
    assert policy["scope"] in json.dumps(sent, ensure_ascii=False)
    assert "核对发票" in str(sent["state"]) and "现在几点" not in str(sent)
    assert "6222020000001234" not in str(sent) and "**** 1234" in str(sent)
    assert (
        sql(
            f"select count(*) from orbit_audit where run_id='{run}' and rule='RELEVANCE' and detail->>'decision'='ALLOW'"
        )
        == "1"
    )
    original = sid
    sid = call("/sessions", {"topic_id": "finance"}, expected=201)["session_id"]

    def clarify(key, text):
        server.score = 0.5
        assert ask(key, text, 422)["decision"] == "CLARIFY"

    clarify("start", "帮我查一下")
    clarify("start", "帮我查一下")
    ask("start", "换一个", 409)
    server.score = None
    assert ask("more", "昨天的", 503)["decision"] == "UNAVAILABLE"
    assert server.requests[-1]["state"]["input"] == "帮我查一下\n昨天的"
    clarify("more", "昨天的")
    assert server.requests[-1]["state"]["input"] == "帮我查一下\n昨天的"
    server.score = [0.5, None]
    assert ask("finish", "发票", 503)["decision"] == "UNAVAILABLE"
    server.score = 0.95
    merged = ask("finish", "发票", 202)["run_id"]
    assert "run.completed" in call(f"/runs/{merged}/events/stream")
    expected = "帮我查一下\n昨天的\n发票"
    assert server.requests[-1]["state"]["input"] == expected
    assert sql(f"select input_text from orbit_run where run_id='{merged}'") == expected
    assert ask("finish", "发票", 200)["run_id"] == merged
    ask("finish", expected, 409)
    clarify("fresh", "继续")
    assert server.requests[-1]["state"]["input"] == "继续"
    clarify("switch-topic", "换个话题，查账")
    assert server.requests[-1]["state"]["input"] == "换个话题，查账"
    clarify("second", "上周")
    clarify("limit", "那笔")
    assert server.requests[-1]["state"]["input"] == "那笔"
    sql(f"update orbit_session set clarify_until=0 where session_id='{sid}'")
    clarify("expired", "这个月")
    assert server.requests[-1]["state"]["input"] == "这个月"
    clarify("long", "字" * 4096)
    assert server.requests[-1]["state"]["input"] == "字" * 4096
    server.score = 0.1
    ask("deny", "天气", 422)
    assert server.requests[-1]["state"]["input"] == "天气"
    clarify("again", "再查")
    server.score = 0.1
    ask("deny2", "天气", 422)
    clarify("after", "查账")
    assert server.requests[-1]["state"]["input"] == "查账"
    ask("guard", "本地禁止", 422)
    clarify("new", "发票")
    assert server.requests[-1]["state"]["input"] == "发票"
    server.score = 0.95
    assert server.requests[-1]["state"]["input"] == "发票"
    server.switch = lambda: ask("concurrent", "本地禁止", 422)
    ask("stale", "上周", 409)
    assert sql(f"select count(*) from orbit_run where session_id='{sid}'") == "1"
    sid = original
    server.score = 0.8
    server.switch = lambda: admin(
        "/active",
        {"version": 1, "enabled": True, "revision": admin()["topic"]["revision"]},
    )
    ask("switch", "核对发票", 409)
    assert admin()["configuration"]["relevance"] == policy
    sql(
        "update orbit_release set relevance_json=null where topic_id='finance' and version=2"
    )
    admin("/active", {"version": 2, "enabled": True}, 422)
    assert admin()["topic"]["active_version"] == 1
    assert sql(f"select count(*) from orbit_run where session_id='{sid}'") == "2"
    sql(
        "update orbit_release set relevance_json=null where topic_id='finance' and version=1"
    )
    assert ask("legacy", "查询", 503)["decision"] == "UNAVAILABLE"
    assert (
        sql(
            f"select count(*) from orbit_audit where session_id='{sid}' and rule='RELEVANCE' and outcome='FAILED' and detail->>'decision'='UNAVAILABLE'"
        )
        == "4"
    )
    customer(server, policies["kefu"])
    print(
        "PASS: topic relevance thresholds, malformed replies, no sandbox on refusal, replay and dialogue context"
    )


def customer(server, policy):
    from urllib.error import HTTPError
    from urllib.request import Request, urlopen

    import kefu

    topic = kefu.CUSTOMER["TOPIC"].copy()
    path = "/admin/topics/" + topic.pop("id")
    topic.update(
        resources={"skills": [kefu.CUSTOMER["SKILL"]], "servers": [], "helpers": []},
        relevance=policy,
    )
    call(path + "/draft", {"configuration": topic}, token=ADMIN)
    call(
        path + "/publish",
        {"revision": call(path, token=ADMIN)["topic"]["revision"], "enabled": True},
        token=ADMIN,
    )
    with ThreadingHTTPServer(("127.0.0.1", 0), kefu.Customer) as business:
        business.orbit = BASE
        Thread(target=business.serve_forever, daemon=True).start()
        session = None
        for score, decision, status in [
            (0.1, "DENY", 422),
            (0.5, "CLARIFY", 422),
            (None, "UNAVAILABLE", 503),
        ]:
            server.score = score
            req = Request(
                f"http://127.0.0.1:{business.server_port}/chat",
                json.dumps({"text": "现在几点", "session": session}).encode(),
                {
                    "Origin": kefu.BASE,
                    "Content-Type": "application/json",
                    "Cookie": "demo_user=" + "a" * 32,
                },
            )
            try:
                urlopen(req, timeout=8)
            except HTTPError as error:
                assert error.code == status
                reply = json.load(error)
                assert reply["decision"] == decision and reply["detail"]
                sid = error.headers["X-Session-Id"]
                assert sid and (not session or session == sid)
                session = sid
            else:
                raise AssertionError("Rejected question dispatched")
        business.shutdown()
    assert sql(f"select count(*) from orbit_run where session_id='{session}'") == "0"
