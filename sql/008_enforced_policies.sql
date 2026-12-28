-- Preserve historical configuration for inspection and copying to a new draft.
-- Never activate an old trial by changing the meaning of its version number.
BEGIN;
DO $$
BEGIN
 IF EXISTS (SELECT FROM information_schema.columns WHERE table_schema=current_schema()
            AND table_name='orbit_release' AND column_name='observe') THEN
   ALTER TABLE orbit_release RENAME COLUMN observe TO draft_only;
   ALTER TABLE orbit_topic DROP COLUMN observe_version;
   ALTER TABLE orbit_guard DROP COLUMN observe_version;
 END IF;
END $$;
COMMIT;
