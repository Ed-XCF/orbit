"""Local demonstration only. Return a five-second ticket after identity verification."""

import secrets
import time


def exchange(verify, claim):
    if not verify(claim):
        raise PermissionError("Identity rejected")
    return secrets.token_hex(20), time.monotonic() + 5, claim
