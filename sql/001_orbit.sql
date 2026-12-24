BEGIN;
CREATE TABLE orbit_topic (
 topic_id text PRIMARY KEY, engine text NOT NULL, policy_version bigint NOT NULL DEFAULT 1,
 enabled boolean NOT NULL DEFAULT true, block_output boolean NOT NULL DEFAULT false
);
CREATE TABLE orbit_member (
 topic_id text REFERENCES orbit_topic, user_id text, PRIMARY KEY(topic_id,user_id)
);
CREATE TABLE orbit_session (
 session_id text PRIMARY KEY, topic_id text NOT NULL REFERENCES orbit_topic,
 user_id text NOT NULL, engine text NOT NULL, sandbox_id text UNIQUE,
 snapshot_id text, blocked_reason text, created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE orbit_run (
 run_id text PRIMARY KEY, session_id text NOT NULL REFERENCES orbit_session,
 request_id text NOT NULL, delivery text NOT NULL DEFAULT 'PENDING' CHECK(delivery IN ('PENDING','REDACTED','BLOCKED','AVAILABLE','NONE')),
 request_key text NOT NULL, input_text text NOT NULL, policy_version bigint NOT NULL,
 status text NOT NULL CHECK(status IN ('QUEUED','PREPARING','RUNNING','CANCELLING','SAVING','COMPLETED','CANCELLED','FAILED')),
 sandbox_id text, dispatched boolean NOT NULL DEFAULT false,
 engine_result text CHECK(engine_result IN ('COMPLETED','CANCELLED','FAILED')),
 internal_cursor bigint NOT NULL DEFAULT 0, snapshot_id text,
 created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(session_id,request_key)
);
CREATE UNIQUE INDEX one_active_run ON orbit_run(session_id)
 WHERE status NOT IN ('COMPLETED','CANCELLED','FAILED');
CREATE TABLE orbit_event (
 run_id text REFERENCES orbit_run, sequence bigint CHECK(sequence>0),
 kind text NOT NULL, content text, PRIMARY KEY(run_id,sequence)
);
CREATE UNIQUE INDEX one_final_event ON orbit_event(run_id)
 WHERE kind IN ('RUN_COMPLETED','RUN_CANCELLED','RUN_FAILED');
CREATE TABLE orbit_audit (
 request_id text NOT NULL, session_id text NOT NULL REFERENCES orbit_session,
 run_id text REFERENCES orbit_run, policy_version bigint NOT NULL, action text NOT NULL,
 created_at timestamptz NOT NULL DEFAULT now()
);
COMMIT;
