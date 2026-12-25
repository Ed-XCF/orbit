"""Local E2B backend. All credentials here are ephemeral test values."""

import json
import os
import secrets
import time
from pathlib import Path
from urllib.request import Request, urlopen

URL = "http://127.0.0.1:18984"
os.environ.update(
    E2B_API_URL=URL,
    E2B_SANDBOX_URL=URL,
    E2B_DOMAIN="127.0.0.1:18984",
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
HISTORY = HOME + "history/messages.json"
MODEL = Path(__file__).with_name("model.ts").read_text()
ROUTE = {
    "apiKeyEnv": "ORBIT_FIXTURE_KEY",
    "api": "openai-completions",
    "baseURL": "http://127.0.0.1:8790/v1",
    "retryPolicy": {"mode": "normal", "maxRetries": 0},
    "models": [
        {"id": "orbit", "name": "Orbit", "contextWindow": 65536, "maxTokens": 4096}
    ],
}


def request(binding, path, body=None):
    headers = {
        "E2b-Sandbox-Id": binding["id"],
        "E2b-Sandbox-Port": "8080",
        "Authorization": "Bearer " + binding["token"],
        "Content-Type": "application/json",
    }
    data = json.dumps(body).encode() if body else None
    return urlopen(Request(URL + path, data, headers), timeout=25)


def provision(folder, data):
    token = secrets.token_hex(32)
    policy = data["instance"]["execution"]
    sandbox = Sandbox.create(
        timeout=600,
        metadata={"orbit": folder.name},
        cpu_count=policy["cpu_cores"],
        memory_mb=policy["memory_mib"],
    )
    binding = {"id": sandbox.sandbox_id, "token": token}
    try:
        for name, value in data["files"].items():
            sandbox.files.write(HOME + name, value)
        for path in (folder / "resources").rglob("*"):
            if path.is_file():
                sandbox.files.write(
                    HOME + str(path.relative_to(folder)), path.read_text()
                )
        sandbox.files.write(HOME + "model.ts", MODEL)
        sandbox.commands.run("mkdir -p worktree")
        sandbox.commands.run("bun model.ts", background=True, timeout=0)
        sandbox.commands.run("bun /app/orbit-port.ts", background=True, timeout=0)
        env = {
            "ALWITH_DSH_HTTP_TOKEN": token,
            "ALWITH_DSH_PROVIDER": "orbit-local",
            "ALWITH_DSH_MODEL": "orbit",
            "ALWITH_DSH_PRESET": "minimal",
            "ALWITH_DSH_PERMISSION_MODE": "read-only",
            "ALWITH_DSH_WORKSPACE_ROOT": HOME + "worktree",
            "ALWITH_DSH_PI_PROVIDERS": json.dumps({"orbit-local": ROUTE}),
            "ORBIT_FIXTURE_KEY": "local",
        }
        sandbox.commands.run(
            "cd /app && exec bun src/main.ts http",
            background=True,
            envs=env,
            timeout=0,
        )
        for _ in range(80):
            try:
                with request(binding, "/v1/models") as response:
                    if json.load(response)["data"][0]["id"] == "orbit":
                        return binding
            except OSError:
                time.sleep(0.15)
        raise TimeoutError("dsh-agent readiness")
    except BaseException:
        sandbox.kill()
        raise


def chat(binding, session, prompt):
    sandbox = Sandbox.connect(binding["id"], timeout=600)
    history = json.loads(sandbox.files.read(HISTORY))
    messages = [
        {"role": "system", "content": session["skills"] + "\n" + session["memory"]}
    ]
    for turn in history:
        messages.extend(
            [
                {"role": "user", "content": turn["input"]},
                {"role": "assistant", "content": turn["output"]},
            ]
        )
    messages.append({"role": "user", "content": prompt})
    with request(
        binding,
        "/v1/chat/completions",
        {"model": "orbit", "messages": messages, "stream": True},
    ) as stream:
        finished = False
        for line in stream:
            if not line.startswith(b"data: "):
                continue
            if line.strip() == b"data: [DONE]" and finished:
                return
            frame = json.loads(line[6:])
            if "error" in frame:
                raise ValueError("dsh-agent failed")
            choice = frame["choices"][0]
            if choice["delta"].get("content"):
                yield choice["delta"]["content"]
            finished = choice["finish_reason"] == "stop"
    raise ValueError("incomplete dsh-agent stream")


def terminate(binding):
    try:
        Sandbox.kill(binding["id"])
    except NotFoundException:
        pass


def save(binding, files):
    sandbox = Sandbox.connect(binding["id"], timeout=600)
    sandbox.files.write(HISTORY, files["history/messages.json"])
    for name, expected in files.items():
        if sandbox.files.read(HOME + name) != expected:
            raise ValueError("Sandbox file mismatch")
