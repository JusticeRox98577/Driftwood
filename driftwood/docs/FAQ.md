# Driftwood FAQ: online services and mobile data

This page is for Fisker Ocean owners who are deciding whether to make Driftwood a permanent part of the car. It answers two practical questions:

1. How much does Driftwood depend on Ocean Live's servers, and what happens if they go away?
2. How much mobile data does Driftwood use?

The answers come from reading Driftwood's source code. The data figures are **estimates**: we haven't yet measured them on a real drive. Where something is uncertain, we say so.

---

## Part 1: Online services and long-term availability

### The short version

- **Driftwood runs on the car.** It has no licence check, no account check at start-up, no expiry date and no remote "off switch". Nothing on our servers can disable an installed Driftwood. The one exception is **Remote diagnostics** (in Developer options, off by default): while you have it switched on, Ocean Live can run diagnostic commands on the car. Turn it off and that stops. New versions only install when you allow updates (see "Updates" below).
- **The core features work with no internet at all.** That covers the launcher, your apps, vehicle data, climate, the displays, media controls and basic voice commands.
- **Some features need the internet.** Online navigation, the voice copilot, profile sync and updates stop working when our servers can't be reached.
- **Without the internet you lose those online extras, not the launcher.** Driftwood keeps running without them.

### What works fully on the car (no internet needed)

| Feature | Works offline? | Notes |
|---|---|---|
| Launcher, app list, opening installed apps | Yes | Handled entirely by Android on the car. |
| Vehicle data (speed, battery, temperatures, etc.) | Yes | Read straight from the car. |
| OBD data via a Bluetooth LE adapter | Yes | Bluetooth LE adapters only (no classic Bluetooth). |
| Climate controls and Dog mode | Yes | |
| Automatic heated seats | Yes | Uses the car's own outside temperature. Off until you switch it on (Settings → Automatic heated seats). |
| Driver display / cluster turn arrows | Yes | The arrows still need a route, and calculating a route needs the internet (see below). |
| Media "now playing" and controls | Yes | Album art (automatic) and lyrics (Karaoke mode) need the internet. |
| Quick settings, trip log, dashcam | Yes | |
| Simple voice commands | Yes, after a one-time download | Runs on the car once the offline speech model (about 40 MB) is installed. |
| Offline (robot) voice for spoken replies | Yes, once the free eSpeak voice is installed | Driftwood installs it during setup (this needs the internet once). Without it, replies are shown on screen only. |
| Fault-code descriptions (when available) | Yes, after a one-time download | You type in a code you've seen; Driftwood doesn't read codes from the car. The list is downloaded when you press the button, then kept on the car. |
| First-run tour and setup | Yes | No account or sign-in needed (navigation and the copilot ask for a free Ocean Live sign-in later). Every step can be skipped. Installing the free voice during setup needs an internet connection; everything else works offline. |
| Send to car, same Wi-Fi | Yes | Your phone uploads straight to the car over its Wi-Fi or hotspot; the file never leaves the car. See [send-to-car.md](send-to-car.md). |

### What needs Ocean Live's servers

| Feature | If our servers are briefly down | Fallback |
|---|---|---|
| **Updates** | The update card shows an error and tries again after 5, 15 and 30 minutes, then hourly. | Nothing else is affected. |
| **Navigate screen** (route planning, place search, weather and chargers along the route; needs a free Ocean Live sign-in in Driftwood) | "No connection to the map service." If you're already driving a route and need a reroute, the old route stays on screen and you get a notice. | None that works reliably on the car (see "Why navigation depends on us" below). |
| **Map tiles** (the map picture), in North America only | Our tiles cover Canada, the USA, Puerto Rico and Mexico, and need the same free Ocean Live sign-in. If they can't be reached, Driftwood switches to a free public map service (OpenFreeMap) for 20 minutes, then tries ours again. | We haven't verified that OpenFreeMap works on the car's Android 8.1. |
| **Voice copilot** (questions, sign-in) | The car tells you it can't reach the copilot. | Simple voice commands still work on the car. |
| **Online speech recognition** | Falls back within about 3-8 seconds. | The car decodes the same audio itself with the offline model, if it is installed. |
| **Natural online voice** | Falls back within about 4 seconds. | The offline voice speaks instead (if installed). Recent clips are cached on the car. |
| **Profile sync** (only if you linked a profile) | Sync pauses quietly. | Your profile keeps working on the car. Profile sync uses your Ocean Live sign-in (the same one as the copilot). |
| **App Store list** | The last downloaded list is used. | Installing apps also needs F-Droid (a third party). |
| **Fault-code download, diagnostic uploads, phone pairing** | The button shows an error. | Already downloaded fault codes keep working. |
| **Send to car through the internet** (any car with an up-to-date Driftwood) | "Can't reach the server." | Use Send to car on the same Wi-Fi instead: it needs no server. The file stays on our server only until the car has fetched it (at most a day). |

### What needs third-party services (not run by Ocean Live)

These depend on other organisations, so an Ocean Live outage doesn't affect them (and an outage on their side doesn't affect the rest of Driftwood).

| Feature | Service | If it's down |
|---|---|---|
| Map tiles outside North America | OpenFreeMap (free public service) | No map picture. This is where the map always comes from outside North America, not a fallback. We haven't verified yet that it works on the car's Android 8.1. |
| Nearby chargers screen | OpenStreetMap (Overpass) | Shows the last list for that area, marked as offline. Lists are kept for a day. |
| Live charger status (optional) | Open Charge Map, with your own key | Status not updated. |
| Album art for Bluetooth music | Apple iTunes search | No cover shown. |
| Lyrics (Karaoke mode) | LRCLIB | No lyrics. |
| Internet radio | radio-browser.info and the stations | No radio. |
| Offline speech model download (one time) | alphacephei.com | Can't download it until the site is back. Once it is installed you no longer need the site. |
| App Store downloads | F-Droid | Can't install new store apps. |
| CoastPlay (optional) | fiskercharm.com, its developer's site | Can't install or update CoastPlay until the site is back. The installed one keeps working. |
| Live telemetry to ABRP (optional, off by default) | Iternio / ABRP (needs your ABRP token and an Iternio API key) | No telemetry sent. |
| Streaming video (Watch screen) | Netflix, Prime Video, etc. | Those apps or sites don't work. |

### Why navigation depends on us

The car runs Android 8.1, which can't connect to websites that only accept the newest security standard (TLS 1.3). Many of the free public routing and search services now require it. So we run a **map gateway** on our own server that the car can talk to. It does the routing, place search, weather and chargers-along-the-route for you. It needs a free Ocean Live sign-in in Driftwood, and daily usage limits apply.

Driftwood's Route tab can still try the public routing services directly, but on the car this will most likely fail for the same security reason. **In practice, online route calculation in Driftwood needs our gateway.** If you plan the same trip again from the same starting point within a week, Driftwood reuses the saved route instead of asking the server. This saves a request, but it doesn't make navigation work offline.

Driftwood doesn't currently support offline map areas.

### What if Ocean Live shut down permanently?

We have no plans to, but this is a fair question. Here is what the code would do:

**Keeps working**
- The installed version of Driftwood keeps running as it does today. Nothing in it needs our server to start.
- Everything in the "works fully on the car" table above. The offline voice needs the free eSpeak voice: if you don't have it yet, install it on Wi-Fi now, or later from an APK file.
- Third-party features (chargers, album art, lyrics, radio, ABRP).
- Map tiles outside North America: nothing changes, they already come from OpenFreeMap.
- The cached App Store list and any fault codes you already downloaded.
- Installing apps by hand from a file (see below).

**Stops working**
- Updates from our server. The update card shows a failed check and retries about once an hour. That costs a tiny amount of data and nothing else. You can turn off **Install updates by themselves** (Settings, Updates) to stop it.
- Navigate screen and online route planning (because of the security issue above).
- Ocean Live map tiles in North America. OpenFreeMap would be tried instead, but this hasn't been verified on the car.
- Voice copilot, natural online voice and online speech recognition. Simple offline voice commands and the offline voice remain.
- Profile sync, fault-code downloads, diagnostic uploads and phone pairing.
- Updates through CoastPilot/CoastPlay, because those also ask our server what is new.

### Can I install updates without the update server?

**Yes, by hand.** From Driftwood 2.0.0 build 2, the **Store** tab (in Park) has **Install from file**. It accepts an APK (or split-APK bundle) from a USB stick or the Downloads folder and passes it to Android's normal install screen. No internet connection is needed.

Things to know:

- **Android only accepts an update signed with the same key as the version you already have.** This is an Android security rule and it protects you from fake updates. A future Driftwood update must be signed by Ocean Live's release key to install over your current one.
- We take care to keep the signing key safe and backed up. If the key were ever lost, an update signed with a new key couldn't be installed over the old app. You would have to uninstall Driftwood and install the new version fresh, and you would lose your Driftwood settings. (If your profile is linked to an Ocean Live account, your look, places, route and media settings could come back from it, but that itself needs our servers.)
- We haven't yet tested the "install Driftwood over itself from a USB stick" path on a car. The code allows it, and we'll update this page once it's confirmed.

**Honest summary:** if we disappeared, your car would keep its Driftwood as it is. You would lose online navigation and the copilot, and you would only get new versions if someone published a build signed with the same key.

---

## Part 2: Mobile data usage

### Before you read the numbers

- **These are estimates worked out from the code, not measurements.** Map tiles and the natural voice are the biggest unknowns. We plan to measure a real drive and update this page.
- **The numbers don't include** video streaming (about 1-3 GB per hour, like on any device), music streaming apps, or CarPlay and Android Auto (those use your phone's data).
- Driftwood contains **no analytics, tracking or ad traffic**.

### Per-activity estimates

| Activity | Estimated data | Notes |
|---|---|---|
| **Background** (head unit on, nothing open) | About 0.05-0.2 MB per day | One small update check every 6 hours and at every start-up. |
| + Profile sync (if linked) | About 30 KB per hour the car is awake | A small check every 10 minutes. Usually the answer is "nothing changed". |
| + ABRP telemetry (optional) | About 0.5-1 MB per hour of driving, plus about 0.1 MB per hour while the car is on but parked | Off by default. Needs your ABRP token and an Iternio API key. |
| **Normal use, no voice copilot, no navigation** | About 0-3 MB per hour | Close to zero unless you play Bluetooth music: album art is fetched automatically (there is no switch), about 80-160 KB per new song, roughly 1-3 MB per hour of Bluetooth music. |
| Nearby chargers screen | About 50-300 KB per new area | Kept for a day. |
| **Navigation in a city, new area** | About 6-21 MB per hour | Mostly map tiles, plus about 0.5-1 MB per hour for spoken directions in the natural voice. |
| **Navigation on the highway** | About 3.5-11 MB per hour | Fewer, lighter tiles, plus spoken directions. |
| Navigation in an area you drove earlier the same day | About 0.5-2 MB per hour | Tiles come from the car's cache; mostly spoken directions. |
| Planning a trip (route, weather, chargers) | About 0.1-0.5 MB per trip | Rerouting only happens when you leave the route. |
| **Voice copilot question with spoken reply** | About 0.2-0.6 MB per question (longer questions and answers use more) | Your question audio goes up, the spoken answer comes back. Commands the car understands itself send no audio. With the natural voice on (it's on by default), their spoken reply is downloaded once (a few KB) and then reused. |
| Frequent copilot use (about 20 questions an hour) | About 4-12 MB per hour | |
| **Driftwood update** | About 40-50 MB per update | Always the full app, never a small patch. |
| CoastPlay update (if you use it) | About 25-30 MB per update | CoastPlay downloads its own updates, on the track chosen in CoastPlay (an older one gets them from Driftwood). |
| Offline speech model (one time) | About 40 MB | Only if you ask for it. |

**About map tiles:** Ocean Live's map tiles are kept on the car for about a day (other map providers set their own times), so a daily commute costs about the same each day.

### Monthly estimates (30 days)

| Profile | What it assumes | Estimated total |
|---|---|---|
| **Light** | About 1 hour a day in the car, no navigation, no copilot, 1 update a month | **About 0.05-0.15 GB / month** (the upper end if you play Bluetooth music, because of album art) |
| **Typical** | 30 min of navigation a day (mostly familiar roads), 5 copilot questions a day, 2 updates a month | **About 0.2-0.5 GB / month** |
| **Heavy** | 2 hours of navigation a day, often in new areas, 30 copilot questions a day, ABRP on, 4 updates plus CoastPlay | **About 1-2.5 GB / month** |

How often updates come out depends on our release schedule, not on the app. We guess 1-4 public updates a month, which is about 50-200 MB a month for updates alone.

### Tips to save mobile data

- **Update on Wi-Fi.** Updates are the biggest single download. On mobile data, turn off **Install updates by themselves** (Settings, Updates). With it off, **Check for updates now** only tells you whether there is a new version; it doesn't download it. On Wi-Fi, turn the switch back on (or tap Check for updates now to see if there is one, then turn the switch on to download it).
- **Download once, on Wi-Fi.** Get the offline speech model and, when available, the fault-code list while on Wi-Fi. After that, both work with no data.
- **Plan your trip before you leave.** The route is stored, and rerouting only uses data if you leave it.
- **Use simple voice commands where you can.** The car handles those itself and sends no audio. Each copilot question costs a few hundred KB.
- **Use the offline voice if your data is tight.** You can switch off the natural online voice in the voice settings, so spoken replies, confirmations and navigation directions use the car's own voice.
- **Leave ABRP telemetry off** if you don't use it.
- **Watch video only on Wi-Fi.** It uses far more data than everything else on this page put together.
- **Update downloads restart from zero if interrupted.** On a weak hotspot, a broken update download starts again from the beginning, so start updates where the signal is good. (The offline speech model download picks up where it stopped.)

**Offline maps:** Driftwood doesn't currently support downloading map areas for offline use. Only the automatic tile cache (about a day for Ocean Live's tiles) is available.

---

*Last reviewed: December 2026. These answers describe the current public Driftwood build and may change with future versions.*
