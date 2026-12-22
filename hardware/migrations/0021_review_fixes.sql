-- Fixes from the December 2026 review (src/preorders.ts, shop.ts, dev.ts, releases.ts).

-- Reservation links: a new link only replaces the one that was opened last once it is opened itself, so someone who
-- asks for a link to another person's address can't switch off the one that person uses. A link that was never opened
-- is replaced at once. token_opened: the newest link was opened (links made before this column count as opened).
ALTER TABLE preorders ADD COLUMN prev_token_hash TEXT;
ALTER TABLE preorders ADD COLUMN token_opened INTEGER NOT NULL DEFAULT 1;
CREATE INDEX preorders_prev_token ON preorders (prev_token_hash) WHERE prev_token_hash IS NOT NULL;

-- A cancellation that still has work to do, so a request that dies half way is finished by a retry or the daily
-- job: refund_due is the deposit still to give back through Stripe (US cents), cancel_from the status it was
-- cancelled from while the admin hasn't been told yet ('' once told). refund_tries: refunds Stripe refused, part
-- of the next one's idempotency key (Stripe answers a repeated key with the stored refusal).
ALTER TABLE preorders ADD COLUMN refund_due INTEGER NOT NULL DEFAULT 0;
ALTER TABLE preorders ADD COLUMN cancel_from TEXT NOT NULL DEFAULT '';
ALTER TABLE preorders ADD COLUMN refund_tries INTEGER NOT NULL DEFAULT 0;

-- A payment after a cancellation: when its refund was done (a claim without it is finished by the next event or the
-- daily job), and how often Stripe refused it. Rows from before this column count as done.
ALTER TABLE late_refunds ADD COLUMN refunded_at INTEGER;
ALTER TABLE late_refunds ADD COLUMN tries INTEGER NOT NULL DEFAULT 0;
UPDATE late_refunds SET refunded_at = at;

-- Payments that must never count again: 'used' belonged to a reservation that has started over since, 'failed'
-- is a bank payment that bounced. Kept for good: Stripe keeps answering for old Checkout pages.
CREATE TABLE spent_payments (
  pi TEXT PRIMARY KEY,
  reservation INTEGER NOT NULL,
  why TEXT NOT NULL,
  at INTEGER NOT NULL
) WITHOUT ROWID;
-- bank payments that bounced before this table was there: still stored as their reservation's payment until now
INSERT OR IGNORE INTO spent_payments (pi, reservation, why, at)
  SELECT CASE status WHEN 'deposit_requested' THEN deposit_pi ELSE balance_pi END, id, 'failed', CAST(strftime('%s', 'now') AS INTEGER) * 1000
  FROM preorders WHERE pay_state = 'failed' AND CASE status WHEN 'deposit_requested' THEN deposit_pi WHEN 'balance_requested' THEN balance_pi END IS NOT NULL;
UPDATE preorders SET deposit_pi = NULL WHERE pay_state = 'failed' AND status = 'deposit_requested';
UPDATE preorders SET balance_pi = NULL WHERE pay_state = 'failed' AND status = 'balance_requested';

-- A paid reservation that starts over (reserved or confirmed again after a cancellation): its old payment and
-- signature record, kept for the books. The old row itself is reused for the new reservation.
CREATE TABLE preorder_history (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  reservation INTEGER NOT NULL,
  product TEXT NOT NULL,
  email TEXT NOT NULL,
  name TEXT NOT NULL,
  status TEXT NOT NULL,
  price_cents INTEGER NOT NULL,
  deposit_cents INTEGER NOT NULL,
  warranty_cents INTEGER NOT NULL,
  refunded_cents INTEGER NOT NULL,
  deposit_pi TEXT,
  balance_pi TEXT,
  paid_at INTEGER,
  balance_paid_at INTEGER,
  cancelled_at INTEGER,
  sig_name TEXT NOT NULL,
  sig_png BLOB,
  sig_at INTEGER,
  sig_version TEXT NOT NULL,
  archived_at INTEGER NOT NULL
);

-- Parts shop: which emails about a paid order went out (1 the buyer's receipt, 2 the owner's notice; orders from
-- before this column count as both), so a repeated webhook or the daily job can send what an earlier one didn't.
ALTER TABLE shop_orders ADD COLUMN notified INTEGER NOT NULL DEFAULT 0;
UPDATE shop_orders SET notified = 3 WHERE status IN ('paid', 'shipped');
-- The daily job used to cancel an old checkout without asking Stripe how it ended, and cancelled ones are now deleted
-- after 30 days. So every one goes back to pending once: the job asks Stripe and settles it (paid, refunded or expired).
UPDATE shop_orders SET status = 'pending' WHERE status = 'cancelled' AND payment_intent IS NULL AND stripe_session IS NOT NULL;

-- Developer certificates: the start count the newest lease sent for each runs to, so forged check-ins can't walk a
-- lease forward and a lost answer gets the same lease again.
ALTER TABLE dev_certs ADD COLUMN issued_until INTEGER NOT NULL DEFAULT 0;
UPDATE dev_certs SET issued_until = COALESCE(
  (SELECT MAX(k.dev_starts) FROM dev_checkins k WHERE k.serial = dev_certs.serial AND k.token LIKE '%renew') + lease, 0);

-- Dev channel builds: their file is fetched by a random number (sent only to boards marked dev TX), not by their id,
-- which anyone can count through.
ALTER TABLE releases ADD COLUMN file_id INTEGER;
UPDATE releases SET file_id = 2147483648 + abs(random() % 2147483648) WHERE channel = 'dev';
CREATE INDEX releases_file_id ON releases (file_id) WHERE file_id IS NOT NULL;
