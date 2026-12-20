-- Trips from the phone (src/trip.ts): a trip planned in the Ocean Live app or on the web page, picked up and started
-- by Driftwood in the car. Rows are keyed by the hashed account (maps.ts accountHash), never the raw account id.
-- At most the newest 5 per account, none older than 30 days (trimmed on every new trip and by the daily cleanup).
CREATE TABLE trips (
  account_key TEXT NOT NULL,                -- maps.ts accountHash(account id)
  id          TEXT NOT NULL,                -- 16 random bytes, base64url
  version     INTEGER NOT NULL,             -- goes up on every change (ETag "<id>.<version>")
  status      TEXT NOT NULL CHECK (status IN ('ready', 'picked_up', 'started', 'done', 'dismissed', 'replaced')),
  taken_by    TEXT,                         -- short device label from the car, e.g. "car"
  created     INTEGER NOT NULL,             -- ms
  updated     INTEGER NOT NULL,             -- ms
  data        TEXT NOT NULL,                -- trip JSON v1 (trip.ts validateTrip), at most 16 KB
  PRIMARY KEY (account_key, id)
);
CREATE INDEX trips_recent ON trips (account_key, updated DESC);
CREATE INDEX trips_updated ON trips (updated);
