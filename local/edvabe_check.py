"""Exercise the real agent with the offline model on a dedicated Edvabe instance."""

import base64
import json
import time
from pathlib import Path

from edvabe import (
    HOME,
    NotFoundException,
    Sandbox,
    collect,
    healthy,
    history_path,
    workspace,
)
from lifecycle import box_of
from support import ADMIN, call, submit, wait_sql


def terminal_events(run):
    # SSE subscriptions expire after 20s. A cold image boot may take longer.
    for _ in range(4):
        events = call(f"/runs/{run}/events/stream")
        if "event: run." in events and any(
            name in events for name in ("run.completed", "run.failed", "run.cancelled")
        ):
            return events
    raise AssertionError(f"Run did not finish: {run}")


def round_trip(session, prompt, answer):
    run = submit(session, prompt)
    events = terminal_events(run)
    assert "run.completed" in events and answer in events, events
    return box_of(run)


def check_parallel_cancel(session, folder, sandbox):
    binding = json.loads((folder / "e2b.json").read_text())
    before = collect(binding)
    run = submit(session, "orbit-wait")
    for _ in range(80):
        if sandbox.files.exists(HOME + "waiting"):
            break
        time.sleep(0.1)
    else:
        raise AssertionError("Model did not receive the request")
    # While the first agent is blocked, a second session must be able to finish
    # and must not see the first session's history.
    peer = call("/sessions", {"topic_id": "finance"}, expected=201)["session_id"]
    peer_box = round_trip(peer, "orbit-next", "orbit-response")
    peer_id = json.loads((folder.parent / peer_box / "e2b.json").read_text())["id"]
    assert peer_id != sandbox.sandbox_id
    assert (
        Sandbox.connect(peer_id).files.read(
            workspace(peer) + "templates/finance/initial.xlsx", format="bytes"
        )
        == b"\x00\xff"
    )
    call(f"/runs/{run}/cancel", {})
    for _ in range(50):
        job = json.loads((folder / (run + ".json")).read_text())
        if job.get("cancelling") or job["result"] != "RUNNING":
            break
        time.sleep(0.1)
    assert job["result"] == "RUNNING" and job.get("cancelling"), job
    sandbox.files.write(HOME + "release", "ok")
    assert "run.cancelled" in terminal_events(run)
    assert collect(binding) == before
    recycle(peer_box, peer_id)
    return peer_id


def recycle(box, instance):
    wait_sql(f"select state from orbit_binding where sandbox_id='{box}'", "TERMINATED")
    try:
        Sandbox.get_info(instance)
    except NotFoundException:
        return
    raise AssertionError(f"Sandbox {instance} was not recycled")


def edvabe(root):
    check_git(root)
    check_permissions()
    check_discovery()
    topic = "/admin/topics/finance"
    detail = call(topic, token=ADMIN)
    cfg = detail["configuration"]
    cfg["resources"]["templates"] = {
        "finance/initial.xlsx": "AP8=",
        "large.bin": base64.b64encode(bytes(9 * 1024 * 1024)).decode(),
    }
    call(
        topic + "/draft",
        {"revision": detail["topic"]["revision"], "configuration": cfg},
        token=ADMIN,
    )
    call(
        topic + "/publish",
        {"revision": call(topic, token=ADMIN)["topic"]["revision"], "enabled": True},
        token=ADMIN,
    )
    session = call("/sessions", {"topic_id": "finance"}, expected=201)["session_id"]
    box = round_trip(session, "orbit-first", "orbit-response")
    folder = Path(root, "cloud", box)
    first = json.loads((folder / "e2b.json").read_text())["id"]
    source = Sandbox.connect(first)
    root_path = workspace(session)
    initial = root_path + "templates/finance/initial.xlsx"
    assert source.files.read(HOME + "memory/MEMORY.md") == "preferences.md\nfacts.md\n"
    assert source.files.read(HOME + "memory/preferences.md") == ""
    assert source.files.read(HOME + "memory/facts.md") == ""
    native_id = json.loads(source.files.read(history_path(session)))["sessionId"]
    assert native_id != session
    assert not source.files.exists(
        history_path(session).replace("orbit.json", "messages.json")
    )
    assert not (folder / "pending.json").exists()
    assert source.files.read(initial, format="bytes") == b"\x00\xff"
    source.commands.run(
        f'test "$(stat -c %s {root_path}templates/large.bin)" = 9437184'
    )
    source.files.write(initial, "edited")
    extra = history_path(session).replace("orbit.json", "nested/state.json")
    source.files.write(extra, "updated")
    source.files.write(root_path + "artifacts/nested/binary.xlsx", b"\x00\xff")
    source.files.write(root_path + "templates/artifacts/temp.txt", "discard")
    assert round_trip(session, "orbit-next", "orbit-restored") == box
    assert source.files.read(initial) == "edited"
    assert (
        json.loads(source.files.read(history_path(session)))["sessionId"] == native_id
    )
    # A preview restart rotates the model connection while Edvabe retains the box.
    path = folder / "e2b.json"
    binding = json.loads(path.read_text())
    assert binding["id"] == first
    assert healthy(binding)
    binding["model_binding"] = "stale"
    path.write_text(json.dumps(binding))
    # Local state may be stale. Only the committed snapshot is authoritative.
    (folder / "files.json").write_text(json.dumps({"history/messages.json": "[]"}))
    replacement = round_trip(session, "orbit-next", "orbit-restored")
    assert replacement != box
    box = replacement
    folder = Path(root, "cloud", box)
    refreshed = json.loads((folder / "e2b.json").read_text())["id"]
    assert refreshed != first
    sandbox = Sandbox.connect(refreshed)
    assert not sandbox.files.exists(root_path + "artifacts/nested/binary.xlsx")
    assert sandbox.files.read(initial, format="bytes") == b"\x00\xff"
    assert sandbox.files.read(extra) == "updated"
    sandbox.files.remove(initial)
    sandbox.files.remove(extra)
    assert not sandbox.files.exists(root_path + "templates/artifacts/temp.txt")
    peer_id = check_parallel_cancel(session, folder, sandbox)
    recycle(box, refreshed)
    cold = round_trip(session, "orbit-next", "orbit-restored")
    second = json.loads(Path(root, "cloud", cold, "e2b.json").read_text())["id"]
    assert box != cold and second not in (first, refreshed, peer_id)
    restored = Sandbox.connect(second)
    assert (
        json.loads(restored.files.read(history_path(session)))["sessionId"] == native_id
    )
    assert not restored.files.exists(extra)
    assert restored.files.read(initial, format="bytes") == b"\x00\xff"
    before = collect(json.loads(Path(root, "cloud", cold, "e2b.json").read_text()))
    denied = submit(session, "orbit-blocked-answer")
    events = terminal_events(denied)
    assert "run.completed" in events and "orbit:credential-blocked" not in events
    audit = call(f"/runs/{denied}/audit")["events"]
    assert any(
        e["action"] == "OUTPUT_CHECK" and e.get("rule") == "CREDENTIAL" for e in audit
    )
    final_binding = json.loads(
        Path(root, "cloud", box_of(denied), "e2b.json").read_text()
    )
    assert collect(final_binding) == before
    active = Sandbox.connect(final_binding["id"])
    history = json.loads(active.files.read(history_path(session)))
    assert history["sessionId"] == native_id
    active.commands.kill(final_binding["engine_pid"])
    assert not healthy(final_binding)
    recycle(cold, second)
    print(
        "PASS: dsh-agent SSE, warm reuse, parallel sessions, cancellation, restore and recycling",
        first,
        peer_id,
        second,
    )


def check_permissions():
    from edvabe import isolate

    for mode in ("NONE", "READ_ONLY", "READ_WRITE"):
        box = Sandbox.create(timeout=90)
        try:
            box.files.write(history_path("one"), "[]")
            box.files.write(HOME + "mcp/config.json", "{}")
            box.files.write(HOME + "skills/a/SKILL.md", "skill")
            box.files.write(HOME + "memory/preferences.md", "coffee")
            box.files.write(workspace("one") + "templates/a", "original")
            isolate(box, mode, workspace("one"))
            command = """
                set -eu
                cd /home/user
                test ! -r sessions/one/orbit.json
                test ! -w skills/a/SKILL.md
                test ! -w mcp/config.json
                test ! -w memory/preferences.md
                test "$(cat memory/preferences.md)" = coffee
            """
            if mode == "READ_WRITE":
                command += """
                echo changed > worktrees/one/templates/a
                ln -s /home/user/sessions/one/orbit.json worktrees/one/link
                test ! -r worktrees/one/link
                """
            elif mode == "READ_ONLY":
                command += "test -r worktrees/one/templates/a && test ! -w worktrees/one/templates/a"
            else:
                command += "test ! -r worktrees/one/templates/a"
            box.commands.run(command, user="bun", cwd="/app")
        finally:
            box.kill()


def check_discovery():
    from tempfile import TemporaryDirectory

    from edvabe import allocate, discover

    with TemporaryDirectory() as directory:
        folder = Path(directory)
        (folder / "creating").touch()
        box = Sandbox.create(timeout=60, metadata={"orbit": folder.name})
        try:
            assert discover(folder.name) == box.sandbox_id
            assert allocate(folder).sandbox_id == box.sandbox_id
        finally:
            box.kill()
    assert not healthy(
        {"id": box.sandbox_id, "token": "expired", "engine_pid": 1, "port_pid": 2}
    )


def check_git(root):
    topic = "/admin/topics/contracts"
    detail = call(topic, token=ADMIN)
    config = detail["configuration"]
    config["execution"] = {
        "file_access": "READ_WRITE",
        "network_hosts": [],
    }
    config["resources"]["git"] = {
        "url": "https://repo.orbit.test:8443/docs/.git",
        "branch": "release/v1",
    }

    def publish():
        revision = call(topic, token=ADMIN)["topic"]["revision"]
        call(
            topic + "/draft",
            {"configuration": config, "revision": revision},
            token=ADMIN,
        )
        call(
            topic + "/publish",
            {
                "revision": call(topic, token=ADMIN)["topic"]["revision"],
                "enabled": True,
            },
            token=ADMIN,
        )

    def connect(box):
        return Sandbox.connect(
            json.loads(Path(root, "cloud", box, "e2b.json").read_text())["id"]
        )

    def can_connect(box, user):
        result = box.commands.run(
            "if timeout 3 bash -c 'echo >/dev/tcp/repo.orbit.test/8443'; "
            "then echo connected; else echo blocked; fi",
            user=user,
        )
        return result.stdout.strip() == "connected"

    marker = Path(root, "cloud", "git-fixture")
    marker.write_text("first")
    try:
        publish()
        sid = call("/sessions", {"topic_id": "contracts"}, expected=201)["session_id"]
        first = round_trip(sid, "orbit-first", "orbit-response")
        instance = json.loads(Path(root, "cloud", first, "instance.json").read_text())
        assert instance["execution"]["network_hosts"] == []
        box = connect(first)
        assert can_connect(box, "user")
        assert not can_connect(box, "bun"), "Agent inherited Git network access"
        templates = workspace(sid) + "templates/"
        path = templates + "reports/data"
        assert box.files.read(path).strip() == "first"
        assert not box.files.exists(templates + ".git")
        box.commands.run(
            "mkdir -p sessions/scan && cp " + templates + "large sessions/scan/large",
            cwd=HOME,
        )
        assert "history/large" in collect({"session": "scan", "id": box.sandbox_id})
        box.files.write(path, "edited")
        marker.write_text("latest")
        assert round_trip(sid, "orbit-next", "orbit-restored") == first
        assert box.files.read(path) == "edited"
        recycle(first, box.sandbox_id)
        second = round_trip(sid, "orbit-next", "orbit-restored")
        assert second != first
        rebuilt = connect(second)
        assert rebuilt.files.read(path).strip() == "latest"
        config["execution"]["network_hosts"] = ["repo.orbit.test"]
        publish()
        allowed = call("/sessions", {"topic_id": "contracts"}, expected=201)[
            "session_id"
        ]
        granted = round_trip(allowed, "orbit-first", "orbit-response")
        assert can_connect(connect(granted), "bun")
        config["resources"]["git"]["branch"] = "missing"
        publish()
        other = call("/sessions", {"topic_id": "contracts"}, expected=201)["session_id"]
        run = submit(other, "orbit-first")
        events = terminal_events(run)
        assert "run.failed" in events and "run.started" not in events
        assert not Path(root, "cloud", box_of(run), "e2b.json").exists()
        print(
            "PASS: published sandbox Git HTTPS, warm reuse, latest on rebuild and invalid branch"
        )
    finally:
        marker.unlink(missing_ok=True)


if __name__ == "__main__":
    # Only the isolated controller equips new test boxes with an in-network TLS remote.
    import runpy

    import edvabe

    allocate = edvabe.allocate

    def with_remote(folder):
        box = allocate(folder)
        marker = folder.parent / "git-fixture"
        if not marker.exists():
            return box
        box.files.write(HOME + "remote.mjs", Path("local/git_fixture.mjs").read_text())
        box.commands.run(
            """
            set -eu
            cd /home/user
            echo '127.0.0.1 repo.orbit.test' >> /etc/hosts
            openssl req -x509 -nodes -newkey rsa:2048 -days 1 -subj /CN=repo.orbit.test \
                -addext subjectAltName=DNS:repo.orbit.test -keyout key.pem -out cert.pem
            cp cert.pem /usr/local/share/ca-certificates/orbit.crt
            update-ca-certificates
            git init -b main docs
            cd docs
            git config user.email orbit@example.com
            git config user.name orbit
            mkdir reports
            echo original > reports/data
            truncate -s 9437184 large
            git add .
            git commit -m initial
            git checkout -b release/v1
            echo first > reports/data
            git commit -am first
            """,
            user="root",
        )
        box.commands.run(
            "cd /home/user && exec bun remote.mjs",
            user="root",
            background=True,
            timeout=0,
        )
        box.commands.run(
            "for i in $(seq 1 50); do (echo >/dev/tcp/127.0.0.1/8443) 2>/dev/null && exit 0; sleep 0.1; done; exit 1",
            user="root",
        )
        if marker.read_text() == "latest":
            box.commands.run(
                "cd /home/user/docs && echo latest > reports/data && git commit -am latest",
                user="root",
            )
        return box

    edvabe.allocate = with_remote
    runpy.run_path("local/cloud.py", run_name="__main__")
