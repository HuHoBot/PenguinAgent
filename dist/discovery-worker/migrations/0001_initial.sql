-- Apply with `wrangler d1 migrations apply <database_name> --remote`.
-- Only the admin can create pending rows; public requests never write to nodes.
CREATE TABLE IF NOT EXISTS nodes (
  id TEXT PRIMARY KEY NOT NULL CHECK (length(id) = 36),
  base_url TEXT NOT NULL UNIQUE,
  status TEXT NOT NULL CHECK (status IN ('pending', 'approved', 'revoked')),
  created_at INTEGER NOT NULL,
  approved_at INTEGER,
  revoked_at INTEGER,
  verification_note TEXT,
  CHECK (length(base_url) <= 261),
  CHECK (verification_note IS NULL OR length(verification_note) <= 512),
  CHECK (status != 'approved' OR (approved_at IS NOT NULL AND verification_note IS NOT NULL)),
  CHECK (status != 'revoked' OR revoked_at IS NOT NULL)
);
CREATE INDEX IF NOT EXISTS nodes_status_approval ON nodes (status, approved_at DESC, id);
CREATE INDEX IF NOT EXISTS nodes_status_creation ON nodes (status, created_at DESC, id);

-- SHA-256 of the Cloudflare-supplied client IP, never the original address.
-- One row per IP/route class; stale rows are removed at a fixed maximum per request.
CREATE TABLE IF NOT EXISTS rate_limits (
  key TEXT PRIMARY KEY NOT NULL,
  window_id INTEGER NOT NULL,
  hits INTEGER NOT NULL CHECK (hits >= 1)
);
CREATE INDEX IF NOT EXISTS rate_limits_expiration ON rate_limits (window_id, key);
