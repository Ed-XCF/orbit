"""Read-only local MCP fixture and deterministic tool selection for kefu."""

import json
import re
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.request import Request, urlopen

from execution import Denied

AUDIENCE = "kefu-mcp"
TOOLS = {"order": "查询订单", "shipping": "查询物流", "refund": "查询退款"}
ORDERS = {
    "A1001": {
        "order": "云朵随行杯，¥89.00，已发货。包裹正在运输中。",
        "shipping": "包裹已到杭州转运中心，预计明天 18 点前送达。",
        "refund": "商品已发货，可以在送达时拒收。仓库收到退件后，¥89.00 将原路退回。当前尚未发起退款。",
    },
    "A1002": {
        "order": "轻旅收纳包，¥59.00，退货退款已完成。",
        "shipping": "退货包裹已由上海仓签收。",
        "refund": "¥59.00 已原路退回，请在支付平台的交易记录里查看。",
    },
}
ASK_ORDER = "请告诉我订单号，例如 A1001 或 A1002。"
ORDER = re.compile(r"(?<![A-Z0-9])[A-Z]?\d{4,}(?![A-Z0-9])")
tickets = {}
lock = threading.Lock()


class Mcp(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        if self.path != "/mcp":
            return self.send_error(404)
        key = self.headers.get("Authorization", "")
        with lock:
            grant = tickets.get(key)
        if not grant or time.monotonic() >= grant[0]:
            return self.send_error(401)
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
                params = msg["params"]
                tool = params["name"]
                order = params["arguments"]["order_id"]
                if (tool, order) != grant[1:]:
                    return self.send_error(403)
                text = (
                    f"订单 {order} · {ORDERS[order][tool]}"
                    if order in ORDERS
                    else "没找到这个订单，请核对订单号。可试试 A1001 或 A1002。"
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
    server = ThreadingHTTPServer(("127.0.0.1", 18083), Mcp)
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
            "http://127.0.0.1:18083/mcp",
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
        return "这里是模拟客服，无法转接真人。可以帮你查订单、物流和退款进度。"
    order = ORDER.search(prompt.upper())
    intent = prompt
    if order and history and history[-1]["output"] == ASK_ORDER:
        intent = prompt + " " + history[-1]["input"]
    if not order and not re.search(
        "物流|快递|包裹|到|退|订单|发货|在哪|进度|钱|费用|价格|送达|几天", prompt
    ):
        return "你好！我可以查订单、物流和退款。试试问我「A1001 到哪了？」"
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
        s["audience"] == AUDIENCE and s["endpoint"] == "mock://" + AUDIENCE
        for s in execution.servers
    ):
        raise Denied("MCP")
    execution.authorize(f"调用工具 {AUDIENCE} {tool}")
    return lookup(issue(), tool, order.group())
