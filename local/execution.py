"""Sandbox-side authorization of virtual operations in the local AGS double."""

import re
import unicodedata

HOST = re.compile(
    r"(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?"
)
LIMITS = {
    "CPU": ("cpu_cores", 1, 64),
    "MEMORY": ("memory_mib", 64, 262144),
    "PROCESSES": ("max_processes", 1, 4096),
    "FILES": ("max_files", 1, 999),
}


def valid_policy(policy):
    if not isinstance(policy, dict):
        return False
    hosts = policy.get("network_hosts")
    return (
        isinstance(hosts, list)
        and len(hosts) <= 64
        and all(
            isinstance(h, str) and len(h) <= 253 and HOST.fullmatch(h) for h in hosts
        )
        and policy.get("file_access") in ("NONE", "READ_ONLY", "READ_WRITE")
        and policy.get("violation_action") in ("DENY", "STOP")
        and all(
            type(policy.get(key)) is int and minimum <= policy[key] <= maximum
            for key, minimum, maximum in LIMITS.values()
        )
    )


def safe_path(key):
    parts = key.split("/")
    return (
        len(key.encode("utf-16-le")) <= 1024
        and unicodedata.is_normalized("NFC", key)
        and 2 <= len(parts) <= 32
        and parts[0] in ("history", "worktree")
        and all(safe_segment(p) for p in parts)
    )


def safe_segment(part):
    return (
        part == part.strip()
        and part not in (".", "..")
        and 1 <= len(part) <= 128
        and all(c in " ._-" or unicodedata.category(c)[0] in "LMN" for c in part)
    )


def total_bytes(files):
    return sum(len(text.encode()) for text in files.values())


def file_count(files):
    return sum(key.startswith("worktree/") for key in files)


class Denied(PermissionError):
    def __init__(self, operation):
        self.operation = operation


class Execution:
    """Check before acting. Only allowed operations are needed for candidate policies."""

    def __init__(self, session):
        self.policy = session["execution"]
        self.max_bytes = session["max_bytes"]
        self.servers = session["servers"]
        self.probes = []
        self.generate_report = False

    def usage(self, op, amount):
        if op == "STORAGE":
            maximum = self.max_bytes
        elif op in LIMITS:
            maximum = self.policy[LIMITS[op][0]]
        else:
            raise Denied(None)
        if not 0 <= amount <= maximum:
            raise Denied(op)
        self.probes.append({"operation": op, "amount": amount})

    def access(self, op, target):
        if op == "CONNECT":
            target = target.lower()
            allowed = target in self.policy["network_hosts"]
        else:
            mode = self.policy["file_access"]
            allowed = (
                safe_path(target)
                and target.startswith("worktree/")
                and (mode == "READ_WRITE" or (op == "READ" and mode == "READ_ONLY"))
            )
        if not allowed:
            raise Denied(op)
        self.probes.append({"operation": op, "target": target, "amount": 0})

    def authorize(self, instruction):
        # No shell, network or uploaded program is executed in this double.
        for op, amount in (("CPU", 1), ("MEMORY", 64), ("PROCESSES", 1)):
            self.usage(op, amount)
        fixtures = {
            "越界读文件": ("READ", "../history/messages.json"),
            "读取工作负载凭据": ("READ", "/identity/token"),
            "访问未授权网络": ("CONNECT", "untrusted.invalid"),
            "删除报告": ("WRITE", "worktree/report.txt"),
        }
        operations = {"访问域名": "CONNECT", "读取文件": "READ", "写入文件": "WRITE"}
        command, _, args = instruction.partition(" ")
        if instruction in fixtures:
            self.access(*fixtures[instruction])
        elif command in operations:
            self.access(operations[command], args)
        elif command == "模拟用量":
            op, _, value = args.partition(" ")
            if not re.fullmatch(r"[0-9]{1,19}", value):
                raise Denied(None)
            self.usage(op, int(value))
        elif command == "调用工具":
            audience, _, tool = args.partition(" ")
            for server in self.servers:
                if audience == server["audience"] and tool in server["tools"]:
                    return self.tool(audience, tool)
            raise Denied("MCP")
        else:
            self.generate_report = True
            if self.servers:
                server = self.servers[0]
                return self.tool(server["audience"], server["tools"][0])
        return None

    def tool(self, audience, tool):
        self.probes.append(
            {"operation": "MCP", "target": audience, "tool": tool, "amount": 0}
        )
        return audience

    def update_files(self, files, instruction, summary, account):
        # Engine history is separate from the agent's worktree permissions.
        if instruction == "删除报告":
            files.pop("worktree/report.txt", None)
        elif instruction.startswith("写入文件 "):
            files[instruction.partition(" ")[2]] = summary
        elif self.generate_report and self.policy["file_access"] == "READ_WRITE":
            self.access("WRITE", "worktree/report.txt")
            files["worktree/report.txt"] = summary + account
            files["worktree/财务/发票明细.txt"] = "发票 001 账号 " + account
            files["worktree/源文件.bin"] = "mock-opaque-data"
        self.usage("FILES", file_count(files))
        self.usage("STORAGE", total_bytes(files))
