"""Shared clients and fixtures for the local Orbit black-box checks."""

import json
import os
import secrets
import subprocess
import time
from urllib.error import HTTPError
from urllib.request import Request, urlopen

ADMIN = secrets.token_hex(32)
TOKEN = secrets.token_hex(32)
INTERNAL = secrets.token_hex(32)
PLATFORM = secrets.token_hex(32)
IDENTITY = secrets.token_hex(32)
BASE = "http://127.0.0.1:18981"
CLOUD = "http://127.0.0.1:18982"


def call(
    path,
    payload=None,
    token=TOKEN,
    user="alice",
    key=None,
    base=BASE,
    expected=200,
    **headers,
):
    headers.update(
        {
            "X-User-Id": user,
            "Authorization": "Bearer " + token,
            "Content-Type": "application/json",
        }
    )
    if key:
        headers["Idempotency-Key"] = key
    request = Request(
        base + path,
        json.dumps(payload).encode() if payload is not None else None,
        headers,
    )
    try:
        response = urlopen(request, timeout=25)
    except HTTPError as error:
        response = error
    with response:
        body = response.read().decode()
        assert response.status in (
            expected if isinstance(expected, tuple) else (expected,)
        ), (
            path,
            response.status,
            expected,
            body[:160],
        )
        return json.loads(body) if body.startswith("{") else body


def wait_for(url, process):
    for _ in range(150):
        if process.poll() is not None:
            raise RuntimeError("process exited, see service logs")
        try:
            with urlopen(url, timeout=2) as response:
                if response.status == 200:
                    return
        except OSError:
            time.sleep(0.2)
    raise TimeoutError(url)


def submit(session, text):
    return call(
        "/sessions/" + session + "/runs",
        {"input": text},
        key=secrets.token_hex(12),
        expected=202,
    )["run_id"]


SCHEMA = "orbit_check_" + secrets.token_hex(10)


def sql(statement):
    env = dict(
        os.environ,
        PGUSER=os.environ["ORBIT_DATABASE_USERNAME"],
        PGPASSWORD=os.environ["ORBIT_DATABASE_PASSWORD"],
        PGOPTIONS="-c search_path=" + SCHEMA,
    )
    return subprocess.check_output(
        [
            "psql",
            "-XqAt",
            "-v",
            "ON_ERROR_STOP=1",
            os.environ["ORBIT_DATABASE_URL"].removeprefix("jdbc:"),
        ],
        input=statement,
        env=env,
        text=True,
    ).strip()


def wait_sql(query, expected):
    for _ in range(80):
        actual = sql(query)
        if actual == expected:
            return
        time.sleep(0.1)
    raise AssertionError((query, expected, actual))
