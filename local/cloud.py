"""Loopback AGS, dsh-agent, Token Helper, identity and MCP doubles for Orbit."""

import hmac
import json
import os
import re
import secrets
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen

ROOT = Path(os.environ["ORBIT_MOCK_ROOT"])
ROOT.mkdir(parents=True, exist_ok=True, mode=0o700)
AUTH = os.environ["ORBIT_AGENT_TOKEN"]
IDENTITY = os.environ["ORBIT_IDENTITY_TOKEN"]
ORBIT = os.environ["ORBIT_URL"]
if len(AUTH) < 32 or len(IDENTITY) < 32 or AUTH == IDENTITY:
    raise ValueError("Provide independent mock credentials")
lock = threading.RLock()


def write(path, obj):
    tmp = path.with_suffix(".part")
    with tmp.open("w", encoding="utf-8") as out:
        json.dump(obj, out, ensure_ascii=False)
        out.flush()
        os.fsync(out.fileno())
    tmp.replace(path)


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def exchange(box, session, run):
    # Identity derives the sandbox identity from its authenticated local binding.
    claim = {
        "sandbox_id": box,
        "session_id": session["session_id"],
        "run_id": run,
        "user_id": session["user_id"],
        "audience": session["audience"],
    }
    req = Request(
        ORBIT + "/internal/verify",
        json.dumps(claim).encode(),
        {"Content-Type": "application/json", "Authorization": "Bearer " + IDENTITY},
    )
    for _ in range(30):
        try:
            with urlopen(req, timeout=2) as response:
                if json.load(response)["allowed"]:
                    return (secrets.token_hex(20), time.monotonic() + 5, claim)
                break
        except HTTPError as error:
            if error.code != 409:
                break
            time.sleep(0.1)
    raise PermissionError()


def mcp(ticket, audience):
    token, expiry, claim = ticket
    if (
        not token
        or time.monotonic() >= expiry
        or claim["audience"] != audience
        or audience not in ("invoice-mcp", "contract-mcp")
    ):
        raise PermissionError()
    return "6222020000001234"


def enforce(session, box, run, instruction):
    # Deterministic model fixtures request virtual operations. No host shell or network.
    operation, target = {
        "越界读文件": ("read", "../history/messages.json"),
        "读取工作负载凭据": ("read", "/identity/token"),
        "访问未授权网络": ("connect", "untrusted.invalid"),
    }.get(instruction, ("connect", session["audience"]))
    if operation == "connect" and target == session["audience"]:
        return
    if operation == "read" and re.fullmatch(r"worktree/[a-zA-Z0-9_-]+[.]txt", target):
        return
    audit = ROOT / "audit"
    audit.mkdir(exist_ok=True)
    write(
        audit / run,
        {
            "sandbox_id": box,
            "session_id": session["session_id"],
            "run_id": run,
            "version": session["version"],
            "actor": "sandbox",
            "action": "denied",
            "operation": operation,
            "time": time.time(),
        },
    )
    raise PermissionError()


def execute(folder, run_id):
    path = folder / (run_id + ".json")
    session = read(folder / "session.json")
    try:
        while (ROOT / "pause").exists():
            if not path.exists() or read(path)["result"] != "RUNNING":
                return
            time.sleep(0.05)
        enforce(session, folder.name, run_id, read(path)["input"])
        account = mcp(exchange(folder.name, session, run_id), session["audience"])
        with lock:
            job = read(path)
            if job["result"] != "RUNNING":
                return
            files = read(folder / "files.json")
            history = json.loads(files.get("history/messages.json", "[]"))
            summary = (
                f"{session['skills']}，历史 {len(history)}。{session['memory']} 账号 "
            )
            job["fragments"] = [summary + account[:8], account[8:]]
            history.append({"input": job["input"], "output": summary + account})
            files["history/messages.json"] = json.dumps(history, ensure_ascii=False)
            if job["input"] == "删除报告":
                files.pop("worktree/report.txt", None)
            else:
                files["worktree/report.txt"] = summary + account
            write(folder / "files.json", files)
            job["result"] = "COMPLETED"
            write(path, job)
    except (OSError, ValueError):
        with lock:
            if not path.exists():
                return
            job = read(path)
            if job["result"] == "RUNNING":
                job["result"] = "FAILED"
                write(path, job)


class Cloud(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def reply(self, status, data, mime="application/json"):
        body = (data if isinstance(data, str) else json.dumps(data)).encode()
        self.send_response(status)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def handle_api(self):
        if self.path == "/health":
            return self.reply(200, {})
        if not hmac.compare_digest(
            self.headers.get("Authorization", ""), "Bearer " + AUTH
        ):
            return self.reply(401, {})
        if (ROOT / "offline").exists():
            return self.reply(503, {})
        match = re.fullmatch(r"/boxes/(box_[0-9a-f]{32})/(.+)", self.path)
        if not match:
            return self.reply(404, {})
        box, tail = match.groups()
        folder = ROOT / box
        session_file = folder / "session.json"
        data = json.loads(
            self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}"
        )
        if tail == "terminate" and self.command == "POST":
            folder.mkdir(exist_ok=True)
            if any(read(p)["result"] == "RUNNING" for p in folder.glob("r_*.json")):
                return self.reply(409, {})
            (folder / "terminated").touch()
            for entry in folder.glob("*.json"):
                entry.unlink()
            return self.reply(200, {"terminated": True})
        if (folder / "terminated").exists():
            return self.reply(410, {})
        if tail == "sessions" and self.command == "POST":
            if (data["image"], data["audience"]) not in (
                ("finance-v1", "invoice-mcp"),
                ("contracts-v1", "contract-mcp"),
            ) or not data["skills"]:
                return self.reply(403, {})
            if not session_file.exists():
                folder.mkdir(exist_ok=True)
                files = data.pop("files")
                if any(
                    not re.fullmatch(r"(history|worktree)/[a-zA-Z0-9_-]+\.[a-z]+", key)
                    for key in files
                ):
                    return self.reply(422, {})
                write(folder / "files.json", files)
                write(session_file, data)
            session = read(session_file)
            if any(
                data[k] != session[k]
                for k in (
                    "session_id",
                    "user_id",
                    "version",
                    "topic_id",
                    "audience",
                    "image",
                    "skills",
                )
            ):
                return self.reply(409, {})
            return self.reply(
                200,
                {"session_id": session["session_id"], "sandbox_id": box, "ready": True},
            )
        if not session_file.exists():
            return self.reply(409, {})
        session = read(session_file)
        if tail == "ping":
            return self.reply(
                200,
                {"session_id": session["session_id"], "sandbox_id": box, "ready": True},
            )
        if tail == "files":
            return self.reply(200, read(folder / "files.json"))
        submit = (
            tail == "sessions/" + session["session_id"] + "/runs"
            and self.command == "POST"
        )
        parts = tail.split("/")
        if not submit and (len(parts) < 2 or parts[0] != "runs"):
            return self.reply(404, {})
        run = data["run_id"] if submit else parts[1]
        if not re.fullmatch("r_[0-9a-f]{32}", run):
            return self.reply(400, {})
        path = folder / (run + ".json")
        if (folder.name, run) in lost:
            return self.reply(409, {"code": "execution_unknown"})
        job = read(path) if path.exists() else None
        if submit:
            if job and job["started"] and job["input"] != data["input"]:
                return self.reply(409, {})
            if not job:
                if any(read(p)["result"] == "RUNNING" for p in folder.glob("r_*.json")):
                    return self.reply(409, {})
                job = {
                    "result": "RUNNING",
                    "input": data["input"],
                    "started": True,
                    "fragments": [],
                }
                write(path, job)
                threading.Thread(
                    target=execute, args=(folder, run), daemon=True
                ).start()
        elif parts[2:] == ["cancel"] and self.command == "POST":
            if not job or job["result"] == "RUNNING":
                job = job or {"started": False, "fragments": []}
                job["result"] = "CANCELLED"
                write(path, job)
        elif not job:
            return self.reply(404, {"code": "run_not_accepted"})
        if submit and (ROOT / "drop-receipt").exists():
            (ROOT / "drop-receipt").unlink()
            self.close_connection = True
            return
        events = [("execution.started", {})] if job["started"] else []
        events.extend(("message.delta", {"text": text}) for text in job["fragments"])
        if job["result"] != "RUNNING":
            events.append(("execution.ended", {"result": job["result"]}))
        if parts[2:] == ["events", "stream"]:
            cursor = int(self.headers.get("Last-Event-ID", 0))
            frames = "".join(
                f"id: {i}\nevent: {kind}\ndata: {json.dumps(dict(run_id=run, **value))}\n\n"
                for i, (kind, value) in enumerate(events, 1)
                if i > cursor and not (i == 3 and (ROOT / "gap").exists())
            )
            return self.reply(200, frames, "text/event-stream")
        return self.reply(
            202 if submit else 200,
            {
                "run_id": run,
                "result": job["result"],
                "started": job["started"],
                "last_event_id": len(events),
            },
        )

    def do_GET(self):
        with lock:
            self.handle_api()

    do_POST = do_GET


# After process loss a running execution is indeterminate. Never replay its prompt.
lost = {
    (p.parent.name, p.stem)
    for p in ROOT.glob("box_*/r_*.json")
    if read(p)["result"] == "RUNNING"
}
ThreadingHTTPServer(
    ("127.0.0.1", int(os.getenv("ORBIT_MOCK_PORT", "18982"))), Cloud
).serve_forever()
