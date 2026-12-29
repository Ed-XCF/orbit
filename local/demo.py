"""Explicit fixtures for the isolated local preview and its integration checks."""

import json
import os
from pathlib import Path

import support

ROOT = Path(__file__).with_name("fixtures")
CONFIG = json.loads((ROOT / "mcp.json").read_text())
RELEVANCE = json.loads((ROOT / "topic-relevance.json").read_text())
IMAGES = list(dict.fromkeys(t["image"] for t in CONFIG["topics"]))
PROGRAM = CONFIG["program"]
PROGRAM["content"] = (ROOT / PROGRAM["filename"]).read_text()


def services(cloud):
    return {
        s["audience"]: dict(s, endpoint=s["endpoint"].format(cloud=cloud))
        for s in CONFIG["services"]
    }


def endpoints(cloud):
    return ",".join(
        filter(
            None,
            [
                os.getenv("ORBIT_MCP_DISCOVERY_ENDPOINTS"),
                *(s["endpoint"] for s in services(cloud).values()),
            ],
        )
    )


def seed(orbit, cloud, token):
    def admin(path, payload=None):
        return support.call("/admin/" + path, payload, token=token, base=orbit)

    servers = services(cloud)
    selected = [s for s in servers.values() if s["endpoint"].startswith(cloud + "/")]
    admin(
        "mcp",
        {
            "revision": 0,
            "resources": {"servers": selected, "helpers": [PROGRAM], "skills": []},
        },
    )
    for topic in CONFIG["topics"]:
        path = "topics/" + topic["id"]
        text = topic["skill"]
        config = dict(
            name=topic["name"],
            description=topic["description"],
            image=topic["image"],
            **CONFIG["defaults"],
            execution=None,
            relevance=RELEVANCE[topic["id"]],
            resources={
                "skills": [
                    {"id": "default", "name": text, "files": {"SKILL.md": text}}
                ],
                "servers": [dict(servers[topic["audience"]], tools=topic["tools"])],
                "helpers": [PROGRAM],
            },
        )
        admin(path + "/draft", {"configuration": config})
        admin(
            path + "/publish",
            {"revision": admin(path)["topic"]["revision"], "enabled": True},
        )


def discovery(handler):
    service = next(
        (
            s
            for s in CONFIG["services"]
            if s["endpoint"].startswith("{cloud}/")
            and s["endpoint"].removeprefix("{cloud}") == handler.path
        ),
        None,
    )
    if not service:
        return handler.reply(404, {})
    size = int(handler.headers.get("Content-Length", 0))
    if not 0 < size <= 8192:
        return handler.reply(400, {})
    msg = json.loads(handler.rfile.read(size))
    method = msg.get("method")
    if method == "initialize":
        result = {
            "protocolVersion": "2025-06-18",
            "capabilities": {"tools": {}},
            "serverInfo": {"name": service["name"], "version": "1.0"},
        }
    elif method == "notifications/initialized":
        return handler.reply(202, "")
    elif method == "tools/list":
        result = {
            "tools": [
                {"name": name, "inputSchema": {"type": "object"}}
                for name in service["tools"]
            ]
        }
    else:
        return handler.reply(400, {})
    return handler.reply(200, {"jsonrpc": "2.0", "id": msg["id"], "result": result})


if __name__ == "__main__":
    seed(
        os.environ["ORBIT_URL"],
        os.environ["ORBIT_AGENT_URL"],
        os.environ["ORBIT_ADMIN_TOKEN"],
    )
