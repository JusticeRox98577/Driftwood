# Custom display interface: options for the Ocean's centre screen

Status: research only (Nov 2026). Nothing bought, downloaded or tested yet. Facts carry a source link. Anything marked **UNVERIFIED** is a guess or a claim no public source confirms.

Goal: show Ocean Live live-data screens, and ideally wireless CarPlay / Android Auto and other apps, on the Ocean's 17.1" centre display (the "ICC" screen), similar to what OceanLink Pulse does. We don't copy Pulse's design. We only use the public facts about how it works.

---

## 1. What the car allows

### Confirmed (public sources)

- **No CarPlay or Android Auto from the factory.** Fisker never shipped it. Pre-launch coverage only had "unofficial confirmation", and Fisker's own release notes don't mention it.
  - https://www.motorbiscuit.com/2023-fisker-ocean-apple-carplay
  - https://develop.motorbiscuit.com/2023-fisker-ocean-android-auto
  - https://www.fiskerinc.com/software-release
- **Stock "Apps" page:** streaming apps only, video only in Park, no app store, no third-party apps. https://fisker-ocean-manual.pages.dev/manual/infotainment/apps/apps/
- **OV Loop is now the only authorized software provider.** American Lease and the bankruptcy trustee hired it after Fisker's Chapter 7. It runs OTA, LTE and the cloud. It has also disabled the old third-party APIs (OceanLink Pro is no longer supported), and only its O Loop app can reach the vehicle. https://ocean.ovloop.com/
- **OV Loop OS 2.6** costs $499 one-time and needs OS 2.5 ($299) first. It adds Android Auto and CarPlay **through a USB hardware kit**, plus phone mirroring, "Autokit integration", Hollywood Mode and remote power on. https://ocean.ovloop.com/
  - The kit is included for US orders. Outside the US you buy a **Carlinkit CPC200-CCPA** adapter and a specific 30 cm USB 3.0 Y-cable. Only those exact parts are tested.
  - The kit plugs into the service USB port in the front wall of the centre console. Bluetooth connections to the Carlinkit adapter are not supported.
    - User guide: https://ovloop.com/wp-content/uploads/2025/12/Ocean-Loop-OTA-2.6-UserGuide-rev1.5.pdf
    - Forum summary: https://www.oceanforums.com/threads/os-2-6-sneak-peek.3354/
- **OV Loop OS 2.7** (upcoming, $299) adds a "Landscape AI Box" mode. It needs an AI box the owner buys, and it streams over the phone's hotspot. https://ocean.ovloop.com/
- **The CCPA is a dongle for Android head units.** The head unit runs the AutoKit app, and the dongle handles the phone side.
  - https://manuals.plus/ae/1005003092956975
  - https://autokitcarplay.com/products/autokit-carplay-adapter-for-android-car-stereo
- **USB ports:** 1x USB-A and 1x USB-C in the front console storage, which "support device charging and data transfer". There are also 2x USB-C at the rear of the console, but their data support isn't stated. The manual warns against hubs. https://fisker-ocean-manual.pages.dev/manual/driving-and-operating/accessory-connections/usb-connections/
- **No public video input, developer mode or sideloading on the ICC.** The cameras are factory only. https://fisker-ocean-manual.pages.dev/manual/infotainment/apps/apps/
- **How OceanLink Pulse connects (from its public install guide):**
  - Pull fuse RF22 (15 A) to power down the ICC.
  - Plug the Pulse harness inline at the ICC's **HSD** (high-speed automotive data) connectors.
  - Tap "cable #28" on the ICC connector.
  - Connect CAN at Spider Port pins 11, 12, 13 and 14.
  - Move the ICC fuse into the Pulse cable and power Pulse from the fuse box.
  - Pulse mounts in the centre console, has its own modem and runs Android apps. Early testing ran EV Play (the Rivian product) on the ICC.
  - Sources: https://www.oceanlinkpulse.com/ , https://tidal-wave.eu/oceanlink-pulse (about €544 incl. VAT), https://fiskeroa.com/articles/fisker-ocean-buying-guide/
- **EV Play (Rivian) works the same way.** It's an Android box that taps the car's video and CAN connectors.
  - The touchscreen keeps working, and a remote toggles between the native UI and the box UI.
  - It returns to the native UI in Reverse so the backup camera shows.
  - Price $399.
  - https://insideevs.com/news/769544/rivian-r1s-r1t-carplay-ev-play-device/
- **An Ocean live-data launcher for AI boxes already exists.** "Ocean Rider" reads data through a vLinker FD+ OBD dongle. https://buymeacoffee.com/unfiskered/ocean-rider-feature-list?l=en

### UNVERIFIED

- The ICC's operating system. It is branded "Ocean OS", and the screen comes from Foxconn/Sharp. The OS is probably Android/AOSP, since it can host Carlinkit's AutoKit app, but no public source says so.
  - https://techcrunch.com/2021/11/17/the-all-electric-fisker-ocean-suv-debuts-with-a-rotating-screen-from-foxconn
  - https://www.cbtnews.com/sharp-to-supply-infotainment-screens-for-fisker-and-why-it-matters/
- What travels on the HSD lines (probably LVDS, FPD-Link or GMSL video between the ICC computer and the panel), how touch is passed through, and what "cable #28" carries (probably wake or ignition). None of this is public.
- Whether an AI box works on OS 2.6 (CCPA path) or only on OS 2.7's landscape mode. OV Loop names no tested AI box model.
- Whether the console USB ports lose power when the car sleeps.
- A German forum screenshot listing "OS 3.00" with CarPlay and Android Auto. The page returned 404. https://www.fisker-ocean-forum.de/forum/user-post-list/420-fo101/?pageNo=86
- Fisker GmbH's EU product guide (Dec 2025) reportedly lists the OS 2.6 CarPlay / Android Auto upgrade. The PDF wouldn't render, so this comes from a search summary only. https://www.fisker-service.com/wp-content/uploads/2025/12/FiskerOcean_ProductGuide_v12.2025.pdf
- Pulse's hardware price history (an older forum post said $399, later about +$100 because of memory costs). The forum thread was behind a bot wall. https://www.oceanforums.com/threads/need-help-with-fisker-ocean-info.3129/
- **Driver display:** no public method or product puts custom content on it.

---

## 2. Options (ranked)

Every option keeps the Ocean Live device itself as the data source: 4 CAN buses via DLC1, plus cellular. Only the screen path changes.

### Option 1: Ocean Live on CarPlay / Android Auto via the phone (recommended first)

**How it works.**
- The Ocean Live device sends live data to the phone over Bluetooth LE, with our cloud as the fallback.
- The phone's existing Ocean Live CarPlay / Android Auto screen then shows on the car's display through OV Loop's OS 2.6 + Carlinkit kit.

**What the owner sees.**
- Ocean Live screens on the centre display, using the CarPlay / Android Auto templates (lists, grids, info panes, not free-form gauges).
- Normal CarPlay / Android Auto (maps, music, messages) works alongside, provided by OV Loop's kit.

**Cost per device:** $0 added to our hardware bill of materials. The owner pays OV Loop $499 for OS 2.6, plus $299 for 2.5 if they don't have it, plus about €35-54 for the CCPA and Y-cable outside the US. Adapter prices:
- https://aio.lv/en/product--carlinkit-cpc200-ccpa--10686184.md
- https://geizhals.at/carlinkit-ccpa-a3537779.html

**Effort:** about 1-3 weeks to feed BLE live data into the existing CarPlay / Android Auto screens (estimate).

**Licensing.**
- Nothing new for the car side, because Carlinkit and OV Loop hold that.
- On the app side, the screens must stay inside the category our CarPlay entitlement and Android Auto listing are approved for.
  - https://developer.apple.com/carplay/
  - https://developer.android.com/training/cars/apps
- **UNVERIFIED:** which category the current Ocean Live CarPlay / Android Auto UI is approved under.

**Risks to the car.**
- No wiring at all.
- The Ocean Live device must only advertise and talk over BLE while the car is awake. No polling or reconnect loops while parked, per our car-sleep rule.
- No added 12 V load beyond our own device.

**Limits.**
- Needs the owner to have bought OS 2.6.
- Template UI only.
- The phone has to be in the car.

### Option 2: An Ocean Live "car dashboard" app on an Android AI box (optional accessory)

**How it works.**
- The owner buys an Android AI box and plugs it into the same USB path. We publish a landscape, full-screen, touch-friendly Ocean Live Android app (or an "AI box mode" in the existing Android app).
- The app gets data from our device over BLE, or from the cloud through the box's own SIM or the phone's hotspot.
- Sideloading an APK is reported to work on the Carlinkit Tbox Plus. https://www.carplaylife.com/video/carlinkit-t-box-plus-carplay-android-11-ai-box-review/

**What the owner sees.**
- A full Ocean Live dashboard (free-form gauges, charts, anything we design) on the big screen.
- Any other Android apps the box can run, plus CarPlay / Android Auto from the box.
- This is the closest to the "Pulse experience" without touching wiring.

**Cost per device:** $0 to our BOM if it stays an accessory the owner buys. Example boxes:

| Box | Price |
|---|---|
| Carlinkit R2 | ~$109 |
| Tbox Lite | ~€80 |
| Tbox Plus | ~$220-285 |
| Tbox Ultra / Ultra 2 / Ultra 3 | ~$259-300 |

Bundling a box would add $109 or more and break the under-$100 device target. Sources:
- https://www.carplaylife.com/review/is-the-carlinkit-r2-the-best-value-carplay-ai-box-in-2025/
- https://www.autogarsas.lt/en/products/carlinkit-tbox-lite-carplay-android-auto-bevielis-adapteris
- https://audi.carlinkitfactory.com
- https://www.desertcart.nl/products/662485933-tbox-plus-android-13-0-carplay-box-for-wired-carplay

**Effort:** about 2-4 weeks for the landscape kiosk screen and BLE pairing (estimate). After that, testing each box model.

**Licensing.**
- None for us. The box maker holds the CarPlay authentication, and a sideloaded APK isn't subject to app-store rules.
- The box's preinstalled app store is reported as unverified, so we tell owners to install only our APK.

**Risks to the car.**
- The box draws power from the console USB. If that port stays powered while parked, the box could drain the 12 V battery or keep systems awake (**UNVERIFIED**, so test it first).
- Our app must stop BLE and cloud traffic when the car sleeps.

**Limits.**
- Probably needs OS 2.7's landscape AI Box mode. It is **UNVERIFIED** whether 2.6 works.
- Box behaviour varies by model.

### Option 3: Pulse-style "own the screen" harness (possible but large)

**How it works.**
- Our own Android board sits inline between the ICC computer and the panel on the HSD video link. It switches between the car's picture and ours (or overlays ours) and passes touch through.
- It uses CAN for vehicle state, wake/sleep and Reverse (to hand the screen back for the backup camera).
- This is the public approach of Pulse and EV Play.

**What the owner sees.** Full control of the screen with no OV Loop OS purchase needed. That means our own launcher and live-data screens, Android apps and, if licensed, wireless CarPlay / Android Auto.

**Cost per device (our estimates, UNVERIFIED):**

| Part | Cost |
|---|---|
| Android system-on-module (e.g. RK3566) | ~$40-125 |
| Wi-Fi/BT, power, carrier board | ~$15-30 |
| Video serializer/deserializer chips and switch | ~$20-60 |
| HSD connectors and custom harness | ~$20-40 |
| **Total** | **roughly $100-250 added to the BOM**, before enclosure and certification |

- Module prices: https://www.luckfox.com/EN-Core3566 , https://www.cnx-software.com/2023/07/04/luckfox-core3566-raspberry-pi-compute-module-4-alternative/
- For comparison, Pulse sells for about €544 and EV Play for $399.

**Effort:** 6-12+ months of hardware R&D (estimate). The HSD video protocol, pinout and touch path aren't public. We would have to measure them ourselves on the owner's own car harness with a scope and logic analyser. That is passive measurement of our own wiring, not breaking any security, but it takes real time. On top of that come a custom harness, EMC testing and CE/FCC certification (Pulse's EU deliveries were held up waiting on CE).

**Licensing.**
- **CarPlay** on our own board needs Apple MFi membership, an Apple authentication chip in every unit and a per-unit fee. Only companies can apply, and Apple runs a system review. A box feeding a third-party display doesn't fit a documented MFi category.
  - https://mfi.apple.com/en/how-it-works
  - https://mfi.apple.com/faqs
  - https://developer.apple.com/forums/thread/765300
  - https://9to5mac.com/2014/12/11/apple-carplay-mfi-standards/
- **Android Auto as a head unit** needs Google partner certification, with no public self-serve route. Open-source receivers (OpenAuto, aasdk) exist, but commercial use is legally untested.
  - https://awesome.ecosyste.ms/projects/github.com%2Fopencardev%2Fopenauto
  - https://github.com/stf-ftw/LibAuto
- Realistic workaround: buy a licensed CarPlay module or white-label box from an MFi-licensed maker such as Carlinkit and put it inside our product. Their terms and prices are **UNVERIFIED**.
- Showing our own Ocean Live UI and plain Android apps needs no CarPlay or Android Auto licence.

**Risks to the car.**
- Cutting into the screen's video link can black out the display, including the **backup camera**, if our board fails. It must fall back to pass-through on any fault and always hand back the screen in Reverse.
- The board must follow CAN sleep exactly and never hold the ICC awake.
- It moves the ICC fuse into our harness, which adds a 12 V failure point.
- The warranty is already gone (Fisker is defunct), but an inline harness is still harder to undo than a USB plug.

### Option 4: Our own small screen (fallback for cars without OS 2.6)

**How it works.** A dash-mounted display shows Ocean Live directly. It can be one of three things:
- an off-the-shelf portable wireless CarPlay / Android Auto screen (~$60-150, **UNVERIFIED** marketplace pricing, https://shopsavvy.com/reviews-tldr/portable-wireless-carplay-screen.md);
- a cheap Android tablet running the Ocean Live app over BLE;
- a later "Ocean Live Display" of our own (ESP32-S3 + 3.5-7" LCD, roughly +$15-40 BOM, **UNVERIFIED**).

**What the owner sees:** Ocean Live on a separate screen, not the car's own display.

**Cost:** $0 to us for the off-the-shelf screen or tablet, or +$15-40 for our own display.

**Licensing:** none (our own UI, or the owner's own licensed screen).

**Risks to the car:** power it from a switched outlet so it turns off with the car.

---

## 3. Recommendation

1. **Ship Option 1 now.** Wire BLE live data from the Ocean Live device into the existing CarPlay / Android Auto screens, with the cloud as fallback. It adds $0 to the device and needs no car wiring. It works for any owner who has bought OV Loop OS 2.6.
2. **Add Option 2 next** as a software-only "AI box mode". This is a landscape full-screen dashboard in the Android app. We recommend (not bundle) one or two tested boxes, and the R2 at ~$109 is the cheapest candidate. This gives the free-form Pulse-like dashboard without any harness, once OS 2.7 or a confirmed 2.6 path is available.
3. **Keep Option 4 as the answer for cars without OS 2.6.**
4. **Treat Option 3 as a separate, later product** to start only if Options 1-2 prove there's demand. "Fine with the cost" covers the parts, but the real costs are 6-12+ months of R&D, certification, and the CarPlay licence problem. The backup-camera and sleep risks also have to be engineered out. If we do it, start by measuring the HSD link on the owner's car and use a licensed CarPlay module, not our own stack.

---

## 4. What to test on the owner's car first

Do these with the car awake and parked, and leave it to sleep normally afterwards. No emulators; real-car checks only.

1. **OS version:** check which OV Loop OS the car runs (2.5 / 2.6 / 2.7) in the software screen.
2. **USB power when asleep:** plug a USB power meter into each console port (front USB-A, front USB-C, rear USB-C). Lock the car, wait for full sleep (30+ min), and check whether the ports still supply power. This decides whether an AI box is safe (Option 2).
3. **12 V sleep current baseline:** measure the 12 V battery current with the car asleep, with and without the Ocean Live device plugged in. We need this before adding anything else.
4. **If OS 2.6 is installed:**
   - Connect the CCPA kit and confirm the Ocean Live CarPlay and Android Auto screens appear and update.
   - Check how long it takes after waking the car before they show.
   - Confirm the BLE link drops cleanly when the car sleeps.
5. **Which USB port the CCPA kit uses** and whether it needs the Y-cable's second plug for power. The user guide says the service port in the front wall of the console.
6. **If testing an AI box later (owner's choice to buy):**
   - Check whether it shows full-screen on 2.6 or needs 2.7.
   - Check whether our APK installs and runs.
   - Check whether touch works.
   - Check whether it shuts down when the car sleeps.
7. **Only if Option 3 goes ahead:** with fuse RF22 pulled and the ICC off, look at (do not cut) the HSD connectors behind the ICC. Note their count, coding and colour, and check whether the Spider Port CAN pins 11-14 match our `spider-port-dlc1.md` notes. Video-signal measurements come later, with proper adapters and pass-through cables.
