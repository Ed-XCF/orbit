"""Exercise offline 006 → 007 backfill in a disposable PostgreSQL schema."""

import hashlib
import json
import tempfile
from pathlib import Path

from migrate_audit import migrate
from support import SCHEMA, sql


def verify(objects):
    def store(value):
        data = json.dumps(value).encode()
        key = hashlib.sha256(data).hexdigest()
        (objects / key).write_bytes(data)
        return key

    for file in (
        "001_orbit",
        "002_lifecycle",
        "003_guardrails",
        "004_admin",
        "006_execution",
        "009_mcp",
    ):
        sql(Path("sql", file + ".sql").read_text())
    sql("""insert into orbit_topic(topic_id,engine) values ('finance','DSH_AGENT');
    insert into orbit_rule(version,audiences,max_per_user) values(2,'invoice-mcp',7);
    update orbit_guard set active_version=2,mcp_revision=1;""")
    base = dict(
        session_id="s",
        topic_id="finance",
        user_id="alice",
        request_id="req",
        policy_version=1,
        guard_version=1,
        occurred="2026-10-01T01:02:03Z",
    )
    standalone = store(
        dict(base, audit_id=9, action="INPUT_BLOCKED", rule="CREDENTIAL")
    )
    packed = store(
        dict(
            run_id="r",
            events=[],
            audits=[
                dict(
                    base,
                    audit_id=10,
                    run_id="r",
                    action="EXECUTION_DENY_OBSERVED",
                    rule="MCP",
                    guard_version=2,
                )
            ],
        )
    )
    sql(f"""
    insert into orbit_session(session_id,topic_id,user_id,engine) values('s','finance','alice','DSH_AGENT');
    insert into orbit_run(run_id,session_id,request_id,request_key,input_text,policy_version,status,archive_id) values('r','s','req','k','test',1,'COMPLETED','{packed}');
    insert into orbit_audit_archive values(9,'req','s',null,'{standalone}','2026-10-01T01:02:03Z');
    insert into orbit_execution_observation values(null,2,'MCP','DENY',2);
    insert into orbit_audit(session_id,request_id,policy_version,action,rule) values('s','req',1,'INPUT_BLOCKED','GLOBAL');""")
    good = (objects / packed).read_bytes()
    (objects / packed).write_bytes(b"wrong")
    try:
        migrate(objects)
        raise AssertionError("corrupt pack accepted")
    except ValueError:
        assert sql("select count(*) from orbit_audit_archive") == "1"
    (objects / packed).write_bytes(good)
    sql("create table orbit_artifact (artifact_id text)")
    migrate(objects)
    migrate(objects)
    assert sql("select to_regclass(current_schema() || '.orbit_artifact') is null") == "t"
    assert sql("select max_per_user from orbit_capacity") == "7"
    assert sql("select to_regclass('orbit_rule') is null") == "t"
    assert sql(
        "select audit_id,action,outcome from orbit_audit order by audit_id"
    ).splitlines() == [
        "1|INPUT_CHECK|DENIED",
        "9|INPUT_CHECK|DENIED",
        "10|EXECUTION_CHECK|OBSERVED",
        "11|EXECUTION_SUMMARY|UNKNOWN",
    ]
    assert sql("select detail->>'hits' from orbit_audit where audit_id=11") == "1"
    assert (
        sql(
            "select to_regclass('orbit_audit_archive') is null and to_regclass('orbit_execution_observation') is null"
        )
        == "t"
    )
    sql("""update orbit_session set sandbox_id='box' where session_id='s';
    insert into orbit_binding(sandbox_id,session_id,state) values('box','s','UNKNOWN');
    insert into orbit_run(run_id,session_id,request_id,request_key,input_text,policy_version,status,sandbox_id) values('lost','s','original','lost','test',1,'RUNNING','box');
    call resolve_lost_run('lost','box',null,'confirmed','done')""")
    assert (
        sql(
            "select outcome from orbit_audit where request_id='original' and action='RUN_FINISH'"
        )
        == "FAILED"
    )
    print(
        "PASS: archive integrity, standalone and packed attribution, residual counts and rerun"
    )


if __name__ == "__main__":
    sql("create schema " + SCHEMA)
    try:
        with tempfile.TemporaryDirectory() as root:
            verify(Path(root))
    finally:
        sql("drop schema " + SCHEMA + " cascade")
