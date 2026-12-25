"""Exercise the real agent with the offline model on a dedicated Edvabe instance."""

import json
import time
from pathlib import Path

from edvabe import HISTORY, HOME, NotFoundException, Sandbox
from lifecycle import box_of
from support import call, submit, wait_sql


def round_trip(session, prompt, answer):
    run = submit(session, prompt)
    events = call(f"/runs/{run}/events/stream")
    assert "run.completed" in events and answer in events, events
    return box_of(run)


def check_parallel_cancel(session, folder, sandbox):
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
    call(f"/runs/{run}/cancel", {})
    for _ in range(50):
        job = json.loads((folder / (run + ".json")).read_text())
        if job.get("cancelling") or job["result"] != "RUNNING":
            break
        time.sleep(0.1)
    assert job["result"] == "RUNNING" and job.get("cancelling"), job
    sandbox.files.write(HOME + "release", "ok")
    assert "run.cancelled" in call(f"/runs/{run}/events/stream")
    assert "orbit-wait" not in sandbox.files.read(HISTORY)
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
    session = call("/sessions", {"topic_id": "finance"}, expected=201)["session_id"]
    box = round_trip(session, "orbit-first", "orbit-response")
    folder = Path(root, "cloud", box)
    first = json.loads((folder / "e2b.json").read_text())["id"]
    sandbox = Sandbox.connect(first)
    assert round_trip(session, "orbit-next", "orbit-restored") == box
    peer_id = check_parallel_cancel(session, folder, sandbox)
    recycle(box, first)
    cold = round_trip(session, "orbit-next", "orbit-restored")
    second = json.loads(Path(root, "cloud", cold, "e2b.json").read_text())["id"]
    assert box != cold and second not in (first, peer_id)
    recycle(cold, second)
    print(
        "PASS: dsh-agent SSE, warm reuse, parallel sessions, cancellation, restore and recycling",
        first,
        peer_id,
        second,
    )
