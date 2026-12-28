"""Start an isolated, persistent local console with simulated enterprise services."""

import argparse
import os
import re
import secrets
import subprocess
from pathlib import Path

import support

ORBIT = "http://127.0.0.1:18080"
CLOUD = "http://127.0.0.1:18082"


def seed(token):
    def admin(action="", payload=None):
        return support.call(
            "/admin/topics/finance" + action, payload, token=token, base=ORBIT
        )

    cfg = admin()["configuration"]
    cfg["resources"] = {
        "skills": [
            {
                "name": "发票核验",
                "id": "invoice-check",
                "files": {
                    "SKILL.md": "# 发票核验\n\n逐笔核对发票号码、金额和开票日期，标注重复项。",
                    "scripts/totals.py": "def total(amounts):\n    return sum(amounts)\n",
                },
            },
            {
                "name": "财务报表分析",
                "id": "report-analysis",
                "files": {
                    "SKILL.md": "# 财务报表分析\n\n按月汇总收支，列出主要差异和数据来源。"
                },
            },
            {
                "name": "费用分类",
                "id": "expense-classifier",
                "files": {
                    "SKILL.md": "# 费用分类\n\n按照费用类别归集报销条目，缺少依据的项目单独列示。"
                },
            },
        ],
        "servers": [
            {
                "name": "发票查询服务",
                "audience": "invoice-mcp",
                "endpoint": "mock://invoice-mcp",
                "tools": ["query", "list", "verify"],
                "helper": "enterprise",
            },
            {
                "name": "合同查询服务",
                "audience": "contract-mcp",
                "endpoint": "mock://contract-mcp",
                "tools": ["read", "search"],
                "helper": "enterprise",
            },
        ],
        "helpers": [
            {
                "id": "enterprise",
                "name": "企业身份换票",
                "filename": "exchange.py",
                "content": "# Local example. The simulator provides the identity client.\ndef exchange(identity, claim):\n    return identity.issue(claim)\n",
            }
        ],
    }
    admin("/draft", {"configuration": cfg, "revision": admin()["topic"]["revision"]})
    admin(
        "/publish",
        {"revision": admin()["topic"]["revision"], "enabled": True, "observe": False},
    )


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--kefu", action="store_true")
    demo = parser.parse_args().kefu
    if demo and os.environ.get("ORBIT_SANDBOX", "mock") != "mock":
        parser.error("--kefu uses the local mock engine")
    os.umask(0o077)
    home = Path(
        os.environ.get("ORBIT_PREVIEW_ROOT", Path.home() / ".orbit" / "preview")
    )
    home.mkdir(mode=0o700, parents=True, exist_ok=True)
    if home.stat().st_mode & 0o077 or home.is_symlink():
        raise RuntimeError("Choose a private preview directory (0700)")
    schema_file = home / "schema"
    token_file = home / "admin-token"
    fresh = not schema_file.exists()
    if fresh:
        support.SCHEMA = "orbit_preview_" + secrets.token_hex(8)
        support.sql("create schema " + support.SCHEMA)
        for script in (
            "001_orbit.sql",
            "002_lifecycle.sql",
            "003_guardrails.sql",
            "004_admin.sql",
            "006_execution.sql",
            "007_audit.sql",
            "local.sql",
        ):
            support.sql(Path("sql", script).read_text())
        schema_file.write_text(support.SCHEMA)
        token_file.write_text(support.ADMIN)
    schema = schema_file.read_text()
    if not re.fullmatch(r"orbit_preview_[0-9a-f]{16}", schema):
        raise RuntimeError("Invalid preview schema")
    if not fresh:
        support.SCHEMA = schema
        from migrate_audit import migrate

        migrate(home / "objects")
    token = token_file.read_text().strip()
    env = dict(
        os.environ,
        SPRING_PROFILES_ACTIVE="local",
        SERVER_ADDRESS="127.0.0.1",
        SERVER_PORT="18080",
        SPRING_DATASOURCE_HIKARI_SCHEMA=schema,
        ORBIT_DATABASE_URL=os.environ["ORBIT_DATABASE_URL"],
        ORBIT_KEFU="1" if demo else "0",
        ORBIT_MOCK_PORT="18082",
        ORBIT_MOCK_ROOT=str(home / "cloud"),
        ORBIT_OBJECT_ROOT=str(home / "objects"),
        ORBIT_URL=ORBIT,
        ORBIT_AGENT_URL=CLOUD,
        ORBIT_PLATFORM_URL=CLOUD,
        ORBIT_ADMIN_TOKEN=token,
        ORBIT_SERVICE_TOKEN=support.TOKEN,
        ORBIT_PLATFORM_TOKEN=support.PLATFORM,
        ORBIT_AGENT_TOKEN=support.INTERNAL,
        ORBIT_IDENTITY_TOKEN=support.IDENTITY,
    )
    processes = []
    try:
        for args, url in [
            (["python3", "local/cloud.py"], CLOUD + "/health"),
            (
                ["java", "-jar", "backend/target/orbit-0.0.1-SNAPSHOT.jar"],
                ORBIT + "/actuator/health",
            ),
        ]:
            processes.append(subprocess.Popen(args, env=env))
            support.wait_for(url, processes[-1])
        if fresh:
            seed(token)
        print(f"Orbit  {ORBIT}/admin/\n管理员令牌文件  {token_file}", flush=True)
        if demo:
            import kefu

            kefu.configure(ORBIT, token)
            kefu.serve(ORBIT)
        else:
            processes[-1].wait()
    except KeyboardInterrupt:
        pass
    finally:
        for process in reversed(processes):
            if process.poll() is None:
                process.terminate()
                process.wait(timeout=20)


if __name__ == "__main__":
    main()
