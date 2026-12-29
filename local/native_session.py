"""Native HTTP session state. Accept a binding only after a complete SSE response."""

import base64
import hashlib
import json
import uuid


def valid_id(value):
    return isinstance(value, str) and str(uuid.UUID(value)) == value


def resume_state(files):
    state = json.loads(files["history/orbit.json"])
    if not isinstance(state, dict) or "history/messages.json" in files:
        raise ValueError("Invalid native session state")
    logs = [key for key in files if key.startswith("history/native/")]
    if not state and not logs:
        return {}
    session_id = state.get("sessionId")
    if not valid_id(session_id) or not any(
        f"/{session_id}/" in key and key.endswith((".jsonl", ".jsonl.zstd"))
        for key in logs
    ):
        raise ValueError("Missing native session history")
    return state


def request_body(model, state, prompt, context, instructions):
    messages = []
    if prompt is not None:
        fingerprint = hashlib.sha256(context.encode()).hexdigest()
        if state.get("context") != fingerprint:
            instructions = "\n".join(filter(None, (context, instructions)))
            state["context"] = fingerprint
    if instructions:
        messages.append({"role": "system", "content": instructions})
    if prompt is not None:
        messages.append({"role": "user", "content": prompt})
    body = {"model": model, "messages": messages, "stream": True}
    if "sessionId" in state:
        body["sessionId"] = state["sessionId"]
    return body


def completion(stream, state):
    terminal = None
    for line in stream:
        if not line.startswith(b"data:"):
            continue
        data = line[5:].strip()
        if data == b"[DONE]":
            if not terminal:
                break
            state["sessionId"] = terminal
            return
        frame = json.loads(data)
        if terminal or "error" in frame:
            raise ValueError("Invalid agent stream")
        choice = frame["choices"][0]
        if choice["delta"].get("content"):
            yield choice["delta"]["content"]
        if choice["finish_reason"] is not None:
            terminal = frame.get("sessionId")
            if (
                choice["finish_reason"] != "stop"
                or not valid_id(terminal)
                or state.get("sessionId", terminal) != terminal
            ):
                raise ValueError("Invalid native session response")
    raise ValueError("Incomplete agent stream")


def compressed(path):
    return path.startswith("history/native/") and path.endswith(".jsonl.zstd")


def file_bytes(path, value):
    return (
        base64.b64decode(value, validate=True) if compressed(path) else value.encode()
    )
