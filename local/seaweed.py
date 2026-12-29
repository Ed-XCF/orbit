"""Local S3 for the persistent preview or an isolated, disposable check."""

import argparse
import hashlib
import os
import secrets
import subprocess
import time
from contextlib import contextmanager
from pathlib import Path

import boto3
from botocore.config import Config
from botocore.exceptions import ClientError, ConnectionError, HTTPClientError

# SeaweedFS 4.59, multi-platform image.
IMAGE = "chrislusf/seaweedfs@sha256:99e4fa17c0e5e449e75faa67957a6216b4c342f9c5ab868474c25d5f028c3aef"
BUCKET = "orbit"


def docker(*args, env=None):
    return subprocess.check_output(["docker", *args], text=True, env=env).strip()


def storage_name(home):
    return (
        "orbit-seaweed-" + hashlib.sha256(str(home.resolve()).encode()).hexdigest()[:12]
    )


@contextmanager
def seaweed(home=None, *, port=8333):
    persistent = home is not None
    key = secrets.token_hex(32)
    name = "orbit-seaweed-" + secrets.token_hex(6)
    args = ["--rm"]
    if persistent:
        name = storage_name(home)
        secret = home / "s3-secret"
        if not secret.exists():
            if docker("volume", "ls", "-q", "--filter", f"name=^{name}$"):
                raise RuntimeError(
                    "Restore the missing SeaweedFS secret before starting"
                )
            with secret.open("x") as f:
                f.write(key)
            secret.chmod(0o600)
        key = secret.read_text().strip()
        args = ["-v", name + ":/data"]
    if persistent and docker("ps", "-aq", "--filter", f"name=^/{name}$"):
        docker("start", name)
    else:
        docker(
            "run",
            "-d",
            "--name",
            name,
            *args,
            "-p",
            f"127.0.0.1:{port}:8333" if persistent and port else "127.0.0.1::8333",
            "-e",
            "AWS_ACCESS_KEY_ID",
            "-e",
            "AWS_SECRET_ACCESS_KEY",
            "-e",
            "S3_BUCKET",
            IMAGE,
            "mini",
            "-dir=/data",
            "-ip.bind=0.0.0.0",
            env=dict(
                os.environ,
                AWS_ACCESS_KEY_ID="orbit",
                AWS_SECRET_ACCESS_KEY=key,
                S3_BUCKET=BUCKET,
            ),
        )
    try:
        endpoint = "http://" + docker("port", name, "8333/tcp")
        s3 = boto3.resource(
            "s3",
            endpoint_url=endpoint,
            region_name="us-east-1",
            aws_access_key_id="orbit",
            aws_secret_access_key=key,
            config=Config(
                s3={"addressing_style": "path"},
                retries={"max_attempts": 1},
                connect_timeout=2,
                read_timeout=5,
            ),
        )
        bucket = s3.Bucket(BUCKET)
        for _ in range(60):
            try:
                bucket.meta.client.head_bucket(Bucket=BUCKET)
                break
            except (ConnectionError, HTTPClientError, ClientError):
                time.sleep(0.25)
        else:
            raise RuntimeError("SeaweedFS bucket unavailable: " + name)
        yield (
            bucket,
            {
                "ORBIT_S3_ENDPOINT": endpoint,
                "ORBIT_S3_BUCKET": BUCKET,
                "ORBIT_S3_REGION": "us-east-1",
                "ORBIT_S3_ACCESS_KEY": "orbit",
                "ORBIT_S3_SECRET_KEY": key,
                "ORBIT_S3_PATH_STYLE": "true",
            },
        )
    finally:
        if not persistent:
            docker("stop", "-t", "3", name)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--port", type=int, default=8333, help="0 selects a free loopback port"
    )
    args = parser.parse_args()
    os.umask(0o077)
    home = Path(
        os.environ.get("ORBIT_PREVIEW_ROOT", Path.home() / ".orbit" / "preview")
    )
    home.mkdir(mode=0o700, parents=True, exist_ok=True)
    with seaweed(home, port=args.port) as (bucket, settings):
        print(settings["ORBIT_S3_ENDPOINT"])
