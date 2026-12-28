BEGIN;
LOCK TABLE orbit_audit, orbit_audit_archive, orbit_run, orbit_execution_observation IN ACCESS EXCLUSIVE MODE;
-- Existing installations must supply checked objects through local/migrate_audit.py.
CREATE TEMP TABLE legacy_objects (object_id text PRIMARY KEY, payload jsonb NOT NULL) ON COMMIT DROP;
-- IMPORT VERIFIED OBJECTS
DO $migration$
BEGIN
 IF EXISTS (SELECT FROM orbit_audit_archive a LEFT JOIN legacy_objects o USING(object_id)
            WHERE (payload->>'audit_id')::bigint IS DISTINCT FROM a.audit_id
            OR payload->>'request_id' IS DISTINCT FROM a.request_id
            OR payload->>'session_id' IS DISTINCT FROM a.session_id
            OR payload->>'run_id' IS DISTINCT FROM a.run_id)
 OR EXISTS (SELECT FROM orbit_run r LEFT JOIN legacy_objects o ON r.archive_id=o.object_id
            WHERE archive_id IS NOT NULL AND (payload->>'run_id' IS DISTINCT FROM r.run_id
            OR jsonb_typeof(payload->'audits') IS DISTINCT FROM 'array'))
 THEN RAISE EXCEPTION 'Missing or mismatched audit objects. Run local/migrate_audit.py offline'; END IF;
END $migration$;

CREATE TEMP TABLE legacy_entries ON COMMIT DROP AS
 SELECT payload AS item, a.run_id FROM orbit_audit_archive a JOIN legacy_objects USING(object_id)
 UNION ALL
 SELECT item,r.run_id FROM orbit_run r JOIN legacy_objects ON archive_id=object_id
 CROSS JOIN LATERAL jsonb_array_elements(payload->'audits') item;
DO $migration$
BEGIN
 IF EXISTS (SELECT FROM legacy_entries e LEFT JOIN orbit_session s ON s.session_id=item->>'session_id'
            LEFT JOIN orbit_run r ON r.run_id=e.run_id
            WHERE s.session_id IS NULL OR s.user_id IS DISTINCT FROM item->>'user_id'
            OR s.topic_id IS DISTINCT FROM item->>'topic_id'
            OR e.run_id IS DISTINCT FROM item->>'run_id'
            OR (e.run_id IS NOT NULL AND r.session_id IS DISTINCT FROM s.session_id))
 THEN RAISE EXCEPTION 'Audit attribution mismatch'; END IF;
END $migration$;
INSERT INTO orbit_audit(audit_id,request_id,session_id,run_id,policy_version,guard_version,action,rule,created_at)
 OVERRIDING SYSTEM VALUE
 SELECT (item->>'audit_id')::bigint,item->>'request_id',item->>'session_id',run_id,
 (item->>'policy_version')::bigint,(item->>'guard_version')::bigint,item->>'action',item->>'rule',
 (item->>'occurred')::timestamptz FROM legacy_entries;
SELECT setval(pg_get_serial_sequence('orbit_audit','audit_id'),coalesce(max(audit_id),1),count(*)>0) FROM orbit_audit;
DROP INDEX orbit_execution_denial;
DROP INDEX orbit_run_audits;
ALTER TABLE orbit_audit
 DROP CONSTRAINT orbit_audit_session_id_fkey, DROP CONSTRAINT orbit_audit_run_id_fkey,
 DROP CONSTRAINT orbit_audit_guard_version_fkey,
 ALTER rule DROP NOT NULL, ALTER rule DROP DEFAULT, ALTER session_id DROP NOT NULL, ALTER policy_version DROP NOT NULL, ALTER guard_version DROP NOT NULL,
 ALTER guard_version DROP DEFAULT,
 ADD topic_id text, ADD user_id text, ADD sandbox_id text, ADD source text, ADD actor text,
 ADD outcome text, ADD detail jsonb NOT NULL DEFAULT '{}', ADD occurred_at timestamptz;
UPDATE orbit_audit a SET topic_id=s.topic_id,user_id=s.user_id,occurred_at=a.created_at
 FROM orbit_session s WHERE s.session_id=a.session_id;
UPDATE orbit_audit a SET sandbox_id=r.sandbox_id,
 detail=CASE WHEN a.action LIKE 'EXECUTION%OBSERVED' THEN
 jsonb_build_object('mode','OBSERVE','expected',split_part(a.action,'_',2),'actual','ALLOW','scope',
 CASE WHEN a.policy_version<>r.policy_version AND a.guard_version=r.guard_version THEN 'TOPIC'
      WHEN a.guard_version<>r.guard_version AND a.policy_version=r.policy_version THEN 'GLOBAL'
      ELSE 'UNKNOWN' END)
 ELSE '{}'::jsonb END
 FROM orbit_run r WHERE r.run_id=a.run_id;
UPDATE orbit_audit SET
 source=CASE WHEN action IN ('EXECUTION_DENIED','EXECUTION_STOPPED') THEN 'SANDBOX' ELSE 'ORBIT' END,
 actor=CASE WHEN action IN ('EXECUTION_DENIED','EXECUTION_STOPPED') THEN 'AGENT'
            WHEN action='TICKET_ALLOWED' THEN 'IDENTITY' ELSE 'ORBIT' END,
 outcome=CASE WHEN action LIKE '%OBSERVED' THEN 'OBSERVED' WHEN action LIKE '%REDACTED' THEN 'REDACTED'
              WHEN action='TICKET_ALLOWED' THEN 'ALLOWED'
              WHEN action ~ '_(BLOCKED|DENIED|STOPPED)$' THEN 'DENIED' ELSE 'UNKNOWN' END,
 detail=detail||jsonb_build_object('legacy',action),
 rule=CASE WHEN action='TICKET_ALLOWED' THEN NULL ELSE rule END,
 action=CASE WHEN action LIKE 'OUTPUT_RECHECK%' THEN 'OUTPUT_RECHECK'
             WHEN action='TICKET_ALLOWED' THEN 'TICKET_VERIFY'
             ELSE split_part(action,'_',1)||'_CHECK' END;
ALTER TABLE orbit_audit ALTER outcome SET NOT NULL, ALTER occurred_at SET NOT NULL;
-- Keep the internal sequence private. Public cursors refer to an opaque event identifier.
UPDATE orbit_audit SET detail=detail||jsonb_build_object('event_id','evt_'||replace(gen_random_uuid()::text,'-',''));
CREATE UNIQUE INDEX audit_event_id ON orbit_audit((detail->>'event_id'));
CREATE FUNCTION audit_identity() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 NEW.detail=NEW.detail||jsonb_build_object('event_id','evt_'||replace(gen_random_uuid()::text,'-',''));
 RETURN NEW;
END $$;
CREATE TRIGGER assign_audit_id BEFORE INSERT ON orbit_audit FOR EACH ROW EXECUTE FUNCTION audit_identity();
CREATE INDEX audit_subrequests ON orbit_audit((detail->>'subrequest_id')) WHERE detail->>'subrequest_id' IS NOT NULL;
CREATE INDEX audit_requests ON orbit_audit(request_id,audit_id);
CREATE INDEX audit_runs ON orbit_audit(run_id,audit_id);
CREATE INDEX audit_sessions ON orbit_audit(session_id,audit_id);
CREATE INDEX audit_topics ON orbit_audit(topic_id,occurred_at);
CREATE INDEX audit_users ON orbit_audit(user_id,occurred_at);
CREATE INDEX audit_time ON orbit_audit(occurred_at DESC,audit_id DESC);
-- Preserve only unmatched counts. These are migration facts, never invented run evidence.
WITH remaining AS (
 SELECT h.*,h.hits-(SELECT count(DISTINCT a.run_id) FROM orbit_audit a
 WHERE a.action='EXECUTION_CHECK' AND a.outcome='OBSERVED' AND a.rule=h.rule AND a.detail->>'expected'=h.action
 AND ((h.topic_id IS NULL AND a.detail->>'scope'='GLOBAL' AND a.guard_version=h.version)
 OR (a.topic_id=h.topic_id AND a.detail->>'scope'='TOPIC' AND a.policy_version=h.version))) AS n
 FROM orbit_execution_observation h)
INSERT INTO orbit_audit(request_id,topic_id,policy_version,guard_version,action,outcome,rule,detail,occurred_at)
 SELECT 'migration-007',topic_id,CASE WHEN topic_id IS NOT NULL THEN version END,
 CASE WHEN topic_id IS NULL THEN version END,'EXECUTION_SUMMARY','UNKNOWN',rule,
 jsonb_build_object('scope',CASE WHEN topic_id IS NULL THEN 'GLOBAL' ELSE 'TOPIC' END,
 'expected',action,'hits',n),now() FROM remaining WHERE n>0;
DROP TABLE orbit_audit_archive, orbit_execution_observation;
-- The DBA recovery procedure bypasses the Java event publisher.
CREATE FUNCTION audit_resolution() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 INSERT INTO orbit_audit(request_id,topic_id,user_id,session_id,run_id,sandbox_id,
    policy_version,guard_version,source,actor,action,outcome,detail,occurred_at)
 SELECT r.request_id,s.topic_id,s.user_id,s.session_id,r.run_id,r.sandbox_id,
    r.policy_version,r.guard_version,'ORBIT','ADMIN',v.action,v.outcome,
    '{"phase":"MANUAL","status":"FAILED"}',NEW.reviewed_at
 FROM orbit_run r JOIN orbit_session s USING(session_id)
 CROSS JOIN (VALUES ('RUN_RECOVER','SUCCESS'),('SANDBOX_DESTROY','SUCCESS'),('RUN_FINISH','FAILED')) v(action,outcome)
 WHERE r.run_id=NEW.run_id;
 RETURN NEW;
END $$;
CREATE TRIGGER record_resolution AFTER INSERT ON orbit_resolution
 FOR EACH ROW EXECUTE FUNCTION audit_resolution();
COMMIT;
