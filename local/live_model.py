"""Use a local Claude Code DeepSeek profile without passing its key to the sandbox."""

import json
import os
import re
import secrets
import subprocess
from contextlib import contextmanager
from pathlib import Path


def settings(path):
    env = json.loads(Path(path).expanduser().read_text())["env"]
    model = re.sub(r"\[1[mM]\]$", "", env["ANTHROPIC_MODEL"])
    if (
        env["ANTHROPIC_BASE_URL"].rstrip("/") != "https://api.deepseek.com/anthropic"
        or not re.fullmatch(r"deepseek-[a-z0-9.-]+", model)
        or not env["ANTHROPIC_AUTH_TOKEN"]
    ):
        raise ValueError("Expected a DeepSeek Anthropic profile")
    return model, env["ANTHROPIC_AUTH_TOKEN"]


@contextmanager
def provider(path):
    model, key = settings(path)
    name = "orbit-model"
    token = secrets.token_hex(32)
    network = "orbit-model-out"
    if subprocess.run(
        ["docker", "network", "inspect", network], capture_output=True
    ).returncode:
        subprocess.run(["docker", "network", "create", network], check=True)
    cmd = [
        "docker",
        "run",
        "--rm",
        "-i",
        "--name",
        name,
        "--network",
        "orbit-edvabe",
        "--network",
        network,
        "--log-driver=json-file",
        "--log-opt=max-size=5m",
        "--log-opt=max-file=2",
        "--read-only",
        "--cap-drop=ALL",
        "--security-opt=no-new-privileges",
        "--entrypoint",
        "bun",
        "orbit-dsh:local",
        "/app/orbit-provider.ts",
    ]
    process = subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.DEVNULL)
    try:
        process.stdin.write(
            json.dumps(
                dict(
                    key=key,
                    token=token,
                    model=model,
                    conversations=os.environ.get("ORBIT_LOG_CONVERSATIONS") == "1",
                )
            ).encode()
        )
        process.stdin.write(b"\n")
        process.stdin.flush()
        yield dict(
            ORBIT_MODEL_URL=f"http://{name}:8790",
            ORBIT_MODEL_TOKEN=token,
            ORBIT_MODEL_ID=model,
        )
    finally:
        process.stdin.close()
        try:
            process.wait(timeout=3)
        except subprocess.TimeoutExpired:
            subprocess.run(
                ["docker", "stop", "-t", "2", name], stdout=subprocess.DEVNULL
            )
            process.wait(timeout=10)
