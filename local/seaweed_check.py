"""Exercise scoped storage and persistence in a disposable SeaweedFS volume."""

import hashlib
import json
import tempfile
from pathlib import Path

from botocore.exceptions import ClientError
from seaweed import docker, seaweed, storage_name


def verify(home):
    from object_layout import ensure_layout

    source = home / "objects"
    source.mkdir()
    (source / ("a" * 64)).write_bytes(b"ignored")
    base = "topics/t/users/~Li4vYWxpY2U/sessions/s/"
    run = "r_" + "b" * 32
    with seaweed(home, port=0) as (bucket, _):
        assert not list(bucket.objects.all())

        def store(prefix, data):
            digest = hashlib.sha256(data).hexdigest()
            bucket.Object(base + prefix + digest).put(Body=data)
            return digest

        history = store("history/", b"{}")
        key = store(
            "snapshots/",
            json.dumps(
                {
                    "metadata": {"session_id": "s", "run_id": run},
                    "entries": {"history/orbit.json": history},
                }
            ).encode(),
        )
        receipt = base + "snapshots/final-" + run
        obj = bucket.Object(receipt)
        obj.put(Body=key.encode(), IfNoneMatch="*")
        try:
            obj.put(Body=b"replacement", IfNoneMatch="*")
            raise AssertionError("Duplicate receipt overwritten")
        except ClientError as error:
            assert error.response["ResponseMetadata"]["HTTPStatusCode"] == 412
    docker("stop", "-t", "5", storage_name(home))
    with seaweed(home, port=0) as (bucket, _):
        assert bucket.Object(receipt).get()["Body"].read() == key.encode()
        refs = [["session", "t", "../alice", "s", run, [key], None]]
        ensure_layout(bucket, refs)
        bucket.Object(base + "history/" + history).delete()
        try:
            ensure_layout(bucket, refs)
            raise AssertionError("Broken manifest accepted")
        except RuntimeError:
            pass
    print(
        "PASS: SeaweedFS scoped objects, immutable receipts, restart and reference checks"
    )


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as root:
        home = Path(root)
        name = storage_name(home)
        try:
            verify(home)
        finally:
            if docker("ps", "-aq", "--filter", f"name=^/{name}$"):
                docker("rm", "-f", name)
            if docker("volume", "ls", "-q", "--filter", f"name=^{name}$"):
                docker("volume", "rm", name)
