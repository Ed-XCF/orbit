BEGIN;

-- Each generation owns one capacity slot until the cloud confirms termination.
CREATE TABLE orbit_sandbox (
 sandbox_id text PRIMARY KEY,
 instance_id text UNIQUE,
 generation bigint NOT NULL CHECK (generation > 0),
 session_id text NOT NULL REFERENCES orbit_session,
 user_id text NOT NULL,
 topic_id text NOT NULL REFERENCES orbit_topic,
 config_version bigint NOT NULL,
 memory_version bigint NOT NULL,
 status text NOT NULL CHECK (status IN ('STARTING','RUNNING','STOPPING','UNKNOWN','STOPPED','FAILED')),
 stop_requested boolean NOT NULL DEFAULT false,
 startup_failed boolean NOT NULL DEFAULT false,
 history_restore_failed boolean NOT NULL DEFAULT false,
 absence_reference text,
 created_at timestamptz NOT NULL DEFAULT now(),
 ready_at timestamptz,
 sts_expires_at timestamptz,
 stopped_at timestamptz,
 UNIQUE (session_id, generation),
 CHECK ((stopped_at IS NOT NULL) = (status IN ('STOPPED','FAILED'))),
 CHECK (status <> 'RUNNING' OR (instance_id IS NOT NULL AND ready_at IS NOT NULL AND NOT stop_requested))
);
CREATE UNIQUE INDEX orbit_one_current_sandbox ON orbit_sandbox(session_id) WHERE stopped_at IS NULL;

-- Binding fields are immutable within a sandbox_id. Only ticket digests are persisted.
CREATE TABLE orbit_connection_ticket (
 digest text PRIMARY KEY,
 sandbox_id text NOT NULL REFERENCES orbit_sandbox,
 expires_at timestamptz NOT NULL
);
CREATE INDEX orbit_ticket_expiry ON orbit_connection_ticket(expires_at);
COMMIT;
