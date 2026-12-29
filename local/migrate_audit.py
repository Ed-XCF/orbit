"""Offline upgrade. Verify both immutable object formats before changing PostgreSQL."""

import hashlib
import json
import re
import sys
from pathlib import Path

import support


def migrate(objects):
    migrate_policies(objects)
    support.sql(Path("sql/012_topic_relevance.sql").read_text())
    support.sql(Path("sql/011_disable_file_export.sql").read_text())


def migrate_policies(objects):
    if (
        support.sql("select to_regclass(current_schema() || '.orbit_mcp') is not null")
        == "t"
    ):
        return
    migrate_audit(objects)
    support.sql(Path("sql/008_enforced_policies.sql").read_text())
    support.sql(Path("sql/009_mcp.sql").read_text())
    if support.sql("select mcp_revision from orbit_guard") == "0":
        migrate_mcp(objects)
    support.sql(Path("sql/010_topic_guardrails.sql").read_text())


def migrate_mcp(objects):
    servers, helpers = {}, {}
    keys = support.sql("""select distinct resources_id from orbit_release r join orbit_topic t
        on t.topic_id=r.topic_id and t.policy_version=r.version where resources_id is not null""")
    for key in keys.splitlines():
        if not re.fullmatch("[a-f0-9]{64}", key):
            raise ValueError("Invalid resource key")
        data = (objects / key).read_bytes()
        if hashlib.sha256(data).hexdigest() != key:
            raise ValueError("Resource digest mismatch")
        resources = json.loads(data)
        for item in resources["helpers"]:
            if helpers.setdefault(item["id"], item) != item:
                raise ValueError("Conflicting global helper: " + item["id"])
        for item in resources["servers"]:
            previous = servers.setdefault(item["audience"], item)
            if any(previous[k] != item[k] for k in ("endpoint", "helper")):
                raise ValueError("Conflicting MCP binding: " + item["audience"])
            previous["tools"] = list(dict.fromkeys(previous["tools"] + item["tools"]))
    catalog = (
        json.dumps(
            {
                "skills": [],
                "servers": list(servers.values()),
                "helpers": list(helpers.values()),
            }
        )
        .encode()
        .hex()
    )
    support.sql(
        f"update orbit_guard set mcp_revision=1,mcp_catalog=convert_from(decode('{catalog}','hex'),'UTF8') where mcp_revision=0"
    )


def migrate_audit(objects):
    if (
        support.sql(
            "select exists(select from information_schema.columns where table_schema=current_schema() and table_name='orbit_audit' and column_name='outcome')"
        )
        == "t"
    ):
        return
    support.sql(Path("sql/006_execution.sql").read_text())
    keys = support.sql(
        "select object_id from orbit_audit_archive union select archive_id from orbit_run where archive_id is not null"
    )
    inserts = []
    for key in keys.splitlines():
        if not re.fullmatch("[a-f0-9]{64}", key):
            raise ValueError("Invalid archive key")
        data = (objects / key).read_bytes()
        if hashlib.sha256(data).hexdigest() != key:
            raise ValueError("Archive digest mismatch")
        record = json.loads(data)
        record.pop("events", None)
        value = json.dumps(record).encode().hex()
        inserts.append(
            f"insert into legacy_objects values ('{key}',convert_from(decode('{value}','hex'),'UTF8')::jsonb);"
        )
    sql = Path("sql/007_audit.sql").read_text()
    support.sql(sql.replace("-- IMPORT VERIFIED OBJECTS", "\n".join(inserts)))


if __name__ == "__main__":
    if not re.fullmatch("[a-z_][a-z_0-9]*", sys.argv[1]):
        raise ValueError("Invalid schema")
    support.SCHEMA = sys.argv[1]
    migrate(Path(sys.argv[2]))
