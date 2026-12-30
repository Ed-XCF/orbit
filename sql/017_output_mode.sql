BEGIN;
ALTER TABLE orbit_release
  ADD COLUMN output_mode text NOT NULL DEFAULT 'ENFORCE'
  CHECK (output_mode IN ('ENFORCE', 'AUDIT', 'OFF'));
COMMIT;
