"""Demo business backend. The browser never receives Orbit credentials."""

import json
import re
import secrets
import time
from http.cookies import SimpleCookie
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen

import demo
import support
from kefu_mcp import AUDIENCE, CUSTOMER, SERVICE

BASE = "http://127.0.0.1:18081"


def forward_events(stream, resume, output):
    """Orbit ends each SSE subscription after 20 s, even during a cold start."""
    deadline = time.monotonic() + 300
    cursor = "0"
    while True:
        with stream:
            terminal = False
            for line in stream:
                if line.startswith(b"id: "):
                    cursor = line[4:].strip().decode("ascii")
                if line.startswith(b"event: "):
                    terminal = line.strip() in (
                        b"event: run.completed",
                        b"event: run.failed",
                        b"event: run.cancelled",
                    )
                output.write(line)
                if terminal and not line.strip():
                    return
        if time.monotonic() >= deadline:
            return
        stream = resume(cursor)


def configure(orbit, token):
    def admin(path, body=None, status=200):
        return support.call(
            "/admin/" + path, body, base=orbit, token=token, expected=status
        )

    topic = CUSTOMER["TOPIC"].copy()
    topic_id = topic.pop("id")
    path = "topics/" + topic_id
    existing = next(
        (t for t in admin("topics")["topics"] if t["topic_id"] == topic_id), None
    )
    if existing and (existing["has_draft"] or not existing["enabled"]):
        raise RuntimeError("客服主题有未发布草稿或已停用，请先在控制台处理")
    cfg = (
        admin(path)["configuration"]
        if existing
        else dict(topic, resources={"skills": [], "servers": [], "helpers": []})
    )
    resources = cfg["resources"]
    server = next((s for s in resources["servers"] if s["audience"] == AUDIENCE), None)
    if server:
        return
    registry = admin("mcp")
    catalog = registry["resources"]
    registered = SERVICE
    existing_service = next(
        (s for s in catalog["servers"] if s["audience"] == AUDIENCE), None
    )
    if existing_service and existing_service != registered:
        raise RuntimeError("请检查客服服务地址、工具与认证程序")
    if demo.PROGRAM not in catalog["helpers"]:
        catalog["helpers"].append(demo.PROGRAM)
    if not existing_service:
        catalog["servers"].append(registered)
        admin("mcp", registry)
    resources["servers"].append(registered)
    if demo.PROGRAM not in resources["helpers"]:
        resources["helpers"].append(demo.PROGRAM)
    if not resources["skills"]:
        resources["skills"].append(CUSTOMER["SKILL"])
    if not cfg.get("relevance"):
        cfg["relevance"] = demo.RELEVANCE[topic_id]
    draft = {"configuration": cfg}
    if existing:
        draft["revision"] = existing["revision"]
    admin(path + "/draft", draft)
    admin(
        path + "/publish",
        {
            "revision": admin(path)["topic"]["revision"],
            "enabled": True,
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
                timeout=30,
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
                with orbit("/sessions", {"topic_id": CUSTOMER["TOPIC"]["id"]}) as res:
                    sid = json.load(res)["session_id"]
            with orbit(
                f"/sessions/{sid}/runs",
                {"input": text},
                **{"Idempotency-Key": secrets.token_hex(16)},
            ) as res:
                run = json.load(res)["run_id"]
            stream = orbit(f"/runs/{run}/events/stream")
        except HTTPError as error:
            if error.code in (422, 503):
                try:
                    response = json.load(error)
                    if response.get("decision") in ("DENY", "CLARIFY", "UNAVAILABLE"):
                        self.send_response(error.code)
                        self.send_header("Content-Type", "application/json")
                        self.send_header("Cache-Control", "no-store")
                        self.send_header("X-Session-Id", sid)
                        self.end_headers()
                        self.wfile.write(json.dumps(response).encode())
                        return
                except ValueError:
                    pass
            return self.send_error(error.code)
        except (ValueError, KeyError, TypeError, AttributeError):
            return self.send_error(400)
        except OSError:
            return self.send_error(502)
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream; charset=utf-8")
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Session-Id", sid)
        self.end_headers()
        try:
            forward_events(
                stream,
                lambda cursor: orbit(
                    f"/runs/{run}/events/stream", **{"Last-Event-ID": cursor}
                ),
                self.wfile,
            )
        except OSError:
            return


def serve(orbit):
    with ThreadingHTTPServer(("127.0.0.1", 18081), Customer) as server:
        server.orbit = orbit
        print("客服演示  " + BASE, flush=True)
        server.serve_forever()
