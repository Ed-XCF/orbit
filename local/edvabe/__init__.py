"""Local E2B backend. All credentials here are ephemeral test values."""

import base64
import hashlib
import ipaddress
import json
import os
import re
import secrets
import shlex
import subprocess
import time
from pathlib import Path
from urllib.request import Request, urlopen

from execution import safe_path, safe_segment
from native_session import (
    completion,
    compressed,
    file_bytes,
    request_body,
    resume_state,
)

PORT = int(os.environ.get("ORBIT_EDVABE_PORT", "18984"))
URL = f"http://127.0.0.1:{PORT}"
os.environ.update(
    E2B_API_URL=URL,
    E2B_SANDBOX_URL=URL,
    E2B_DOMAIN=f"127.0.0.1:{PORT}",
    E2B_API_KEY="edvabe_local",
)
from e2b import NotFoundException, Sandbox, SandboxException
from httpx import HTTPError

FAILURES = (
    SandboxException,
    HTTPError,
    OSError,
    ValueError,
    KeyError,
    IndexError,
    TypeError,
)

HOME = "/home/user/"
LIVE = "/var/lib/orbit-native"


def history_path(session):
    return HOME + f"sessions/{session}/orbit.json"


def workspace(session):
    return HOME + f"worktrees/{session}/"


SCAN = "bun -e " + shlex.quote(Path(__file__).with_name("snapshot.mjs").read_text())

OFFLINE = os.environ.get("ORBIT_OFFLINE_MODEL") == "1"
MODEL_ID = "orbit" if OFFLINE else os.environ["ORBIT_MODEL_ID"]
ROUTE = {
    "apiKeyEnv": "ORBIT_MODEL_TOKEN",
    "api": "openai-completions" if OFFLINE else "anthropic-messages",
    "baseURL": "http://127.0.0.1:8790/v1" if OFFLINE else os.environ["ORBIT_MODEL_URL"],
    "retryPolicy": {"mode": "normal", "maxRetries": 0},
    "models": [
        {"id": MODEL_ID, "name": MODEL_ID, "contextWindow": 65536, "maxTokens": 4096}
    ],
}


# Rebuild old sandboxes without the agent egress filter on the next dispatch.
MODEL_BINDING = hashlib.sha256(
    json.dumps(
        ["native-v2", ROUTE, None if OFFLINE else os.environ["ORBIT_MODEL_TOKEN"]],
        sort_keys=True,
    ).encode()
).hexdigest()


def request(binding, path, body=None):
    headers = {
        "E2b-Sandbox-Id": binding["id"],
        "E2b-Sandbox-Port": "8080",
        "Authorization": "Bearer " + binding["token"],
        "Content-Type": "application/json",
    }
    data = json.dumps(body).encode() if body else None
    return urlopen(Request(URL + path, data, headers), timeout=120 if body else 3)


def healthy(binding):
    try:
        with request(binding, "/v1/models") as response:
            return json.load(response)["data"][0]["id"] == MODEL_ID
    except OSError:
        # A transport outage alone is not evidence that we lost the engine.
        try:
            sandbox = Sandbox.connect(binding["id"], timeout=600)
            live = {process.pid for process in sandbox.commands.list()}
        except NotFoundException:
            return False
        if not {binding["engine_pid"], binding["port_pid"]} <= live:
            return False
        raise


def isolate(sandbox, access, root):
    # SDK file operations run as user. The engine and its tools run as bun.
    grant = {"READ_WRITE": "g+rwX", "READ_ONLY": "g+rX", "NONE": "g-rwx"}[access]
    sandbox.commands.run(
        f"""set -eu
        cd /home/user
        chmod 711 .
        mkdir -p skills memory mcp empty
        chmod 700 sessions
        chmod -R a+rX,a-w skills memory mcp empty
        chgrp -R bun worktrees
        chmod -R go-rwx worktrees
        chmod 711 worktrees
        chmod -R {grant} {shlex.quote(root)}
        """,
        user="root",
    )
    readable = "!" if access == "NONE" else ""
    writable = "" if access == "READ_WRITE" else "!"
    sandbox.commands.run(
        f"""set -eu
        cd /home/user
        test ! -x sessions
        for dir in skills memory mcp empty; do
          test -r "$dir"
          test ! -w "$dir"
        done
        test {readable} -r {shlex.quote(root)}
        test {writable} -w {shlex.quote(root)}
        """,
        user="bun",
        cwd="/app",
    )


def discover(box):
    # Edvabe 0.4.5 omits cpuCount required by SDK list(). The unpaged
    # controller endpoint returns all instances and ignores metadata filters.
    req = Request(
        URL + "/v2/sandboxes", headers={"X-API-Key": os.environ["E2B_API_KEY"]}
    )
    with urlopen(req, timeout=5) as response:
        if response.headers.get("X-Next-Token"):
            raise ValueError("Incomplete instance list")
        matches = [
            item["sandboxID"]
            for item in json.load(response)
            if (item.get("metadata") or {}).get("orbit") == box
        ]
    if len(matches) > 1:
        raise ValueError("Ambiguous sandbox binding")
    return matches[0] if matches else None


def pending_instance(folder):
    marker = folder / "creating"
    existing = discover(folder.name)
    if (
        not existing
        and not marker.read_text()
        and time.time() - marker.stat().st_mtime < 600
    ):
        raise TimeoutError("Waiting for ambiguous create to expire")
    return existing


def allocate(folder):
    # The cloud adapter serializes provisioning by the persisted Orbit box ID.
    marker = folder / "creating"
    if marker.exists():
        existing = pending_instance(folder)
        if existing:
            if not marker.read_text():
                return Sandbox.connect(existing, timeout=600)
            # A partial installation may already have started an engine.
            # No task can have been accepted before session.json was committed.
            terminate({"id": existing})
    marker.write_text("")
    return Sandbox.create(timeout=600, metadata={"orbit": folder.name})


class TemplateCloneError(ValueError):
    pass


def clone_templates(sandbox, root, source):
    url, branch = source["url"], source["branch"]
    if not re.fullmatch(
        r"https://[a-zA-Z0-9.-]+(:[0-9]{1,5})?(/[a-zA-Z0-9._~-]+)+/?", url
    ):
        raise ValueError("Git origin is not allowed")
    # No interactive prompts, credential helpers, redirects, submodules or checkout hooks.
    sandbox.commands.run(
        """
        set -eu
        export GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL=/dev/null GIT_TERMINAL_PROMPT=0
        export GIT_ALLOW_PROTOCOL=https
        git check-ref-format --branch "$BRANCH" >/dev/null
        timeout 20 git -c credential.helper= -c http.followRedirects=false clone \\
          --quiet --depth 1 --single-branch --no-tags --no-checkout --branch "$BRANCH" -- "$REPO" templates
        cd templates
        test "$(git symbolic-ref HEAD)" = "refs/heads/$BRANCH"
        git ls-tree -r HEAD > .git/tree
        if grep -Eq '^(120000|160000) ' .git/tree; then exit 1; fi
        git -c core.hooksPath=/dev/null reset --hard --quiet HEAD
        rm -rf -- .git
        """,
        cwd=root,
        envs={"BRANCH": branch, "REPO": url},
        timeout=24,
    )


def restrict_egress(sandbox, hosts):
    # Apply rules from a short-lived Docker helper. The sandbox never gets NET_ADMIN.
    rules = [
        "table inet orbit {",
        "chain output {",
        "type filter hook output priority mangle; policy accept;",
        'meta skuid != "bun" accept',
        "ct state established,related accept",
        "ip daddr 127.0.0.11 udp dport 53 accept",
        "ip daddr 127.0.0.11 tcp dport 53 accept",
    ]
    model = "127.0.0.1" if OFFLINE else "orbit-model"
    names = shlex.join([model, *hosts])
    resolved = sandbox.commands.run(
        f'for name in {names}; do getent ahosts "$name" | '
        """awk -v name="$name" '$2 == "STREAM" {print name, $1}'; done""",
        timeout=5,
    )
    for line in resolved.stdout.splitlines():
        name, address = line.split()
        ip = ipaddress.ip_address(address)
        family = "ip" if ip.version == 4 else "ip6"
        ports = "" if name in hosts else " tcp dport 8790"
        rules.append(f"{family} daddr {ip}{ports} accept")
    rules.extend(["reject", "}", "}"])
    try:
        subprocess.run(
            [
                "docker",
                "run",
                "--rm",
                "-i",
                "--cap-drop=ALL",
                "--cap-add=NET_ADMIN",
                "--network",
                "container:" + sandbox.sandbox_id,
                "--entrypoint",
                "nft",
                "orbit-dsh:local",
                "-f",
                "-",
            ],
            input="\n".join(rules) + "\n",
            text=True,
            timeout=8,
            check=True,
        )
    except subprocess.SubprocessError as error:
        raise OSError("Cannot apply sandbox egress policy") from error


def provision(folder, files, session, execution, memory, git=None):
    access = execution["file_access"]
    if not safe_segment(session):
        raise ValueError("Invalid session")
    resume_state(files)
    root = workspace(session)
    token = secrets.token_hex(32)
    marker = folder / "creating"
    sandbox = allocate(folder)
    marker.write_text(sandbox.sandbox_id)
    binding = {
        "session": session,
        "id": sandbox.sandbox_id,
        "token": token,
        "model_binding": MODEL_BINDING,
    }
    try:
        if access == "NONE":
            sandbox.files.make_dir(HOME + "empty")
        sandbox.files.make_dir(root)
        if git:
            try:
                clone_templates(sandbox, root, git)
            except FAILURES as error:
                raise TemplateCloneError("Git initialization failed") from error
        for name, value in files.items():
            if name.startswith("history/"):
                sandbox.files.write(
                    HOME + f"sessions/{session}/" + name.removeprefix("history/"),
                    file_bytes(name, value),
                )
            else:
                sandbox.files.write(
                    root + name.removeprefix("worktree/"),
                    base64.b64decode(value, validate=True),
                )
        for path in (folder / "resources").rglob("*"):
            if path.is_file():
                sandbox.files.write(
                    HOME + str(path.relative_to(folder / "resources")), path.read_text()
                )
        sandbox.files.write(HOME + "memory/MEMORY.md", "preferences.md\nfacts.md\n")
        sandbox.files.write(HOME + "memory/preferences.md", memory)
        sandbox.files.write(HOME + "memory/facts.md", "")
        restrict_egress(sandbox, execution["network_hosts"])
        isolate(sandbox, access, root)
        restore_native(sandbox, session)
        if OFFLINE:
            sandbox.files.write(
                HOME + "model.ts", Path(__file__).with_name("model.ts").read_text()
            )
            sandbox.commands.run("bun model.ts", background=True, timeout=0)
        binding["port_pid"] = sandbox.commands.run(
            "bun /app/orbit-port.ts", background=True, timeout=0
        ).pid
        env = {
            "ALWITH_DSH_HTTP_TOKEN": token,
            "ALWITH_DSH_PERSISTENCE": "dsh",
            "ALWITH_DSH_SESSIONS_ROOT": LIVE,
            "ALWITH_DSH_PROVIDER": "orbit-local",
            "ALWITH_DSH_MODEL": MODEL_ID,
            "ALWITH_DSH_PRESET": "minimal",
            "ALWITH_DSH_PERMISSION_MODE": "workspace-write"
            if access == "READ_WRITE"
            else "read-only",
            "ALWITH_DSH_WORKSPACE_ROOT": root,
            "ALWITH_DSH_PI_PROVIDERS": json.dumps({"orbit-local": ROUTE}),
            "ORBIT_MODEL_TOKEN": "local"
            if OFFLINE
            else os.environ["ORBIT_MODEL_TOKEN"],
        }
        binding["engine_pid"] = sandbox.commands.run(
            "exec bun src/main.ts http",
            user="bun",
            cwd="/app",
            background=True,
            envs=env,
            timeout=0,
        ).pid
        for _ in range(80):
            try:
                with request(binding, "/v1/models") as response:
                    if json.load(response)["data"][0]["id"] == MODEL_ID:
                        return binding
            except OSError:
                time.sleep(0.15)
        raise TimeoutError("dsh-agent readiness")
    except BaseException:
        sandbox.kill()
        marker.unlink(missing_ok=True)
        raise


def chat(sandbox, binding, session, state, prompt, instructions=""):
    context = ""
    if prompt is not None:
        context = (
            session["skills"]
            + "\n"
            + sandbox.files.read(HOME + "memory/preferences.md")
        )
    body = request_body(MODEL_ID, state, prompt, context, instructions)
    with request(binding, "/v1/chat/completions", body) as stream:
        yield from completion(stream, state)


def terminate(binding):
    try:
        Sandbox.kill(binding["id"])
    except NotFoundException:
        pass


def restore_native(sandbox, session):
    # Engine writes into its own tree. Only published turns enter the protected copy.
    directory = shlex.quote(str(Path(history_path(session)).parent))
    sandbox.commands.run(
        f"""set -eu
        cd {directory}
        mkdir -p native
        rm -rf -- {LIVE}
        cp -a native {LIVE}
        chown -hR bun:bun {LIVE}
        chmod 700 {LIVE}
        """,
        user="root",
    )


def save(sandbox, session, state):
    directory = shlex.quote(str(Path(history_path(session)).parent))
    sandbox.files.write(history_path(session) + ".next", json.dumps(state))
    sandbox.commands.run(
        f"""set -eu
        cd {directory}
        test -d {LIVE}
        test ! -L {LIVE}
        test -z "$(find {LIVE} ! -type d ! -type f -print -quit)"
        cp -a {LIVE} native.next
        chown -hR user:user native.next
        mv native native.old
        mv native.next native
        mv orbit.json.next orbit.json
        rm -rf -- native.old
        sync -f .
        """,
        user="root",
    )


def collect(binding, requested=None):
    sandbox = Sandbox.connect(binding["id"], timeout=600)
    session = binding["session"]
    env = {"ORBIT_HISTORY": HOME + f"sessions/{session}"}
    if requested is not None:
        env["ORBIT_READ"] = json.dumps(list(requested), ensure_ascii=False)
    result = sandbox.commands.run(SCAN, envs=env)
    entries = json.loads(result.stdout)
    for name in entries:
        if name.startswith("history/") and safe_path(name):
            if requested is not None and not compressed(name):
                entries[name] = base64.b64decode(entries[name], validate=True).decode()
        else:
            raise ValueError("Invalid snapshot path")
    return entries
