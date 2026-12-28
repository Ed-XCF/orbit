"""Read-only local MCP fixture and deterministic tool selection for kefu."""

import json
import re
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.request import Request, urlopen
from urllib.parse import urlsplit

from execution import Denied
import demo

CUSTOMER = json.loads((demo.ROOT / "customer.json").read_text())
AUDIENCE = CUSTOMER["AUDIENCE"]
SERVICE = demo.services("")[AUDIENCE]
ENDPOINT = SERVICE["endpoint"]
ADDRESS = urlsplit(ENDPOINT)
TOOLS = {name: CUSTOMER["TOOLS"][name] for name in SERVICE["tools"]}
ORDERS = CUSTOMER["ORDERS"]
ASK_ORDER = CUSTOMER["ASK_ORDER"]
ORDER = re.compile(r"(?<![A-Z0-9])[A-Z]?\d{4,}(?![A-Z0-9])")
tickets = {}
lock = threading.Lock()


class Mcp(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        if self.path != ADDRESS.path:
            return self.send_error(404)
        key = self.headers.get("Authorization", "")
        with lock:
            grant = tickets.get(key)
        length = int(self.headers.get("Content-Length", 0))
        if not 0 < length <= 8192:
            return self.send_error(400)
        try:
            msg = json.loads(self.rfile.read(length))
            method = msg["method"]
            if method == "initialize":
                result = {
                    "protocolVersion": "2025-06-18",
                    "capabilities": {"tools": {}},
                    "serverInfo": {"name": AUDIENCE, "version": "1.0"},
                }
            elif method == "notifications/initialized":
                self.send_response(202)
                self.end_headers()
                return
            elif method == "tools/list":
                result = {
                    "tools": [
                        {
                            "name": name,
                            "description": desc,
                            "inputSchema": {
                                "type": "object",
                                "properties": {"order_id": {"type": "string"}},
                                "required": ["order_id"],
                            },
                        }
                        for name, desc in TOOLS.items()
                    ]
                }
            elif method == "tools/call":
                if not grant or time.monotonic() >= grant[0]:
                    return self.send_error(401)
                params = msg["params"]
                tool = params["name"]
                order = params["arguments"]["order_id"]
                if (tool, order) != grant[1:]:
                    return self.send_error(403)
                text = (
                    f"订单 {order} · {ORDERS[order][tool]}"
                    if order in ORDERS
                    else CUSTOMER["NOT_FOUND"]
                )
                result = {"content": [{"type": "text", "text": text}]}
                print("客服 MCP", tool, flush=True)
            else:
                return self.send_error(400)
            body = json.dumps(
                {"jsonrpc": "2.0", "id": msg["id"], "result": result}
            ).encode()
        except (ValueError, KeyError, TypeError):
            return self.send_error(400)
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


def start():
    if ADDRESS.hostname != "127.0.0.1" or not ADDRESS.port:
        raise ValueError("Customer fixture requires a loopback address and port")
    server = ThreadingHTTPServer((ADDRESS.hostname, ADDRESS.port), Mcp)
    threading.Thread(target=server.serve_forever, daemon=True).start()


def lookup(ticket, tool, order):
    token, expiry, claim = ticket
    if claim["audience"] != AUDIENCE:
        raise Denied("MCP")
    key = "Bearer " + token

    def rpc(method, params, number=None):
        msg = {"jsonrpc": "2.0", "method": method, "params": params}
        if number is not None:
            msg["id"] = number
        req = Request(
            ENDPOINT,
            json.dumps(msg).encode(),
            {
                "Authorization": key,
                "Content-Type": "application/json",
                "Accept": "application/json, text/event-stream",
                "MCP-Protocol-Version": "2025-06-18",
            },
        )
        with urlopen(req, timeout=3) as res:
            if number is not None:
                return json.load(res)["result"]

    with lock:
        tickets[key] = (expiry, tool, order)
    try:
        rpc(
            "initialize",
            {
                "protocolVersion": "2025-06-18",
                "capabilities": {},
                "clientInfo": {"name": "orbit-local", "version": "1.0"},
            },
            1,
        )
        rpc("notifications/initialized", {})
        result = rpc("tools/call", {"name": tool, "arguments": {"order_id": order}}, 2)
        return result["content"][0]["text"]
    finally:
        with lock:
            tickets.pop(key, None)


def answer(prompt, history, execution, issue):
    if "人工" in prompt:
        return CUSTOMER["HUMAN"]
    order = ORDER.search(prompt.upper())
    intent = prompt
    if order and history and history[-1]["output"] == ASK_ORDER:
        intent = prompt + " " + history[-1]["input"]
    if not order and not re.search(
        "物流|快递|包裹|到|退|订单|发货|在哪|进度|钱|费用|价格|送达|几天", prompt
    ):
        return CUSTOMER["WELCOME"]
    for turn in reversed(history):
        if order:
            break
        order = ORDER.search(turn["input"].upper())
    if not order:
        return ASK_ORDER
    if re.search("退|到账", intent):
        tool = "refund"
    elif re.search("物流|快递|包裹|到|发货|在哪|送达|几天", intent):
        tool = "shipping"
    else:
        tool = "order"
    if not any(
        s["audience"] == AUDIENCE and s["endpoint"] == ENDPOINT
        for s in execution.servers
    ):
        raise Denied("MCP")
    execution.authorize(f"调用工具 {AUDIENCE} {tool}")
    return lookup(issue(), tool, order.group())
