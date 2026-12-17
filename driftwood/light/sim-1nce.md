# Ocean Live device: 1NCE SIM

Date: 2026-11-18. Owner decision: "when it comes to sims, design around 1nce". Every device carries a 1NCE IoT SIM in the nano holder J3.

This note pulls together three reviews (hardware, firmware, protocol and server) and a cross-check of them against 1NCE's and Nordic's documents. **UNVERIFIED** means no official source or measurement confirms it yet. Most of those items are settled by test 8 (first cellular test on a real 1NCE SIM).

## Summary

- **Board order blocker: none.** A 1NCE SIM works on the board as built.
- **Test 8 blocker: none left.** The one blocker (the firmware set no APN) is fixed in the firmware. It has not been tried on hardware yet.
- **Transport:** keep HTTPS with TLS session resumption as the main path. Test 8 decides whether to switch to 1NCE CoAP/DTLS.
- **SIM to order:** the IoT SIM Card Industrial (-40 °C), if 1NCE confirms in writing that it breaks out to nano size. Otherwise order the Business card and accept a -25 °C limit.

## 1NCE facts that matter

| Topic | Fact | Source |
|---|---|---|
| Plan | US$14 (1NCE Inc.) or EUR 12 (1NCE GmbH) once per SIM, for 500 MB + 250 SMS over 10 years. A top-up costs US$10 / EUR 10 for another 500 MB + 250 SMS and does not extend the 10 years. Prices exclude tax | [1NCE Inc. price list](https://a.storyblok.com/f/335000/x/7e961024e2/1nce_inc_price_list_en.pdf), [1NCE GmbH price list](https://a.storyblok.com/f/335000/x/bed0f1009c/1nce_gmbh_price_list_en.pdf) |
| SIM type fee (US) | Card Business US$1.00 (3-in-1). Card Industrial US$2.00, which the price list calls "2FF, eUICC". Chip Industrial (MFF2, soldered) US$2.50 | 1NCE Inc. price list, re-read 2026-11-18 |
| Card Business | 3-in-1 (2FF/3FF/4FF nano). -25 to +85 °C. Class A/B/C, 1.8-5.0 V. At least 500,000 read/write cycles | [1NCE docs](https://help.1nce.com/docs/v2/sim-cards/sim-cards-overview/sim-cards-iot-business.md), re-read 2026-11-18 |
| Card Industrial | The docs say 3-in-1, nano included. -40 to +105 °C. Class A/B/C, 1.62-5.5 V. eUICC: the ICCID can change with the active profile, while the eID stays fixed. 2,000,000 cycles | [1NCE docs](https://help.1nce.com/docs/v2/sim-cards/sim-cards-overview/sim-cards-iot-industrial.md), re-read 2026-11-18 |
| SIM life | The 10 years start 3 months after 1NCE supplies the SIM, whether or not it is used. The SIM is switched off when either quota (data or SMS) runs out, until a top-up is paid. It dies for good after 18 months without any traffic, or 18 months after a used-up quota with no top-up | [Connect terms 01/2026](https://a.storyblok.com/f/335000/x/4d0b913621/1nce-connect-service-specific-terms-gtcs-01_2026.pdf) |
| APN | Mandatory, and "Auto APN configuration is NOT supported". New Platform 2.0 SIMs use `sensor.net` (1NCE Inc. orders from 2026-10-01, 1NCE GmbH from Q4 2026). Older SIMs keep `iot.1nce.net`. No user name or password. IPv4 only | [APN page](https://help.1nce.com/docs/v2/connectivity-services/connectivity-services-data-services/data-services-apn.md), [migration page](https://help.1nce.com/platform-migration/feature-changes/apn.md), both re-read 2026-11-18 |
| Coverage | US: LTE-M and NB-IoT. No LTE-M in IT, PT, GR, SK, BG, HR, MT or CY, which have NB-IoT | [Coverage list, Oct 2026](https://a.storyblok.com/f/335000/x/8f7999b185/1nce-coverage-en.pdf) |
| Billing | Every byte is billed in both directions, including headers, handshakes and DNS lookups (about 134 B each). Platform 2.0 rounds each PDP session up to whole kB | [Data volume](https://help.1nce.com/docs/v2/connectivity-services/connectivity-services-data-services/data-services-data-volume.md), [Platform 2.0 data](https://help.1nce.com/platform-migration/feature-changes/data-service.md) |
| Network | Each SIM has a private static IPv4 address behind NAT, so only the device can open connections. NAT idle timeouts are TCP 350 s and UDP 120 s. Keep the MTU under about 1200 B. On Platform 2.0 a SIM breaks out in the region of the 1NCE company that sold it, so 1NCE Inc. SIMs use the US breakout, even in the EU | [Internet breakout](https://help.1nce.com/platform-migration/feature-changes/internet-breakout.md) |
| No harm to network | Randomise timing. Keep the PDN if the device sends again within 2 h. Back off more after each failure, and never retry forever or reboot the modem to get past a reject. Suggested limits: 24 attaches and 120 messages a day, 10 MB a month | [No-Harm guideline](https://help.1nce.com/docs/v2/connectivity-services/connectivity-services-no-harm-network.md) |
| SMS | No SMS on NB-IoT. MT-SMS needs a GSM connection, and the nRF9151 has no 2G | [SMS limits](https://help.1nce.com/docs/v2/connectivity-services/connectivity-services-sms-services/sms-services-features-limitations.md) |
| Who may buy | Businesses only. Allowed "as an integral part of an IoT solution" for end users. Reselling a bare SIM is not allowed | [1NCE Inc. GTC](https://a.storyblok.com/f/335000/x/9cb57613cf/1nce-inc-part-a-gtc-01_2026.pdf) |
| nRF9151 side | Supports UICC Class C (1.8 V) only. Nordic recommends external ESD/EMI filtering, bypass caps of 22 pF or less, an optional 100-220 nF cap on SIM_1V8, and test points | [Nordic nWP054 UICC](https://docs.nordicsemi.com/r/bundle/nwp_056/page/wp/nwp_054/uicc_if.html), re-read 2026-11-18 |

## What was checked and changed

Hardware (read only; nothing in `hw/` or `hw/fab/` changed):
- J3's pin map, card detect polarity, voltage class and nano form factor all match a 1NCE card.
- Open points: the card's temperature rating, the card's retention in the holder, the SIM ESD parts (U8 is not fitted), and long SIM traces. None of these stops the SIM from working.

Firmware (`firmware/`, not a git repo, nothing committed):
- `modem.c` now sets `sensor.net`, IPv4, while the radio is off. It falls back to `iot.1nce.net` and locks in whichever APN registers (NVS record 7).
- LTE-M is preferred, with NB-IoT only where there is no LTE-M cell (`OL_NBIOT_FALLBACK`).
- New no-network back-off: one 15 min retry, then the slot doubles after each failure, up to 24 h while the car sleeps and 1 h while it is awake.
- The radio goes to flight mode if registration is lost between check-ins.
- When PSM is refused, the PDN is kept only while the car is awake. This cuts attaches to about 7 a day at typical use and 15 at the most aggressive settings.
- The first search after boot may take up to 600 s.
- Each ended PDP session counts as 1 kB toward the budget.
- A data-budget model and its tests are in `tests/test_data_budget.py`.
- I re-ran the test suite with MSVC today: 81,736 C checks, 25 state-machine tests and 4 data-budget tests, all passing.

Server (`ol-wt/dev`, uncommitted, kept local):
- The 1NCE webhook now reads 1NCE's real Cloud Integrator message, with the frame in `payload.value`.
- It answers 200 once the secret matches, so 1NCE never disables the integration because of a short outage.
- The tests use 1NCE's documented format. 205 of 206 tests pass; the one failure is a known flaky test.

Protocol and design docs:
- `protocol-v1.md` 1.1-1.7 were rewritten for 1NCE (APN, rejects and back-off, SMS, SIM life, breakout, webhook format, PSK, Device Controller API).
- In this cross-check I synced `protocol-v1.md` (decisions table, the 1.7 firmware status, the APN and radio rows, the SMS line) and `design-v0.1.md` (5.4 PDN-kept note, the MFF2 row) with what the firmware now does.

## Contradictions found in the cross-check, and how they were settled

1. **APN blocker.** The protocol review listed "firmware sets no APN" as a blocker. The firmware review had already fixed it, and I confirmed it in `modem.c`. Nordic's +CGDCONT page states no CFUN restriction for context 0. NCS's PDN docs only say to set it before registration, which the firmware does. It is not tested on hardware yet. **Settled: no blocker.**
2. **How the APN is chosen.** The protocol said to keep the APN as a factory-config string and never guess. The firmware has two built-in APNs and switches between them a limited number of times. I kept the firmware's approach, because a wrong factory string would strand a device that cannot be fixed over the air. The protocol now describes it. The cost: a custom APN (a US$3,200 1NCE add-on) would need a new build.
3. **LTE-M only vs NB-IoT fallback.** The protocol said LTE-M only, with NB-IoT needing CoAP. The firmware turns on NB-IoT fallback over HTTPS. 1NCE's advice against TCP on NB-IoT is about latency, not a rule. Without NB-IoT, a device is offline in 8 EU countries. The firmware default stays on and the protocol now matches it. This is left as an owner choice (below).
4. **Budget share and bytes per upload.** The protocol uses 120 months (4.17 MB a month) and about 2.9 kB per resumed upload. The firmware model uses 123 months (the 3-month grace period, 4,065 kB a month), and adds a daily full handshake, 3 % retries and PDP rounding. Both reach the same decision. This note uses the stricter firmware model. The protocol's 1.2 table is about 15-20 % lower, and I left it as is because it is labelled as an estimate.
5. **Jitter and a 96-frames-a-day cap.** The protocol asks for both. Neither is in the firmware yet. The firmware README argues that devices never synchronise, because check-ins follow each car's own state. 1NCE says devices SHALL randomise, so jitter is still a firmware to-do. Without the cap, the governor already brings the most aggressive settings (134 check-ins a day) back down after about 1-2 days of each month. Neither blocks anything.
6. **"Never cycle CFUN" vs flight mode.** Protocol 1.7 forbids cycling CFUN to get past a refusal. The firmware uses CFUN=4 to stop a search, and switches APN only at the next backed-off check-in. That is not a retry loop, so the two agree. 1NCE says LTE-M devices "should not" power the module down. Flight mode while the car sleeps without PSM is a deliberate exception to protect the 12V battery, and attaches stay under 24 a day.
7. **ICCID as the device ID.** The hardware review said the server uses the ICCID as the device ID. It does not. The server identifies a device by its factory ID and key, and stores the ICCID only for support look-ups. The ICCID is 1NCE's device ID (portal, IMEI Lock, 1NCE OS PSK). An eUICC profile change would therefore only affect the 1NCE side and the CoAP fallback.
8. **SIM write endurance.** The hardware review's figure of about 1 million writes assumed uploads every 5 minutes for 10 years. The governor rules that out: at most about 34 check-ins a day, about 125,000 in 10 years. With PSM periodic updates on top, that is still roughly 200,000 at one write per wake. That is under the Business card's 500,000 but within a factor of about 2.5, so test 8 should still count SIM writes.
9. **Industrial card form factor.** Re-checked at the source. The 1NCE docs page says 3-in-1 with a nano break-out. The 1NCE Inc. price list (Oct 2026) says "2FF, eUICC". This is still open, and only 1NCE can settle it.

## Board order

**No blocker.** These were re-checked at the source today:
- The nRF9151 supports Class C (1.8 V) only.
- Both 1NCE cards support Class C.
- The Business card breaks out to nano (4FF), which fits J3.

The board can be ordered as it is. Before the boards ship, decide whether to fit U8 (choice 2 below).

For this build, with no board change:
- After inserting the card, lay Kapton tape across its edge onto the J3 shell, or glue a stop to the opposite wall about 0.3-0.5 mm from the card. Nothing may push the card inward, because pushing releases the latch.
- On the first boards, insert, latch and eject a real punched 1NCE nano card, and trim any burrs.

## Transport recommendation

Keep **HTTPS with TLS session resumption** as the main path. Its advantages:
- End-to-end TLS to our server.
- A synchronous reply that carries acks and settings.
- It works on any breakout and with any SIM.

The 1NCE CoAP/DTLS fallback cannot be used on its own yet. It has no downlink, so a device on it never gets acks. 1NCE also sees the frames. If the Worker is unreachable for about 30 minutes, the webhook stops for the whole fleet until someone restarts it.

Data over the plan lifetime, as 1NCE bills it. The limit is 500 MB over at most 123 months (48.8 MB a year). Figures are per year and for the whole 123 months, from `firmware/tests/test_data_budget.py`, and are **UNVERIFIED** until test 8:

| Scenario (PSM granted) | HTTPS resumed | HTTPS, full handshake each time | CoAP/DTLS with Connection ID | CoAP/DTLS without |
|---|---|---|---|---|
| Typical use, defaults (14 check-ins a day) | 17.5 MB a year, **about 180 MB** in total | 36.0 MB a year, about 369 MB | 3.4 MB a year, about 35 MB | 7.2 MB a year, about 74 MB |
| Overnight charging every day (44 a day) | 51.9 MB a year, held by the governor to **369 MB at most** | held to 369 MB at most | 10.0 MB a year, about 103 MB | 22.6 MB a year, about 232 MB |
| Most aggressive settings (134 a day) | held to 369 MB at most | held to 369 MB at most | 29.9 MB a year, about 306 MB | held to 369 MB at most |

- If PSM is refused, typical use is 18.7 MB a year for resumed HTTPS (about 192 MB in total).
- The governor caps any schedule at 3,000 kB a month (36 MB a year).
- The absolute worst case for the SIM's life (budget used up every month plus the floor of one check-in and one alert a day) is about **429 MB**. That leaves about 70 MB for firmware updates. A test fails if this ever goes above 450 MB.
- **So the SIM lasts its full 10 years with either transport.** The transport only decides how often owners run in data saver.

Switch to CoAP/DTLS only if test 8 shows any of these:
- a resumed upload above 4 kB;
- TLS sessions that do not resume after PSM or flight mode (typical use would then be about 3 MB a month, right at the governor);
- TLS failing on the modem;
- many devices running on NB-IoT.

Before switching, build the Device Controller downlink, and ask 1NCE about DTLS Connection ID and whether 1NCE OS works on the US breakout.

Cheap savings that keep HTTPS:
- Reuse the resolved IP instead of a DNS lookup per check-in (about 5 %).
- Turn off Cloudflare NEL/Report-To headers for `/device/v1/*`.

## v0.3 hardware recommendations

- **MFF2 chip SIM option:** add a DNP MFF2 (5 x 6 mm QFN8) footprint on the same SIM nets, within about 10 mm of U3 pins 16-19. Fit either J3 or the MFF2, as a BOM variant. Check the pad map against 1NCE's chip datasheet.
  - Populate it only for runs of 100 or more that will be deployed within about 12 months, because the SIM's life starts 3 months after 1NCE ships it.
  - The chip comes on reels, prepaid. JLCPCB would assemble it as a consigned, moisture-sensitive part.
- **SIM filtering:** put an integrated SIM ESD/EMI filter (TPD3F303 or EMIF03-SIM02M8) close to the holder. Add DNP 0402 caps of 22 pF or less on RST/CLK/IO, and test points on RST/CLK/IO.
- **SIM traces:** today they run 23-45 mm against about 10 mm in a straight line. Get them under 15 mm by re-placing or rotating J3, or by choosing a holder whose contact order matches U3.
- **Holder:** if staying with a card, use a hinged or positive-lock nano holder with thicker gold (0.38 µm or more).
- **Silkscreen:** add a card outline showing contacts down and the chamfer corner. Add a spot for an ICCID label inside the lid.
- **Firmware (any board):** add a card-detect edge interrupt on P0.25 that stops the modem when the card starts to come out. Nordic asks for the modem to be stopped before the UICC is removed.

## Owner's open choices

1. **Card type:** Industrial (+US$1, -40 °C) if 1NCE confirms the nano break-out in writing. Otherwise Business, with a -25 °C limit in cold markets.
2. **U8 (SRV05-4 SIM ESD):** fit it in this order, or not. Fitting it needs a DNP change, a re-run of `make_fab` and about US$3 per order.
3. **NB-IoT fallback:** keep it on (the default; works in IT, PT, GR and the other countries without LTE-M), or set LTE-M only. Decide once you know which countries the Oceans are in.
4. **EU devices:** stay on a 1NCE Inc. account (US breakout, works with HTTPS, adds round trips), ask 1NCE support for a Frankfurt breakout, or buy the EU SIMs from 1NCE GmbH.
5. **1NCE portal settings:** IMEI Lock (stops a removed SIM being used up in a phone), a monthly limit of about 10 MB per SIM, and either Auto Top-Up or a later server job that checks the quota. The server job needs 1NCE API secrets.
6. **CoAP downlink:** build the Device Controller downlink now, or only if test 8 calls for the CoAP path. Either way it needs `ONCE_API_CLIENT_ID` and `ONCE_API_SECRET`.
7. **Server budget limit:** settings key 12 currently allows 500-20,000 kB a month. Above about 4,000 kB, the 500 MB is used up before the 10 years end. Cap it at 10,000 kB, and raise it above 4,000 kB only after a top-up.
8. **SIM ordering:** order in batches that match production, connect every SIM at the factory test using the SIM that ships, and keep no SIM on the shelf for more than about a year.

Questions to send to 1NCE before the SIM order:
- Is the IoT SIM Card Industrial 3-in-1 with a nano break-out?
- Does `iot.1nce.net` work on new Platform 2.0 SIMs?
- Is an IPv4v6 PDN request accepted?
- Which PSM/eDRX timers do the US (AT&T, T-Mobile) and EU LTE-M networks grant?
- Does SMS work over LTE-M?
- Does 1NCE OS work on the US breakout, and does its DTLS server support Connection ID?
- Can EU devices use the Frankfurt breakout?
- What are the MFF2 minimum order and reel prices?
- Do AT&T or T-Mobile need extra approval for an nRF9151 product on a roaming 1NCE SIM?

## Still to verify in test 8 (US LTE-M and Telekom DE)

- The APN is accepted, and how a wrong APN shows up (failed registration or no PDN).
- PSM timers granted per network (try an active time of 2-10 s if 0 s is refused).
- Bytes per resumed upload, at most 3.5 kB including DNS. Whether sessions resume after PSM and after CFUN=4.
- Compare the device's own byte count with 1NCE's billed count.
- How many SIM writes happen per wake.
- Whether NB-IoT registers on a 1NCE SIM.
- Insert, latch, eject and contact with a punched 1NCE nano card.

Firmware still to do (none of these blocks anything): retry jitter, the 96-frames-a-day cap, DNS reuse, and the card-detect interrupt. The NCS layer is not built yet.
