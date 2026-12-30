BEGIN;
ALTER TABLE orbit_release ADD COLUMN model text;
ALTER TABLE orbit_session ADD COLUMN model text;
COMMIT;
