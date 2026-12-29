-- Retire the download index only. Preserve historical audits and immutable objects.
DO $$
BEGIN
  EXECUTE format('DROP TABLE IF EXISTS %I.orbit_artifact', current_schema());
END $$;
