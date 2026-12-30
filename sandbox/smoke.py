"""Run a disposable image check with the existing SeaweedFS and model fixtures."""

import hashlib
import json
import os
import subprocess
import sys
import time
from contextlib import contextmanager
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "local"))
from seaweed import docker, seaweed

PREFIX = "topics/topic/users/user/sessions/s/"
MODEL = ROOT / "sandbox/model.fixture.ts"
IMAGE = os.getenv("ORBIT_TEST_IMAGE", "orbit-superorbit:dev")


def bootstrap(bucket, generation):
    resources = "a" * 64
    prefix = "topics/topic/resources/1/"
    skills = json.dumps(
        [
            {
                "id": "orders",
                "name": "orders",
                "files": {
                    "SKILL.md": "Refer to references/help.md for order details.",
                    "references/help.md": "Use the order number to find details.",
                },
            }
        ]
    ).encode()
    bucket.put_object(Key=prefix + "skills/" + resources, Body=skills)
    template = b"sample"
    digest = hashlib.sha256(template).hexdigest()
    bucket.put_object(Key=prefix + "templates/" + digest, Body=template)
    index = json.dumps({"demo.txt": digest}).encode()
    bucket.put_object(Key=prefix + "templates/index-" + resources, Body=index)
    policy = {
        "policy_version": 1,
        "block_output": False,
        "deny_input": "forbidden",
        "deny_output": "credential-blocked",
        "execution_json": None,
        "relevance_json": None,
        "skills": "",
        "audience": "",
        "mcp_grants": "",
        "resources_id": resources,
        "output_mode": "audit" if generation == 1 else "enforce",
    }
    raw = json.dumps(
        {
            "policy": policy,
            "manifest": {
                "skills_sha256": hashlib.sha256(skills).hexdigest(),
                "template_kind": "index",
                "template_sha256": hashlib.sha256(index).hexdigest(),
            },
            "model": "orbit",
            "memory_version": 0,
            "memory": "",
            "resources_prefix": "topics/topic/resources/1/",
        }
    ).encode()
    key = (
        PREFIX
        + f"generations/{generation}/bootstrap/"
        + hashlib.sha256(raw).hexdigest()
    )
    bucket.put_object(Key=key, Body=raw)
    return key


@contextmanager
def workspace_volume():
    volume = docker("volume", "create")
    try:
        yield volume
    finally:
        docker("volume", "rm", volume)


def run(bucket, storage, volume, generation, prompts, *, missing_index=False):
    route = {
        "apiKeyEnv": "ORBIT_MODEL_TOKEN",
        "api": "openai-completions",
        "baseURL": "http://127.0.0.1:8790/v1",
        "retryPolicy": {"mode": "normal", "maxRetries": 0},
        "models": [
            {"id": "orbit", "name": "orbit", "contextWindow": 65536, "maxTokens": 4096}
        ],
    }
    env = {
        "ORBIT_SESSION_PREFIX": PREFIX,
        "ORBIT_USER_ID": "user",
        "ORBIT_SESSION_ID": "s",
        "ORBIT_TOPIC_ID": "topic",
        "ORBIT_SANDBOX_ID": f"box{generation}",
        "ORBIT_GENERATION": str(generation),
        "ORBIT_INTERNAL_URL": "http://orbit",
        "ORBIT_BOOTSTRAP_KEY": bootstrap(bucket, generation),
        "S3_BUCKET": "orbit",
        "S3_REGION": "us-east-1",
        "S3_ACCESS_KEY_ID": "orbit",
        "S3_SECRET_ACCESS_KEY": storage["ORBIT_S3_SECRET_KEY"],
        "S3_ENDPOINT": storage["ORBIT_S3_ENDPOINT"].replace(
            "127.0.0.1", "host.docker.internal"
        ),
        "ALWITH_DSH_HTTP_TOKEN": "local",
        "ORBIT_MODEL_TOKEN": "local",
        "ALWITH_DSH_PROVIDER": "fixture",
        "ALWITH_DSH_PI_PROVIDERS": json.dumps({"fixture": route}),
    }
    if missing_index:
        bucket.Object("topics/topic/resources/1/templates/index-" + "a" * 64).delete()
    args = [item for k in env for item in ("-e", k)]
    cid = docker(
        "run",
        "--platform",
        "linux/amd64",
        "-d",
        *args,
        "-v",
        f"{MODEL}:/tmp/model.ts:ro",
        "-v",
        f"{volume}:/workspace",
        IMAGE,
        "http",
        env={**os.environ, **env},
    )
    try:
        docker("exec", "-d", cid, "bun", "/tmp/model.ts")
        for _ in range(120):
            logs = subprocess.check_output(
                ["docker", "logs", cid], stderr=subprocess.STDOUT, text=True
            )
            if "ACP_READY" in logs:
                assert not missing_index, (
                    "missing published template must prevent readiness"
                )
                break
            if docker("inspect", "-f", "{{.State.Running}}", cid) != "true":
                if missing_index:
                    assert "template" in logs.lower(), logs
                    return
                raise RuntimeError("DSH exited")
            time.sleep(0.25)
        else:
            raise RuntimeError("DSH startup timed out")
        assert docker("exec", cid, "cat", "/workspace/templates/demo.txt") == "sample"
        docker(
            "exec",
            cid,
            "sh",
            "-c",
            "test ! -w /opt/orbit/plugins/guardrails/src/index.ts && test ! -w /opt/orbit/presets/orbit",
        )
        if generation == 1:
            docker(
                "exec",
                cid,
                "sh",
                "-c",
                "echo saved >/workspace/work && echo edited >/workspace/templates/demo.txt",
            )
        else:
            assert docker("exec", cid, "cat", "/workspace/work") == "saved"
        for index, (task, question, expected) in enumerate(prompts):
            body = {
                "taskId": task,
                "model": "orbit",
                "messages": [{"role": "user", "content": question}],
            }
            if generation != 1 or index != 0:
                body["sessionId"] = "s"
            result = docker(
                "exec",
                cid,
                "bun",
                "-e",
                """
              const response=await fetch("http://127.0.0.1:8787/v1/chat/completions", {
                method:"POST",headers:{Authorization:"Bearer local","Content-Type":"application/json"},
                body:process.argv[1],signal:AbortSignal.timeout(20000)})
              console.log(await response.text())
            """,
                json.dumps(body),
            )
            print(task, result)
            assert expected in result and "credential-blocked" not in result
    except Exception:
        subprocess.run(["docker", "logs", cid], check=False)
        raise
    finally:
        docker("rm", "-f", cid)


with seaweed() as (bucket, storage), workspace_volume() as volume:
    run(bucket, storage, volume, 1, [("first", "orbit-first", "orbit-response")])
    run(
        bucket,
        storage,
        volume,
        2,
        [
            ("second", "orbit-next", "orbit-restored"),
            ("third", "orbit-blocked-answer", "拦截"),
            ("fourth", "forbidden", "拦截"),
            ("third", "duplicate", "error"),
        ],
    )
    public = [
        obj.get()["Body"].read()
        for obj in bucket.objects.filter(Prefix=PREFIX + "messages/")
    ]
    assert len(public) == 3 and b"credential-blocked" not in b"".join(public)
    assert [json.loads(x.splitlines()[1])["messageId"] for x in public] == [
        "first",
        "second",
        "third",
    ]
    assert (
        b"forbidden"
        not in bucket.Object(PREFIX + "history/native/session.jsonl")
        .get()["Body"]
        .read()
    )
    end = PREFIX + "generations/2/tasks/third/finished.json"
    assert (
        json.loads(bucket.Object(end).get()["Body"].read())["deliveryStatus"]
        == "BLOCKED"
    )
    first = PREFIX + "generations/1/tasks/first/"
    assert (
        json.loads(bucket.Object(first + "finished.json").get()["Body"].read())[
            "deliveryStatus"
        ]
        == "DELIVERED"
    )
    events = [
        json.loads(item.get()["Body"].read())
        for item in bucket.objects.filter(Prefix=first + "audit/")
    ]
    assert any(
        event["action"] == "TOOL_RESULT"
        and event["detail"].get("tool") == "orbit_skill_read"
        for event in events
    )
    assert any(event["action"] == "OUTPUT_CHECK" for event in events)
    run(bucket, storage, volume, 3, [], missing_index=True)
