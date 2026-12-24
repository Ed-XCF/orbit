-- Upgrade only. Back up the legacy grants and stop old Orbit instances first.
DO $$
BEGIN
  EXECUTE format('DROP TABLE IF EXISTS %I.orbit_member', current_schema());
END $$;
