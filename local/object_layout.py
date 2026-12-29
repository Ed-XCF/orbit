"""Verify database references against scoped SeaweedFS keys without modifying data."""

import base64
import hashlib
import json
import re


def segment(value):
    if re.fullmatch("[a-zA-Z0-9_-]{1,128}", value):
        return value
    return "~" + base64.urlsafe_b64encode(value.encode()).decode().rstrip("=")


def checked(bucket, path, digest):
    data = bucket.Object(path).get()["Body"].read()
    if hashlib.sha256(data).hexdigest() != digest:
        raise ValueError("Invalid object: " + path)
    return data


def ensure_layout(bucket, refs):
    keys = {obj.key for obj in bucket.objects.all()}
    verified = set()

    def require(path):
        if path not in keys:
            raise RuntimeError("Missing SeaweedFS object: " + path)

    def require_digest(prefix, digest):
        if not re.fullmatch("[0-9a-f]{64}", digest):
            raise ValueError("Invalid object digest")
        require(prefix + digest)

    def snapshot(base, session, digest):
        require_digest(base + "snapshots/", digest)
        path = base + "snapshots/" + digest
        if path in verified:
            return
        manifest = json.loads(checked(bucket, path, digest))
        metadata = manifest["metadata"]
        if metadata.get("session_id", metadata.get("sessionId")) != session:
            raise ValueError("Wrong snapshot session")
        entries = manifest["entries"]
        if "history/orbit.json" not in entries or "history/messages.json" in entries:
            raise ValueError("Missing native session metadata")
        for name, key in entries.items():
            if not name.startswith("history/"):
                raise ValueError("Unknown snapshot path")
            require_digest(base + "history/", key)
        verified.add(path)

    for kind, topic, *row in refs:
        root = f"topics/{segment(topic)}/"
        if kind == "release":
            version, key = row
            prefix = root + f"resources/{version}/"

            index = prefix + "templates/index-" + key
            if index in keys:
                for digest in json.loads(
                    bucket.Object(index).get()["Body"].read()
                ).values():
                    require_digest(prefix + "templates/", digest)
            require(prefix + "skills/" + key)
            require(prefix + "mcp/" + key)
            continue
        if kind == "draft":
            require_digest(root + "resources/drafts/", row[0])
            continue
        user, *rest = row
        owner = root + f"users/{segment(user)}/"
        if kind == "memory":
            require(owner + f"memory/{rest[0]}/preferences.json")
            continue
        session, run, snapshots, archive = rest
        base = owner + f"sessions/{segment(session)}/"
        for digest in filter(None, snapshots):
            snapshot(base, session, digest)
        if archive:
            if not archive.startswith(base + f"events/{segment(run)}/"):
                raise RuntimeError("Misplaced event archive")
            require(archive)


def check_references(bucket):
    from support import sql

    rows = sql("""
        select json_build_array('session',s.topic_id,s.user_id,s.session_id,r.run_id,
            array[s.snapshot_id,r.snapshot_id,c.object_id,x.previous_snapshot],r.archive_id)
        from orbit_session s left join orbit_run r using(session_id)
        left join orbit_checkpoint c using(run_id) left join orbit_resolution x using(run_id)
        union all select json_build_array('release',topic_id,version,resources_id)
            from orbit_release where resources_id is not null
        union all select json_build_array('draft',topic_id,draft_id)
            from orbit_topic where draft_id is not null
    """)
    memory = sql("""
        select json_build_array('memory',topic_id,user_id,version)
        from orbit_memory order by version
    """)
    ensure_layout(bucket, map(json.loads, rows.splitlines() + memory.splitlines()))
