"""Exercise the customer backend through Orbit, including contextual tool calls."""

import json
from http.cookiejar import CookieJar
from urllib.request import HTTPCookieProcessor, Request, build_opener

BASE = "http://127.0.0.1:18081"
client = build_opener(HTTPCookieProcessor(CookieJar()))


def send(text, session=None):
    req = Request(
        BASE + "/chat",
        json.dumps({"text": text, "session": session}).encode(),
        {"Content-Type": "application/json", "Origin": BASE},
    )
    with client.open(req, timeout=30) as res:
        events = res.read().decode()
        assert "event: run.completed" in events, events
        return res.headers["X-Session-Id"], events


if __name__ == "__main__":
    client.open(BASE).close()
    sid, answer = send("帮我查一下 A1001 的物流")
    assert "杭州" in answer, answer
    same, answer = send("这个订单能退款吗", sid)
    assert same == sid and "拒收" in answer, answer
    _, answer = send("A1002 的退款进度", sid)
    assert "已原路退回" in answer, answer
    _, answer = send("查订单 A9999", sid)
    assert "没找到" in answer, answer
    fresh, answer = send("什么时候到")
    assert fresh != sid and "订单号" in answer, answer
    _, answer = send("A1001", fresh)
    assert "杭州" in answer, answer
    print(
        "PASS: customer → Orbit kefu → MCP, order, shipping, refund and session isolation"
    )
