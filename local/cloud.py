"""Loopback AGS, dsh-agent, Token Helper, identity and MCP doubles for Orbit."""

import hashlib
import hmac
import importlib
import json
import os
import re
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

import demo
import native_session
from execution import (
    Denied,
    Execution,
    safe_path,
    safe_segment,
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

mode = os.environ["ORBIT_SANDBOX"]
if mode == "edvabe":
    import edvabe
elif mode != "mock":
    raise ValueError("Unknown ORBIT_SANDBOX")
if customer_demo or mode == "mock":
    # Only load a module selected by the operator in the local fixture directory.
    # MCP uploads are compared to it as data and never imported.
    source = demo.PROGRAM["filename"]
    if not re.fullmatch(r"[a-zA-Z_]\w*\.py", source):
        raise ValueError("Expected a local Python module")
    trusted_program = importlib.import_module("fixtures." + Path(source).stem)
    trusted_source = Path(trusted_program.__file__).read_bytes()


box_locks = weakref.WeakValueDictionary()


def state_lock(box):
    if mode == "mock":
        return lock
    with lock:
        return box_locks.setdefault(box, threading.RLock())


credential = re.compile(
    r"""(?:password|api[_-]?key|token|client[_-]?secret)["']?\s*[:=]|bearer\s+|-----BEGIN .*PRIVATE KEY|\bsk-[a-z0-9_-]{16,}|\[orbit:credential-blocked\]""",
    re.IGNORECASE,
)


def run_agent(folder, path, session, execution):
    binding = read(folder / "e2b.json")
    prompt = read(path)["input"]

    sandbox = edvabe.Sandbox.connect(binding["id"], timeout=600)
    state = json.loads(sandbox.files.read(edvabe.history_path(binding["session"])))
    first = True

    def chat(instructions=""):
        nonlocal first
        message = prompt if first else None
        first = False
        return edvabe.chat(sandbox, binding, session, state, message, instructions)

    if customer_demo and session["topic_id"] == kefu_mcp.CUSTOMER["TOPIC"]["id"]:

        def issue():
            if read(path).get("cancelling"):
                raise PermissionError("Cancelled")
            return exchange(
                folder, dict(session, audience=kefu_mcp.AUDIENCE), path.stem
            )

        orders = kefu_mcp.ORDER.findall(prompt.upper())
        if orders:
            state["orders"] = orders
        stream = kefu_mcp.respond(chat, state.get("orders", []), execution, issue)
    else:
        stream = chat()
    # Assemble before writing any fragments, including split credentials.
    try:
        answer = "".join(stream)
    except (PermissionError, ValueError, HTTPError):
        edvabe.restore_native(sandbox, binding["session"])
        raise
    blocked = credential.search(answer) is not None

    # The chat API cannot cancel by Run ID. Keep the lease until the stream ends.
    with state_lock(folder.name):
        job = read(path)
        job["probes"] = execution.probes
        if job.get("cancelling") or blocked:
            edvabe.restore_native(sandbox, binding["session"])
        else:
            edvabe.save(sandbox, binding["session"], state)
        if job.get("cancelling"):
            job["result"] = "CANCELLED"
        else:
            job["fragments"] = ["[orbit:credential-blocked]" if blocked else answer]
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


def initialize_files(data):
    files = {}
    for name, value in data["files"].items():
        if name.startswith("history/") and safe_path(name):
            files[name] = value
        else:
            raise ValueError("Invalid restore path")
    for name, value in (data.get("resources") or {}).get("templates", {}).items():
        target = "worktree/templates/" + name
        if not safe_path(target):
            raise ValueError("Invalid template path")
        files[target] = value
    if not data["files"]:
        files["history/orbit.json"] = "{}"
    if "history/orbit.json" not in files:
        raise ValueError("Missing native history")
    native_session.resume_state(files)
    return files


def snapshot_files(files):
    return {
        name: value
        for name, value in files.items()
        if name.startswith("history/") and safe_path(name)
    }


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
    audience = session["audience"]
    server = next((s for s in session["servers"] if s["audience"] == audience), None)
    if not server or not server.get("helper"):
        raise PermissionError("Missing exchange program")
    path = folder / "resources/mcp"
    binding = read(path / "config.json")["helpers"].get(server["helper"])
    if not binding or (path / binding).read_bytes() != trusted_source:
        raise PermissionError("Untrusted exchange program")
    configured = demo.services(os.environ["ORBIT_AGENT_URL"]).get(audience)
    if not configured or server["endpoint"] != configured["endpoint"]:
        raise PermissionError("Unknown service")

    box = read(folder / "ready.json")["sandbox_id"]
    claim = {
        "sandbox_id": box,
        "session_id": session["session_id"],
        "run_id": run,
        "user_id": session["user_id"],
        "audience": session["audience"],
    }
    ticket = trusted_program.exchange(verify, claim)
    (ROOT / ("issued-" + run)).touch()
    return ticket


def verify(claim):
    req = Request(
        ORBIT + "/internal/verify",
        json.dumps(claim).encode(),
        {"Content-Type": "application/json", "Authorization": "Bearer " + IDENTITY},
    )
    for _ in range(30):
        try:
            with urlopen(req, timeout=2) as response:
                return json.load(response)["allowed"]
        except HTTPError as error:
            if error.code != 409:
                break
            (ROOT / ("deferred-" + claim["run_id"])).touch()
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
    return demo.CONFIG["account"]


def execute(folder, run_id):
    path = folder / (run_id + ".json")
    session = read(folder / "session.json")
    execution = Execution(session)
    try:
        while (ROOT / "pause").exists():
            if not path.exists() or read(path)["result"] != "RUNNING":
                return
            time.sleep(0.05)
        if mode == "edvabe":
            try:
                return run_agent(folder, path, session, execution)
            except (PermissionError, ValueError, HTTPError):
                raise
            except edvabe.FAILURES as error:
                print("Edvabe run failed", type(error).__name__, flush=True)
                with state_lock(folder.name):
                    lost.add((folder.name, run_id))
                return
        audience = execution.authorize(read(path)["input"])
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
            turns = int(files.get("history/turn-count", "0"))
            summary = f"{session['skills']}，历史 {turns}。{session['memory']}"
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
            files["history/turn-count"] = str(turns + 1)
            execution.update_files(files, job["input"], summary)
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
                if isinstance(error, Denied):
                    # Do not resume work. Orbit cancels and confirms the terminal state.
                    job.update(
                        denied=True, violation=error.operation, probes=execution.probes
                    )
                else:
                    job["probes"] = execution.probes
                    job["result"] = "CANCELLED" if job.get("cancelling") else "FAILED"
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
        if self.command == "POST" and self.path.startswith("/mcp/"):
            return demo.discovery(self)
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
            if mode == "edvabe":
                try:
                    if (folder / "e2b.json").exists():
                        edvabe.terminate(read(folder / "e2b.json"))
                    if (folder / "creating").exists():
                        existing = edvabe.pending_instance(folder)
                        if existing:
                            edvabe.terminate({"id": existing})
                except edvabe.FAILURES:
                    return self.reply(503, {})
            (folder / "creating").unlink(missing_ok=True)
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
            if spec["sandbox_id"] != box or spec["image"] not in demo.IMAGES:
                return self.reply(403, {})
            if resources is None and not session_file.exists():
                return self.reply(422, {})
            git = (resources or {}).get("git")
            if git is not None and (
                mode != "edvabe" or not git or resources.get("templates")
            ):
                return self.reply(422, {})
            if resources is not None:
                servers = resources["servers"]
                if spec["audience"] != ",".join(s["audience"] for s in servers):
                    return self.reply(403, {})
            if not session_file.exists():
                try:
                    files = initialize_files(data)
                except ValueError:
                    return self.reply(422, {})
                folder.mkdir(exist_ok=True)
                if resources is not None:
                    try:
                        install_resources(folder, resources)
                    except ValueError:
                        return self.reply(422, {})
                if mode == "edvabe":
                    try:
                        binding = edvabe.provision(
                            folder,
                            files,
                            spec["session_id"],
                            spec["execution"],
                            data["memory"],
                            git,
                        )
                    except edvabe.TemplateCloneError:
                        return self.reply(422, {"code": "git_clone_failed"})
                    except edvabe.FAILURES as error:
                        print(
                            "Edvabe provision failed", type(error).__name__, flush=True
                        )
                        return self.reply(503, {})
                    write(folder / "e2b.json", binding)
                    (folder / "e2b.json").chmod(0o600)
                write(folder / "instance.json", spec)
                if mode != "edvabe":
                    write(folder / "files.json", files)
                write(folder / "restored", list(files))
                write(
                    session_file,
                    dict(
                        spec,
                        skills="\n".join(
                            s["files"]["SKILL.md"] for s in resources["skills"]
                        )
                        if mode == "edvabe"
                        else data["skills"],
                        memory=data["memory"] if mode == "mock" else "",
                        servers=servers,
                    ),
                )
                (folder / "creating").unlink(missing_ok=True)
                with (ROOT / "created").open("a") as counter:
                    counter.write(box + "\n")
            return self.reply(200, read(folder / "instance.json"))
        if not session_file.exists():
            return self.reply(409, {})
        session = read(session_file)
        if tail in ("manifest", "read"):
            if mode == "edvabe":
                try:
                    binding = read(folder / "e2b.json")
                    if tail == "manifest" and self.command == "GET":
                        return self.reply(200, edvabe.collect(binding))
                    files = edvabe.collect(binding, data)
                except edvabe.FAILURES:
                    return self.reply(503, {})
            else:
                files = snapshot_files(read(folder / "files.json"))
            hashes = {
                k: hashlib.sha256(native_session.file_bytes(k, v)).hexdigest()
                for k, v in files.items()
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
            if mode == "edvabe" and self.command == "GET":
                binding = folder / "e2b.json"
                if (
                    not binding.exists()
                    or read(binding).get("session") != session["session_id"]
                    or read(binding).get("model_binding") != edvabe.MODEL_BINDING
                ):
                    return self.reply(409, {"code": "rebuild_required"})
                try:
                    if not edvabe.healthy(read(binding)):
                        return self.reply(409, {"code": "rebuild_required"})
                except edvabe.FAILURES:
                    return self.reply(503, {})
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
        if submit and (ROOT / "slow-receipt").exists():
            (ROOT / "slow-receipt").unlink()
            time.sleep(0.15)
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
