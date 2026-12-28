"""Demo business backend. The browser never receives Orbit credentials."""

import json
import re
import secrets
from http.cookies import SimpleCookie
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen

import support
from kefu_mcp import AUDIENCE, TOOLS

BASE = "http://127.0.0.1:18081"


def configure(orbit, token):
    def admin(path, body=None, status=200):
        return support.call(
            "/admin/" + path, body, base=orbit, token=token, expected=status
        )

    path = "topics/kefu"
    existing = next(
        (t for t in admin("topics")["topics"] if t["topic_id"] == "kefu"), None
    )
    if existing and (existing["has_draft"] or not existing["enabled"]):
        raise RuntimeError("客服主题有未发布草稿或已停用，请先在控制台处理")
    cfg = admin(path if existing else "topics/finance")["configuration"]
    if not existing:
        cfg.update(
            name="客服",
            description="本地订单、物流和退款演示",
            deny_input="",
            deny_output="",
            resources={"skills": [], "servers": [], "helpers": []},
        )
    resources = cfg["resources"]
    server = next((s for s in resources["servers"] if s["audience"] == AUDIENCE), None)
    if server and (
        server["endpoint"] != "mock://" + AUDIENCE
        or not set(TOOLS) <= set(server["tools"])
    ):
        raise RuntimeError("已有客服 MCP 与演示配置不一致，请检查工具和地址")
    policies = admin("policies")
    active = next(
        p for p in policies["versions"] if p["version"] == policies["active_version"]
    )
    if server:
        if AUDIENCE not in active["audiences"]:
            raise RuntimeError("当前全局护栏未允许客服 MCP，请在控制台确认")
        return
    if AUDIENCE not in active["audiences"]:
        version = max(p["version"] for p in policies["versions"]) + 1
        admin(
            "policies",
            dict(active, version=version, audiences=active["audiences"] + [AUDIENCE]),
            201,
        )
        admin(
            "policies/active",
            {"version": version, "observe_version": policies["observe_version"]},
        )
    resources["servers"].append(
        {
            "name": "客服订单服务",
            "audience": AUDIENCE,
            "endpoint": "mock://" + AUDIENCE,
            "tools": list(TOOLS),
            "helper": "",
        }
    )
    if not resources["skills"]:
        resources["skills"].append(
            {
                "id": "order-support",
                "name": "订单客服",
                "files": {
                    "SKILL.md": "根据订单号查询订单、物流和退款，缺少订单号时先询问。只读查询，不执行退款。"
                },
            }
        )
    draft = {"configuration": cfg}
    if existing:
        draft["revision"] = existing["revision"]
    admin(path + "/draft", draft)
    admin(
        path + "/publish",
        {
            "revision": admin(path)["topic"]["revision"],
            "enabled": True,
            "observe": False,
        },
    )


class Customer(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def user(self):
        cookie = SimpleCookie(self.headers.get("Cookie", "")).get("demo_user")
        if cookie and re.fullmatch("[0-9a-f]{32}", cookie.value):
            return cookie.value

    def do_GET(self):
        if self.path != "/":
            return self.send_error(404)
        html = Path(__file__).with_name("kefu.html").read_bytes()
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(html)))
        if not self.user():
            self.send_header(
                "Set-Cookie",
                f"demo_user={secrets.token_hex(16)}; HttpOnly; SameSite=Strict; Path=/",
            )
        self.end_headers()
        self.wfile.write(html)

    def do_POST(self):
        if (
            self.path != "/chat"
            or self.headers.get("Origin") != BASE
            or not self.user()
            or self.headers.get_content_type() != "application/json"
        ):
            return self.send_error(403)
        headers = {
            "Authorization": "Bearer " + support.TOKEN,
            "Content-Type": "application/json",
            "X-User-Id": "guest_" + self.user(),
        }

        def orbit(path, body=None, **extra):
            data = json.dumps(body).encode() if body is not None else None
            return urlopen(
                Request(self.server.orbit + path, data, {**headers, **extra}),
                timeout=26,
            )

        try:
            size = int(self.headers.get("Content-Length", 0))
            if not 0 < size <= 16384:
                return self.send_error(400)
            data = json.loads(self.rfile.read(size))
            text = data["text"].strip()
            sid = data.get("session")
            if (
                not text
                or len(text) > 2000
                or (sid and not re.fullmatch("[a-zA-Z0-9_-]{1,128}", sid))
            ):
                return self.send_error(400)
            if not sid:
                with orbit("/sessions", {"topic_id": "kefu"}) as res:
                    sid = json.load(res)["session_id"]
            with orbit(
                f"/sessions/{sid}/runs",
                {"input": text},
                **{"Idempotency-Key": secrets.token_hex(16)},
            ) as res:
                run = json.load(res)["run_id"]
            stream = orbit(f"/runs/{run}/events/stream")
        except HTTPError as error:
            return self.send_error(error.code)
        except (ValueError, KeyError, TypeError, AttributeError):
            return self.send_error(400)
        except OSError:
            return self.send_error(502)
        with stream:
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream; charset=utf-8")
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Session-Id", sid)
            self.end_headers()
            for line in stream:
                self.wfile.write(line)


def serve(orbit):
    with ThreadingHTTPServer(("127.0.0.1", 18081), Customer) as server:
        server.orbit = orbit
        print("客服演示  " + BASE, flush=True)
        server.serve_forever()
