-- The registry is edited independently of the effective allow-list.
ALTER TABLE orbit_guard
 ADD COLUMN IF NOT EXISTS mcp_revision bigint NOT NULL DEFAULT 0,
 ADD COLUMN IF NOT EXISTS mcp_catalog text NOT NULL DEFAULT '{"skills":[],"servers":[],"helpers":[]}';
