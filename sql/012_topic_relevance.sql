-- A release without scope can only be restored as a draft for configuration.
ALTER TABLE orbit_release ADD COLUMN IF NOT EXISTS relevance_json text;

-- Pending user turns are session-local and never enter the agent history before admission.
ALTER TABLE orbit_session ADD COLUMN IF NOT EXISTS clarify_json text,
                          ADD COLUMN IF NOT EXISTS clarify_until bigint;
CREATE INDEX IF NOT EXISTS orbit_session_clarify_expiry ON orbit_session(clarify_until)
 WHERE clarify_until IS NOT NULL;
-- UTF-16 offset of the submitted turn in the assembled prompt, for idempotent retries.
ALTER TABLE orbit_run ADD COLUMN IF NOT EXISTS submitted_offset integer NOT NULL DEFAULT 0;
