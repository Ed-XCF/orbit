"""Exercise the customer backend through Orbit, including contextual tool calls."""

import json
import os
from http.cookiejar import CookieJar
from io import BytesIO
from pathlib import Path
from urllib.request import HTTPCookieProcessor, Request, build_opener

from kefu import forward_events
from support import call

BASE = "http://127.0.0.1:18081"
client = build_opener(HTTPCookieProcessor(CookieJar()))


def send(text, session=None):
    req = Request(
        BASE + "/chat",
        json.dumps({"text": text, "session": session}).encode(),
        {"Content-Type": "application/json", "Origin": BASE},
    )
    with client.open(req, timeout=255) as res:
        events = res.read().decode()
        assert "event: run.completed" in events, events
        return res.headers["X-Session-Id"], events


def check_resume():
    output = BytesIO()
    cursors = []
    started = b"id: 1\nevent: run.started\ndata: {}\n\n"
    completed = b"id: 2\nevent: run.completed\ndata: {}\n\n"

    def resume(cursor):
        cursors.append(cursor)
        return BytesIO(started if cursor == "0" else completed)

    forward_events(BytesIO(b": waiting\n\n"), resume, output)
    assert cursors == ["0", "1"] and output.getvalue().endswith(started + completed)


if __name__ == "__main__":
    check_resume()
    client.open(BASE).close()
    sid, answer = send("帮我查一下 A1001 的物流")
    assert "杭州" in answer, answer
    same, answer = send("这个订单能退款吗", sid)
    assert same == sid and "拒收" in answer, answer
    _, answer = send("A1002 的退款进度", sid)
    assert "原路" in answer, answer
    _, answer = send("查订单 A9999", sid)
    assert any(
        word in answer
        for word in ("没找到", "未找到", "未查", "查不到", "没有", "未能", "不存在")
    ), answer
    fresh, answer = send("什么时候到")
    assert fresh != sid and "订单号" in answer, answer
    _, answer = send("A1001", fresh)
    assert "杭州" in answer, answer
    home = Path(
        os.environ.get("ORBIT_PREVIEW_ROOT", Path.home() / ".orbit" / "preview")
    )
    events = call(
        f"/admin/audit?sessionId={sid}",
        base="http://127.0.0.1:18080",
        token=(home / "admin-token").read_text().strip(),
    )["events"]
    assert any(
        e["action"] == "TICKET_VERIFY"
        and e["outcome"] == "ALLOWED"
        and e["detail"].get("audience") == "kefu-mcp"
        for e in events
    )
    assert not any(e["action"] == "OUTPUT_RECHECK" for e in events)
    assert not any(
        e["action"] == "TICKET_VERIFY" and e["outcome"] == "DENIED" for e in events
    )
    assert {
        e["detail"]["tool"] for e in events if e["action"] == "EXECUTION_CHECK"
    } == {"shipping", "refund", "order"}
    assert any(
        e["action"] == "EXECUTION_CHECK"
        and e["source"] == "SANDBOX"
        and e["detail"].get("phase") == "MCP"
        for e in events
    )
    assert "A1001" not in str(events) and "杭州" not in str(events)
    print(
        "PASS: customer → Orbit kefu → MCP, order, shipping, refund and session isolation"
    )
