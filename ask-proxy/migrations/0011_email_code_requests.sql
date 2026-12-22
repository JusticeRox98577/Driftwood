-- Sign-in codes know the device that asked for them (src/auth.ts, emailVerify): /auth/email/start answers with a random
-- request ID, and only tries that send it back use up the code's own 5 tries (attempts). Everyone else's tries are
-- counted in `strangers`, so a stranger who types an owner's address can't use up the owner's code.
ALTER TABLE email_codes ADD COLUMN request_hash TEXT;                 -- SHA-256 of the request ID
ALTER TABLE email_codes ADD COLUMN strangers INTEGER NOT NULL DEFAULT 0;
