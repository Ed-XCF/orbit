BEGIN;
-- Keep the effective capacity and registry. Existing audit events retain their original metadata.
ALTER TABLE orbit_capacity
 ADD COLUMN max_active integer NOT NULL DEFAULT 32 CHECK(max_active>0),
 ADD COLUMN max_per_user integer NOT NULL DEFAULT 4 CHECK(max_per_user>0),
 ADD COLUMN max_per_topic integer NOT NULL DEFAULT 32 CHECK(max_per_topic>0),
 ADD COLUMN revision bigint NOT NULL DEFAULT 0;
UPDATE orbit_capacity SET max_active=r.max_active,max_per_user=r.max_per_user,max_per_topic=r.max_per_topic
 FROM orbit_rule r JOIN orbit_guard g ON g.active_version=r.version;
ALTER TABLE orbit_guard DROP COLUMN active_version, DROP COLUMN available;
ALTER TABLE orbit_guard RENAME TO orbit_mcp;
ALTER TABLE orbit_run DROP COLUMN guard_version;
ALTER TABLE orbit_session DROP COLUMN guard_version;
ALTER TABLE orbit_binding DROP COLUMN guard_version;
DROP TABLE orbit_rule;
CREATE OR REPLACE FUNCTION audit_resolution() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 INSERT INTO orbit_audit(request_id,topic_id,user_id,session_id,run_id,sandbox_id,
    policy_version,source,actor,action,outcome,detail,occurred_at)
 SELECT r.request_id,s.topic_id,s.user_id,s.session_id,r.run_id,r.sandbox_id,
    r.policy_version,'ORBIT','ADMIN',v.action,v.outcome,
    '{"phase":"MANUAL","status":"FAILED"}',NEW.reviewed_at
 FROM orbit_run r JOIN orbit_session s USING(session_id)
 CROSS JOIN (VALUES ('RUN_RECOVER','SUCCESS'),('SANDBOX_DESTROY','SUCCESS'),('RUN_FINISH','FAILED')) v(action,outcome)
 WHERE r.run_id=NEW.run_id;
 RETURN NEW;
END $$;
COMMIT;
