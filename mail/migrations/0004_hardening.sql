-- Sessions end when MAIL_PIN changes, copies of automatic emails expire, and news can be retried safely.

-- SHA-256 of the PIN together with the session's own token (src/auth.ts). A session from before this migration has
-- none and has to sign in again once.
ALTER TABLE sessions ADD COLUMN pin_hash TEXT;

-- When a stored message is deleted for good, in ms: only copies of emails other Workers sent (src/notify.ts).
ALTER TABLE messages ADD COLUMN expires_at INTEGER;
CREATE INDEX messages_by_expiry ON messages (expires_at) WHERE expires_at IS NOT NULL;

-- One key per composed news email, made by the page, so pressing Send again never queues a second campaign.
ALTER TABLE list_campaigns ADD COLUMN client_key TEXT;
CREATE UNIQUE INDEX list_campaigns_by_client_key ON list_campaigns (client_key) WHERE client_key IS NOT NULL;

-- The chunk a queued delivery was last sent with, so a retry goes to exactly the same people under the same key.
ALTER TABLE list_deliveries ADD COLUMN batch TEXT;
