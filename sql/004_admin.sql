BEGIN;
-- The draft points to an immutable object. Its revision protects concurrent editors.
ALTER TABLE orbit_topic
 ADD COLUMN revision bigint NOT NULL DEFAULT 0 CHECK(revision >= 0),
 ADD COLUMN draft_id text,
 ADD COLUMN draft_name text,
 ADD COLUMN draft_description text,
 ADD CONSTRAINT orbit_draft_complete CHECK(
   num_nonnulls(draft_id,draft_name,draft_description) IN (0,3));
ALTER TABLE orbit_release
 ADD COLUMN display_name text,
 ADD COLUMN description text NOT NULL DEFAULT '',
 ADD COLUMN resources_id text,
 ADD COLUMN mcp_grants text,
 ADD COLUMN created_at timestamptz;
COMMIT;
