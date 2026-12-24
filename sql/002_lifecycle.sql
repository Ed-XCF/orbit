BEGIN;
ALTER TABLE orbit_session ADD COLUMN last_used timestamptz NOT NULL DEFAULT now(),
 ADD COLUMN binding_version bigint, ADD COLUMN memory_version bigint,
 ADD COLUMN agent_session_id text;
ALTER TABLE orbit_run ADD COLUMN archive_id text, ADD COLUMN memory_processed boolean NOT NULL DEFAULT false;
CREATE TABLE orbit_release (
 topic_id text REFERENCES orbit_topic, version bigint CHECK(version>0),
 image text NOT NULL, skills text NOT NULL, audience text NOT NULL,
 deny_input text NOT NULL DEFAULT '', deny_output text NOT NULL DEFAULT '',
 observe boolean NOT NULL DEFAULT false, PRIMARY KEY(topic_id,version)
);
CREATE TABLE orbit_memory (
 version bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 topic_id text NOT NULL REFERENCES orbit_topic, user_id text NOT NULL,
 source_run text NOT NULL UNIQUE REFERENCES orbit_run, preference text NOT NULL
);
CREATE INDEX latest_memory ON orbit_memory(topic_id,user_id,version DESC);
CREATE INDEX idle_session ON orbit_session(last_used) WHERE sandbox_id IS NOT NULL;
CREATE INDEX pending_archive ON orbit_run(updated_at) WHERE archive_id IS NULL;
CREATE TABLE orbit_binding (
 sandbox_id text PRIMARY KEY, session_id text NOT NULL REFERENCES orbit_session,
 created_at timestamptz NOT NULL DEFAULT now(), terminated_at timestamptz,
 state text NOT NULL CHECK(state IN ('CREATING','READY','UNKNOWN','RELEASING','TERMINATED'))
);
CREATE UNIQUE INDEX one_live_binding ON orbit_binding(session_id) WHERE terminated_at IS NULL;
CREATE TABLE orbit_capacity (id integer PRIMARY KEY CHECK(id=1));
INSERT INTO orbit_capacity VALUES(1);
CREATE TABLE orbit_checkpoint (
 run_id text PRIMARY KEY REFERENCES orbit_run, object_id text NOT NULL,
 saved_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE orbit_resolution (
 run_id text PRIMARY KEY REFERENCES orbit_run, sandbox_id text NOT NULL REFERENCES orbit_binding,
 previous_snapshot text, missing_from bigint CHECK(missing_from > 0),
 termination_evidence text NOT NULL CHECK(length(trim(termination_evidence)) > 0),
 business_outcome text NOT NULL CHECK(length(trim(business_outcome)) > 0),
 reviewed_by text NOT NULL DEFAULT session_user, reviewed_at timestamptz NOT NULL DEFAULT now()
);

-- DBA only. External termination and business effects must be verified independently first.
CREATE PROCEDURE resolve_lost_run(target text, box text, missing bigint, evidence text, outcome text)
LANGUAGE plpgsql AS $$
DECLARE
 s orbit_session%ROWTYPE;
 r orbit_run%ROWTYPE;
BEGIN
 SELECT * INTO STRICT s FROM orbit_session WHERE sandbox_id=box FOR UPDATE;
 SELECT * INTO STRICT r FROM orbit_run WHERE run_id=target AND session_id=s.session_id
   AND sandbox_id=box AND status IN ('PREPARING','RUNNING','CANCELLING','SAVING') FOR UPDATE;
 UPDATE orbit_binding SET state='TERMINATED',terminated_at=now()
   WHERE sandbox_id=box AND state='UNKNOWN' AND session_id=s.session_id;
 IF NOT FOUND THEN RAISE EXCEPTION 'Expected unknown binding'; END IF;
 INSERT INTO orbit_resolution(run_id,sandbox_id,previous_snapshot,missing_from,termination_evidence,business_outcome)
 VALUES(target,box,s.snapshot_id,missing,evidence,outcome);
 UPDATE orbit_session SET sandbox_id=null,agent_session_id=null,binding_version=null,memory_version=null
   WHERE session_id=s.session_id;
 UPDATE orbit_run SET status='FAILED',delivery='NONE',updated_at=now() WHERE run_id=target;
 INSERT INTO orbit_event(run_id,sequence,kind,content)
 SELECT target,coalesce(max(sequence),0)+1,'RUN_FAILED',
   CASE WHEN s.snapshot_id IS NULL THEN '无可用快照' ELSE '可恢复至上次提交的快照' END
 FROM orbit_event WHERE run_id=target;
END $$;
REVOKE ALL ON PROCEDURE resolve_lost_run(text,text,bigint,text,text) FROM PUBLIC;
COMMIT;
