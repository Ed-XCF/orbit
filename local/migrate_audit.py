"""Offline upgrade. Verify both immutable object formats before changing PostgreSQL."""

import hashlib
import json
import re
import sys
from pathlib import Path

import support


def migrate(objects):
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
