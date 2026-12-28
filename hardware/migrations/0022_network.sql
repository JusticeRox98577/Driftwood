-- The Ocean network (src/network.ts): how public fast chargers worked for other Oceans.
-- `who` is made in the car from a random secret and the charger's own ID, so it is another one at every charger: rows of
-- one car can't be joined. Only the day is kept, never the time; no account, no car, no network address.
CREATE TABLE net_charges (
  charger TEXT NOT NULL,          -- "node/123", "way/123", "relation/123" or "ocm/456"
  who     TEXT NOT NULL,          -- 32 hex
  day     INTEGER NOT NULL,       -- days since 1970, UTC
  worked  INTEGER NOT NULL,       -- 1 it charged, 0 it didn't
  peak_kw INTEGER,                -- the most it gave, kW
  kwh     INTEGER,
  minutes INTEGER,
  PRIMARY KEY (charger, who, day)
);
CREATE INDEX net_charges_day ON net_charges (day);
