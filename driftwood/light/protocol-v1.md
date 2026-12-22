# Ocean Live device <-> server protocol, v1

Date: 2026-11-16. Status: contract draft for the parallel builds (firmware, ask-proxy server, Android, iPhone). Nothing here is deployed. It builds on `design-v0.1.md` (Sections 2, 5, 7, 10, 13.2), `ocean-live-device-plan.md` and `spider-port-dlc1.md`.

How to read this:
- **UNVERIFIED** means it could not be confirmed from an official source or a measurement. Treat it as a guess until test 8 (design Section 11) or a bench test settles it.
- **Judgement** marks a number chosen as a starting value. The owner can change it.
- "Device" in this document means the Ocean Live hardware. In the existing server code, `device` means an app install ID (`questions.device`). The new tables use `dn` (device number) and `devices.id` to keep the two apart.

Owner decisions this contract follows (all from the owner in chat):
- 12V tracking while the phone is away, with owner-set measure interval, upload interval and alert thresholds.
- Four listen-only CAN buses (CH1 EV/OBD, CH2 Thermal, CH3 Body, CH4 Inverter).
- Remote commands later (clock, pre-conditioning, lock, then unlock last). **None is enabled in v1: no code path may transmit on CAN.** The envelope is reserved and the server rejects it.
- The device may wake the car only when the owner explicitly taps a command (future). Never on a timer, never retries, never keep-alive.
- Monitoring scope: 12V plus what the app already reads. No GNSS, no motion sensor.
- Data budget: the 1NCE SIM gives about 500 MB over 10 years. Upload summaries only, never raw CAN.
- SIM: "when it comes to sims, design around 1nce" (2026-11-18). Every device carries a 1NCE IoT SIM; Section 1.7 is the network profile that follows from it.

Revision 2026-11-18 (1NCE review): Sections 1.1, 1.2, 1.4, 3.8, 8, 9, 10 and the sources were checked against 1NCE's current docs; Section 1.7 (1NCE network profile and SIM life) is new. Server: the fallback webhook now reads 1NCE's real Cloud Integrator message format (1.4).

Revision 2026-11-18 (OTA, owner: "it should also support OTA updates"): firmware updates over the air are now part of the contract. New or changed: Section 0 (OTA row), 1.6 (OTA bytes have their own cap), 3.3 (up key 10, hello keys 10 and 11, feature bits 4 and 5, events 17-22), 3.4 (down key 10 is the update offer), 3.7 (rewritten: the OTA contract), 3.9 (OTA test vectors), 4.4 (new: `GET /device/v1/firmware/<rid>`), 5.1 (migration `0010_device_ota.sql`), 7, 8, 9 and 10. The design, with the reasons, is `ota-design.md`. Devices built before this revision never existed in the field, so nothing older has to be supported.

---

## 0. Decisions at a glance

| Topic | Decision | Section |
|---|---|---|
| Transport | **HTTPS** from the nRF9151 modem's TLS offload to `api.oceanlive.org`, TLS session resumption on, one short connection per upload | 1 |
| Fallback | 1NCE OS CoAP over DTLS (PSK; Connection ID if 1NCE supports it) to 1NCE, forwarded by the 1NCE Cloud Integrator webhook to the Worker. Same frame format, so only the carrier changes. Downlink not built | 1.4 |
| SIM and network | 1NCE IoT SIM (owner decision). APN set explicitly (`sensor.net` for new Platform 2.0 SIMs, `iot.1nce.net` as the built-in fallback), PDN type IPv4, LTE-M preferred with NB-IoT only where no LTE-M cell is found, outbound connections only, no SMS in v1, back off on every network reject | 1.7 |
| Data budget | About 2.8 kB per resumed HTTPS upload (~2.9 kB with a DNS lookup, as 1NCE counts it), about 1.2 MB a month at default settings and typical use (28-30 % of the 4.17 MB a month share). A device-side budget governor paces uploads at 3,000 kB a month | 1.2, 1.6 |
| Device auth | Per-device 256-bit key made at the factory. Every frame carries a truncated HMAC-SHA256 over its bytes, a strictly increasing frame counter and the device ID. No mTLS (Cloudflare turns session resumption off for mTLS zones) | 2 |
| Claim | QR code on the label: `https://oceanlive.org/d#<DEVICE ID>.<CLAIM CODE>`. The signed-in account claims it with `POST /devices/claim`. One owner at a time | 2.3 |
| Encoding | Device <-> server: CBOR (RFC 8949) with small integer keys, CDDL below. App <-> server: JSON, like the rest of ask-proxy | 3 |
| Settings | Server-held document with a version number that only goes up. Delivered in the reply to the next upload. The device reports the applied version in every frame | 3.5 |
| Alerts | Device and server both evaluate low resting voltage and fast drop. The server alone raises "device offline" (a 15-minute cron). Email first; push is phase 2 | 3.6 |
| Remote commands | Envelope defined (account-signed, nonce, expiry, one-shot). v1 server answers `403 commands_disabled`. v1 firmware has no CAN TX path | 3.8 |
| Firmware updates (OTA) | MCUboot images signed with the owner's ECDSA P-256 key, offered in a MAC'd reply (down key 10), downloaded with `GET /device/v1/firmware/<rid>` in 64 KiB ranges on the check-in's connection while the car is awake, installed only when parked with a good battery, confirmed after a verified reply or reverted. Modem: Nordic delta updates. Device cap 4,000 kB a year. Server switch `OTA_ENABLED`, off by default | 3.7, 4.4, `ota-design.md` |
| Storage | D1 migration `0009_devices.sql`: 9 tables. Raw 12V readings kept 90 days, hourly summaries, events, trip/charge summaries and alerts kept 24 months | 5 |
| Feature flag | Server var `DEVICES_ENABLED` defaults to `"false"`: every new path answers 404 until the owner turns it on. The apps keep their own flag, off by default | 9 |

---

## 1. Transport

### 1.1 What 1NCE actually offers (checked 2026-11-16, re-checked 2026-11-18 on help.1nce.com and the 1NCE price lists)

| 1NCE feature | What the docs say | Matters because |
|---|---|---|
| Plan | IoT Lifetime Flat: one payment per SIM (US$14 at 1NCE Inc., EUR 12 at 1NCE GmbH, plus US$1-2.50 for the SIM type) for **500 MB + 250 SMS over 10 years**. Top-up US$10 / EUR 10 = another 500 MB + 250 SMS, does not extend the 10 years. Up to 1 Mbit/s, enforced per PDP context on Platform 2.0 | The 4.17 MB a month share (1.2) is the whole budget unless the owner pays for top-ups |
| 1NCE OS cost | Included in the Lifetime Flat at no extra cost. Paid add-ons exist (IPSec about US$2,000 a year, custom APN, custom DNS) | (b) costs nothing extra unless an add-on is needed |
| 1NCE OS regions | Dev Hub: Device Authenticator / Integrator / Controller work only through the Frankfurt, US East (N. Virginia) and Tokyo breakouts. The Service Description (Aug 2026) says Frankfurt only. On Platform 2.0, new SIMs are locked to the breakout of the 1NCE company the account is with (1NCE Inc. = US) | **UNVERIFIED** whether (b) works for SIMs on the US breakout. (a) works with any breakout |
| UDP endpoint | `udp://udp.os.1nce.com:4445`. Device identified by its SIM (ICCID). "Maximum safe payload size of 508 bytes". No encryption mentioned | Plain text. Too small for a 30-day backlog in one message |
| CoAP endpoint | `coap://coap.os.1nce.com:5683` (plain) and `coaps://coap.os.1nce.com:5684` (DTLS), path `/` or `/data`. Safe payload up to 1024 bytes. Telemetry POST answers `2.04 Changed` **with an empty payload**; `4.01` for an unknown or inactive SIM. Each OS hostname resolves to two IPs that may change | No synchronous reply from our server: settings and acks cannot ride on the response |
| DTLS keys | PSK, identity = the SIM's ICCID. Fetched by a GET to `coap://...:5683/bootstrap` (plain CoAP, answers CSV `ICCID,PSK,coapsUrl`), or set by the customer through the 1NCE OS API (`POST /v1/integrate/devices/{ICCID}/presharedkey`, `{secretKey, protocol: "COAP", format: "STRING" / "HEX"}`). **A bootstrap 5 minutes or more after the last one makes a new PSK unless the customer set it.** DTLS version and Connection ID support are not documented | 1NCE holds the PSK and can read the data; the bootstrap itself is in the clear |
| Cloud Integrator (webhook) | HTTPS POST only, 2xx within 20 s, no self-signed certificates. Static custom headers (for example an API key); `:iccid:`, `:imsi:`, `:ip:` can be put into the URL or headers. **No signature scheme is documented.** Body: one JSON message, `{type: "TELEMETRY_DATA", source: "COAP", payload: {type, encoding: "base64", value, topic}, device: {iccid, imsi, ip}, received, id, version}`; a raw CoAP payload is always base64 in `payload.value`. Other types: `TEST_MESSAGE`, `LIFECYCLE`, `ERROR`, `LOCATION`, `GEOFENCE`. Five attempts (retries after 150, 180, 420, 1020 s); **after five failures the integration goes to `INTEGRATION_FAILED` and must be restarted by hand** (API `.../webhooks/{id}/restart` or the portal), with an `ERROR` event `CloudIntegrator[IntegrationDisabled]`. Two webhooks cannot share one URL. Source IPs 52.29.71.11 and 18.157.211.95 (Platform 1.0 list; Platform 2.0 may differ) | One server outage of about 30 minutes stops the whole fleet's data until someone restarts the integration |
| Device Controller (downlink) | `POST https://api.1nce.com/management-api/v1/integrate/devices/{ICCID}/actions/COAP`, body `{payload, payloadType: "BASE64", port, path, requestType: "POST", requestMode: "SEND_NOW" / "SEND_WHEN_ACTIVE"}`, answers `202` with an id. UDP max 508 B, CoAP max 1024 B. `SEND_WHEN_ACTIVE` holds up to 10 messages per device until the device next sends anything; a held message fails after 24 h. **CoAP DTLS is not supported.** The device ACKs to the Device Controller's IP, not to the CoAP server | Settings would come back in plain CoAP, after a delay, through a second API with OAuth credentials |
| Data counting | Every IP byte inside the tunnel, both ways: headers, TCP and TLS handshakes, ACKs, retransmissions and **DNS lookups (~134 B each)**. Platform 2.0 rounds usage per PDP session to 1 kB at the end of the session ("100 bytes in 1 PDP session = 1 KB"; the examples round up). 1NCE advises long-running PDP sessions and one active PDP session | With PSM the PDN connection stays up across uploads, so rounding is small. If PSM is refused and the PDN goes down between uploads, every upload pays up to +1 kB |
| Network | IPv4 only on the 1NCE core; APN must be set by the device (Section 1.7). Private static IP behind NAT: only outbound connections. NAT idle timeouts TCP 350 s, UDP 120 s (Platform 2.0). MTU below about 1200 B. Default DNS 8.8.8.8 / 8.8.4.4 | Fine for one short HTTPS connection per upload. Without DTLS Connection ID, a DTLS session does not survive the 120 s UDP NAT timeout |
| SMS | 250 included (each MO and each MT counts). Only device <-> customer server (A2P). Not possible on NB-IoT; 1NCE says MT-SMS needs the device "connected to the GSM network". Per the Connect terms, using up **either** the data or the SMS quota deactivates the SIM until a top-up | v1 sends and receives no SMS (1.7, 3.8) |

Sources are listed at the end.

### 1.2 Bytes per upload

All figures are estimates from protocol sizes (IPv4, TCP with timestamps, TLS 1.2 AES-GCM, Cloudflare's ECDSA certificate chain). **UNVERIFIED**: measure in test 8 with `AT%XCONNSTAT` (modem byte counters; check the command on the nRF9151 firmware) or a modem trace.

Per upload, both directions, on the air (IP bytes):

| Part | (a) HTTPS, resumed session | (a) HTTPS, full handshake | (b) CoAP + DTLS-CID via 1NCE |
|---|---|---|---|
| TCP open and close (SYN, SYN-ACK, ACK, 2 x FIN/ACK) | ~0.4 kB | ~0.4 kB | 0 |
| TLS / DTLS handshake | ~0.8 kB (ClientHello with ticket ~0.45 kB, ServerHello + Finished, new ticket) | ~4.5 kB (ECDSA chain leaf + intermediate ~2-3.5 kB, key exchange, tickets, extra segments) | 0 with CID + saved session; ~0.8 kB when a new DTLS session is needed |
| Request and response headers | ~0.15 kB request + ~0.25-0.7 kB Cloudflare response headers (`cf-ray`, `server`, `date`; more if NEL / Report-To are on for the zone) | same | ~0.05 kB |
| Record overhead, pure ACKs, close_notify | ~0.5 kB | ~0.7 kB | ~0.06 kB |
| Our frames (Section 3.10): typical 4 h asleep upload 148 B + reply 43 B | ~0.2 kB | ~0.2 kB | ~0.2 kB (+ downlink via Device Controller only when settings change) |
| **Total, rounded** | **~2.8 kB** (range 2.3-3.5) | **~6.7 kB** (range 5-8) | **~0.55 kB** |
| Not in the total: DNS lookup of the host, when the modem's cache has expired (Cloudflare's proxied TTL is 300 s, so about one per upload) | +0.13 kB | +0.13 kB | +0.13 kB (or none with the cached OS IPs) |
| Not in the total: (b) downlink reply through the Device Controller (reply frame + CoAP + UDP/IP, and the device's CoAP ACK), when acks or settings are due | 0 | 0 | +0.15-0.2 kB |
| Not in the total: (b) new DTLS PSK handshake when 1NCE does not support Connection ID (the UDP NAT mapping times out after 120 s, so every upload after a longer gap) | 0 | 0 | +0.8 kB |

1NCE counts all of these (1.1, data counting). With them, per upload as 1NCE bills it: **(a) resumed ~2.9 kB, (a) full ~6.8 kB, (b) ~0.85 kB with Connection ID or ~1.65 kB without**. The apps' and server's `estimate` keep 2.8 kB (inside the 2.3-3.5 range) until test 8 measures it.

Per month (30.4 days). The budget share is 500 MB / 120 months = **4.17 MB a month**.

| Scenario | Uploads a day | (a) resumed | (a) full handshake every time | (b) CoAP/DTLS |
|---|---|---|---|---|
| Default settings, typical use: 22 h asleep at 4 h, 2 h awake at 15 min | 14 | **1.2 MB (28 %)** | 2.9 MB (69 %) | 0.23 MB (6 %) |
| Default settings, overnight AC charging every day: 10 h awake at 15 min, 14 h asleep at 4 h | 44 | 3.7 MB (88 %) | 9.0 MB (215 %) | 0.74 MB (18 %) |
| Most aggressive settings allowed: 10 h awake at 5 min, 14 h asleep at 1 h | 134 | 11.2 MB (270 %) | 27 MB (650 %) | 2.3 MB (54 %) |

12V payload on its own is small: 384 readings a day (22 h at 5 min, 2 h at 1 min) is about 0.5 kB a day in this format.

Two things decide whether (a) fits:
1. **Session resumption must work across PSM.** Whether the modem keeps its TLS session cache through PSM (and through `CFUN=4` flight mode if PSM is refused) is **UNVERIFIED**. Cloudflare keeps session ticket keys for at most 18 hours (Cloudflare blog; may have changed), so upload intervals of 12 h or less can resume, and 24 h will mostly do full handshakes (one a day, which is fine).
2. **Long awake periods.** Overnight charging at the default 15-minute awake interval is the case that eats the budget. The governor in 1.6 handles it.

Energy: (a) needs about 5-6 round trips (TCP, TLS, HTTP, close), (b) about 1-2. So (a) keeps the radio on longer per upload. Design Section 5.3 uses a 1 J (low) to 6 J (plan) range per upload; (a) is likely in the middle of it (**UNVERIFIED**, test 8). Uploads while the car is awake are carried by the car's DC-DC (design 2.2), so only asleep uploads count against the 12V battery.

### 1.3 Decision: (a) HTTPS with session resumption

Why (a):
- **End-to-end TLS to our own server.** No third party holds keys or sees readings in the clear. With (b), 1NCE holds the DTLS PSK and the downlink is plain CoAP.
- **Synchronous reply.** The reply to each upload carries the record acks, server time and new settings. With (b) all of that needs the separate Device Controller API, a receive window kept open on the device after each upload, a 24 h expiry and a second set of 1NCE credentials in the Worker.
- **Fewest moving parts.** One endpoint on the existing Worker, testable with vitest like the rest of ask-proxy. (b) adds a webhook that stops for the whole fleet after five failed deliveries until restarted by hand.
- **No lock-in.** Works with any SIM, including a later replacement for 1NCE.
- **Fits the budget at default settings** with resumption (28 % for typical use), and the governor caps the bad cases.
- **mTLS is not used** for device auth: Cloudflare turned off TLS session resumption for zones with mTLS (Cloudflare blog, 2025), which would force full handshakes and more than double the bytes. Device auth is in the frame instead (Section 2).
- **Independent of 1NCE's breakout region and of 1NCE OS.** On Platform 2.0 a 1NCE Inc. account's SIMs all use the US breakout, EU devices included, and whether 1NCE OS (needed by (b)) works there is contradicted between two 1NCE documents (1.1). (a) only needs an IPv4 route to Cloudflare.

Re-checked 2026-11-18 with 1NCE as the SIM, using 1NCE's own counting (1.2, DNS and handshakes included). Per month and as a share of the 4.17 MB a month:

| Scenario | Uploads a month | (a) resumed, 2.9 kB | (b) with CID, 0.85 kB | (b) without CID, 1.65 kB |
|---|---|---|---|---|
| Typical, defaults (14 a day) | 426 | 1.23 MB (30 %) | 0.36 MB (9 %) | 0.70 MB (17 %) |
| Overnight AC charging every day (44 a day) | 1,338 | 3.9 MB (93 %) | 1.1 MB (27 %) | 2.2 MB (53 %) |
| Most aggressive settings (134 a day) | 4,074 | 11.8 MB (283 %) | 3.5 MB (83 %) | 6.7 MB (161 %) |
| 10 years at typical use | 51,000 | 148 MB of 500 | 43 MB | 84 MB |

The governor (1.6) holds (a) at 3,000 kB a month, about 1,030 resumed uploads (34 a day). Decision unchanged: (a) stays primary. (b) would save about 2 kB per upload (about 0.9 MB a month at typical use) but gives 1NCE the readings in the clear, has no downlink yet, can stop the whole fleet after five failed webhook deliveries, and may not be available on the US breakout. The switch rules in 1.4 still decide, after test 8 on a real 1NCE SIM (on the breakout the fleet will use).

### 1.4 Fallback: (b) 1NCE CoAP/DTLS -> Cloud Integrator -> Worker

The frame format (Section 3) is self-authenticating and the same over both carriers, so the server's frame handler is shared and the firmware changes only its transport layer.

Switch to (b) only if test 8 shows one of these:
- a resumed HTTPS upload costs more than 4 kB on the air, or resumption does not survive PSM and typical use would exceed 3 MB a month;
- energy per HTTPS upload is above 3 J and the battery draw at defaults exceeds the design's 0.5-1.3 mAh a day by more than half;
- TLS to Cloudflare fails on the modem (for example a certificate chain the modem cannot verify).
- The fleet has to run on NB-IoT somewhere (1NCE has no LTE-M in some EU countries, 1.7): 1NCE advises against TCP and TLS on NB-IoT (1-10 s latency per round trip) and recommends CoAP there.

Before switching, also confirm with 1NCE that 1NCE OS works on the breakout the fleet's SIMs use (1.1) and whether their DTLS server supports Connection ID (RFC 9146).

(b) as specified for that case:
- Uplink: CoAP POST (confirmable) to `coaps://coap.os.1nce.com:5684/data`, DTLS 1.2 PSK with Connection ID (`NRF_SO_SEC_DTLS_CID`, **UNVERIFIED** that 1NCE supports it) and a saved session (`NRF_SO_SEC_DTLS_CONN_SAVE` / `_LOAD`) so most uploads skip the handshake. Without Connection ID every upload after more than 120 s needs a new handshake (UDP NAT timeout). Payload = one uplink frame, at most **1000 bytes** (backlog split over several frames). Resolve `coap.os.1nce.com` by DNS when the cached address fails (its two IPs may change).
- DTLS PSK: identity = the SIM's ICCID. Preferred (judgement): the Worker sets the PSK through the 1NCE OS API when the device first says `hello` over HTTPS, as `PSK = HMAC-SHA256(K_dev, "OLv1psk" || ICCID)[0..16]`, which the device derives itself, so no plain-text bootstrap is ever needed and 1NCE never regenerates it. Otherwise: the device calls `/bootstrap` once, stores the PSK in flash and bootstraps again only after a DTLS authentication failure, at most once a day (a bootstrap 5 minutes or more after the last one replaces a PSK the customer did not set).
- 1NCE Cloud Integrator webhook -> `POST https://api.oceanlive.org/device/v1/1nce` with the static custom header `X-OL-Hook: <ONCE_HOOK_SECRET>` (1NCE documents no signature; this header is the only check, so the secret is 32+ random characters). The ICCID comes in the body (`device.iccid`), so no extra header is needed. Event type `TELEMETRY_DATA` only; "Parse JSON payload" may stay on, because a CBOR frame is never valid JSON and so always arrives as base64.
- The Worker (implemented, `device-ingest.ts`): reads `payload.value` (base64) of `TELEMETRY_DATA` messages with `source: "COAP"` and `payload.encoding: "base64"`, runs the normal ingest with the 1,000 B cap, accepts an array of up to 4 messages, and answers 200 `{ok: true, ignored: type}` to `TEST_MESSAGE`, `LIFECYCLE` and `ERROR`. It answers **200 for everything once the secret matches**, rejected frames and its own D1 errors included, so 1NCE never disables the integration because of one device or a short outage. Nothing is lost: the device frees records only when a MAC'd reply acks them.
- Watching the webhook: a second 1NCE webhook subscribed to `ERROR` events only, at `https://api.oceanlive.org/device/v1/1nce?w=errors` (1NCE refuses the same URL twice; the query string makes it a different URL), catches `CloudIntegrator[IntegrationDisabled]`. Today the Worker only acknowledges it; an admin email is a later addition.
- Downlink (**not built**; needs `ONCE_API_CLIENT_ID` / `ONCE_API_SECRET` and an owner decision): the Worker sends the reply frame through the 1NCE Device Controller (`POST https://api.1nce.com/management-api/v1/integrate/devices/{ICCID}/actions/COAP`, `{payload: <base64 frame>, payloadType: "BASE64", port: <device's port>, path: "/r" (judgement), requestType: "POST", requestMode: "SEND_NOW"}`, falling back to `SEND_WHEN_ACTIVE`). Plain CoAP: 1NCE does not support DTLS for downlink. The device keeps a receive window of about 10 s after each uplink (judgement) and ACKs to the Device Controller's source IP. The frame is MAC'd (Section 2.2), so the downlink cannot be forged; settings carry no personal data. Until this is built, a device on (b) never gets an ack and keeps resending, so (b) is not usable on its own yet.
- Extra secrets in that case: `ONCE_HOOK_SECRET`, `ONCE_API_CLIENT_ID`, `ONCE_API_SECRET` (an OAuth2 client ID and secret made under Account -> Management API Access; token from `POST https://api.1nce.com/management-api/oauth/token` with HTTP Basic and `grant_type=client_credentials`; 10 requests a second; an Owner-role user cannot call the API). Not needed for (a). Management API v1 retires at the end of 2026; whether the 1NCE OS `/v1/integrate/...` paths move too is **UNVERIFIED**.

Also reserved: the same 1NCE path is the emergency route to push a certificate update if a Cloudflare CA change ever breaks TLS on deployed devices.

Rejected: plain 1NCE UDP (no encryption, 508 B); LwM2M through 1NCE OS (much more firmware for no gain here); our own CoAP server (Workers accept HTTPS only, and a VPS is a purchase).

### 1.5 HTTPS profile (device side)

| Item | Value |
|---|---|
| Host | `api.oceanlive.org`, port 443. SNI and hostname check on (`NRF_SO_SEC_HOSTNAME`) |
| Peer verify | Required (`NRF_SO_SEC_PEER_VERIFY` = required). Never turned off, not even after failures |
| TLS | TLS 1.2 (modem support for 1.3 **UNVERIFIED**). Cipher list led by `TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256`: Cloudflare gives free zones an ECDSA certificate only (Cloudflare docs) |
| Session cache | `NRF_SO_SEC_SESSION_CACHE` on. The firmware logs whether each handshake resumed (modem firmware 2.0.1+ can report it) and counts full handshakes in the status (`mode` bit 5) |
| Root CAs | Cloudflare picks the Universal SSL CA itself among Let's Encrypt, Google Trust Services and SSL.com, with Sectigo for backup certificates, and choosing one needs the paid Advanced Certificate Manager. So provision the ECDSA roots of all four: ISRG Root X1 and X2, GTS Root R1 and R4, the SSL.com ECC roots, USERTrust ECC. Check Cloudflare's CA page at build time. Whether the modem's credential storage fits all of them in one security tag is **UNVERIFIED** |
| Request | `POST /device/v1/ingest HTTP/1.1`, headers `Host`, `User-Agent: OLD/<fw>` (short; some Cloudflare security features dislike an empty agent), `Content-Type: application/cbor`, `Content-Length`, `Connection: close`. No cookies, no other headers. Firmware downloads (4.4) are `GET` requests with `Host`, `User-Agent`, `Range` and `Authorization` on the same connection |
| Timeouts | Connect 30 s, whole exchange 60 s (judgement). A timeout counts as a network failure |
| Connections | One connection per upload, at most 4 frames per connection (judgement; backlog continues at the next check-in) |
| Zone settings (owner) | Do not turn on mTLS for the zone. Keep minimum TLS 1.2. Make sure Bot Fight Mode or similar does not challenge `/device/v1/*` (the existing apps already call this host without a browser, so it is probably fine). All 1NCE SIMs on one breakout share a few public NAT addresses (AWS NAT gateways on Platform 2.0), so the whole fleet arrives from the same IPs: never rate-limit or block `/device/v1/*` per IP tightly, or one rule can cut off every device |

### 1.6 Data budget governor (device)

- The device counts this calendar month's bytes (modem counter via `AT%XCONNSTAT`, or its own count of socket bytes plus the per-upload overhead) and reports kB in every frame (`status.kb`).
- Budget: settings key 12, default **3,000 kB a month** (72 % of the 4.17 MB share; the rest is kept for firmware updates and slack). Not owner-editable in v1. Range 500-20,000 kB, so a 1NCE top-up can raise it.
- Firmware updates (3.7) are counted apart from this budget, against their own device caps: 4,000 kB a calendar year, 1,000 kB and 600 s of transfer a UTC day. An update never pushes the device into data saver. Worst case over the SIM's 123 months, routine traffic at the governor every month plus the OTA cap in every year: about 473 MB of 500 MB (`ota-design.md` 7).
- Pacing rule, checked before each scheduled upload: if `used > budget x (elapsed fraction of the month) + 300 kB`, the device is "behind pace" and uses at least 60 min for the awake upload interval and at least 6 h asleep until it is back on pace. It reports this as `mode` bit 2 (data saver). Judgement.
- If `used >= budget`: only alert uploads (Section 3.6, limited to one per alert type per 6 h) and one check-in a day until the month ends.
- Alert uploads are always allowed, data saver or not.
- The server shows "Data saver on" and uses the stretched intervals for its offline check (Section 3.6).
- Added 2026-11-18 (1NCE "No harm to network" suggested limits: 24 attaches, 120 application messages a day, 10 MB a month per device): at most **96 frames a UTC day** that are not alert uploads (judgement). Alert uploads stay limited to one per alert type per 6 h (at most 16 a day for the 4 device-side types), so the total stays under 120. Past 96, routine and backlog uploads wait for the next UTC day. The server's 300-a-day cap (Section 8) stays as the abuse limit. Firmware: not yet implemented.

### 1.7 1NCE network profile and SIM life (device and owner)

Added 2026-11-18. Firmware status (cross-checked 2026-11-18, see `sim-1nce.md`): `modem.c` sets the APN and PDN type before the first attach, prefers LTE-M with NB-IoT fallback, and requests PSM. A check-in without registration (no coverage, wrong APN, or a SIM blocked at attach) uses the no-network back-off: one 15 min retry, then the routine slot doubles after each further failure, up to 24 h while the car sleeps and 1 h while it is awake. The jitter below and the 96-frames-a-day cap (1.6) are **not yet implemented**.

Network attach and PDN:

| Item | Value | Why / source |
|---|---|---|
| APN | **`sensor.net`**, no user name or password, authentication none (PAP only if the modem insists). Set before the first attach (NCS: `CONFIG_PDN_DEFAULTS_OVERRIDE=y`, `CONFIG_PDN_DEFAULT_APN="sensor.net"`, `CONFIG_PDN_DEFAULT_FAM_IPV4=y`; the PDN library is deprecated in the newest NCS in favour of LTE link control's PDN functions) | 1NCE Platform 2.0: "Auto APN configuration is NOT supported"; new SIMs (1NCE Inc. orders since 2026-10-01, 1NCE GmbH from Q4 2026) default to `sensor.net`. Older Platform 1.0 SIMs use `iot.1nce.net` |
| APN choice | As built (replaces the earlier "factory-config string, no guessing" idea): two APNs are built in (Kconfig `OL_APN` = `sensor.net`, `OL_APN_FALLBACK` = `iot.1nce.net`). Until one has registered on this device, a check-in without registration tries the other one at the next (backed-off) check-in; the one that registers is stored (NVS record 7) and used first, and is only given up after 4 failed registrations in a row (a replaced SIM). So a batch of Platform 1.0 SIMs needs no new firmware, a wrong APN never strands a device, and ordinary coverage gaps never flip it. A custom APN (a paid 1NCE add-on) would need a new build. The factory bench check-in must use the SIM that ships in the device, which also locks the right APN | Whether `iot.1nce.net` also works on new Platform 2.0 SIMs is **UNVERIFIED**; ask 1NCE before the first SIM order |
| PDN type | **IPv4** | 1NCE APN docs: the core "only supports IPv4 ... IPv4 must be used". Their "No harm to network" page asks for IPv4v6; whether an IPv4v6 request is downgraded or refused is **UNVERIFIED** (test 8 can try IPv4v6 once and fall back) |
| Radio | LTE-M preferred, NB-IoT only where no LTE-M cell is found (`modem.c`, Kconfig `OL_NBIOT_FALLBACK=y`; `n` restores LTE-M only). 1NCE lists LTE-M in the US and in DE, AT, CH, FR, NL, BE, DK, SE, NO, FI, ES, UK, IE and others, but **not** in IT, PT, GR, SK, BG, HR, MT, CY, where an LTE-M-only device finds no network. HTTPS (a) runs over NB-IoT but slowly (1NCE advises CoAP there because of 1-10 s round trips) and with more energy per upload (**UNVERIFIED**). NB-IoT registration with a 1NCE SIM failed in one field report | If many devices end up on NB-IoT, the switch rule in 1.4 applies. Owner: check which EU countries the Oceans are in |
| PSM / eDRX | Request PSM as now. 1NCE does not publish PSM/eDRX support per network; one report (Telekom DE) got PSM with the network's own timers (TAU 1 h, active 60 s) and no eDRX. The device must accept whatever timers the network grants and report them (`mode` bit 0) | **UNVERIFIED** per network, test 8 in the US and EU |
| Connections | Outbound only (private IP behind NAT). One HTTPS connection per upload, then close. No TCP or UDP keep-alives (NAT idle timeouts TCP 350 s, UDP 120 s; 1NCE: LTE-M devices "should not" send keep-alives) | 1NCE Internet Breakout docs |
| DNS | The network's DNS (8.8.8.8 / 8.8.4.4 by default). Use the modem's cache; never resolve more than once per upload | Each lookup is ~134 B of billed data |
| MTU | Keep IP packets under 1,200 B (TLS record size is limited by TCP's MSS, fine; for (b) the 1,000 B frame cap keeps a DTLS record under it) | 1NCE breakout docs |

Rejects and retries (1NCE "No harm to network", which also protects the 12V battery; never a reconnect loop):
- Network attach or PDN refused: keep the data, back off to the next scheduled slot and double the gap after each refused try, up to 24 h. Never reboot the modem or cycle `CFUN` to get past a refusal. Never retry without limit inside one slot.
- PDN refused because the data quota or a monthly limit is used up (1NCE: "PDP Context Request rejected, because endpoint is currently blocked due to exceeded traffic limit"; the network still allows attach): one PDN try per 24 h until it succeeds; report it in the next accepted frame (status `fails`).
- Add random jitter to every retry and back-off (for example 0-20 % of the interval), and to the first upload after boot (0-120 s), so devices never move in step after a network or server outage. The 15 min retry in Section 4.1 becomes 15-18 min; the 24 h and 7 day tries in 4.1 get the same jitter.
- The PDN stays up across uploads with PSM (1NCE: keep a persistent PDN when traffic is less than 2 h apart). That also keeps the per-session rounding (1.1) small.

SMS: v1 sends no SMS and the server sends none. SMS counts against the same SIM (using up the 250 could deactivate it under the Connect terms), is impossible on NB-IoT, and 1NCE says MT-SMS needs a GSM connection, which the nRF9151 (LTE-M and NB-IoT, no 2G) never has. SMS wake (3.8) is therefore off the table unless 1NCE confirms SMS over LTE-M.

SIM life (1NCE Connect terms; owner and factory rules, not code):
- The 10 years start 3 months after 1NCE ships the SIM, used or not. A SIM whose quota ran out and was not topped up within 18 months, or **with no data or SMS for 18 months in a row**, ends its life early. Buy SIMs in batches that match production, connect each one at the factory test (that counts as activity), and do not keep SIMs on the shelf for more than about a year.
- An owner whose device has been unplugged for a long time: after 18 months without a check-in its SIM is gone for good. The app could warn after 12 months offline (later decision).
- When the 500 MB runs out the SIM stops until a top-up is paid (US$10 / EUR 10 for 500 MB + 250 SMS). The device governor keeps a device near 3,000 kB a month (about 360 MB in 10 years). Options for the owner: 1NCE Auto Top-Up (per account, buys more below 20 % left), or a later server job that reads `GET /v2/sims/{ICCID}/quota/data` once a day (needs the 1NCE API secrets).
- The device's `status.kb` is its own count. 1NCE's count is the one that is billed (rounding per PDP session included); compare the two in test 8.
- Recommended in the 1NCE portal: **IMEI Lock** (the nano-SIM is removable; a SIM moved to a phone or router would use up the quota), and a per-SIM monthly data limit of about 10 MB as a safety net against a firmware fault (the device then sees the PDN reject above and backs off). Enabling IMEI Lock drops the current PDP session once.
- Breakout: a 1NCE Inc. account puts every SIM on the US breakout, EU devices included (an automatic nearest-breakout mode is "planned"). That works for (a) but adds transatlantic round trips for EU devices (about 5-6 per resumed HTTPS upload, so maybe 0.5 s more radio time; **UNVERIFIED**). If many devices go to the EU, ask 1NCE support for a Frankfurt breakout for them, or buy the EU SIMs from 1NCE GmbH.
- 1NCE sells to businesses only and allows its service "as an integral part of an IoT solution provided ... to third parties", which is what the device is; reselling the SIM on its own is not allowed.

---

## 2. Device identity and auth

### 2.1 IDs, keys and factory provisioning

| Item | Form | Where |
|---|---|---|
| Device ID | 64-bit random, shown as 16 hex digits. API and database: lower case `a1b2c3d4e5f60718`. Label: upper case in groups, `A1B2-C3D4-E5F6-0718`. Parsing ignores case, spaces and dashes | Device flash, label, `devices.id` |
| Device key `K_dev` | 32 random bytes from the factory tool's OS random source | Device: TF-M internal trusted storage as a PSA HMAC-SHA256 key, not exportable to the non-secure app. Server: wrapped (below) |
| Claim code | 16 Crockford base32 characters (`0-9 A-Z` without `I L O U`), 80 bits. Input normalising: upper case, drop spaces and dashes, `I`/`L` -> `1`, `O` -> `0` | Label and QR only. The server stores `claim_hash = sha256_hex("<id>|<CODE>")`, never the code |
| Counter epoch | 32-bit random, made when the device first initialises its record counters (and again if they are ever reset) | Device flash, sent in `hello` |

Factory steps (per board, after the mandatory 12V calibration in design 6.2):
1. The factory tool makes the device ID, `K_dev` and the claim code, writes ID and key to the device over the programming link, and prints the label.
2. It writes the calibration (gain, offset) to the device and keeps a copy for the server, then erases the ring buffer and event log so bench readings (11.000 / 14.000 V) never reach an owner. Record counters are not reset.
3. It enables `APPROTECT` and `SECUREAPPROTECT` so the key cannot be read back over SWD. (Not automatic: no firmware build and no tool here does it yet. It is a separate last step with the probe, driftwood/docs/light-bringup.md, section 8, and the station must check that the probe can no longer attach.)
4. It appends one line to a provisioning file: `{"id", "key" (base64url, 32 B), "claimHash", "hwRev", "variant", "cal"}`.
5. An owner uploads the file on the admin page (`POST /admin/devices/import`, Section 7). The server wraps each key at once: `key_wrapped = base64url(iv[12] || AES-256-GCM(DEVICE_KEY_WRAP, K_dev, aad = "olk1|" + id))`, where `DEVICE_KEY_WRAP` is a new Worker secret (32 random bytes). Delete the file after import.

The key passes through the factory PC once. That is accepted for v1. A later version can generate an ECDSA key pair inside the device and register only the public key (server stores no device secret then).

### 2.2 Frame authentication, replay and ordering

Every message in either direction is a **frame** (Section 3.2): `[v, did, seq, body, mac]`.

- `mac = HMAC-SHA256(K_dev, LABEL || did || seq_be32 || body)`, first 16 bytes.
  - `LABEL` is the 6 ASCII bytes `OLv1up` for device -> server and `OLv1dn` for server -> device, so a reply can never be replayed as an upload.
  - `seq_be32` is `seq` as 4 bytes big-endian.
  - `body` is the exact bytes inside the `body` byte string. The server verifies the received bytes and never re-encodes them.
  - Compare MACs in constant time.
- **Uplink `seq`**: the device's frame counter, 32-bit, strictly increasing, written to flash **before** the frame is sent, never reused (a retry gets a new `seq`). The server accepts a frame only if `seq > devices.last_seq` and moves `last_seq` with a conditional update (`... WHERE dn = ? AND last_seq < ?`), so two copies cannot both pass.
- **Downlink `seq`** (`dseq`): the server's counter per device, +1 for every MAC'd reply. The device rejects any reply with `dseq <= last accepted dseq` and stores the new value. Gaps are fine.
- **Lost reply**: if the server stored a frame but the reply was lost, the device sends the same records again in a new frame. The server drops records at or below its high-water marks (`rn_hi`, `ern_hi`, `sn_hi`), so nothing is stored twice.
- **Counter loss on the device** (flash corruption): the server answers `409` with a MAC'd reply carrying a `seq` floor (down key 8). The device verifies the MAC, sets its counter above the floor and retries once. A new counter epoch in `hello` makes the server reset its record high-water marks.
- TLS already authenticates the server for path (a). The downlink MAC is kept anyway so the same frames work over the fallback path and so a reply is bound to the device's key.

### 2.3 Claim (QR) and consent

QR content: `https://oceanlive.org/d#A1B2C3D4E5F60718.K7M2Q9X4T6W8R3P5` (device ID, a dot, claim code). The code is in the URL fragment, so a phone camera that opens the link never sends the code to a web server. The apps' scanner reads the fragment; the label also prints both values for typing. A page at `oceanlive.org/d` that says "Open Ocean Live to add this device" is optional and is not part of this contract.

Flow:
1. The owner signs in to the app (accounts are required already), scans the QR, sees the consent text (what is collected, retention, that readings from up to 7 days before pairing may be uploaded) and accepts.
2. App -> `POST /devices/claim { code, name?, consentVersion }` with the existing bearer session.
3. Server: rate limits (Section 8), parse and normalise, look up the device, compare `claim_hash`.
   - Unknown device or wrong code: `404 invalid_code` (same answer for both).
   - Revoked: `403 revoked`.
   - Already this account's: `200` with the device (idempotent).
   - Another account's: `409 already_claimed`.
   - Account already has `DEVICE_MAX_PER_ACCOUNT` (5, judgement): `409 too_many_devices`.
   - Otherwise set `account_id`, `claimed_at`, `consent_ver`, `name`, and answer `200 { device }`.
4. The device learns it is claimed from the next reply (`claimed = true`) and starts sending its readings, backlog included (Section 4.3). Until then the app shows "Waiting for the first check-in (by about HH:MM)". Unplugging and replugging the device makes it check in at once (boot frame).

While a device is unclaimed it sends status-only frames and keeps its readings; the server stores no readings, events or summaries for it. After a claim, the server stores readings, events and CAN summaries back to `claimed_at - DEVICE_PRECLAIM_DAYS` (7, judgement; 0 turns it off) and drops older ones (still acked).

**Consent text.** `consentVersion` names the exact text the owner accepted, so the stored `consent_ver` maps to one text. Both apps send the same version and show the same text (translated into the 5 app languages). Any change to what the text says needs a new version in both apps at once; a translation fix does not.

Version `"1"` (English):

> The device measures the 12V battery every few minutes and uploads the readings, its check-in times, alerts and its own status (mobile signal, temperature, data use) to your Ocean Live account, with technical details: firmware and hardware versions, restart reasons and its SIM card number. Models that listen to the car's data buses also send trip and charge summaries. It sends no location, no speed and no raw bus data.
>
> Readings from up to 7 days before you add the device may be uploaded too.
>
> Raw readings are kept for 90 days; hourly summaries, events and alerts for 24 months. Removing the device or deleting your account deletes its readings, summaries, events and alerts from Ocean Live, and the device clears its memory at its next check-in.

The technical details are the `hello` fields (Section 3.3: hardware revision, modem firmware, ICCID, reset reason). The device row keeps them after a release, without any link to the account.

### 2.4 Release, transfer, revoke, account deletion

| Action | Who | Server effect | Device effect |
|---|---|---|---|
| **Release** (unpair) | Owner: `DELETE /devices/{id}`. Support: `POST /admin/devices/release` | Delete all of the device's readings, hourly rows, events, summaries, alerts and upload log. Clear `account_id`, `claimed_at`, `name`, `consent_ver`. Reset settings to defaults with `version + 1` (versions never go down, also across owners). Set `wipe_pending = 1` | Next reply carries `wipe`. The device erases its ring buffer, resets its settings to firmware defaults (`sv = 0`), keeps its counters, and reports event 16 `wiped` (v1 = last record number erased). The server then clears `wipe_pending` and sets `rn_hi` to that value |
| **Transfer** | Old owner releases, new owner claims with the label code | As release, then claim | While `wipe_pending = 1` the server stores no readings, even if a new owner has already claimed, so the old owner's buffered readings never reach the new owner |
| **Revoke** | Admin only: `POST /admin/devices/revoke` | `status = 'revoked'`. Data stays with the claim until the owner releases or deletes the account. App shows "Disabled by Ocean Live support" | Ingest answers `403`. The device stops routine uploads and tries once every 7 days (judgement), so a restore takes effect without a reconnect loop |
| **Restore** | Admin: `POST /admin/devices/restore` | `status = 'active'` | Next weekly try succeeds; normal schedule resumes |
| **Account deleted** | Owner, existing `DELETE /account` | `deleteAccount` releases every device of the account (as above) and deletes its push tokens | Wipe at next check-in |

A claimed device can only be taken over by its owner releasing it or by support. The label code alone never moves a claimed device.

---

## 3. Message formats

### 3.1 Encoding rules

- Device <-> server: CBOR (RFC 8949). Definite lengths only, shortest integer form, no tags, no floats, no indefinite items, map keys are small unsigned integers in ascending order. Unknown map keys are ignored by both sides (forward compatibility); unknown array positions are not allowed.
- The firmware can generate its codec from the CDDL below with zcbor (part of nRF Connect SDK). The Worker should use a small strict decoder written for this subset (depth <= 4, item counts capped as in Section 8) rather than a general CBOR library.
- Times on the device link: Unix seconds (UTC). Voltages: millivolts. Intervals: seconds.
- App <-> server: JSON. Times are ISO 8601 strings like the rest of ask-proxy, except chart arrays, which use Unix seconds to stay small.

### 3.2 Envelope

```cddl
frame = [
  v:    1,                 ; protocol version
  did:  bstr .size 8,      ; device ID
  seq:  uint .le 4294967295, ; uplink: device frame counter; downlink: server dseq
  body: bstr,              ; .cbor up-body (uplink) or .cbor down-body (downlink)
  mac:  bstr .size 16,     ; HMAC-SHA256(K_dev, LABEL || did || seq_be32 || body)[0..16]
]
```

Size: 32-36 bytes plus the body. Every uplink frame starts with the bytes `85 01 48`; the server can reject anything else before touching D1.

### 3.3 Uplink body

```cddl
up-body = {
  1 => uint,             ; now: device clock, Unix s (0 = clock not set)
  2 => uint,             ; up: seconds since boot
  3 => uint,             ; boot: boot counter
  4 => why,
  5 => status,
  ? 6 => hello,          ; boot frames, after a firmware change, after a wipe
  ? 7 => [+ segment],    ; 12V readings
  ? 8 => [+ event],
  ? 9 => [+ session],    ; CAN trip/charge summaries (CAN builds; provisional)
  ? 10 => ota,           ; firmware update state (3.7): every frame while a job is active,
                         ; until a final state was delivered, and in every frame with hello
}

ota = [
  rid:   uint,  ; release ID this state is about (0 = none)
  st:    uint,  ; 0 idle, 1 offered, 2 downloading, 3 ready (downloaded and verified), 4 installing,
                ; 5 trial (new image running, not confirmed), 6 confirmed, 7 reverted (one more attempt
                ; left, otherwise like 3), 8 failed (final, release blocked), 9 withdrawn (final)
  off:   uint,  ; bytes of the file stored so far
  why:   uint,  ; reason code (3.7), 0 = none
  okb:   uint,  ; firmware-update kB on the air this calendar year (UTC), both directions
  tries: uint,  ; install attempts for rid (at most 2)
]

why = 0 / 1 / 2 / 3 / 4 / 5 / 6
  ; 0 scheduled (asleep interval), 1 alert, 2 boot, 3 awake interval,
  ; 4 retry, 5 last upload before self-protect, 6 backlog (more frames follow)

status = [
  fw:    [uint, uint, uint], ; firmware major, minor, patch
  fwb:   uint,               ; build ID: first 32 bits of the git commit
  sv:    uint,               ; settings version applied (0 = firmware defaults)
  rsrp:  int,                ; dBm, 0 = unknown
  tmp:   int,                ; die temperature, deg C
  kb:    uint,               ; modem data this calendar month, kB (tx + rx)
  pend:  uint,               ; records still waiting in the ring buffer after this frame
  fails: uint,               ; upload failures since the last success
  mode:  uint,               ; bits below
]
; mode bits: 0 PSM granted, 1 self-protect, 2 data saver, 3 CAN domain on,
;            4 calibration pending, 5 last TLS handshake was full (not resumed), 6 unclaimed (as last told)

hello = {
  1 => uint,      ; hardware revision
  2 => uint,      ; variant: 1 = 12V only, 2 = 4-channel CAN
  3 => tstr,      ; modem firmware, e.g. "mfw_nrf91x1_2.0.3" (<= 32 chars)
  4 => tstr,      ; SIM ICCID (<= 22 digits), for 1NCE support look-ups
  5 => uint,      ; reset reason (nRF RESETREAS bits)
  6 => [int, int, uint] / null, ; factory calibration: gain error ppm, offset uV, Unix s of calibration; null = not calibrated
  7 => uint,      ; ring buffer capacity, records
  8 => uint,      ; feature bits: 0 12V, 1 CAN listen, 2 discovery log, 3 budget governor,
                  ;   4 OTA application image, 5 OTA modem delta (CAN TX: never in v1)
  9 => uint,      ; counter epoch (Section 2.1)
  ? 10 => [[uint, uint, uint, uint], bool], ; running application image: version major, minor,
                  ;   revision, build number (as in its MCUboot header), and whether it is confirmed
  ? 11 => [[uint, uint, uint, uint], uint] / null, ; image in MCUboot slot 1: version and state
                  ;   (1 upgrade requested, 2 previous or rejected image); null = no valid image
}

segment = [
  rn0:  uint,     ; record number of the first reading (32-bit, never reset)
  t0:   uint,     ; Unix s of the first reading (seconds since boot if flag 5 is set)
  step: uint,     ; seconds between readings in this segment
  fl:   uint,     ; reading flags, the same for every reading in the segment
  mv0:  uint,     ; first reading, mV (calibrated and trimmed); 0 when flag 4 is set
  d:    [* int],  ; difference of each following reading from the one before, mV
]
; reading i (0 .. len(d)): rn = rn0 + i, t = t0 + i * step, mv = mv0 + d[0] + ... + d[i-1]
; A new segment starts when the flags change, the step changes or a reading is off schedule.
; reading flags: 0 car awake (>= awake threshold), 1 resting (asleep >= 30 min), 2 calibration pending,
;   3 first reading after a reset or brownout, 4 skipped (not measured: overvoltage guard),
;   5 clock not set (t0 is seconds since boot; the server drops these), 6 in self-protect, 7 reserved

event = [
  ern:  uint,     ; event number (32-bit, never reset)
  t:    uint,     ; Unix s
  type: uint,     ; table below
  ? v1: int,
  ? v2: int,
]

session = [       ; PROVISIONAL: the CAN signals are not decoded yet
  sn:   uint,     ; session number (never reset)
  kind: uint,     ; 1 drive, 2 charge, 3 awake (neither)
  t0:   uint,     ; start, Unix s
  t1:   uint,     ; end, Unix s
  m:    { * uint => int }, ; metrics, registry below; absent = not known
  ? bus: [* [ch: uint, frames: uint, err: uint, fd: uint, kbps: uint]], ; per-channel bus statistics
]
```

The device converts timestamps when the clock is set: a reading taken earlier in the same boot gets `t = reading uptime + (clock - uptime at sync)` when the frame is built. Only readings from a boot that ended before the clock was ever set keep flag 5; the server drops those and counts them (`device_uploads.n_drop`). The clock is set from the server time in each reply (down key 1) when it differs by more than 5 s, or from network time if no reply has come yet. A change of more than 60 s is logged as event 11.

Event types (uplink `type`; the app API uses the name):

| Code | Name | v1 | v2 |
|---|---|---|---|
| 1 | `awake_start` | mV | |
| 2 | `awake_end` | seconds awake | |
| 3 | `boot` | reset reason | firmware build ID |
| 4 | `brownout` | | |
| 5 | `protect_enter` | mV | |
| 6 | `protect_exit` | mV | |
| 7 | `settings_applied` | settings version | clamp mask (bit n = settings key n was clamped) |
| 8 | `alert` | alert code (3.6) | mV |
| 9 | `can_on` | reason: 1 car awake (2 = owner command: reserved, never in v1) | |
| 10 | `can_off` | seconds on | |
| 11 | `clock_set` | correction, s | |
| 12 | `ring_overflow` | records dropped | |
| 13 | `trim_applied` | offset mV | 0 applied, 1 no resting reading within 10 min of the reference, 2 clamped to +-200 mV |
| 14 | `sim` | 0 removed, 1 inserted | |
| 15 | `cmd_rejected` | reserved: a command envelope arrived and was ignored (v1) | |
| 16 | `wiped` | last record number erased | |
| 17 | `ota_offered` | release ID | kind: 1 application, 2 modem delta |
| 18 | `ota_downloaded` | release ID | kB on the air for this release |
| 19 | `ota_installed` | release ID | 1 application (new image booted, on trial), 2 modem (new modem firmware running) |
| 20 | `ota_confirmed` | release ID | seconds from the install request to the confirmation |
| 21 | `ota_reverted` | release ID | reason code (3.7) |
| 22 | `ota_failed` | release ID | reason code (3.7) |

Events 17-22 are history for the owner. They are not control events: an unclaimed device does not send them. The server tracks OTA state from up key 10, which every device sends, claimed or not.

Session metric registry (provisional; matches what the app already reads in `Pids.kt`):

| Key | Metric | Unit |
|---|---|---|
| 1, 2 | SoC at start, end | 0.1 % |
| 3, 4 | Odometer at start, end | 0.1 km |
| 5, 6 | Pack voltage min, max | 0.1 V |
| 7, 8 | Pack current max charge, max discharge | 0.1 A |
| 9, 10 | Pack temperature min, max | 0.1 deg C |
| 11, 12 | Cell voltage min, max | mV |
| 13, 14 | 12V (device ADC) min, max during the session | mV |
| 15, 16 | Energy in, out (integrated V x A) | Wh |
| 17 | Coolant inlet max | 0.1 deg C |
| 18 | Isolation resistance min | kOhm |
| 19-63 | reserved for later decoded signals | |

No speed, no location, never raw frames. The discovery log (raw CAN on the 8 MB flash) stays on the device and is never uploaded in v1.

### 3.4 Downlink body (reply to every accepted upload)

```cddl
down-body = {
  1 => uint,         ; server time, Unix s
  2 => uint,         ; ack: rn_hi. The device may free every reading with rn <= this
  ? 3 => uint,       ; ack: ern_hi (events)
  ? 4 => uint,       ; ack: sn_hi (sessions)
  5 => bool,         ; claimed. false: send status-only frames and keep the readings
  ? 6 => settings,   ; present when status.sv < the server's version
  ? 7 => true,       ; wipe (Section 2.4)
  ? 8 => uint,       ; seq floor: the next uplink seq must be greater (with 409)
  ? 9 => uint,       ; retry after, s (with 429)
  ? 10 => offer,     ; firmware update offer or withdrawal (3.7). Only when the server's OTA switch allows it
  ? 20 => any,       ; reserved: remote command envelope (3.8). Never sent in v1
}

offer = {
  1 => uint,                       ; rid: release ID (> 0, never reused)
  2 => uint,                       ; kind: 0 withdraw rid, 1 application image (MCUboot), 2 modem delta
  ? 3 => [uint, uint, uint, uint], ; kind 1: version major (<= 255), minor (<= 255), revision (<= 65535), build number
  ? 4 => uint,                     ; kinds 1, 2: file size, bytes
  ? 5 => bstr .size 32,            ; kinds 1, 2: SHA-256 of the whole file
  ? 6 => tstr,                     ; kind 2: modem firmware the delta produces, as AT+CGMR prints it (<= 32 chars)
  ? 7 => tstr,                     ; kind 2: modem firmware the delta applies to (<= 32 chars)
  ? 8 => uint,                     ; kind 1: variant the image is built for (hello key 2); absent = not checked
  ? 9 => [+ uint],                 ; kind 1: hardware revisions the image supports (hello key 1); absent = any
}
```

If key 20 is ever present, v1 firmware ignores it, applies the rest of the reply, and logs event 15. It never parses it.

A key 10 the firmware cannot parse is skipped and the rest of the reply is applied (one bad field must not stop uploads). Kind 1 needs keys 3, 4 and 5; kind 2 needs 4, 5, 6 and 7; an offer without them is skipped the same way.

### 3.5 Settings document

Device form (CBOR, inside down key 6). Always the full document:

| Key | Setting | Device unit | Default | Allowed (device clamps to these) | App JSON field | App unit |
|---|---|---|---|---|---|---|
| 0 | version | | | uint | `version` | |
| 1 | Measure interval, car asleep | s | 300 | 60-3600 | `measureAsleepMin` | min, 1-60 |
| 2 | Measure interval, car awake | s | 60 | 60-900 | `measureAwakeMin` | min, 1-15 |
| 3 | Upload interval, car asleep | s | 14400 | one of 3600, 7200, 14400, 21600, 43200, 86400 (nearest; a tie goes to the longer interval, in the device and both apps) | `uploadAsleepH` | h, one of 1, 2, 4, 6, 12, 24 |
| 4 | Upload interval, car awake | s | 900 | 300-3600 | `uploadAwakeMin` | min, 5-60 |
| 5 | Low resting voltage, warning | mV | 12200 | 11000-13000 | `lowWarnMv` | mV |
| 6 | Low resting voltage, critical | mV | 11800 | 10500-12500, and below key 5 (else key 5 - 100) | `lowCritMv` | mV |
| 7 | Self-protect cutoff (resume at + 300 mV) | mV | 11600 | 11000-12000 | `protectMv` | mV |
| 8 | Fast drop size | mV | 300 | 100-1000 | `dropMv` | mV |
| 9 | Fast drop window | s | 21600 | 3600-86400 | `dropWindowH` | h, 1-24 |
| 10 | Car-awake threshold (advanced) | mV | 13000 | 12800-13800 | `awakeMv` | mV |
| 11 | Offset trim | mV | 0 | -200..200 | `offsetMv` | mV (read-only in the app; set by calibrate) |
| 12 | Monthly data budget | kB | 3000 | 500-20000 | (server only) | |
| 13 | Trim reference (optional) | [Unix s, mV] | absent | mV 10500-15000 | (set by `POST .../calibrate`) | |

Server-only notification settings (never sent to the device), app JSON `notify`:

| Field | Default | Allowed |
|---|---|---|
| `email` | true | bool |
| `push` | true | bool (phase 2, see 3.6) |
| `quietStart`, `quietEnd` | null (off) | `"HH:MM"` 24 h, both or neither |
| `tz` | the phone's time zone | IANA name, e.g. `Europe/Berlin` |
| `holdoffH` | 12 | 1-48 |

Fixed values (not settings): alert hysteresis 200 mV; device alert-upload limit one per alert type per 6 h; self-protect resume at cutoff + 300 mV.

Version and ack flow:
1. `PUT /devices/{id}/settings` with `baseVersion`. The server checks the limits, increments `version` (only when a device-side value changed), stores the document and answers with the GET shape (`pending = true`).
2. At the next accepted upload, if `status.sv < version`, the reply carries the full settings (key 6).
3. The device checks the limits again, clamps, writes to flash, logs event 7 (`settings_applied`, v1 = version, v2 = clamp mask) and reports `status.sv = version` from then on.
4. The server sets `applied_version` / `applied_at` / `clamped` from `status.sv` and event 7. The app shows "Pending, applies at next check-in (by about HH:MM)" until `appliedVersion == version`, then "Applied".
5. Trim reference (key 13): the device takes its own resting reading nearest to that time (within 10 min), sets `offset = reference - reading` (clamped to +-200), and logs event 13. The server then writes `offsetMv` into its stored document and removes the reference **without** a version bump (the device already holds the same state).

Defaults apply to unclaimed devices too, so a new owner's device needs no settings change before it starts working.

### 3.6 Alerts

Alert codes (shared by device event 8 and the app API):

| Code | App `type` | Raised by | Opens when | Clears when |
|---|---|---|---|---|
| 1 | `low_warn` | device and server | Latest resting reading (flag 1, not flag 2 or 4) < `lowWarnMv` and >= `lowCritMv` | A resting reading >= `lowWarnMv + 200` |
| 2 | `low_crit` | device and server | Latest resting reading < `lowCritMv` (closes an open `low_warn`) | A resting reading >= `lowCritMv + 200` (then `low_warn` is re-checked) |
| 3 | `protect` | device | Event 5 or a reading with flag 6 | Event 6 |
| 4 | `fast_drop` | device and server | While asleep: highest asleep reading within `dropWindowH` before reading R, after the last awake reading, minus R >= `dropMv` | A car-awake reading, or recovery to R + 200 mV |
| 5 | `offline` | server (cron every 15 min) | Claimed, active, not in self-protect, and no accepted frame by the deadline below | The next accepted frame (a "recovered" notice, push only) |

Offline deadline: `last_seen + 2 x upload_asleep + 30 min` when the car was asleep at the last check-in, or `last_seen + upload_awake + upload_asleep + 30 min` when it was awake (the device may have gone to sleep right after, and its next check-in then follows the asleep interval). With data saver on (mode bit 2) use the stretched intervals (60 min awake, at least 6 h asleep). Judgement, after design 2.4.

Rules:
- Calibration pending (`devices.cal` null or reading flag 2): no `low_warn` or `low_crit` from either side. `fast_drop` still works (it uses differences). Self-protect stays active on the device.
- The server re-runs `low_warn`, `low_crit` and `fast_drop` on every accepted frame, so an alert the device missed is still raised. It evaluates the newest resting reading and, for fast drop, the lowest asleep reading in the frame against the highest earlier asleep reading in the window (one indexed query).
- At most one open alert per device and type (unique partial index).
- Notifications: on open, email if `notify.email`, push if `notify.push` (phase 2). Hold-off per device and type: `holdoffH`. Quiet hours hold `low_warn`, `fast_drop` and `offline`; the 15-minute cron sends what was held once the quiet window ends. `low_crit` and `protect` ignore quiet hours. At most 10 alert emails per account per UTC day (judgement; also protects the Resend quota, which is small on the free plan). "Recovered" is push only.
- Push: the server has no FCM or APNs code today. Phase 1: email, plus the app polls `GET /devices/alerts?since=` (Android WorkManager at 15 min or more; iPhone background refresh is not reliable) and shows a local notification. Phase 2: real push through `POST /devices/push` tokens (needs FCM and APNs secrets; owner decision).
- Emails are localised in the 5 app languages, like `email.ts`.

App alert object:

```json
{
  "id": 812,
  "deviceId": "a1b2c3d4e5f60718",
  "type": "low_warn",
  "source": "device",
  "state": "open",
  "raisedAt": "2026-11-18T03:05:00.000Z",
  "clearedAt": null,
  "mv": 12140,
  "detail": { "thresholdMv": 12200 },
  "seen": false
}
```

`detail` by type: `low_*` `{ thresholdMv }`; `fast_drop` `{ fromMv, toMv, minutes }`; `offline` `{ lastSeen, deadline }`; `protect` `{ cutoffMv }`.

### 3.7 Firmware version reporting and updates (OTA)

Reporting:
- Every frame: `status.fw` (major, minor, patch) and `status.fwb` (build ID).
- `hello` (boot, after a firmware change, after a wipe): hardware revision, variant, modem firmware, ICCID, reset reason, calibration, ring capacity, feature bits, counter epoch, and from OTA firmware on the running image (key 10: version with build number, confirmed or not) and the image in slot 1 (key 11).
- Up key 10 (`ota`): the state of the current update job (3.3).
- Server: `devices.fw` (`"1.0.0"`), `fw_build`, `modem_fw`, `hw_rev`, `variant`, `iccid`; `device_ota` holds the image fields and the last `ota` report (5.1). The admin device list shows the fleet's versions.

The update contract (design and reasons: `ota-design.md`):

| Step | Rule |
|---|---|
| Images | Application: one MCUboot image (TF-M + application), swap using move, signed with the owner's ECDSA P-256 key. At most 409,600 bytes (the internal slot-1 limit). Version = major.minor.revision+build, from the firmware's `VERSION` file; the build number goes up with every release. Factory images are `0.0.x`. Modem: Nordic delta files, at most 1 MiB, for exactly one modem firmware version |
| Offer | Down key 10 in a verified reply (MAC and `dseq` checked first). One job at a time. The device accepts a kind 1 offer only if its version is above the running image's (else reason 12), its size is 1,024-409,600 B, and keys 8 and 9 (when present) match the device. It accepts a kind 2 offer only if the modem's `AT+CGMR` text equals key 7. A newer offer replaces a job that has not started installing. During installing and trial, only a withdrawal of that job counts |
| Withdraw | Kind 0 for the current `rid`: the device drops the job (state 9, reason 8). A device on trial with that `rid` does not confirm: it reboots and the bootloader puts the previous image back |
| Download | Only inside a check-in, after its last ingest frame got a verified 200, on the same TLS connection (that frame is then sent without `Connection: close`), while the car is awake, the clock is known, and within the device caps: 120 s of transfer per check-in, 600 s and 1,000 kB per UTC day, 4,000 kB per calendar year, 2 x size + 64 KiB per release. Requests of 65,536 bytes with `Range` (4.4). The device never opens a connection, attaches or retries for OTA: any error ends OTA until the next check-in that qualifies. 3 such check-ins in a row without progress: no OTA for 24 h. Progress is kept across resets |
| Verify | Size and SHA-256 must equal keys 4 and 5. Application: the MCUboot header version must equal key 3. The bootloader then checks the signature |
| Install | Only with the car parked (not awake, not in self-protect), the CAN domain off, the newest reading at or above max(12,200 mV, self-protect cutoff + 600 mV), within 600 s of a verified reply in this boot, at most once a UTC day and twice per release |
| Trial | The new image keeps the CAN domain off. It confirms itself after its self-checks and the first verified 200 that does not withdraw its `rid`. It reverts after 3 registered check-ins in a row without a verified 200, after 48 h unconfirmed, or on a failed self-check. Any reset before the confirmation reverts it (bootloader test mode). Modem deltas get the same trial and roll back with Nordic's rollback call |
| Report | Up key 10 in every frame while a job is active (states 1-5, 7), until a final state (6, 8, 9) has been in a frame that got a verified 200, and in every frame with hello. Events 17-22 for claimed devices |

Reason codes (`ota.why`, events 21 and 22 v2):

| Code | Name | Meaning |
|---|---|---|
| 0 | `none` | |
| 1 | `hash` | Size or SHA-256 differs from the offer |
| 2 | `image` | Not usable on this device (header, version, size, variant, hardware revision, modem from-version, modem DFU area) |
| 3 | `flash` | Flash erase, write or read error; modem DFU write error; confirming failed 3 times |
| 4 | `boot_rejected` | The bootloader did not run the new image (validation or signature) |
| 5 | `trial_reset` | Reset before the new image confirmed itself |
| 6 | `trial_no_server` | No verified reply within the trial limits |
| 7 | `self_check` | A trial self-check failed |
| 8 | `withdrawn` | The server withdrew the release |
| 9 | `bytes` | Per-release byte cap reached |
| 10 | `tries` | Install attempts used up |
| 11 | `modem_result` | Modem DFU result was an error, or the modem version after the update is not key 6 |
| 12 | `downgrade` | Offered version not above the running one |
| 13 | `http` | The server answered 410, or 416 twice |

Server side (5.1, 7):
- `OTA_ENABLED` (9): `"false"` (default): no offer is ever sent and `GET /device/v1/firmware/*` answers 404. `"beta"`: only devices on the `beta` channel. `"true"`: all channels.
- Offers come from `ota_releases` (status `active`) by channel, rollout percent (bucket = first 4 bytes of SHA-256(`"olota1|" + device id`) as a big-endian uint32, modulo 100; offered when bucket < percent; beta devices ignore the percent), variant, hardware revision, `min_from`, a version above the device's (hello key 10), and for modem deltas `modem_from` equal to the device's modem firmware. Application releases go before modem releases. Releases a device reported as failed (state 8) are never offered to it again.
- The reply carries key 10 only when it changes something: a new offer (the device's reported `rid` differs), a newer offer that replaces a job in states 1, 2, 3 or 7, or a withdrawal when the device reports a revoked release in states 1-5 or 7.
- `paused`: no new devices; devices already on it finish. `revoked`: withdrawn from every device that has not confirmed it; downloads answer 410.
- Auto-pause: 2 devices reporting state 7 or 8 (or `tries` >= 1) for an active release pause it (`admin_log` action `ota_auto_pause`).
- An image is accepted for upload only if its SHA-256 TLV, key-hash TLV and ECDSA signature verify with the production public key (`OTA_PUBKEY`) and its header version equals the release version (7).
- OTA works only over HTTPS. The 1NCE fallback carrier (1.4) has no downlink, so no offer is ever delivered through it.

### 3.8 Remote-command envelope (reserved, disabled in v1)

Defined now so later versions do not change the frame format. Nothing in v1 creates, stores, relays or accepts one.

```cddl
cmd = [
  v:    1,
  cid:  bstr .size 16,     ; random nonce; one-shot
  did:  bstr .size 8,
  kind: uint,              ; 1 set clock, 2 pre-conditioning, 3 lock, 4 unlock (last to be enabled)
  args: { * uint => int },
  iat:  uint,              ; Unix s, set by the phone
  exp:  uint,              ; <= iat + 120 s
  kid:  bstr .size 8,      ; account command key ID
  sig:  bstr .size 64,     ; ECDSA P-256 over the CBOR encoding of elements 0-7, by the account command key
]
```

About 120 bytes. Rules for the version that enables it (not v1):
- The account command key is a P-256 key made in the phone's secure hardware (Secure Enclave / Android Keystore) and registered when the owner turns commands on. Its public key reaches the device inside an authenticated settings reply. The server can relay but cannot forge a command.
- Only an explicit owner tap creates a command. Never a timer, never a retry: if it does not arrive before `exp`, it expires and the app asks the owner to tap again. The device keeps the last 32 `cid`s until their `exp` and refuses repeats.
- The CAN domain may be powered for one verified command and goes off again when it is done (design 7.4). One channel transmits at a time. CH4 never.
- Delivery is limited by PSM (the device is only reachable at check-in); eDRX is a separate later decision. SMS wake is not an option with 1NCE as things stand (1.7: no SMS on NB-IoT, MT-SMS only over GSM, and SMS use counts against the SIM's quota).

v1 behaviour:
- Server: `POST /devices/{id}/commands` always answers `403 { "error": "commands_disabled" }` without parsing or storing the body. Down key 20 is never sent. There is no table for commands.
- Firmware: no command parser is compiled in. No code path transmits on CAN: the MCP2518FDs are only ever configured in Listen Only with `SERR2LOM = 1`, the `CANn_SCTL` pins are never driven low, and the TX links are not fitted.

### 3.9 Test vectors

Key `K_dev = 00 01 02 ... 1f` (32 bytes), device ID `a1b2c3d4e5f60718`. Computed with a Node script and cross-checked with Python's `hmac`.

**Uplink**, `seq = 42`. Body `{1: 1795000000, 2: 3600, 3: 7, 4: 0, 5: [[1,0,0], 0x1a2b3c4d, 3, -95, 21, 512, 0, 0, 1], 7: [[1000, 1794985600, 300, 2, 12480, [-1, 0, -2, 1]]]}`:

```
body (59 B): a6011a6afd86c002190e10030704000589830100001a1a2b3c4d03385e151902000000010781861903e81a6afd4e8019012c021930c08420002101
mac:         f9959d27179b3ec5ea7868f1f9d7e99a
frame (91 B): 850148a1b2c3d4e5f60718182a583ba6011a6afd86c002190e10030704000589830100001a1a2b3c4d03385e151902000000010781861903e81a6afd4e8019012c021930c0842000210150f9959d27179b3ec5ea7868f1f9d7e99a
```

This decodes to five resting readings (rn 1000-1004) at 5-minute steps: 12480, 12479, 12479, 12477, 12478 mV.

**Downlink**, `dseq = 9`. Body `{1: 1795000002, 2: 1004, 5: true, 6: {0: 4, 1: 300, 2: 60, 3: 14400, 4: 900, 5: 12200, 6: 11800, 7: 11600, 8: 300, 9: 21600, 10: 13000, 11: 0, 12: 3000}}`:

```
body (62 B): a4011a6afd86c2021903ec05f506ad00040119012c02183c031938400419038405192fa806192e1807192d500819012c091954600a1932c80b000c190bb8
mac:         babea923f113f1b2043276ba0d754d7b
frame (93 B): 850148a1b2c3d4e5f6071809583ea4011a6afd86c2021903ec05f506ad00040119012c02183c031938400419038405192fa806192e1807192d500819012c091954600a1932c80b000c190bb850babea923f113f1b2043276ba0d754d7b
```

Both implementations must reproduce these bytes exactly.

**OTA** (same key and device ID; computed with a Python script and cross-checked with Node's `crypto`). The test file's SHA-256 is SHA-256 of the ASCII text `Ocean Live OTA test image` = `09f2a74e088e9f6168b2dccbd9dd95d289f3a3a82c2bba9d37622ce121758c4d`.

Downlink with an offer, `dseq = 10`. Body `{1: 1795000002, 2: 1004, 5: true, 10: {1: 7, 2: 1, 3: [1, 2, 0, 7], 4: 312345, 5: h'09f2...8c4d', 8: 2}}`:

```
body (68 B): a4011a6afd86c2021903ec05f50aa601070201038401020007041a0004c41905582009f2a74e088e9f6168b2dccbd9dd95d289f3a3a82c2bba9d37622ce121758c4d0802
mac:         e1715cc70191c5bbb3f4256e563655ca
frame (99 B): 850148a1b2c3d4e5f607180a5844a4011a6afd86c2021903ec05f50aa601070201038401020007041a0004c41905582009f2a74e088e9f6168b2dccbd9dd95d289f3a3a82c2bba9d37622ce121758c4d080250e1715cc70191c5bbb3f4256e563655ca
```

Withdrawal body `{1: 1795000002, 2: 1004, 5: true, 10: {1: 7, 2: 0}}` (19 B): `a4011a6afd86c2021903ec05f50aa201070200`

Modem offer (key 10 value only) `{1: 9, 2: 2, 4: 201234, 5: h'09f2...8c4d', 6: "mfw_nrf91x1_2.0.3", 7: "mfw_nrf91x1_2.0.2"}` (84 B): `a601090202041a0003121205582009f2a74e088e9f6168b2dccbd9dd95d289f3a3a82c2bba9d37622ce121758c4d06716d66775f6e7266393178315f322e302e3307716d66775f6e7266393178315f322e302e32`

Up key 10 value `[7, 2, 131072, 0, 141, 0]` (12 B): `8607021a0002000000188d00`. Hello key 10 value `[[1, 1, 0, 6], true]`: `828401010006f5`. Hello key 11 value `[[1, 2, 0, 7], 1]`: `82840102000701`.

Firmware request (4.4), `rid = 7`, bytes 65536-131071, `seq = 43`:

```
request CBOR [7, 65536, 131071] (12 B): 83071a000100001a0001ffff
mac = HMAC-SHA256(K_dev, "OLv1fw" || did || 0000002b || request)[0..16] = 53a29bb6b0aa5c4accc4e7d9250a9d3f
Range: bytes=65536-131071
Authorization: OLv1 a1b2c3d4e5f60718.43.53a29bb6b0aa5c4accc4e7d9250a9d3f
```

Rollout bucket of device `a1b2c3d4e5f60718`: 58.

### 3.10 Frame sizes (computed with the same encoder)

| Frame | Bytes |
|---|---|
| Envelope overhead | 32-36 |
| `status` (key + array) | ~21 |
| Typical 4 h asleep upload: 48 resting readings, 1 event | 148 |
| Awake 15 min upload: 15 readings at 1 min, charging-sized steps | 108 |
| Boot frame with `hello` and a boot event | 151 |
| Reply without settings | 43 |
| Reply with the full settings document | 93 |
| Reply with an application update offer (no settings) | 99 |
| `ota` report in an uplink frame (key + value) | 13-17 |
| One CAN session summary, 8 metrics, 2 bus-stat rows | 73 |
| 30-day backlog (about 8,700 readings) | ~10-13 kB, sent as 2 frames of <= 8 kB (HTTPS) or ~14 of <= 1000 B (fallback) |

---

## 4. Device endpoint

### 4.1 `POST /device/v1/ingest` (api.oceanlive.org and the workers.dev address)

Request: one uplink frame, `Content-Type: application/cbor`, at most 8,192 bytes.

| Status | Body | Meaning | Device reaction |
|---|---|---|---|
| 200 | down frame (CBOR) | Accepted | Verify MAC and `dseq`, free acked records, apply the rest |
| 400 | empty | Malformed frame or body, over a content cap | Log; drop that frame's batch from the retry (send the records in smaller frames at the next slot); no immediate retry |
| 401 | empty | Unknown device or bad MAC (same answer) | Stop routine uploads; one try per 24 h |
| 403 | empty | Revoked | One try per 7 days |
| 404 | empty | Device endpoints switched off (`DEVICES_ENABLED = "false"`) | As a network failure |
| 409 | down frame with key 8 | `seq` not above `last_seq` | Verify MAC, set counter above the floor, retry once at once |
| 413 | empty | Over 8,192 bytes | Halve the batch, retry once |
| 429 | empty, header `Retry-After` (s) | Rate limit | Next try at the later of `Retry-After` and the next scheduled slot |
| 5xx / timeout / no network | | | Network failure: keep the data, one retry after 15 min (plus jitter, 1.7), then the next scheduled slot (design 10). Never more than one retry per slot. Network refusals (attach or PDN rejected) follow the back-off in 1.7 |

No reaction ever powers the CAN domain or sends anything on CAN.

### 4.2 Server ingest algorithm

1. `DEVICES_ENABLED` is not `"false"`; method `POST`; `Content-Length` <= 8,192, else `413`. First bytes `85 01 48`, else `400`.
2. Decode the envelope strictly. Load `devices` by `id` (hex of `did`). Missing: `401`.
3. Unwrap `K_dev` (AES-GCM with `DEVICE_KEY_WRAP`; an in-memory cache per isolate is fine) and verify the MAC over the received bytes, always (the device ID is printed on the label, so a lockout without verifying would let anyone who knows the ID cut the real device off). Bad: `401`, counted in `mac_fails` until it reaches 20 in the current hour; after that bad frames are no longer counted (no D1 write).
4. `status = 'revoked'`: `403`.
5. Rate limits (Section 8). Over: `429` with `Retry-After`.
6. Replay: `UPDATE devices SET last_seq = ?seq WHERE dn = ? AND last_seq < ?seq`. No row changed: `409` with a MAC'd reply carrying key 8 = `last_seq`.
7. Decode the body strictly (caps in Section 8). Bad: `400`.
8. Update the device row from `status` and `hello` (fw, mode, kb, rsrp, temperature, pending, fails, last_seen, awake state, applied settings version). A new counter epoch resets `rn_hi`, `ern_hi`, `sn_hi` to 0.
9. Control events always count, even for unclaimed devices: event 16 (`wiped`) clears `wipe_pending` and sets `rn_hi`; event 7 updates `applied_*`; event 13 updates the stored offset.
10. If claimed and `wipe_pending = 0`: expand segments; drop readings with `rn <= rn_hi`, flag 5, `t > server time + 300 s` or `t < claimed_at - PRECLAIM_DAYS`; insert the rest with one `INSERT OR IGNORE ... SELECT ... FROM json_each(?)` statement (D1 allows only 100 bound parameters per query and 50 queries per invocation on the free plan, so never one row per statement). Recompute `device_hourly` for the hours touched (one `INSERT OR REPLACE ... SELECT ... GROUP BY t / 3600`). Insert events and sessions the same way, with the same time window: drop events with `t` and sessions with `t1` before `claimed_at - PRECLAIM_DAYS` or after server time + 300 s (and sessions with `t0` after it). Move `rn_hi`, `ern_hi`, `sn_hi` to the highest number received (dropped records are still acked).
11. Alerts (3.6): evaluate, open or clear, and queue notifications with `ctx.waitUntil`. Clear an open `offline` alert.
12. Log the frame in `device_uploads`.
13. Build the reply: server time; acks; `claimed`; settings if `status.sv < version`; `wipe` if `wipe_pending`. `dseq + 1`, MAC, `200`.

Target: about 10 D1 statements per frame, all under 10 ms CPU (Workers free-plan limit). D1 `batch()` for the writes in steps 8-12.

### 4.3 Device upload rules (firmware side of the contract)

- Asleep: one upload per `uploadAsleep` interval. Awake: one per `uploadAwake` interval. One upload when the car goes to sleep (the flush in design 10). One at boot (`why = 2`, with `hello`).
- Alert upload (`why = 1`) right after a device-side alert opens, at most one per alert type per 6 h.
- Self-protect: one last upload (`why = 5`), then no routine uploads until resume.
- Unclaimed (last reply said `claimed = false`): status-only frames on the normal schedule; keep all readings.
- After a reply says `claimed = true`: send the backlog oldest first, at most 4 frames per check-in (`why = 6` for all but the last), the rest at later check-ins.
- A record is freed only when a verified reply acks it.
- Never sample the 12V divider while the modem is transmitting (design 2.1).
- Firmware downloads (4.4) only follow a verified 200 in the same check-in, on the same connection (3.7).

### 4.4 `GET /device/v1/firmware/<rid>` (api.oceanlive.org and the workers.dev address)

Downloads one piece of a release file. `<rid>` is the release ID from the offer, in decimal.

Request (on the check-in's open TLS connection; no body):

```
GET /device/v1/firmware/7 HTTP/1.1
Host: api.oceanlive.org
User-Agent: OLD/<fw>
Range: bytes=<a>-<b>
Authorization: OLv1 <did, 16 lower-case hex>.<seq, decimal>.<mac, 32 lower-case hex>
Connection: close          (on the last request of the check-in only)
```

- Auth is the frame auth of 2.2 with its own label: `mac = HMAC-SHA256(K_dev, "OLv1fw" || did || seq_be32 || req)[0..16]`, where `req` is the CBOR array `[rid, a, b]` (shortest form). The label keeps a firmware request from ever passing as an uplink or downlink frame. Unlike frames, the server builds `req` itself from the path and the `Range` header and compares MACs in constant time.
- `seq` is taken from the device's uplink frame counter (the same counter as frames, reserved in flash first, never reused). The server moves `devices.last_seq` with the same conditional update as ingest, so a request can never be replayed.
- `Range`: exactly one range `bytes=a-b` with `a <= b`. The device asks for 65,536 bytes at a time, starting at multiples of 65,536 (a modem delta may resume at the modem's own offset).

Server steps:
1. `DEVICES_ENABLED` and `OTA_ENABLED` allow it (else 404). Method `GET` (else 405).
2. Parse the path, `Range` and `Authorization` strictly (else 400).
3. Load the device. Missing: 401. MAC check exactly as ingest step 3 (bad: 401, counted in `mac_fails`). Revoked: 403.
4. Firmware caps for this device and UTC day (8): over: 429 with `Retry-After` until 00:00 UTC.
5. Replay: `UPDATE devices SET last_seq = ? WHERE dn = ? AND last_seq < ?`. No row changed: 409 (no body).
6. The release must exist, be `active` or `paused`, and be the one last offered to this device (`device_ota.offered_rid`). Else 410.
7. `a >= size`: 416 with `Content-Range: bytes */<size>`. Else serve `a` to `min(b, a + 65535, size - 1)` from R2, read into memory.
8. Count the request and the bytes in `device_ota`. Answer 206 with `Content-Range: bytes a-e/size`, `Content-Length`, `Content-Type: application/octet-stream`, `Cache-Control: no-store`. The body is not MAC'd: the SHA-256 in the MAC'd offer and the image signature protect it.

| Status | Body | Meaning | Device reaction |
|---|---|---|---|
| 206 | file bytes | The range (at most 65,536 B) | Store, next range. A `Content-Range` that does not start at `a` or names another size ends OTA for this check-in |
| 400 | empty | Bad path, `Range` or `Authorization` | End OTA for this check-in (an OTA error) |
| 401 | empty | Unknown device or bad MAC | End OTA for this check-in (an OTA error); the next ingest frame applies the 401 rules if it is real |
| 403 | empty | Device revoked | End OTA for this check-in |
| 404 | empty | Device endpoints or OTA switched off | End OTA for this check-in (an OTA error) |
| 409 | empty | `seq` not above `last_seq` | End OTA for this check-in; the next frame's 409 handling restores the counter |
| 410 | empty | Release revoked, or not offered to this device | Drop the job (state 9, reason 13) |
| 416 | empty, `Content-Range: bytes */size` | Start beyond the file | Start again from 0 once; the second time state 8, reason 13 |
| 429 | empty, `Retry-After` | Daily firmware cap | No OTA before `Retry-After` (at most 24 h) |
| 5xx / timeout | | | End OTA for this check-in (an OTA error) |

Three check-ins in a row with an OTA error and no progress: no OTA for 24 h. None of these reactions arms a retry, opens a connection or powers the CAN domain.

---

## 5. Server data model

### 5.1 Migration `ask-proxy/migrations/0009_devices.sql`

```sql
-- Ocean Live device (the cellular 12V / CAN logger). "Device" here is the hardware, not an app install
-- (questions.device is an install ID). Big tables use dn, the device's internal number.

CREATE TABLE IF NOT EXISTS devices (
  dn INTEGER PRIMARY KEY,                 -- internal number
  id TEXT NOT NULL UNIQUE,                -- 16 lower-case hex digits, on the label
  key_wrapped TEXT NOT NULL,              -- base64url(iv12 || AES-256-GCM(DEVICE_KEY_WRAP, K_dev, aad "olk1|" || id))
  claim_hash TEXT NOT NULL,               -- sha256 hex of "<id>|<CLAIM CODE>"
  hw_rev INTEGER,
  variant INTEGER,                        -- 1 = 12V only, 2 = 4-channel CAN
  cal TEXT,                               -- JSON {gainPpm, offsetUv, at}; NULL = not calibrated (absolute alerts off)
  status TEXT NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'revoked')),
  account_id TEXT,                        -- owner; NULL = unclaimed
  claimed_at TEXT,
  consent_ver TEXT,                       -- consent text version accepted at claim
  name TEXT,                              -- owner's name for it, at most 60 characters
  wipe_pending INTEGER NOT NULL DEFAULT 0,
  last_seq INTEGER NOT NULL DEFAULT 0,    -- highest uplink frame counter accepted
  dseq INTEGER NOT NULL DEFAULT 0,        -- last downlink counter used
  ctr_epoch INTEGER,                      -- hello key 9
  rn_hi INTEGER NOT NULL DEFAULT 0,       -- highest reading number stored or dropped
  ern_hi INTEGER NOT NULL DEFAULT 0,      -- highest event number
  sn_hi INTEGER NOT NULL DEFAULT 0,       -- highest session number
  last_seen TEXT,                         -- last accepted frame (ISO)
  last_accept_ms INTEGER,                 -- last accepted routine upload (why 0 or 3), for the 20 s spacing
  day TEXT,                               -- UTC date of the counters below
  day_frames INTEGER NOT NULL DEFAULT 0,
  day_alert_frames INTEGER NOT NULL DEFAULT 0,
  mac_fail_hour TEXT,                     -- "YYYY-MM-DDTHH" of mac_fails
  mac_fails INTEGER NOT NULL DEFAULT 0,
  fw TEXT, fw_build INTEGER, modem_fw TEXT, iccid TEXT,
  boot INTEGER, reset_reason INTEGER,
  rsrp INTEGER, temp_c INTEGER, kb_month INTEGER, pending INTEGER, fails INTEGER,
  mode INTEGER,                           -- status mode bits
  awake INTEGER,                          -- 1 if the newest reading had the car-awake flag
  last_mv INTEGER, last_t INTEGER, last_fl INTEGER,  -- newest reading, for the device list
  created TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS devices_account ON devices (account_id);
CREATE INDEX IF NOT EXISTS devices_claimed_seen ON devices (last_seen) WHERE account_id IS NOT NULL;

-- Desired settings (Section 3.5). version never goes down, also across owners.
CREATE TABLE IF NOT EXISTS device_settings (
  dn INTEGER PRIMARY KEY,
  version INTEGER NOT NULL,
  doc TEXT NOT NULL,                      -- JSON, app units, device-side settings (+ trimRef while pending)
  notify TEXT NOT NULL,                   -- JSON, server-only alert delivery settings
  updated TEXT NOT NULL,
  applied_version INTEGER NOT NULL DEFAULT 0,
  applied_at TEXT,
  clamped INTEGER NOT NULL DEFAULT 0,     -- clamp mask the device reported for applied_version
  puts_day TEXT,                          -- UTC date of puts_n
  puts_n INTEGER NOT NULL DEFAULT 0
);

-- 12V readings, raw, 90 days.
CREATE TABLE IF NOT EXISTS device_readings (
  dn INTEGER NOT NULL,
  t INTEGER NOT NULL,                     -- Unix s
  mv INTEGER NOT NULL,                    -- 0 = skipped (flag 4)
  fl INTEGER NOT NULL,                    -- reading flags (Section 3.3)
  PRIMARY KEY (dn, t)
) WITHOUT ROWID;

-- Hourly summaries, 24 months. Rebuilt from device_readings for the hours each frame touches.
CREATE TABLE IF NOT EXISTS device_hourly (
  dn INTEGER NOT NULL,
  h INTEGER NOT NULL,                     -- Unix hour (t / 3600)
  n INTEGER NOT NULL,                     -- measured readings
  mv_min INTEGER, mv_max INTEGER, mv_sum INTEGER,
  rest_min INTEGER,                       -- lowest resting reading, NULL if none
  awake_n INTEGER NOT NULL,               -- readings with the car-awake flag
  PRIMARY KEY (dn, h)
) WITHOUT ROWID;

-- Device events (Section 3.3), 24 months.
CREATE TABLE IF NOT EXISTS device_events (
  dn INTEGER NOT NULL,
  ern INTEGER NOT NULL,
  t INTEGER NOT NULL,
  type INTEGER NOT NULL,
  v1 INTEGER, v2 INTEGER,
  PRIMARY KEY (dn, ern)
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS device_events_t ON device_events (dn, t);

-- CAN trip / charge / awake summaries (provisional), 24 months.
CREATE TABLE IF NOT EXISTS device_sessions (
  dn INTEGER NOT NULL,
  sn INTEGER NOT NULL,
  kind INTEGER NOT NULL,                  -- 1 drive, 2 charge, 3 awake
  t0 INTEGER NOT NULL, t1 INTEGER NOT NULL,
  metrics TEXT NOT NULL,                  -- JSON {"socStart": 812, ...} (registry names, raw units)
  bus TEXT,                               -- JSON [[ch, frames, err, fd, kbps], ...]
  PRIMARY KEY (dn, sn)
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS device_sessions_t ON device_sessions (dn, t1);

-- Alerts (Section 3.6), 24 months. At most one open alert per device and type.
CREATE TABLE IF NOT EXISTS device_alerts (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  dn INTEGER NOT NULL,
  type TEXT NOT NULL CHECK (type IN ('low_warn', 'low_crit', 'protect', 'fast_drop', 'offline')),
  source TEXT NOT NULL CHECK (source IN ('device', 'server')),
  state TEXT NOT NULL CHECK (state IN ('open', 'cleared')),
  raised TEXT NOT NULL,
  cleared TEXT,
  mv INTEGER,
  detail TEXT,                            -- JSON, see 3.6
  notified TEXT,                          -- JSON {"email": iso, "push": iso, "recovered": iso}; held for quiet hours: {"held": true, "due": iso of the quiet hours' end}
  seen INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS device_alerts_dn ON device_alerts (dn, id);
CREATE UNIQUE INDEX IF NOT EXISTS device_alerts_open ON device_alerts (dn, type) WHERE state = 'open';
CREATE INDEX IF NOT EXISTS device_alerts_raised ON device_alerts (raised);

-- Accepted frames, 30 days: data use, debugging, test 8.
CREATE TABLE IF NOT EXISTS device_uploads (
  dn INTEGER NOT NULL,
  seq INTEGER NOT NULL,
  t INTEGER NOT NULL,                     -- server time, Unix s
  bytes INTEGER NOT NULL,                 -- frame size
  why INTEGER,
  code INTEGER NOT NULL,                  -- HTTP status answered
  n_rd INTEGER, n_ev INTEGER, n_drop INTEGER,
  PRIMARY KEY (dn, seq)
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS device_uploads_t ON device_uploads (t);

-- Phase 2: app push tokens for device alerts. Deleted with the account.
CREATE TABLE IF NOT EXISTS device_push_tokens (
  token TEXT PRIMARY KEY,
  account_id TEXT NOT NULL,
  platform TEXT NOT NULL CHECK (platform IN ('fcm', 'apns')),
  lang TEXT,
  created TEXT NOT NULL,
  updated TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS device_push_tokens_account ON device_push_tokens (account_id);
```

Admin actions on devices go to the existing `admin_log` (actions `device_import`, `device_revoke`, `device_restore`, `device_release`; `account_id` = the owner at the time, so the row is deleted with that account).

Migration `ask-proxy/migrations/0010_device_ota.sql` (firmware updates, 3.7 and 4.4). A separate file, so the 0009 work and the OTA work do not collide:

```sql
-- Ocean Live device firmware updates (OTA). Contract: device/protocol-v1.md 3.7, 4.4; design: device/ota-design.md.
-- Unused while OTA_ENABLED is "false". The files themselves are in the private R2 bucket bound as OTA_BUCKET.

CREATE TABLE IF NOT EXISTS ota_releases (
  id INTEGER PRIMARY KEY AUTOINCREMENT,   -- rid in offers and download paths; never reused
  kind INTEGER NOT NULL CHECK (kind IN (1, 2)),  -- 1 application image (MCUboot), 2 modem delta
  ver_major INTEGER, ver_minor INTEGER, ver_rev INTEGER, ver_build INTEGER,  -- kind 1: MCUboot header version
  fwb INTEGER,                            -- kind 1: build ID (first 32 bits of the git commit), for display
  modem_from TEXT, modem_to TEXT,         -- kind 2: AT+CGMR text before and after
  min_from TEXT,                          -- kind 1: lowest running version that may take it ("1.0.0+3"); NULL = any
  hw_revs TEXT,                           -- JSON array of hardware revisions; NULL = all
  variants TEXT,                          -- JSON array of variants (1, 2); NULL = all
  channel TEXT NOT NULL DEFAULT 'stable' CHECK (channel IN ('beta', 'stable')),
  percent INTEGER NOT NULL DEFAULT 0 CHECK (percent BETWEEN 0 AND 100),
  size INTEGER, sha256 TEXT,              -- set by the upload
  r2_key TEXT,                            -- fw/<id>/<sha256 hex>.bin
  keyhash TEXT,                           -- kind 1: the image's key-hash TLV (hex)
  sec_cnt INTEGER,                        -- kind 1: security counter TLV, if any
  status TEXT NOT NULL DEFAULT 'draft' CHECK (status IN ('draft', 'active', 'paused', 'revoked')),
  auto_paused INTEGER NOT NULL DEFAULT 0,
  notes TEXT,                             -- at most 500 characters
  created TEXT NOT NULL, created_by TEXT NOT NULL,
  activated TEXT, updated TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS ota_releases_status ON ota_releases (status, kind);

-- One row per device: its update channel, its last OTA report and its images. Hardware state, not owner data:
-- kept across release and transfer, deleted only with the device row.
CREATE TABLE IF NOT EXISTS device_ota (
  dn INTEGER PRIMARY KEY,
  channel TEXT NOT NULL DEFAULT 'stable' CHECK (channel IN ('beta', 'stable', 'off')),
  rid INTEGER, state INTEGER, off INTEGER, why INTEGER, okb INTEGER, tries INTEGER,  -- last up key 10
  reported TEXT,                          -- ISO time of the last report
  img_ver TEXT, img_conf INTEGER,         -- hello key 10: "1.2.0+7", 1 = confirmed
  slot2_ver TEXT, slot2_st INTEGER,       -- hello key 11
  offered_rid INTEGER, offered_at TEXT,   -- last offer sent; downloads must match it (4.4 step 6)
  failed_rids TEXT,                       -- JSON array: releases this device reported as failed (state 8)
  day TEXT,                               -- UTC date of the two counters below
  day_req INTEGER NOT NULL DEFAULT 0,     -- firmware requests today
  day_bytes INTEGER NOT NULL DEFAULT 0    -- firmware bytes served today
);
CREATE INDEX IF NOT EXISTS device_ota_rid ON device_ota (rid, state);
```

OTA admin actions also go to `admin_log` (`ota_create`, `ota_upload`, `ota_activate`, `ota_pause`, `ota_revoke`, `ota_auto_pause`, `device_ota_channel`; `account_id` NULL). Events 17-22 go to `device_events` like every other event.

### 5.2 Retention (daily cron, the existing `17 3 * * *`)

| Table | Kept | Delete statement (shape) |
|---|---|---|
| `device_readings` | 90 days (`DEVICE_RAW_DAYS`) | `DELETE FROM device_readings WHERE dn IN (SELECT dn FROM devices) AND t < ?` (so SQLite uses the primary key per device; check with `EXPLAIN QUERY PLAN` in a test) |
| `device_hourly` | 24 months (`DEVICE_KEEP_MONTHS`) | same shape on `h` |
| `device_events` | 24 months | on `(dn, t)` |
| `device_sessions` | 24 months | on `(dn, t1)` |
| `device_alerts` | 24 months, cleared alerts only | `state = 'cleared' AND raised < ?` |
| `device_uploads` | 30 days | on `t` |
| everything for a device | until release or account deletion | Section 2.4 |

The privacy text needs a matching line: raw 12V readings 90 days, hourly summaries, events and alerts 24 months (design 2.6 proposed 24 months for everything; keeping raw data shorter is a judgement to save space). That is a public-page change for the owner, not part of this contract.

### 5.3 D1 size and row budget (estimate)

Per device and day at defaults: about 384 readings, about 14 frames. Rows written: about 384 readings + 14 x (~5 hourly + 1 device + 1 settings check + 1 upload log) = about 500 a day.

| Devices | Rows written a day | Raw readings stored (90 days) | Hourly rows (24 months) |
|---|---|---|---|
| 10 | ~5,000 | ~350k rows, ~10 MB | ~175k rows |
| 100 | ~50,000 | ~3.5M rows, ~100 MB | ~1.75M rows, ~50 MB |

Workers Free gives 100,000 rows written and 5M rows read a day and 500 MB per database (Cloudflare D1 limits, checked 2026-11-16). The existing app traffic shares that. Beyond about 150 devices, the owner should move to Workers Paid or switch `device_readings` to one row per segment (a schema v2).

---

## 6. App API (api.oceanlive.org and the workers.dev address)

Auth: the existing account session (`Authorization: Bearer <token>`, `sessionAccount`). Answers are JSON with `cache-control: no-store`; errors are `{ "error": "<code>" }` like the rest of ask-proxy. `signin_required` (401) without a session. Android sends PATCH as POST with `X-HTTP-Method-Override: PATCH` (as `auth.ts` already accepts). Another account's device, or one that does not exist, is `404 not_found` either way. Every path answers `404 not_found` unless `DEVICES_ENABLED` allows the account (Section 9).

| # | Method and path | Body / query | Answer |
|---|---|---|---|
| 1 | `GET /devices` | | `{ devices: [DeviceSummary] }` |
| 2 | `POST /devices/claim` | `{ code, name?, consentVersion }`; `code` = the whole QR text, or `"<id>.<code>"`, or the two typed values joined by a dot | `200 { device: DeviceDetail }`; `404 invalid_code`, `403 revoked`, `409 already_claimed`, `409 too_many_devices`, `400 consent_required`, `429 rate_limited` |
| 3 | `GET /devices/{id}` | | `{ device: DeviceDetail }` |
| 4 | `PATCH /devices/{id}` | `{ name }` (at most 60 characters, cleaned like account names) | `{ device: DeviceDetail }` |
| 5 | `DELETE /devices/{id}` | | `{ ok: true }`. Release: data deleted now, device wiped at its next check-in |
| 6 | `GET /devices/{id}/readings` | `from`, `to` (Unix s; default the last 24 h), `res` = `auto` / `raw` / `hour` / `day` | Raw: `{ res: "raw", t: [...], mv: [...], fl: [...] }`. Hour/day: `{ res, t, n, min, max, avg, restMin, awakeN }` (arrays, `null` where none). `auto`: raw up to 8 days, hourly up to 120 days, else daily (UTC days from hourly). Over 3,000 points: `400 too_many_points` |
| 7 | `GET /devices/{id}/events` | `before` (event number), `limit` (default 50, max 200) | `{ events: [{ n, t, type, v1, v2 }], next }`; `type` is the name from 3.3 |
| 8 | `GET /devices/{id}/sessions` | `before` (session number), `limit` | `{ sessions: [{ n, kind: "drive" / "charge" / "awake", t0, t1, metrics: { socStart, ... }, bus }], next }`. Provisional; CAN builds only, empty otherwise |
| 9 | `GET /devices/{id}/settings` | | `{ version, appliedVersion, appliedAt, pending, expectedBy, clamped: ["lowCritMv"], settings, notify, limits, estimate }` |
| 10 | `PUT /devices/{id}/settings` | `{ baseVersion, settings?, notify? }`; partial objects allowed, unknown fields `400` | The GET shape. `409 version_conflict` with the current GET shape when `settings` is sent and `baseVersion` is stale; `400 bad_settings` with `{ field }` when out of limits; `429 rate_limited` |
| 11 | `POST /devices/{id}/calibrate` | `{ multimeterMv, measuredAt? }` (ISO, default now; within the last 24 h) | The settings GET shape (trim reference pending). Counts as a settings change |
| 12 | `GET /devices/alerts` | `state` = `open` (default) / `all`, `since` (ISO) | `{ alerts: [Alert] }` across the account's devices, newest first, max 100. For the app badge and the phase 1 background poll |
| 13 | `GET /devices/{id}/alerts` | `state`, `before` (alert id), `limit` | `{ alerts: [Alert], next }` |
| 14 | `POST /devices/{id}/alerts/seen` | `{ ids: [..] }` or `{ all: true }` | `{ ok: true }` |
| 15 | `GET /devices/{id}/export` | `format` = `csv` / `json`, `from`, `to` (max 400 days; raw readings only exist for 90 days, older ranges export hourly rows) | File download (`content-disposition: attachment`). Readings, events, alerts, sessions |
| 16 | `POST /devices/{id}/commands` | anything | Always `403 { error: "commands_disabled" }` in v1 |
| 17 | `POST /devices/push`, `DELETE /devices/push` | `{ platform: "fcm" / "apns", token, lang }` / `{ token }` | Phase 2. `{ ok: true }` |

`DeviceSummary`:

```json
{
  "id": "a1b2c3d4e5f60718",
  "name": "Garage",
  "variant": "12v",
  "status": "active",
  "claimedAt": "2026-11-18T10:00:00.000Z",
  "lastSeen": "2026-11-18T14:00:02.000Z",
  "nextCheckIn": "2026-11-18T18:00:02.000Z",
  "offline": false,
  "last": { "mv": 12478, "t": 1795014400, "resting": true, "awake": false },
  "mode": { "psm": true, "protect": false, "dataSaver": false, "canOn": false, "calPending": false },
  "fw": "1.0.0",
  "settings": { "version": 4, "appliedVersion": 4 },
  "openAlerts": 0
}
```

`DeviceDetail` = `DeviceSummary` plus `hwRev`, `modemFw`, `rsrp`, `tempC`, `kbMonth`, `budgetKb`, `pendingRecords`, `waitingForWipe`, `estimate`.

`variant`: `"12v"` or `"can4"`. `last` is `null` before the first reading.

`limits` (in the settings answer, so the apps need not hard-code them; the apps still check before sending):

```json
{
  "measureAsleepMin": [1, 60], "measureAwakeMin": [1, 15],
  "uploadAsleepH": [1, 2, 4, 6, 12, 24], "uploadAwakeMin": [5, 60],
  "lowWarnMv": [11000, 13000], "lowCritMv": [10500, 12500], "protectMv": [11000, 12000],
  "dropMv": [100, 1000], "dropWindowH": [1, 24], "awakeMv": [12800, 13800],
  "offsetMv": [-200, 200], "holdoffH": [1, 48]
}
```

`uploadAsleepH` is the list of allowed values; the others are `[min, max]`. Server checks also: `lowCritMv < lowWarnMv`; `quietStart` and `quietEnd` both set or both null.

`estimate` (labelled as an estimate in the apps until test 8):

```json
{ "awakeHoursPerDay": 2.0, "uploadsPerDay": 13.5, "kbPerMonth": 1150, "budgetKbPerMonth": 3000, "mAhPerDay": [0.48, 1.2] }
```

- `awakeHoursPerDay`: average over the last 14 days from `device_hourly.awake_n` (2.0 until there is data).
- `uploadsPerDay = (24 - A) / uploadAsleepH + A x 60 / uploadAwakeMin`.
- `kbPerMonth = uploadsPerDay x 2.8 x 30.4` (2.8 kB per upload, Section 1.2).
- `mAhPerDay = 0.34 + ((24 - A) / uploadAsleepH) x [0.026, 0.156]` (14 uA floor; 1 J and 6 J per upload at 85 % from 12.6 V; awake uploads are carried by the car's DC-DC, design 2.2 and 5).

---

## 7. Admin endpoints (admin.oceanlive.org only)

Same rules as `admin.ts`: Google admin session, `Origin` check on writes, `ADMIN_WRITE_LIMIT`, every write in `admin_log`, 404 on every other host.

| Method and path | Who | Body | Answer |
|---|---|---|---|
| `GET /admin/devices` | admins | `q` = device ID prefix or owner email | `{ devices: [...] }` with status, variant, fw, modem fw, last seen, owner email, kB this month, open alerts |
| `POST /admin/devices/import` | owners | `{ devices: [{ id, key, claimHash, hwRev, variant, cal }] }`, at most 200 | `{ ok, added, skipped: [ids already present] }`. Keys are wrapped at once and never logged |
| `POST /admin/devices/revoke` | admins | `{ id, note }` | `{ ok }` |
| `POST /admin/devices/restore` | admins | `{ id, note }` | `{ ok }` |
| `POST /admin/devices/release` | admins | `{ id, note }` | `{ ok }`. Same effect as the owner's release (Section 2.4), for support transfers |
| `GET /admin/ota/releases` | admins | | `{ releases: [{ id, kind, version, fwb, modemFrom, modemTo, minFrom, hwRevs, variants, channel, percent, status, autoPaused, size, sha256, created, activated, notes, counts: { offered, downloading, ready, installing, trial, confirmed, reverted, failed, withdrawn } }] }` |
| `GET /admin/ota/devices` | admins | `rid` | `{ devices: [{ id, channel, rid, state, off, why, okb, tries, reported, imgVer, imgConf }] }`, at most 500 |
| `POST /admin/ota/releases` | owners | `{ kind: "app" \| "modem", version? ("1.2.0+7", kind app), fwb? (8 hex), modemFrom?, modemTo? (kind modem), minFrom?, hwRevs?, variants?, channel: "beta" \| "stable", notes? }` | `{ ok, id }`, status `draft`. `400 bad_release` for a missing or malformed field, or a version at or below `0.0.x` |
| `PUT /admin/ota/releases/{id}/image` | owners | the file, `Content-Type: application/octet-stream` | `{ ok, size, sha256, keyhash, version }`. Draft only (`409 not_draft`). Kind app: at most 409,600 B (`413 too_large`); `400 bad_image` (header, sizes, TLV layout), `400 version_mismatch`, `400 hash_mismatch`, `400 wrong_key` (key-hash TLV is not SHA-256 of `OTA_PUBKEY`), `400 bad_signature`; `503 ota_key_missing` when `OTA_PUBKEY` is unset. Kind modem: at most 1 MiB. Stored in R2 at `fw/<id>/<sha256>.bin` |
| `POST /admin/ota/releases/{id}/activate` | owners | `{ percent, channel? }` (0-100; `"beta"` or `"stable"`) | `{ ok }`. From `draft` or `paused` to `active`, or a new percent or channel while `active` (a release tested on beta moves to stable without a new upload). `409 no_image` without an upload |
| `POST /admin/ota/releases/{id}/pause` | owners | `{ note }` | `{ ok }`. No new devices; devices already on it finish |
| `POST /admin/ota/releases/{id}/revoke` | owners | `{ note }` | `{ ok }`. Final. Withdrawn at each device's next check-in; downloads answer 410; devices on trial revert |
| `POST /admin/devices/ota-channel` | owners | `{ id, channel: "beta" \| "stable" \| "off" }` | `{ ok }` |

The image upload is a raw body; the admin handler reads it before any JSON parsing. The same Origin check and `ADMIN_WRITE_LIMIT` apply. A "Firmware" tab on the admin page uses these endpoints.

---

## 8. Rate limits and abuse protection

| What | Limit (judgement unless noted) | Counted in | Answer |
|---|---|---|---|
| Frame size | <= 8,192 B (HTTPS), <= 1,000 B (fallback) | request | 413 |
| Frame content | <= 64 segments, <= 3,000 readings, <= 256 events, <= 32 sessions, <= 64 metrics per session, strings <= 32 B; CBOR depth <= 4; no tags, floats or indefinite lengths | decoder | 400 |
| Frame spacing, per device | a routine upload (`why` = 0 or 3) >= 20 s after the last accepted routine upload. `why` = 1 (alert), 2 (boot), 4 (retry), 5 (last before self-protect) and 6 (backlog) are exempt and don't restart the spacing, so the last frame of a multi-frame check-in and a `why = 5` upload right after an alert upload both pass | `devices.last_accept_ms` (routine uploads only) | 429, `Retry-After` |
| Frames per device | <= 300 accepted per UTC day; <= 12 with `why = 1` | `devices.day_frames`, `day_alert_frames` | 429 |
| Bad MAC per device ID | every frame's MAC is checked (cheap: cached key, one HMAC over <= 8 KB), so frames from someone who only knows the printed ID can never lock the real device out. Bad frames are counted up to 20 an hour, then no longer written | `devices.mac_fails` | 401 |
| Unknown device IDs | cheap byte check before D1. Optional Cloudflare WAF rate-limit rule on `/device/v1/*` per IP, set generously, because 1NCE devices share carrier NAT addresses | Cloudflare | 429 |
| Device endpoints and KV | Device ingest never writes KV (Workers Free allows 1,000 KV writes a day) | | |
| Claim | 10 tries an hour per account, 30 an hour per network (hashed IP, as `emailStart` does); unknown device and wrong code give the same answer | KV, 1 h TTL | 429 |
| Devices per account | 5 (`DEVICE_MAX_PER_ACCOUNT`) | D1 | 409 `too_many_devices` |
| Settings changes (PUT, calibrate) | 30 per device per UTC day | `device_settings.puts_n` | 429 |
| Export | 10 per device per UTC day | KV | 429 |
| Readings query | <= 3,000 points per answer | handler | 400 `too_many_points` |
| Alert email | hold-off per device and type (`holdoffH`), <= 10 per account per UTC day | `device_alerts.notified` | not sent (in-app only) |
| Push token | 20 registrations per account per UTC day | KV | 429 |
| Commands | always rejected in v1 | | 403 `commands_disabled` |
| Firmware downloads, per device | <= 40 requests and <= 1,048,576 bytes served per UTC day; <= 65,536 bytes per request. Not counted in the 300 frames a day, and exempt from the 20 s spacing | `device_ota.day_req`, `day_bytes` | 429, `Retry-After` until 00:00 UTC |
| Firmware upload (admin) | application image <= 409,600 B, modem delta <= 1 MiB | request | 413 |
| Data budget | device governor (1.6); the server shows usage and data-saver state | device | |
| Fallback webhook | `X-OL-Hook` must equal `ONCE_HOOK_SECRET` (constant-time compare), else 404; then only `TELEMETRY_DATA` from `COAP` with a base64 payload, at most 4 messages per POST, and the normal frame checks. Once the secret matches the answer is always 200 (result in the JSON), so 1NCE never disables the integration | header | 404 / 200 |

Other protections:
- Device secrets are never logged; IP addresses are never stored (as in the rest of ask-proxy).
- One frame handler for both transports, so the checks above cannot be bypassed through the fallback.
- Claim codes are 80-bit random and stored only as hashes.
- The server never sends a command (key 20) and has no command table in v1.

---

## 9. Server configuration the owner sets

No database or KV IDs change in `wrangler.toml`; the `REPLACE_WITH_*` placeholders stay.

| Kind | Name | Default | Purpose |
|---|---|---|---|
| var | `DEVICES_ENABLED` | `"false"` | `"false"`: every `/devices*` and `/device/v1/*` path is 404 (nothing changes for current users). `"beta"`: device endpoints on; app endpoints only for accounts in `DEVICE_BETA_ACCOUNTS`. `"true"`: on for everyone |
| var | `DEVICE_BETA_ACCOUNTS` | `""` | Comma-separated account IDs |
| var | `DEVICE_MAX_PER_ACCOUNT` | `"5"` | |
| var | `DEVICE_PRECLAIM_DAYS` | `"7"` | Readings before the claim to keep; 0 = none |
| var | `DEVICE_RAW_DAYS` | `"90"` | Raw readings retention |
| var | `DEVICE_KEEP_MONTHS` | `"24"` | Hourly, events, sessions, alerts retention |
| secret | `DEVICE_KEY_WRAP` | | 32 random bytes, base64url. Wraps device keys. Losing it means re-provisioning every device, so keep a copy offline |
| cron | `*/15 * * * *` | | Offline check and held notifications. `scheduled()` tells the two crons apart by `controller.cron`. Check the plan's cron trigger limit |
| secret (fallback only) | `ONCE_HOOK_SECRET`, `ONCE_API_CLIENT_ID`, `ONCE_API_SECRET` | | Only if the 1NCE fallback is switched on. `ONCE_HOOK_SECRET`: 32+ random characters, also set as the webhook's `X-OL-Hook` header in the 1NCE portal. The API pair is a 1NCE OAuth2 client (1.4) |
| 1NCE portal (owner) | APN, IMEI Lock, monthly data limit, Auto Top-Up | | Section 1.7. Not server configuration, listed so it is not forgotten |
| secret (phase 2) | FCM and APNs credentials | | Only when real push is built |
| var | `OTA_ENABLED` | `"false"` | Firmware updates (3.7). `"false"`: no offers, `GET /device/v1/firmware/*` is 404. `"beta"`: only devices on the beta channel. `"true"`: all channels. Needs `DEVICES_ENABLED` on as well |
| var | `OTA_PUBKEY` | `""` | The production signing key's public half: the base64 text between the `BEGIN PUBLIC KEY` lines of `keys/ota-signing-pub.pem` (DER SubjectPublicKeyInfo). Public, so a var, not a secret. Unset: every image upload is refused |
| R2 binding | `OTA_BUCKET` | placeholder bucket name | A private bucket for firmware files (no public access, no `r2.dev` URL). Only the Worker reads and writes it |

---

## 10. Open items

| Item | Status |
|---|---|
| Bytes per HTTPS upload (resumed and full) on the real modem, SIM and zone; Cloudflare's actual response headers (NEL / Report-To) | **UNVERIFIED**, test 8 |
| Modem TLS session cache across PSM and across `CFUN=4`; TLS 1.3 support | **UNVERIFIED**, test 8 |
| Energy per upload, HTTPS vs CoAP | **UNVERIFIED**, test 8 |
| Whether the modem's credential storage holds all the Cloudflare root CAs | **UNVERIFIED**, bench |
| `AT%XCONNSTAT` on the nRF9151 modem firmware | **UNVERIFIED** |
| Cloudflare session ticket lifetime today (18 h in an older blog post) | **UNVERIFIED** |
| 1NCE: PSM/eDRX granted on the visited networks (US and EU); exact rounding rule (the docs say "nearest" but the example rounds up) | **UNVERIFIED**, ask 1NCE / test |
| 1NCE Cloud Integrator payload field names | Done 2026-11-18: `payload.value` (base64) with `payload.encoding = "base64"`, per 1NCE's output-format page; the Worker and its tests use it |
| 1NCE: does `iot.1nce.net` work on new Platform 2.0 SIMs, or only `sensor.net`; is an IPv4v6 PDN request accepted | **UNVERIFIED**, ask 1NCE before the SIM order; firmware sets no APN yet (1.7) |
| 1NCE OS on the US breakout (Dev Hub says yes, Service Description says Frankfurt only); DTLS Connection ID on `coap.os.1nce.com`; whether the 1NCE OS API paths move with Management API v1's retirement at the end of 2026 | **UNVERIFIED**, ask 1NCE; only matters for the fallback (1.4) |
| Breakout for EU devices on a 1NCE Inc. account (US breakout today) | Owner decision: ask 1NCE support or buy EU SIMs from 1NCE GmbH (1.7) |
| Whether AT&T / T-Mobile need extra approval for an nRF9151 product on a roaming 1NCE SIM (PLMN 901-40) | **UNVERIFIED**, ask 1NCE |
| Firmware: APN from factory config, PDN-reject back-off, jitter, 96 frames a day (1.6, 1.7) | To do in the firmware |
| CAN session metrics: none decoded yet; registry is provisional | Discovery log first (design 7.5) |
| Push (FCM/APNs) on the server | Phase 2, owner decision |
| Workers plan (Free vs Paid) for D1 rows and cron triggers at fleet size | Owner decision once past ~150 devices |
| Privacy page lines for device data and retention | Owner, public page |
| QR link opening the Android app: on Android 12+ the camera opens the browser unless the link is a verified app link (`autoVerify` plus `/.well-known/assetlinks.json` on oceanlive.org with the Play signing certificate), or a small `/d` page offers an "Open in Ocean Live" button. Until then the Android app's Add screen offers typing the values or pasting the copied link | Owner decision |
| Car-awake threshold floor (12.8 V, key 10): a lead-acid/AGM battery's surface charge may sit near 12.8-13.0 V after the car sleeps, so the device would count the car as awake (more uploads and 12V draw, CAN domain powered; no CAN transmit). The Android editor warns below the 13.0 V default | **UNVERIFIED**, test 8; raise the floor in server and firmware limits if it shows |
| OTA: image sizes (TF-M, application), swap time, `mcuboot_swap_type()` values, MCUboot security-counter check with swap using move, modem delta sizes and file names, bytes on the air per update | **UNVERIFIED**, bench tests B1-B9 in `ota-design.md` 11, before the first production MCUboot is flashed |
| OTA: MCUboot key-hash TLV = SHA-256 of the DER public key, signature TLV = DER ECDSA over SHA-256 of header + image + protected TLVs (the server's upload check relies on both) | **UNVERIFIED**; the first upload of a real signed image settles it (the server reports the key hash it found) |
| OTA: Cloudflare keeps the connection open after a POST without `Connection: close`, so the GETs can follow | **UNVERIFIED**, test 8; if not, the device downloads nothing and reports no progress (no harm, no extra connection) |

---

## Sources

1NCE (checked 2026-11-16):
- UDP endpoint: https://help.1nce.com/docs/1nce-os/1nce-os-device-integrator/device-integrator-udp/
- CoAP endpoint: https://help.1nce.com/docs/1nce-os/1nce-os-device-integrator/device-integrator-coap.md
- Cloud Integrator features and limits: https://help.1nce.com/docs/1nce-os/1nce-os-cloud-integrator/cloud-integrator-features-limitations/
- Device Controller features and limits: https://help.1nce.com/docs/1nce-os/1nce-os-device-controller/device-controller-features-limitations.md
- Data rounding per PDP session (Platform 2.0): https://help.1nce.com/platform-migration/feature-changes/data-service.md
- 1NCE OS included in the Lifetime Flat: https://1nce.com/en-eu/1nce-os/included-in-1nce-connect

1NCE (checked 2026-11-18):
- Price lists: https://a.storyblok.com/f/335000/x/7e961024e2/1nce_inc_price_list_en.pdf (1NCE Inc.), https://a.storyblok.com/f/335000/x/bed0f1009c/1nce_gmbh_price_list_en.pdf (1NCE GmbH)
- Connect terms (grace period, quota exhaustion, 18-month rules): https://a.storyblok.com/f/335000/x/4d0b913621/1nce-connect-service-specific-terms-gtcs-01_2026.pdf
- Service Description (Auto Top-Up, monthly limits, 1NCE OS breakout): https://a.storyblok.com/f/335000/x/99f92a5140/1nce-global-service-description-en.pdf
- Cloud Integrator output format: https://help.1nce.com/docs/v2/1nce-os/1nce-os-cloud-integrator/cloud-integrator-output-format.md
- Cloud Integrator webhook configuration (headers, placeholders, source IPs): https://help.1nce.com/docs/v2/1nce-os/1nce-os-cloud-integrator/cloud-integrator-webhook-configuration.md
- Cloud Integrator failure event: https://help.1nce.com/docs/v2/1nce-os/1nce-os-cloud-integrator/cloud-integrator-failure-event.md
- CoAP endpoint, bootstrap and PSK: https://help.1nce.com/docs/v2/1nce-os/1nce-os-device-integrator/device-integrator-coap.md ; set a PSK: https://help.1nce.com/api/1nce-os/create-pre-shared-device-key.md
- Device Controller API: https://help.1nce.com/docs/v2/1nce-os/1nce-os-device-controller/device-controller-api.md
- APN (Platform 2.0): https://help.1nce.com/docs/v2/connectivity-services/connectivity-services-data-services/data-services-apn.md ; migration: https://help.1nce.com/platform-migration/feature-changes/apn.md
- Data blocked when a limit is reached: https://help.1nce.com/docs/v2/connectivity-services/connectivity-services-data-services/data-services-features-limitations.md
- How data is counted: https://help.1nce.com/docs/v2/connectivity-services/connectivity-services-data-services/data-services-data-volume.md
- Internet breakout, NAT timeouts and regions: https://help.1nce.com/docs/v2/network-services/network-services-internet-breakout.md , https://help.1nce.com/platform-migration/feature-changes/internet-breakout.md
- No harm to network: https://help.1nce.com/docs/v2/connectivity-services/connectivity-services-no-harm-network.md
- SMS limits: https://help.1nce.com/docs/v2/connectivity-services/connectivity-services-sms-services/sms-services-features-limitations.md
- Coverage list (Oct 2026): https://a.storyblok.com/f/335000/x/8f7999b185/1nce-coverage-en.pdf
- Management API auth on Platform 2.0: https://help.1nce.com/platform-migration/api-migration.md

Cloudflare:
- Session ticket keys rotated hourly, 18 h maximum session lifetime (older posts): https://blog.cloudflare.com/tls-1-3-overview-and-q-and-a , https://blog.cloudflare.com/microsoft-tls-downgrade-schannel-bug/
- Session resumption turned off for zones with mTLS: https://blog.cloudflare.com/resolving-a-mutual-tls-session-resumption-vulnerability/
- Certificate authorities (Let's Encrypt, Google Trust Services, SSL.com; Sectigo for backup; choosing a CA needs Advanced Certificate Manager): https://developers.cloudflare.com/ssl/reference/certificate-authorities/
- D1 limits and pricing: https://developers.cloudflare.com/d1/platform/limits/ , https://developers.cloudflare.com/d1/platform/pricing/

Nordic:
- Modem socket options (`NRF_SO_SEC_SESSION_CACHE`, `NRF_SO_SEC_DTLS_CID`, `NRF_SO_SEC_DTLS_CONN_SAVE`, `NRF_SO_KEEPOPEN`): https://nrfconnectdocs.nordicsemi.com/ncs/latest/nrfxlib/nrf_modem/doc/sockets/socket_options_func.html

Repo: `ask-proxy/src/auth.ts` (sessions, account deletion, PATCH override), `ask-proxy/src/index.ts` (routing, cron, KV counters), `ask-proxy/src/admin.ts` (admin host rules), `ask-proxy/migrations/0001-0008`, `android/app/src/main/java/com/justicemw/oceanlive/obd/Pids.kt` (what the app reads).
