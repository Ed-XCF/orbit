"""Loopback AGS, dsh-agent, Token Helper, identity and MCP doubles for Orbit."""

import hashlib
import hmac
import json
import os
import re
import secrets
import shutil
import tempfile
import threading
import time
import weakref
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import parse_qs, urlsplit
from urllib.request import Request, urlopen

from execution import (
    Denied,
    Execution,
    file_count,
    safe_path,
    safe_segment,
    total_bytes,
    valid_policy,
)

ROOT = Path(os.environ["ORBIT_MOCK_ROOT"])
ROOT.mkdir(parents=True, exist_ok=True, mode=0o700)
AUTH = os.environ["ORBIT_AGENT_TOKEN"]
PLATFORM = os.environ["ORBIT_PLATFORM_TOKEN"]
IDENTITY = os.environ["ORBIT_IDENTITY_TOKEN"]
ORBIT = os.environ["ORBIT_URL"]
if (
    len({AUTH, IDENTITY, PLATFORM}) != 3
    or min(map(len, (AUTH, IDENTITY, PLATFORM))) < 32
):
    raise ValueError("Provide independent mock credentials")
lock = threading.RLock()
customer_demo = os.environ.get("ORBIT_KEFU") == "1"
if customer_demo:
    import kefu_mcp

mode = os.environ.get("ORBIT_SANDBOX", "mock")
if mode == "edvabe":
    import edvabe
elif mode != "mock":
    raise ValueError("Unknown ORBIT_SANDBOX")


box_locks = weakref.WeakValueDictionary()


def state_lock(box):
    if mode == "mock":
        return lock
    with lock:
        return box_locks.setdefault(box, threading.RLock())


def run_agent(folder, path, session):
    binding = read(folder / "e2b.json")
    prompt = read(path)["input"]
    for text in edvabe.chat(binding, session, prompt):
        with state_lock(folder.name):
            job = read(path)
            if not job.get("cancelling"):
                job["fragments"].append(text)
                write(path, job)

    # The chat API cannot cancel by Run ID. Keep the lease until the stream ends.
    with state_lock(folder.name):
        job = read(path)
        if job.get("cancelling"):
            job["result"] = "CANCELLED"
        else:
            files = read(folder / "files.json")
            history = json.loads(files["history/messages.json"])
            history.append({"input": prompt, "output": "".join(job["fragments"])})
            files["history/messages.json"] = json.dumps(history, ensure_ascii=False)
            if total_bytes(files) > session["max_bytes"]:
                job["result"] = "FAILED"
            else:
                # Stage once. Orbit retries the manifest in SAVING on transfer errors.
                write(folder / "pending.json", files)
                job["result"] = "COMPLETED"
        write(path, job)


def write(path, obj):
    tmp = path.with_suffix(".part")
    with tmp.open("w", encoding="utf-8") as out:
        json.dump(obj, out, ensure_ascii=False)
        out.flush()
        os.fsync(out.fileno())
    tmp.replace(path)


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def install_resources(folder, resources):
    # The double never imports or executes uploaded files, or contacts supplied URLs.
    with tempfile.TemporaryDirectory(dir=folder) as tmp:
        root = Path(tmp) / "resources"

        def put(key, text):
            parts = key.split("/")
            if not all(safe_segment(part) for part in parts):
                raise ValueError("invalid resource path")
            path = root / key
            path.parent.mkdir(parents=True, exist_ok=True)
            with path.open("x", encoding="utf-8") as out:
                out.write(text)
            path.chmod(0o444)

        for skill in resources["skills"]:
            for file, content in skill["files"].items():
                put(f"skills/{skill['id']}/{file}", content)
        for helper in resources["helpers"]:
            put(f"mcp/helpers/{helper['id']}/{helper['filename']}", helper["content"])
        put(
            "mcp/config.json",
            json.dumps(
                {
                    "servers": resources["servers"],
                    "helpers": {
                        h["id"]: f"helpers/{h['id']}/{h['filename']}"
                        for h in resources["helpers"]
                    },
                },
                ensure_ascii=False,
            ),
        )
        target = folder / "resources"
        if target.exists():
            shutil.rmtree(target)
        root.rename(target)


def exchange(folder, session, run):
    box = read(folder / "ready.json")["sandbox_id"]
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
                    (ROOT / ("issued-" + run)).touch()
                    return (secrets.token_hex(20), time.monotonic() + 5, claim)
                break
        except HTTPError as error:
            if error.code != 409:
                break
            (ROOT / ("deferred-" + run)).touch()
            time.sleep(0.1)
    raise PermissionError()


def mcp(ticket, audience):
    token, expiry, claim = ticket
    if (
        not token
        or time.monotonic() >= expiry
        or claim["audience"] != audience
        or not audience
    ):
        raise PermissionError()
    return "6222020000001234"


def execute(folder, run_id):
    path = folder / (run_id + ".json")
    session = read(folder / "session.json")
    execution = Execution(session)
    try:
        while (ROOT / "pause").exists():
            if not path.exists() or read(path)["result"] != "RUNNING":
                return
            time.sleep(0.05)
        if customer_demo and session["topic_id"] == "kefu":
            prompt = read(path)["input"]
            files = read(folder / "files.json")
            history = json.loads(files["history/messages.json"])
            reply = kefu_mcp.answer(
                prompt,
                history,
                execution,
                lambda: exchange(
                    folder, dict(session, audience=kefu_mcp.AUDIENCE), run_id
                ),
            )
            with lock:
                job = read(path)
                if job["result"] != "RUNNING":
                    return
                history.append({"input": prompt, "output": reply})
                files["history/messages.json"] = json.dumps(history, ensure_ascii=False)
                execution.usage("STORAGE", total_bytes(files))
                write(folder / "files.json", files)
                job.update(
                    result="COMPLETED", fragments=[reply], probes=execution.probes
                )
                write(path, job)
            return
        audience = execution.authorize(read(path)["input"])
        if mode == "edvabe":
            try:
                return run_agent(folder, path, session)
            except edvabe.FAILURES as error:
                print("Edvabe run failed", type(error).__name__, flush=True)
                with state_lock(folder.name):
                    lost.add((folder.name, run_id))
                return
        account = (
            mcp(
                exchange(folder, dict(session, audience=audience), run_id),
                audience,
            )
            if audience
            else ""
        )
        with lock:
            job = read(path)
            if job["result"] != "RUNNING":
                return
            files = read(folder / "files.json")
            history = json.loads(files.get("history/messages.json", "[]"))
            summary = f"{session['skills']}，历史 {len(history)}。{session['memory']}"
            if account:
                summary += " 账号 "
            job["fragments"] = [summary + account[:8]]
            if (ROOT / "split").exists():
                write(path, job)
        while (ROOT / "split").exists():
            time.sleep(0.02)
        with lock:
            if read(path)["result"] != "RUNNING":
                return
            job["fragments"].append(account[8:])
            history.append({"input": job["input"], "output": summary + account})
            files["history/messages.json"] = json.dumps(history, ensure_ascii=False)
            execution.update_files(files, job["input"], summary, account)
            job["probes"] = execution.probes
            write(folder / "files.json", files)
            job["result"] = "COMPLETED"
            write(path, job)
    except (OSError, ValueError) as error:
        with state_lock(folder.name):
            if not path.exists():
                return
            job = read(path)
            if job["result"] == "RUNNING":
                job["result"] = "FAILED"
                if isinstance(error, Denied):
                    action = session["execution"]["violation_action"]
                    audit = ROOT / "audit"
                    audit.mkdir(exist_ok=True)
                    write(
                        audit / run_id,
                        {
                            "sandbox_id": folder.name,
                            "session_id": session["session_id"],
                            "run_id": run_id,
                            "version": session["version"],
                            "guard_version": session["guard_version"],
                            "actor": "sandbox",
                            "action": action,
                            "operation": error.operation,
                            "time": time.time(),
                        },
                    )
                    job.update(
                        denied=True, violation=error.operation, probes=execution.probes
                    )
                    if action == "STOP":
                        # Freeze until Orbit cancels this run and reads back its terminal state.
                        job["result"] = "RUNNING"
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
        url = urlsplit(self.path)
        control = url.path.rsplit("/", 1)[-1] in (
            "manifest",
            "read",
            "terminate",
            "instance",
            "provision",
        )
        if not hmac.compare_digest(
            self.headers.get("Authorization", ""),
            "Bearer " + (PLATFORM if control else AUTH),
        ):
            return self.reply(401, {})
        if (ROOT / "offline").exists():
            return self.reply(503, {})
        match = re.fullmatch(r"/boxes/(box_[0-9a-f]{32})/(.+)", url.path)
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
            if mode == "edvabe" and (folder / "e2b.json").exists():
                try:
                    edvabe.terminate(read(folder / "e2b.json"))
                except edvabe.FAILURES:
                    return self.reply(503, {})
            (folder / "terminated").touch()
            for entry in folder.glob("*.json"):
                entry.unlink()
            if (folder / "resources").exists():
                shutil.rmtree(folder / "resources")
            return self.reply(200, {"terminated": True})
        if (folder / "terminated").exists():
            return self.reply(410, {})
        if tail == "instance" and self.command == "GET":
            if not session_file.exists():
                return self.reply(404, {"code": "instance_absent"})
            return self.reply(200, read(folder / "instance.json"))
        if tail == "provision" and self.command == "POST":
            spec = data["instance"]
            resources = data.get("resources")
            if not valid_policy(spec.get("execution")):
                return self.reply(422, {})
            if spec["sandbox_id"] != box or spec["image"] not in (
                "finance-v1",
                "contracts-v1",
            ):
                return self.reply(403, {})
            if resources is None:
                if (spec["image"], spec["audience"]) not in (
                    ("finance-v1", "invoice-mcp"),
                    ("contracts-v1", "contract-mcp"),
                ) or not data["skills"]:
                    return self.reply(403, {})
                servers = [{"audience": spec["audience"], "tools": ["query"]}]
            else:
                servers = resources["servers"]
                if spec["audience"] != ",".join(s["audience"] for s in servers):
                    return self.reply(403, {})
            if not session_file.exists():
                files = data["files"]
                if (
                    "history/messages.json" not in files
                    or any(not safe_path(key) for key in files)
                    or file_count(files) > spec["execution"]["max_files"]
                    or total_bytes(files) > spec["max_bytes"]
                ):
                    return self.reply(422, {})
                folder.mkdir(exist_ok=True)
                if resources is not None:
                    try:
                        install_resources(folder, resources)
                    except ValueError:
                        return self.reply(422, {})
                if mode == "edvabe":
                    try:
                        binding = edvabe.provision(folder, data)
                    except edvabe.FAILURES as error:
                        print(
                            "Edvabe provision failed", type(error).__name__, flush=True
                        )
                        return self.reply(503, {})
                    write(folder / "e2b.json", binding)
                    (folder / "e2b.json").chmod(0o600)
                write(folder / "instance.json", spec)
                write(folder / "files.json", files)
                write(folder / "restored", list(files))
                write(
                    session_file,
                    dict(
                        spec,
                        skills=data["skills"],
                        memory=data["memory"],
                        servers=servers,
                    ),
                )
                with (ROOT / "created").open("a") as counter:
                    counter.write(box + "\n")
            return self.reply(200, read(folder / "instance.json"))
        if not session_file.exists():
            return self.reply(409, {})
        session = read(session_file)
        if tail in ("manifest", "read"):
            pending = folder / "pending.json"
            if mode == "edvabe" and pending.exists():
                try:
                    edvabe.save(read(folder / "e2b.json"), read(pending))
                except edvabe.FAILURES:
                    return self.reply(503, {})
                pending.replace(folder / "files.json")
            files = read(folder / "files.json")
            hashes = {
                k: hashlib.sha256(v.encode()).hexdigest() for k, v in files.items()
            }
            if tail == "manifest" and self.command == "GET":
                return self.reply(200, hashes)
            if (
                tail != "read"
                or self.command != "POST"
                or any(
                    k not in hashes or hashes[k] != value for k, value in data.items()
                )
            ):
                return self.reply(409, {})
            with (folder / "transfers").open("a") as log:
                log.write(json.dumps(sorted(data)) + "\n")
            return self.reply(200, {k: files[k] for k in data})
        initialized = folder / "ready.json"
        if tail == "sessions" and self.command == "POST":
            if (
                data.get("sandbox_id") != box
                or data.get("session_id") != session["session_id"]
                or data.get("agent_session_id") != session["session_id"]
                or data.get("mode") not in ("NEW", "RESUME")
            ):
                return self.reply(409, {})
            if not initialized.exists():
                if not isinstance(
                    json.loads(read(folder / "files.json")["history/messages.json"]),
                    list,
                ):
                    return self.reply(422, {})
                write(
                    initialized,
                    {
                        "session_id": session["session_id"],
                        "agent_session_id": data["agent_session_id"],
                        "sandbox_id": data["sandbox_id"],
                        "ready": True,
                    },
                )
            return self.reply(200, read(initialized))
        if not initialized.exists():
            return self.reply(409, {})
        if tail == "ping":
            return self.reply(200, read(initialized))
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
        if (folder.name, run) in lost or (ROOT / "unknown").exists():
            return self.reply(409, {"code": "execution_unknown"})
        job = read(path) if path.exists() else None
        if job and self.command == "GET" and (ROOT / "hold-query").exists():
            (ROOT / "query-held").touch()
            return self.reply(503, {})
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
                with (ROOT / "starts").open("a", encoding="utf-8") as counter:
                    counter.write(run + "\n")
                threading.Thread(
                    target=execute, args=(folder, run), daemon=True
                ).start()
        elif parts[2:] == ["cancel"] and self.command == "POST":
            if (
                mode == "edvabe"
                and job
                and job["result"] == "RUNNING"
                and not job.get("denied")
            ):
                job["cancelling"] = True
                write(path, job)
            elif not job or job["result"] == "RUNNING":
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
        if job.get("input") == "延迟最后两条事件" and job["result"] == "COMPLETED":
            events.extend(("message.delta", {"text": ""}) for _ in range(8))
        events.extend(("message.delta", {"text": text}) for text in job["fragments"])
        if job["result"] != "RUNNING":
            events.append(("execution.ended", {"result": job["result"]}))
        if parts[2:] == ["events", "stream"]:
            cursor = int(self.headers.get("Last-Event-ID", 0))
            if (ROOT / "split").exists() and cursor == 1 and len(job["fragments"]) == 1:
                (ROOT / ("split-read-" + run)).touch()
            through = int(parse_qs(url.query).get("through", [len(events)])[0])
            if through == 12 and (ROOT / "delay-tail").exists():
                (ROOT / "tail-requested").touch()
                through = 10
            frames = "".join(
                f"id: {i}\nevent: {kind}\ndata: {json.dumps(dict(run_id=run, **value))}\n\n"
                for i, (kind, value) in enumerate(events, 1)
                if cursor < i <= through and not (i == 3 and (ROOT / "gap").exists())
            )
            return self.reply(200, frames, "text/event-stream")
        return self.reply(
            202 if submit else 200,
            {
                "run_id": run,
                "result": job["result"],
                "started": job["started"],
                "last_event_id": len(events),
                "denied": job.get("denied", False),
                "violation": job.get("violation"),
                "probes": job.get("probes", []),
            },
        )

    def do_GET(self):
        preparing = False
        if self.path.endswith("/provision") and (ROOT / "delay-first-create").exists():
            with lock:
                if not (ROOT / "create-waiting").exists():
                    (ROOT / "create-waiting").touch()
                    preparing = True
            while preparing and (ROOT / "delay-first-create").exists():
                time.sleep(0.02)
        # Hold the transport before engine acceptance, without locking out cancel.
        delayed = self.path.endswith("/runs") and (ROOT / "delay-submit").exists()
        if delayed:
            (ROOT / "submit-waiting").touch()
            while (ROOT / "delay-submit").exists():
                time.sleep(0.02)
        box = self.path.split("/", 3)
        with state_lock(box[2] if len(box) > 2 else ""):
            self.handle_api()
        if preparing:
            (ROOT / "create-returned").touch()
        if delayed:
            (ROOT / "submit-returned").touch()

    do_POST = do_GET


# After process loss a running execution is indeterminate. Never replay its prompt.
lost = {
    (p.parent.name, p.stem)
    for p in ROOT.glob("box_*/r_*.json")
    if read(p)["result"] == "RUNNING"
}
if customer_demo:
    kefu_mcp.start()
ThreadingHTTPServer(
    ("127.0.0.1", int(os.getenv("ORBIT_MOCK_PORT", "18982"))), Cloud
).serve_forever()
