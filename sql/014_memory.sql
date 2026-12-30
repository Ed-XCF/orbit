-- Existing source_run values remain valid. New identities are immutable task directories
-- (including topic, owner, session, generation and task), independent of the old run table.
ALTER TABLE orbit_memory DROP CONSTRAINT IF EXISTS orbit_memory_source_run_fkey;
