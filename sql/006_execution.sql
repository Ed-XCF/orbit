BEGIN;
-- NULL preserves inherited topic limits and the original global defaults.
ALTER TABLE orbit_rule ADD COLUMN IF NOT EXISTS execution_json text;
ALTER TABLE orbit_release ADD COLUMN IF NOT EXISTS execution_json text;
-- Only aggregated counts survive here after detailed run audits move to object storage.
-- NULL topic_id identifies a global candidate.
CREATE TABLE IF NOT EXISTS orbit_execution_observation (
  topic_id text REFERENCES orbit_topic,
  version bigint NOT NULL CHECK (version > 0),
  rule text NOT NULL,
  action text NOT NULL CHECK (action IN ('DENY', 'STOP')),
  hits bigint NOT NULL DEFAULT 1 CHECK (hits > 0),
  UNIQUE NULLS NOT DISTINCT (topic_id, version, rule, action)
);
COMMIT;
