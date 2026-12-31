# Ocean Live Hardware

The Nova beta tester sign-up, at **https://hardware.oceanlive.org**.

People leave their email, a few optional details (car, phone, which Nova products they'd test,
whether they'd install it themselves) and pick **the five features that matter most to them, in
order**. Answers are saved in Cloudflare D1, and you download them as a spreadsheet.

## Editing the page

Everything people see is in `public/index.html`. Look for the `<!-- EDIT: ... -->` comments:

| What | Where |
| --- | --- |
| Headline and intro | the `doc-hero` section |
| The product cards | the `The line-up` section |
| Car, phone, product and install choices | the `<select>` options and the `chip` checkboxes |
| **The feature list** | the `features` block: one `<label class="feature">` per feature |
| Questions and answers | the `Questions` section |

Each choice has a `value`, a short id (lower case letters, numbers and dashes, up to 40 characters).
That id is what's saved and shown in the spreadsheet. To add a feature, copy a `<label
class="feature">` line and give it a new id. Keep an id the same once people have answered, so old
and new answers still count together. The Worker accepts any id in that shape, so changing the
page never needs a code change. `npm test` checks that every feature id on the page is one the
Worker accepts.

The number of picks (5) is `MAX` in `public/app.js` and `MAX_FEATURES` in `src/form.ts`.

To close sign-ups, set `CLOSED` to `"true"` in `wrangler.jsonc`. The page then says sign-ups are
closed, and the API refuses new ones. The invitation email's wording is in `src/testers.ts`
(`invitation`), and the yes/no page is `public/invite.html`.

## Who sees what

- **Everyone** sees counts only, on the sign-up page (`GET /api/stats`): how many people signed up,
  how many are interested in each product, and how many of the test boards are spoken for. Never
  names, emails or answers.
- **Only `ADMIN_EMAIL`** (justice@oceanlive.org) sees the answers, at
  **https://hardware.oceanlive.org/admin**. There's no password: press *Email me a sign-in link*, and a
  one-time link (good for 15 minutes) goes to that address and nowhere else. The session lasts 30
  days in that browser, or until *Sign out*.

## The admin page

- **Test boards:** one box per board (`BOARDS`, 4), showing who has it: invited (no answer yet) or
  said yes.
- **Most important features:** everyone's top 5 added up: 5 points for a #1 pick down to 1 for #5.
- **Interest:** how many people want to test each product.
- **People:** every answer, newest first, with search and a filter. For each person:
  - **Pick as tester** emails them that they've been picked, with a link to a page where they say
    yes or no. It's refused when all boards are taken, and a board is only taken once the email has
    gone out.
  - **Re-send invitation** sends a new link (the old one stops working).
  - **Un-pick** frees their board; their link stops working. No email is sent, so write to them
    yourself if needed.
  - **Delete** removes their answer, for example when someone asks to be removed.
- **Download CSV** gets every answer as a spreadsheet.

When a picked person answers, you get an email ("said yes" or "said no"). Replying to it writes to
them. A no frees the board straight away; once their board has gone to someone else, they can't
take it back.

## CAN research (the Research tab)

For your own Nova Light running the research build (Oceanlive-nova `fw/nrf/light_research.conf`): the
board listens to the car's CAN networks and reports which IDs it sees. Off for every box until you
mark a board as a research board (Research tab, or the button on a Nova Light in the Boxes tab).
Customer boxes are never marked, so none of this reaches them. Code: `src/research.ts`.

- **Bit rates:** per CAN channel, *Detect* or one fixed rate from the firmware's list. The board gets
  them at its next check-in (every 5 minutes while the car is awake).
- **ID map:** the board sends it at every awake check-in; the page shows frames, errors and IDs per
  channel and a sortable table (frames, length, FD/BRS, which bytes change, lowest and highest per
  byte). *Download ID map* gives the board's raw `NLR1` block.
- **Capture now** asks for the last 2 MB of the board's log (512 sectors of 4096 bytes, 128 per
  check-in). The list shows how far each capture is. **Download** gives one `.nlc` file:

  ```
  "NLC1\n"
  one line of JSON ended by "\n": the board's meta (capture, unix, up, seq, sectors, rates, fixed, fw)
      plus uid, asked, started, finished (milliseconds, or null) and received (sectors in this file)
  then per sector, in ascending seq: seq as 4 bytes little-endian, then the sector's 4096 bytes
  ```

  One capture at a time: **Capture now** is refused while a capture is still waiting or being sent
  (the board starts only the newest number it is given, so an older one would wait for ever).

  **Delete** removes a finished capture and its sectors. Everything is kept in the D1 database (a
  capture is at most 2 MB), so delete captures you no longer need. On an unfinished capture the
  button says **Discard**: it removes the capture here and lets you ask for a new one, but the board
  can't be told to stop. It still freezes its log and sends the whole capture (up to 2 MB of SIM
  data); none of it is kept, and a new capture starts only after that.

The board's uploads (`POST /api/box/research`) carry no secret, like its check-ins. They are only
taken from a board marked research, for a capture you asked for, in the exact sizes the firmware
sends, and up to 2400 an hour per board. Someone who knows the board's device ID could replace its ID
map or spoil a capture in progress; they can't read anything or change a setting.

## Dev transmit (the Transmit tab)

For the owner's own test Nova Light running the dev TX build (Oceanlive-nova `fw/nrf/light_tx.conf`,
`docs/light-tx-dev.md`): that board may send frames on CAN channels 1-3. Customer boards run the
listen-only build, are never marked, and get none of this. Off for every box until you mark a board as
dev TX (Transmit tab, or the button on a Nova Light in the Boxes tab). Code: `src/devtx.ts`; tables in
`migrations/0017_dev_tx.sql`.

- **Dev command key:** *Make a dev key* downloads `light-tx-dev-key.json` (a 32-byte Ed25519 seed and its
  public key) and shows the public key. That hex goes into the firmware build (`OL_LIGHT_TX_PUBKEY`) and
  into the *Mark as dev TX* form. Load the file into the page to sign commands; it stays in the page's
  memory and is never uploaded. Signing uses WebCrypto Ed25519, or `public/ed25519.js` where the browser
  lacks it.
- **Commands** are signed in the page ("NVTX" v1: `src/devtx.ts` has the byte layout) and queued; the server
  checks the format, box, counter, expiry and signature against the key you registered, and hands the
  oldest pending one to the board in its check-in answer. It can't make or change one, and the board
  checks everything again. Lock / Unlock run presets stored on the board; *Set preset* stores frames for
  them; *Send frames* sends up to 8 frames (at most 200 frames and 10 s per command). Each command is valid
  for 5 minutes. Results (code, frames sent, TEC/REC, bus-off) come back at the next check-in and show in
  the history.
- **Live session:** 1 to 60 minutes; the board then checks in about every 10 s, so commands arrive fast.
- **Dev release channel:** upload a Light build with channel *dev*. Only dev TX boxes are offered it, and
  they are offered nothing else, so a public release never replaces the dev build and a dev build never
  reaches anyone else. `/api/updates` and the manifest never list dev releases. Dev builds must carry a
  version above the one running, and are owner-signed like every release.

## Pre-orders (preorder.oceanlive.org)

The same Worker answers on `preorder.oceanlive.org`, where the home page is `public/preorder.html`.
People reserve the Nova Light, SuperNova, Nova Flare or Nova Quasar for free: they sign the
first-generation disclosure in a window on the page (typed name and a drawn signature, kept with the
reservation), then confirm by email. The link in that email (`/reservation#token`) is their order
status page: place, current price, payments, their batch's build progress, and cancelling. Anyone
can get fresh links from "Check your order" on the page.

* **Prices, deposits and goals** are in `PRODUCTS` in `src/preorders.ts`. The SuperNova is one flat
  price, $799, everything included, with 3 years of hardware and support (it was $599 → $499; those
  reservations keep the price they reserved at). The Light's price steps down as its open batch grows
  ($179 → $149 at 25 / 50 / 100); everyone in a batch pays its lowest reached price, never more than when
  they reserved. Deposit $100, goal 10 each.
* **The 3-year add-on.** SuperNovas reserved below the flat price ($599) don't get the 3 years of hardware
  and support automatically: they can add it for $79 (`WARRANTY_ADDON_CENTS`) when they pay the balance on
  their reservation page. It's its own line on Stripe's page, stored in `warranty_cents`, and refunds
  include it. With a pasted payment link instead of Stripe, record it in /admin ("Paid in full + 3-yr warranty").
* **Flare and Quasar are retired** (`retired: true`): not offered and refused by the API, but existing
  reservations still work. A Light reserved with one keeps its $50-off bundle price (`LIGHT_BUNDLE_OFF`).
* **Nobody is charged by this site.** In /admin, Pre-orders:
  1. at 10 confirmed reservations (you get an email), paste a $100 deposit payment link from your
     payment provider (for example a Stripe payment link): everyone reserved gets it;
  2. mark deposits paid as they arrive;
  3. right before ordering the parts, ask everyone whose deposit is paid for the rest. That closes the
     batch at its current volume price and gives it a number. Each email states that person's amount
     (prices can differ: bundled Lights, earlier lower locks), so use a payment link where the customer
     enters the amount, or one link per amount;
  4. mark them paid in full, and tick the batch's **build tracker** steps (`BUILD_STEPS`) as you go.
     The trackers are public (a button on each product) and on each order's status page.
* **Cancelling** from the status page emails you; if they had paid, the email says what to refund.
  The disclosure text is in `public/preorder.html`; bump `DISCLOSURE_VERSION` when you change it.
* `PREORDERS_CLOSED` = `"true"` stops new reservations. Unconfirmed reservations are deleted after
  7 days.
* The text of the page, the terms and the emails are marked `EDIT` in `public/preorder.html` and
  `src/preorders.ts`.

## Parts shop (/parts)

Spare cables and parts at `preorder.oceanlive.org/parts` (`public/parts.html`, `src/shop.ts`), paid by
card on a Stripe Checkout page, shipped to US addresses only.

* **Parts and prices** are in `CATALOG` in `src/shop.ts`; the page only sends part numbers and
  quantities. Shipping is a flat $7, free from $75 (`SHIPPING`, `FREE_FROM`). No sales tax is collected.
* **The Driftwood Shell install key** (`shell-key`) is listed with `price: null`: the page shows "Price
  coming soon" and a link to the do-it-yourself guide (oceanlive.org/driftwood-shell), and checkout refuses
  it. To start selling it, set its price (US cents) and `orderable: true`, then set its stock in /admin.
* **Stock** is set per part in /admin, Parts shop. Every part starts at 0, so nothing sells until you
  set it. Stock is taken when a payment arrives; if it ran short, the order is kept and the "New parts
  order" email says so.
* The Stripe webhook endpoint (`/api/stripe/webhook`) needs `checkout.session.expired` as well as
  `checkout.session.completed`, so unfinished checkouts are cancelled (they're also cancelled after two
  days by the daily cleanup).
* Mark an order shipped in /admin, with an optional tracking note: the buyer gets an email.

## Fault-code descriptions for Ocean Live (/api/dtc-catalog)

`GET /api/dtc-catalog` serves plain-language fault-code descriptions that Ocean Live can download (Faults, Code
descriptions, "Get Fisker fault descriptions"). The list is not in this repo: it is uploaded to the release bucket
at `private-catalog/ocean-dtc-catalog.json` by the owner's private tooling. The route answers 404 unless the var
`DTC_CATALOG_PUBLIC` is `"1"` (wrangler.jsonc ships `"0"`), so uploading the file shares nothing on its own.
Read-only: there is no upload route (src/dtccatalog.ts).

## Map gateway for Nova's navigation (/api/maps)

Nova does turn-by-turn navigation with the heavy work on this server (`src/maps.ts`; its header comment has every
limit, cost and upstream rule). Cars sign in with their Ocean Live session (`Authorization: Bearer <token>`, the same
sign-in as the copilot on api.oceanlive.org), checked through the `ACCOUNTS` service binding to the ask Worker.
Only the accounts in the secret `MAPS_ACCOUNTS` (the cars' account ids, comma-separated, or `*`) get maps; anyone can
make an Ocean Live account. It is off in `wrangler.jsonc` (`MAPS: "false"`) until our own Valhalla is up, answers only on
hardware.oceanlive.org (not workers.dev), and needs Workers Paid.

To turn it on: `npx wrangler secret put MAPS_ACCOUNTS`, set `"MAPS": "true"` and `"ROUTING_URL"` (our server) in
`wrangler.jsonc`, and `npx wrangler secret put ROUTING_KEY`. Commercial use of Open-Meteo needs its paid API:
`npx wrangler secret put OPEN_METEO_KEY` and drop the `OPEN_METEO_URL` line (or set `MAPS_ELEVATION` to `valhalla`
for elevation and keep Open-Meteo for weather only). Nova must call `/geocode` and `/reverse` only on a driver
action, never on a timer (Nominatim's policy).

- `POST /api/maps/route` - Valhalla route as one compact answer: polyline (precision 6), km/min, legs, maneuvers with
  voice lines, lanes and exits, speed limits (`speed_limits_partial` when some stretch is missing), elevation every
  ~1 km, optional alternates. Send `heading` from a moving car.
- `GET /api/maps/geocode?q=&near=lat,lon` and `GET /api/maps/reverse?lat=&lon=` - Nominatim, 1 request/s, cached 7 days.
- `POST /api/maps/chargers-along` - Overpass chargers within a corridor of the route, cached per 0.25 degree tile.
- `GET /api/maps/weather?lat=&lon=` - Open-Meteo now + 12 hours, cached 15 minutes.
- `GET /api/maps/tiles` - the map style list. While our own tiles answer and the car is in North America (Cloudflare's
  country: CA, US, PR, MX), the Ocean Live style comes first under its own key `styles["oceanlive-dark"]`
  (Nova picks it from this version on), with OpenFreeMap's styles as the fallback (loaded straight from OpenFreeMap;
  its terms don't allow re-serving). `style_url` and the OpenFreeMap keys stay as before, so older Nova builds keep
  OpenFreeMap. Cached 1 hour (5 minutes while our tiles don't answer).
- `GET /api/maps/tiles/v1/{z}/{x}/{y}.mvt`, `GET /api/maps/tiles/v1.json` - Ocean Live's own vector tiles (z0-15,
  North America; above z15 is 404) and their TileJSON, public, per network `MAPS_TILES_IP_PER_MINUTE` (1200, counted
  only when the edge cache misses). With own tiles off (`OWN_TILES` "false" or the public routing host) these paths
  and the styles answer 503, so a car still on a cached Ocean Live style switches to OpenFreeMap. Read with HTTP Range
  requests out of `{ROUTING_URL}/tiles/na.pmtiles` on our routing server (`valhalla/tiles.sh`, same `X-Routing-Key`),
  then cached at Cloudflare's edge per tile; tiles outside the file are 204, and from z6 up a tile wholly outside
  `OWN_TILES_COVERAGE` is 422 (an error, so a car on our style there switches to OpenFreeMap). `src/maptiles.ts`.
- `GET /api/maps/styles/oceanlive-dark.json` (and `oceanlive-light.json`) - the Ocean Live MapLibre style
  (`src/mapstyle.ts`): Protomaps basemap layers in Ocean Live colours, larger labels, wider main roads, no one-way
  arrows or house numbers, POIs only from z16. Fonts and shield icons from Protomaps' public assets. Attribution
  "© OpenStreetMap contributors, Protomaps" is in the tile source, so the map shows it.

Own tiles, owner steps: on the routing server run `sudo ./setup.sh --tiles` in the kit folder (details and rollback in
`valhalla/README.md`); nothing to change here, `OWN_TILES` is `"auto"` in `wrangler.jsonc` and the style list switches
to the Ocean Live style a few minutes after the file appears (`"false"` forces OpenFreeMap). Cost: ~$0 (the
routing server we already pay for, Workers Paid requests and the free edge cache).

Upstreams are vars in `wrangler.jsonc` (`ROUTING_URL`, `GEOCODE_URL`, `OVERPASS_URLS`, `OPEN_METEO_URL`, `TILES_URL`).
For our own Valhalla (`valhalla/`) set the var `ROUTING_URL` to it (in `wrangler.jsonc`, not as a secret) and the
secret `ROUTING_KEY` (`wrangler secret put ROUTING_KEY`); it is sent as `X-Routing-Key`, never to the public FOSSGIS
server, and with the optional secret `ROUTING_KEY_HOST` only to that host.

### Maps in Europe

Works today without server work; the own-server upgrade below is optional (faster routes with speed limits, our own
map style in Europe, no reliance on a public server's goodwill).

What the gateway does now (`src/maps.ts`):
- **Routing coverage is explicit.** `ROUTING_COVERAGE` (in `wrangler.jsonc`) lists the boxes our Valhalla graph has
  roads in (`south,west,north,east;...`, North America today). A route with any point outside goes straight to
  `ROUTING_FALLBACK_URL` (default the public FOSSGIS server `valhalla1.openstreetmap.de`); a route inside falls back
  to it when ours fails (5xx, timeout, error 171 "no road near this point", e.g. during the weekly graph swap). The
  answer's `routing` says which answered (`primary` / `fallback`).
- **The public server's policy is kept:** 1 request/s across all Worker instances (even if `ROUTING_MIN_INTERVAL_MS`
  is lower), at most `ROUTING_PUBLIC_DAILY` (1500) calls a day for all cars together, our `X-Routing-Key` never sent
  there, routes cached as usual (`ROUTE_CACHE_SECONDS`), no speed-limit calls (`speed_limits` is null on those
  routes) and elevation from Open-Meteo instead of `/height`. It is a stopgap for a few cars, not a launch plan:
  FOSSGIS promises nothing and asks heavy users to run their own server.
- **Narration language:** the car's locale is mapped to a Valhalla locale (`de-AT` -> `de-DE`, `fr-BE` -> `fr-FR`,
  `en-IE` -> `en-GB`...), so European drivers don't get English by accident.
- **Map tiles by position:** the car (and the phone's trip map) send `near=lat,lon` (whole degrees) to
  `/api/maps/tiles`; our own style is offered only inside `OWN_TILES_COVERAGE` (North America today), elsewhere
  OpenFreeMap's worldwide map, which the car and phone load straight from its CDN. The answer is now `private` (it
  depends on the client). Without `near=` the IP's country decides, as before.
- **Search** (Nominatim) has no country filter: the car's area only biases it (viewbox). **Chargers** come from
  OpenStreetMap (Overpass) and Open Charge Map worldwide; there is no US-only source. Name-only stations of European DC
  networks (Ionity, Fastned, Allego, EnBW, Aral pulse, InstaVolt, Gridserve, Electra, Atlante, Zunder, Powerdot, E.ON,
  Clever, EWE Go, Osprey) count as maybe-DC, and in Europe so do Superchargers (most take CCS2 cars).
- **Car units** default from the device's country (km unless US/UK/Liberia/Myanmar) until the owner picks them.

Owner checks: make sure the European owners' account ids are in the secret `MAPS_ACCOUNTS` (or it is `*`); otherwise
they get 403 "Maps aren't turned on for this account", which looks like "maps don't work".

#### Optional upgrade: Europe on our own server

Two ways. Figures are estimates for late 2026 OpenStreetMap data (Europe's Geofabrik extract is ~33-35 GB, about
twice North America's); check download.geofabrik.de first.

**A. One server with North America + Europe (one graph, one tile file).** Needs a bigger machine than today's CPX42
(16 GB, 320 GB): **64 GB RAM and 1 TB+ NVMe**, e.g. a Hetzner dedicated AX-class (8-core, 64 GB, 2x1 TB NVMe,
roughly €60-90/month).
- Routing graph: combined PBF ~50 GB, graph ~75-90 GB; the weekly build takes ~12-20 h on 8 cores (32 GB + swap
  works but is very slow); disk for live + previous + next graph and the PBFs ~450-500 GB (`update.sh` wants 4x the
  PBF size free).
- Tiles: Europe at z15 ~50-60 GB, combined ~85-95 GB, twice that during the swap; the extract needs ~16 GB RAM.
- Total disk ~650-700 GB with elevation off (elevation adds ~150 GB).
- Steps on the server, in the kit folder (`hardware/valhalla`):
  1. In `.env`: `REGION=north-america-europe` (a preset in `regions.sh`: both PBFs, test route Berlin -> Paris).
  2. For tiles: `TILES_REGION=./tiles-region-na-europe.geojson`, `TILES_MIN_GB=60`, `TILES_EXPECTED_GB=100`.
  3. `sudo ./update.sh` (or wait for Sunday), then `sudo ./tiles.sh`. Move the weekly cron (setup.sh, Sunday 09:17
     UTC) to a time that is night in both places, e.g. 03:17 UTC, if routes during the swap matter.
- Then here, in `wrangler.jsonc`: append `;34,-25,72,45` to `ROUTING_COVERAGE` and to `OWN_TILES_COVERAGE`, deploy.
  European routes then come from our server with speed limits; the public server is only the outage fallback.

**B. A second server in Europe (recommended: lower latency for European cars, one region's outage doesn't hit the
other).** A Hetzner server in Germany or Finland, `sudo ./setup.sh routing-eu.<domain> europe` (add `--tiles` with
`TILES_REGION` set to a Europe-only polygon).
- Graph ~50-60 GB; build RAM 32 GB (64 GB comfortable), ~6-10 h; disk ~300 GB for routing + ~110 GB for tiles
  (live + next), 400-500 GB in all. Cost similar to today's server (~€50-70/month).
- Then here: `ROUTING_FALLBACK_URL` set to `https://routing-eu.<domain>` routes everything outside
  `ROUTING_COVERAGE` there (and our NA server's failures too), and `npx wrangler secret put ROUTING_FALLBACK_KEY` with
  the key from that server's `.env` (sent only to that host; the public FOSSGIS server is then no longer used). Better
  still, keep the public server out of it by giving the European server its own box list later. European own tiles
  from that server need the gateway to read a second archive (code work, not done yet); OpenFreeMap serves Europe
  meanwhile.

Nothing else needs changing for Europe: search, chargers, weather and OpenFreeMap are worldwide.

### Trips from the phone (/api/maps/trip)

Plan a trip in the Ocean Live app or on the web page, and Driftwood picks it up and starts it (`src/trip.ts`; its
header comment has every endpoint and the trip JSON). Same sign-in and `MAPS_ACCOUNTS` list as maps.

- `POST /api/maps/trip/suggest` - charging stops for a route, picked by a port of the car's own stop planner
  (`src/stopplan.ts`, which lists what differs from the car), plus the chargers along the route to swap them for.
  With `stops` it estimates the owner's own picks instead. The car always works out the charge-to % itself.
- `POST /api/maps/trip` sends a trip; `GET /api/maps/trip/latest` is the car's poll (ETag, 304, 204 when nothing is
  waiting); `POST /api/maps/trip/{id}/state` is "picked_up", "started", "done" or "dismissed"; `GET /api/maps/trips`,
  `GET`/`PUT`/`DELETE /api/maps/trip/{id}` for the phone. The newest 5 trips per account are kept, at most 30 days.
  The account server deletes them with the account through the `Trips` entrypoint (service binding only, `src/index.ts`).
- The web page signs in with `POST /api/maps/signin/start` and `/verify` (an emailed code from the account server)
  or `/signin/google`, and gets a host-only cookie. `GET /api/maps/me`, `POST /api/maps/signout`.
- The page itself is `https://hardware.oceanlive.org/plan` (`src/plan.ts` makes it with a fresh script nonce and a
  strict Content-Security-Policy; its code is `public/plan/`, the pure logic in `public/plan/lib/`, tested by
  `test/plan.test.ts`). Sign in, pick a start (your location or a search) and a destination, Fastest or Eco, then
  swap, add or remove charging stops (up to 5) and press "Send to car". It shows the car's progress and your recent
  trips (open to change, or delete). The map is MapLibre GL JS 4.7.1 from cdnjs, pinned with Subresource Integrity;
  without it the page still works as lists.

Owner steps: apply migration `0020_trips.sql` (the deploy command does it). `TRIPS` is `"true"` in `wrangler.jsonc`.
Google sign-in on the page stays hidden until you add `https://hardware.oceanlive.org` under "Authorized JavaScript
origins" of the Google Cloud OAuth client the account server uses (its `GOOGLE_WEB_CLIENT_ID`, the "Web application"
client) and then set `PLAN_GOOGLE` to `"true"` in `wrangler.jsonc`. No new secrets. Deploy this Worker before the
account server (`ask-proxy/`; see "First deploy"). The page's sign-in asks the account server for its web rules (header
`X-Ocean-No-Create`: no new accounts, 30-day sessions), which it has known since the first version of this page. An
email with no Ocean Live account gets "Make your account in the Ocean Live app first."

## First deploy

1. Create the database: `npx wrangler d1 create ocean-live-hardware`. Put its id in the Cloudflare
   build variable `HARDWARE_D1_ID` (the committed `wrangler.jsonc` keeps a placeholder, filled in
   by `scripts/fill-ids.mjs` during the build, the same as `status/`).
2. In Cloudflare, connect this repository as a new Worker (Workers Builds) with the root directory
   `hardware`, build command `npm ci && npm run cf:build` and deploy command `npm run cf:deploy`.
   The custom domain `hardware.oceanlive.org` comes from `routes` in `wrangler.jsonc`.
3. Deploy the mail Worker (`mail/`) first, or with the same push: emails go out through its
   `Notify` entry point (`mail/src/notify.ts`) over a service binding, using its Resend key. This
   Worker has no key of its own. Each email is sent from `MAIL_FROM` (justice@oceanlive.org), and a
   copy is kept in that mailbox's Sent folder in webmail.

Migration `0021_review_fixes.sql` must be applied before the code that uses it runs (`npm run cf:deploy` applies
migrations first). Deploy this Worker before the account server (`ask-proxy/`), whose `TRIPS` binding needs the
`Trips` entrypoint.

Emails that anyone can cause by filling in a form (confirmations, links, notices to the owner) share one budget, so a
flood can't use up the mail service: `PUBLIC_MAIL_PER_HOUR` (15) and `PUBLIC_MAIL_PER_DAY` (90), optional vars.

Deleting things on request, in `/admin` or by hand (signed in): `POST /api/admin/preorders/delete` (a reservation; not
one with payments), `POST /api/admin/boxes/forget` (everything about a box), `POST /api/admin/probe/delete` (a car probe
report). `GET /api/admin/apps/allow` lists the cars approved for the app library. With the release key (or
`REMOTE_KEY_SHA256`'s): `GET` and `DELETE /api/admin/remote/allow` list the cars approved for remote diagnostics and
take one off.

## Secrets

Set with `npx wrangler secret put <NAME>`; none are in `wrangler.jsonc` or in git.

- `LEASE_KEY`: signs developer lease renewals and revocations (contents of lease.key).
- `RELEASE_KEY_SHA256`: SHA-256 (hex) of the key a build machine uses to upload the ICC builds of the Nova app.
- `SIGNING_KEY_SHA256`, `REMOTE_KEY_SHA256`, `INBOX_KEY_SHA256` (optional): SHA-256 (hex) of separate keys for the app
  signing keys (`src/signing.ts`), remote diagnostics and reading the Inbox. While one is set, the release key no longer
  works for that purpose, so a leaked build key can't reach it. Publishing Driftwood reads the app signing keys: before
  you set `SIGNING_KEY_SHA256`, give `driftwood/tools/icc-release/publish.sh` that key as `SIGNING_KEY` (on GitHub, the
  secret `DRIFTWOOD_PUBLISH_SIGNING_KEY` in the environments `driftwood-release` and `driftwood-beta`), or publishing stops working.
- `OWNER_CHANNEL_KEY_SHA256`: SHA-256 (hex) of the owner key. While it is set, the `app-icc` update target
  (the owner's own test builds) answers only requests whose `X-Nova-Owner-Key` header is that key: anyone else
  gets no update and 404 for its manifest and files (the same 404 as an id that doesn't exist), and those answers
  are never cached publicly. Unset, `app-icc` is served like every other target. Other targets (`app-icc-public`
  included) are not affected. It may hold several hashes separated by commas, so a new key can be added, the
  builds moved to it, and only then the old hash removed.

  Things to know before turning it on:
  - The key is inside every build that carries it, so such a build must never be served while the lock is off:
    anyone who downloads it can read the key out. Turn the lock on first, then put the first build with the key on
    the device by hand (adb or USB); from then on it updates itself through the locked target. If a build with
    the key was ever served while the lock was off, treat the key as known: make a new one and replace the hash.
  - Every build published to `app-icc` from then on must carry the key (the Nova repo's ICC publish script
    refuses to build it without one). A build without it that gets installed can't update any more, and only a
    manual install brings it back.
  - Only requests to this Worker are checked. Upload `app-icc` builds as files, not as external links (a link is
    public at its own address), and keep the `nova-releases` R2 bucket without public access (no r2.dev URL and
    no custom domain), or its objects can be fetched around the lock.
  - Anything that fetches `app-icc` for the device without the key (another app that relays updates offline, for
    example) gets nothing: the owner's device then updates only over its own internet connection.
- `OWNER_DEVICE_IDS`: device hashes (64 hex digits each, separated by commas or spaces) that keep the `app-icc`
  target. Newer `app-icc` builds send `X-Nova-Device`: a SHA-256 the app makes from its device id (the id itself is
  never sent). Every `app-icc` check with that header is recorded (the hash, the version it has, whether the owner
  key was right, first and last seen) and listed in `/admin` under Releases, which is the only place to find a
  device's hash: there is nothing to compute by hand. At most 1000 devices are kept, and a device not seen for 90
  days is deleted by the daily cleanup.

  With it set:
  - Lock off (`OWNER_CHANNEL_KEY_SHA256` unset): a check whose `X-Nova-Device` is not listed gets
    `{ "update": null, "switch": { "manifest": … } }`, where `manifest` is the newest stable `app-icc-public` build
    (1.0.0 or later), exactly as `/api/updates/manifest?target=app-icc-public` gives it, so the app can offer to
    move to it. No `switch` is sent while there is no such build. Listed devices, and checks without the header
    (older builds), are answered as before. Manifest and file downloads are unchanged.
  - Lock on: `app-icc` (check, manifest and files) is served only to requests with the owner key **and** a listed
    `X-Nova-Device`. A check with the owner key but a hash that isn't listed gets the `switch` answer above;
    everything else gets what the lock already gave (no update, 404).

  All `app-icc` answers are then private (`private, no-store`, `Vary: X-Nova-Owner-Key, X-Nova-Device`).
  Unset, device hashes change nothing (they are still recorded and listed). Other targets are not affected.

  Things to know before setting it:
  - Find your own device's row by its device ID, not by time: other devices on the same build show the same version
    and the owner key. The app shows the first 12 characters of its hash (the device ID) next to the update channel;
    tap Check now there, then pick the row in `/admin` with that device ID and a matching last check. After setting
    the secret, refresh `/admin`: your row must say Listed and nothing may be "not seen here".
  - Set it only after your own device has checked in with a build that sends the header. With the lock on, a build
    that doesn't send the header can't get `app-icc` updates once this is set, so your own device must already run
    such a build.
  - With the lock on, devices that still run a build without the header get nothing at all, so they never reach a
    build that offers the switch. Leave the lock off for some weeks after setting this list (until no older builds
    check in), so those devices first update to a build that sends the header.
  - The hash is tied to the app's signing key, the device and its Android user: a factory reset, a new system image
    that wipes user data, a new Android user, or a build signed with another key gives a new hash, and the device
    then gets the switch answer instead of updates (the app then says its updates are paused). After any of these,
    open the app once, tap Check now, find the new device ID in `/admin` and add it (the list may hold several)
    before removing the old one. `/admin` flags a listed device that hasn't checked in for 7 days.
  - Recording: with the lock on, only checks with the owner key are recorded; one network can add at most 20 new
    devices a day; listed devices are never dropped by the 1000-row cap or the 90-day cleanup.
  - Deploy: migration `0018_icc_devices.sql` must be applied before this code runs (`npm run cf:deploy` applies
    migrations first). Until it is, checks still work, but `/admin` can't list devices.
  - Keep it a secret (`wrangler secret put`), never in `wrangler.jsonc` or in git.
- `PHONE_DOWNLOAD_DEVICE_IDS` (a secret; unset: off): the cars whose locked `app-icc` build a phone may fetch, because they
  have no internet of their own. The same hashes as in `OWNER_DEVICE_IDS`, and a car has to be on both lists.
  `GET /api/updates/manifest?target=app-icc` and `app-icc` files then also answer a request with that car's
  `X-Nova-Device`, without the owner key. Checks, uploads and `/admin` stay as they are, and any other device, also one
  that is only on `OWNER_DEVICE_IDS`, gets the same 404 as before. The car gives its hash only to CoastPlay
  (`UpdateBridge.kt`, `device_id`), for the phone; never the key.

  Things to know before adding a car:
  - The device hash then works like a password for the `app-icc` builds, and it doesn't change or expire by itself. Taking
    the car off this list ends that and leaves the car's own updates alone.
  - The APK a phone downloads contains the owner key, like every `app-icc` build. A phone that has fetched one holds both
    the key and the hash, all the car itself uses. So do other phones allowed in that car's CoastPlay.
- `STRIPE_SECRET_KEY`, `STRIPE_WEBHOOK_SECRET`: pre-order payments.
- `MAPS_ACCOUNTS`, `ROUTING_KEY`, `ROUTING_KEY_HOST`, `OPEN_METEO_KEY`: the map gateway (above).

## Privacy

The page sets no cookies and loads nothing from other sites. What's kept is what people type in. To
slow down spam, each sign-up counts against a hashed network address, and that counter is deleted
after an hour. A hidden field catches simple bots. Signing up again with the same email replaces the
earlier answer.

## How it is built

- `src/` the Worker: `form.ts` (checking an answer), `store.ts` (D1, the CSV, the ranking and the
  public counts), `auth.ts` (admin sign-in), `testers.ts` (picking testers and their answers),
  `mail.ts` (sending through the mail Worker), `research.ts` (the CAN research build), `index.ts` (the API).
- `public/` the pages: `index.html` (sign-up), `admin.html`, `invite.html`. Plain HTML, CSS and
  JavaScript modules, in the oceanlive.org look.
- `migrations/` the database tables.
- `test/` tests that run in the Workers runtime: `npm test`.

Try it locally, with the mail Worker alongside (emails stop at the mail Worker without its Resend key):

```sh
npm ci
npx wrangler d1 migrations apply ocean-live-hardware --local
npx wrangler dev -c wrangler.jsonc -c ../mail/wrangler.jsonc
```
