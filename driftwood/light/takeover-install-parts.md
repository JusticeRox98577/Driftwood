# Takeover box: install parts list (v0.1, 16 Nov 2026)

Research only. Nothing has been bought and nobody has been contacted. Prices are listings seen on 16 Nov 2026, so recheck them before ordering. UNVERIFIED means a claim is not confirmed. Codes are final (owner, 16 Nov 2026): the ICC's centre-screen port is green, **Code E**; the car's screen cable ends in a water-blue plug, **Code Z**; Pulse's extension has a green E end. Background: `screen-takeover-plan.md`, `photos/README.md`.

## 1. Check on the car first (12 V disconnected as the manual describes)
- **Count the HSD cables** from the ICC to the screen. We expect one, on the green port. If there are two, buy two of every HSD item below.
- **Check the gender.** Photograph the green port and the car's water-blue plug face-on and from the side.
  - Expected: the port shows 4 pins in a metal sleeve (a male header); the car's plug shows 4 holes (a female jack). Pulse's green end looks female in the photo.
  - If you see the opposite, every gender in this list flips.
- **Check the code from the key.** The green port takes both Pulse's green plug and the car's water-blue plug. That proves it is E, not O (light green) or L (yellow green), because those cable-up codes don't accept a Z plug.
  - Don't mistake Z water blue for C signal blue.
  - Fit-test one genuine E header (Section 3) against the car's plug and against Pulse's plug. Each should go in with a normal click. Never force a plug: the coding holds 80 N or more, and forcing it can break the ICC's header.
- **Size the #28 wire.** Measure its insulation diameter with calipers: about 1.0-1.2 mm is 24-26 AWG; about 1.2-1.6 mm is 20-22 AWG (UNVERIFIED).

## 2. HSD cables (genuine 100 Ohm star quad, Dacar 535 class, gold contacts, wired 1:1)
The end that goes into the ICC is **female** (Rosenberger D4K, "jack"). The part that accepts the car's plug is **male** (D4S, "plug" or header). A Z female end fits the green port: the car's own cable does exactly that.

| Use | Part | Price and link |
|---|---|---|
| **Connector saver and margin test (buy first).** Female end into the ICC, male end takes the car's plug, like Pulse's extension | Z male-female, 0.5 m, Plinkwirekb, Rosenberger D4S10A/D4K10A-1D5A5-Z (genuineness UNVERIFIED) | $33.99 at https://www.ebay.com/itm/800759340886, or £26.36 at https://www.amazon.co.uk/Plinkwirekb-Male-to-Female-Blue/dp/B0F1XPXB7G |
| Same use, from a distributor | Amphenol RF HSDSJZSPZ06-17, Z, 1 m | $68.52 at https://www.digikey.com/en/products/result?keywords=HSDSJZSPZ |
| **Prototype lead, ICC to box** | Z female-female, Plinkwirekb D4K10A-1D5A5-Z | 1 m €36.90 at https://www.amazon.de/Original-Rosenberger-D4K10A-1D5A5-Z-HSD-Kabel-FPD-Link/dp/B0F1XMS49B; 0.5 m at https://www.amazon.com/dp/B0FGJ7FLST (price not read) |
| **Production pigtail** (Code E, so it fits only the green port) | Adam Tech HSD-04E-S-SD-SG-C4 field-fit E jack on Dacar 535-2 cable (fit with Rosenberger headers UNVERIFIED), or Rosenberger D4K10A-1D5A5-E crimp jack (price on request, needs the crimp tool) | $5.86 at https://www.digikey.com/en/products/detail/adam-tech/HSD-04E-S-SD-SG-C4/12139189 |

- **Label any Z lead "GREEN PORT ONLY".** A Z lead also fits the blue, bordeaux and black ports.
- **Margin test:** in Park, put the 0.5 m saver between the ICC and the car's plug, then the 1 m one. If the screen, touch and reverse camera stay clean, the box's added loss (about 1 dB, UNVERIFIED) is very likely fine.
- **Avoid:**
  - generic "4C AWG26 shielded" cables;
  - 6-pin "HSD 4+2P" parts;
  - cable-up codes (G-O, "R/A K coded");
  - single-coax FAKRA leads;
  - USB-pinned HSD cables;
  - male-male or female-female adapters stacked in the path.

## 3. HSD jacks for the box (male PCB headers, 100 Ohm, rated DC-2 GHz)

| Part | Price and link | Notes |
|---|---|---|
| **Rosenberger D4S20L-40MA5-E (pick)** | $8.60 at 1, 112 in stock, https://www.digikey.com/en/products/result?keywords=D4S20%20Rosenberger%20E | Pin-in-paste; can sit flush in the enclosure wall |
| Rosenberger D4S20G-400A5-Z | $10.42 at 1, 3,518 in stock, https://www.digikey.com/en/products/detail/rosenberger/D4S20G-400A5-Z/7927223 | Also takes the car's Z plug |
| Rosenberger D4S20D-40MA5-E | About $6-7 (UNVERIFIED) | LCSC C7264114, for JLCPCB assembly |

**How many:** 2 for the prototype box (one input from the ICC lead, one for the car's plug), 2 for a 1:1 pass-through test board with DC test pads, plus 1-2 spares. In production, 1 header plus the E pigtail.

## 4. Wire tap on #28 (sense only)
- **Where:** a straight run 10-15 cm back from the ICC connector. Not in the backshell and not in a bend.
- **Tap:** Posi-Tap PTA2426 (24-26 AWG) at $1.26, or PTA2022 (20-22 AWG) at $1.42, from https://www.easternbeaver.com/?p=2316.
  - The car's wire is not cut or stripped. To remove the tap, unscrew it and tape the pin-hole.
  - Practise on scrap wire of the same size. Hand-tighten only.
- **At the tap**, within 50 mm, built on the bench:
  1. Littelfuse 0251.250MXL, 250 mA (only if #28 is a 12 V line): https://www.digikey.ca/en/products/detail/littelfuse-inc/0251-250MXL/700699
  2. Then 2 x Vishay MBA02040C1003FCT00, 100 kOhm, in series, $0.21 each: https://www.digikey.com/en/products/detail/vishay-beyschlag-draloric-bc-components/MBA02040C1003FCT00/5062186
  3. Seal in 3M EPS-300 1/8 in adhesive-lined heat shrink, $16.68 per 4 ft: https://www.digikey.ca/en/products/detail/3m/EPS-300-1-8-BL48-BX/4517788
  4. Run 22 AWG twisted pair to the box.
- **Box end:** 47 kOhm pull-down and 10 nF into a TI SN74LVC1G17. No pull-up anywhere. An open lead must read as "relay off".
  - If #28 stays live while the car sleeps, use about 2 x 1 MOhm plus 470 kOhm instead, to stay inside the sleep budget.
- **Wrap** the tap with tesa 51036 cloth tape, 19 mm, about $7.39 at TME: https://www.tme.com/us/en-us/katalog/fixing-tapes_113378/params/b138_width/p1454017_19mm/
- **Don't use** Scotchlok IDC connectors or T-taps (made for thicker wire, and they cut fine strands), and don't solder-splice.

## 5. Tools
- Calipers
- 10 MOhm DMM
- Plastic trim tools
- Klein 11057 stripper, $21-31: https://www.digikey.com/en/products/detail/klein-tools-inc/11057/6804879
- Pinecil V2 iron, $25.99 (for the bench-built tap module only)
- Wagner HT1000 heat gun, $22-25
- An HSD crimp tool, only for production E pigtails (price not found)

## 6. Install cautions
- **Disconnect the 12 V battery first,** as the manual describes, and wait the time it states. Never plug or unplug at the ICC with the car awake. Stay away from yellow SRS connectors.
- **Don't kink HSD.** No sharp bends near the plugs, no pulling on the cable, nothing crushed under trim, no tight cable ties. Push each plug in straight until it clicks.
- **Keep extensions short:** 0.2-0.5 m, at most one saver, no stacked adapters.
  - HSD is rated for only 25 mating cycles. Plug into the ICC once and do all swaps at the saver.
- **The screen must work normally with the box unplugged.** The car's water-blue plug goes straight back into the green port.
  - Before refitting the trim, check screen, touch and reverse camera that way, and again with the box fitted but unpowered.
  - Keep the stock cable routing so a restore takes minutes.
- **The #28 tap is sense-only:** at least 100 kOhm at the tap, never driven, never grounded at the tap, and fused if #28 is a 12 V line.
