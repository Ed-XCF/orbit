BEGIN;
-- Keep existing snapshot identifiers unchanged. The relational columns store enum names.
UPDATE orbit_topic SET engine=upper(replace(engine,'-','_')) WHERE engine IN ('dsh-agent','simulator');
UPDATE orbit_session SET engine=upper(replace(engine,'-','_')) WHERE engine IN ('dsh-agent','simulator');
CREATE TABLE orbit_rule (
 version bigint PRIMARY KEY CHECK (version>0),
 deny_input text NOT NULL DEFAULT '',
 deny_output text NOT NULL DEFAULT '',
 audiences text NOT NULL CHECK(audiences ~ '^[a-z0-9_-]+(,[a-z0-9_-]+)*$'),
 max_active integer NOT NULL DEFAULT 32 CHECK (max_active>0),
 max_per_user integer NOT NULL DEFAULT 4 CHECK (max_per_user>0),
 max_per_topic integer NOT NULL DEFAULT 32 CHECK (max_per_topic>0),
 max_bytes bigint NOT NULL DEFAULT 8388608 CHECK (max_bytes BETWEEN 1 AND 8388608)
);
-- No external targets are permitted until the enterprise publishes its own policy.
INSERT INTO orbit_rule(version,audiences) VALUES(1,'disabled');
CREATE TABLE orbit_guard (
 id integer PRIMARY KEY CHECK(id=1),
 active_version bigint NOT NULL REFERENCES orbit_rule,
 observe_version bigint REFERENCES orbit_rule,
 available boolean NOT NULL DEFAULT true,
 CHECK(active_version IS DISTINCT FROM observe_version)
);
INSERT INTO orbit_guard(id,active_version) VALUES(1,1);
ALTER TABLE orbit_topic ADD COLUMN observe_version bigint;
ALTER TABLE orbit_member ADD COLUMN enabled boolean NOT NULL DEFAULT true;
ALTER TABLE orbit_release
 ADD COLUMN max_active integer NOT NULL DEFAULT 32 CHECK(max_active>0),
 ADD COLUMN max_bytes bigint NOT NULL DEFAULT 8388608 CHECK(max_bytes BETWEEN 1 AND 8388608);
ALTER TABLE orbit_run ADD COLUMN guard_version bigint NOT NULL DEFAULT 1 REFERENCES orbit_rule;
ALTER TABLE orbit_session ADD COLUMN guard_version bigint REFERENCES orbit_rule;
ALTER TABLE orbit_audit ADD COLUMN guard_version bigint NOT NULL DEFAULT 1 REFERENCES orbit_rule;
ALTER TABLE orbit_binding ADD COLUMN policy_version bigint,
 ADD COLUMN guard_version bigint REFERENCES orbit_rule, ADD COLUMN image text;
ALTER TABLE orbit_run ADD COLUMN issue text CHECK (issue IN
 ('EVENT_GAP','EXECUTION_UNKNOWN','SANDBOX_UNAVAILABLE','STORAGE_FAILURE','GUARD_UNAVAILABLE','COMMIT_FAILED')),
 ADD COLUMN issue_since timestamptz, ADD COLUMN missing_from bigint CHECK(missing_from>0),
 ADD COLUMN expected_last bigint CHECK(expected_last>0);
ALTER TABLE orbit_audit ADD COLUMN audit_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 ADD COLUMN rule text NOT NULL DEFAULT 'LEGACY';
CREATE INDEX orbit_run_audits ON orbit_audit(run_id,created_at);
CREATE UNIQUE INDEX orbit_execution_denial ON orbit_audit(run_id) WHERE action='EXECUTION_DENIED';
CREATE TABLE orbit_audit_archive (
 audit_id bigint PRIMARY KEY, request_id text NOT NULL, session_id text NOT NULL REFERENCES orbit_session,
 run_id text REFERENCES orbit_run, object_id text NOT NULL, created_at timestamptz NOT NULL
);
CREATE INDEX orbit_audit_requests ON orbit_audit_archive(request_id);
CREATE TABLE orbit_artifact (
 run_id text NOT NULL REFERENCES orbit_run, artifact_id text NOT NULL, path text NOT NULL,
 delivery text NOT NULL CHECK(delivery IN ('AVAILABLE','REDACTED','BLOCKED')),
 PRIMARY KEY(run_id,artifact_id), UNIQUE(run_id,path)
);
COMMIT;
