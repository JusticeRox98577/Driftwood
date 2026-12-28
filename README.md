# Driftwood

This is the public source for **Driftwood** and **Ocean Live**, independent, owner-made software and hardware for
the Fisker Ocean.

* **Driftwood** is a launcher for the Ocean's centre screen (the head unit, "ICC"). It replaces the stock home
  screen with its own: navigation, media, live car data (battery, charging, climate, tyres), driver-display
  directions, an app store, quick settings and a voice copilot. It runs as an ordinary Android app on the head
  unit and updates itself over the air.
* **Ocean Live** is the phone app (Android, Wear OS, iPhone, Apple Watch) that reads battery, 12V, trips and fault
  codes through a Bluetooth OBD adapter. It also covers the Ocean Live hardware (Nova Light, Flare, Quasar,
  SuperNova) and the Cloudflare Workers behind the website, accounts, maps and updates.

Everything is in one repository so that owners can see exactly what runs on their car and on our servers. The
Cloudflare Workers deploy from this repository's `main` branch.

Not affiliated with or endorsed by Fisker, Harman or TomTom. None of their software is in this repository.

## What's in this repository

| Folder | What it is | Docs |
| --- | --- | --- |
| [`driftwood/android/`](driftwood/android/) | Driftwood, the car app (Kotlin, Jetpack Compose), plus the switcher app | [driftwood/README.md](driftwood/README.md), [nova-app.md](driftwood/docs/nova-app.md) |
| [`driftwood/hw/`](driftwood/hw/) | Boards (KiCad), ICC adapter, enclosures, packaging | [hw/README.md](driftwood/hw/README.md), [nova-design.md](driftwood/docs/nova-design.md) |
| [`driftwood/fw/`](driftwood/fw/) | Firmware (Zephyr): bootloader, supervisor, video card, nRF9151 LTE build, tools | [software.md](driftwood/docs/software.md), [nrf.md](driftwood/docs/nrf.md) |
| [`driftwood/light/`](driftwood/light/), [`driftwood/light2/`](driftwood/light2/) | Nova Light and Nova Light 2: cellular CAN reader hardware and firmware | [light/README.md](driftwood/light/README.md), [light-bringup.md](driftwood/docs/light-bringup.md) |
| [`driftwood/tools/`](driftwood/tools/) | Driftwood Shell (USB install key), in-car help builder, release and test tools | [nova-key](driftwood/tools/nova-key/README.md) |
| [`driftwood/docs/`](driftwood/docs/) | Design docs for the app, updates, driver display, VHAL, hardware | [FAQ](driftwood/docs/FAQ.md) |
| [`emulator/`](emulator/) | ICC emulator kit: an Android 8.1 emulator shaped like the head unit, with a simulated car | [emulator/README.md](emulator/README.md) |
| [`hardware/`](hardware/) | Cloudflare Worker for hardware.oceanlive.org: beta sign-ups, updates/releases, box check-in, map gateway | [hardware/README.md](hardware/README.md) |
| [`ask-proxy/`](ask-proxy/) | Cloudflare Worker: "Any questions?" and the copilot, accounts, account.oceanlive.org | [ask-proxy/README.md](ask-proxy/README.md) |
| [`site/`](site/) | Cloudflare Worker and static site for [oceanlive.org](https://oceanlive.org) | [site/README.md](site/README.md) |
| [`status/`](status/) | Cloudflare Worker for status.oceanlive.org | [status/README.md](status/README.md) |
| [`discord-bot/`](discord-bot/) | Cloudflare Worker: Discord bot that answers questions about Driftwood in one channel | [discord-bot/README.md](discord-bot/README.md) |
| [`mail/`](mail/) | Cloudflare Worker: webmail for oceanlive.org mailboxes and the news mailing list | [mail/README.md](mail/README.md) |
| [`android/`](android/) | Ocean Live phone app for Android, and the Wear OS app | [ocean-live-apps.md](docs/ocean-live-apps.md) |
| [`ios/`](ios/) | Ocean Live for iPhone, widgets, Live Activity and Apple Watch | [ocean-live-apps.md](docs/ocean-live-apps.md) |
| [`brand/`](brand/), [`downloads/`](downloads/), [`legal/`](legal/), [`proofs/`](proofs/) | Brand notes, the Driftwood Shell firmware file, legal texts, proof-of-existence hashes | |

Many file and package names under `driftwood/` still say "Nova", Driftwood's earlier name. Note that `android/`
at the root is the **phone** app; the **car** app is `driftwood/android/`.

## Building

Each part builds on its own. The sub-READMEs have the details; in short:

| Part | How |
| --- | --- |
| Driftwood car app | `cd driftwood/android && gradle testDebugUnitTest assembleDebug` (JDK 21, Gradle 8.14). CI: [driftwood-android.yml](.github/workflows/driftwood-android.yml) |
| Firmware (STM32 boards) | Zephyr 4.2 via west: from the folder that holds this checkout (named `Driftwood`), `west init -l --mf driftwood/fw/west.yml Driftwood && west update`, then `west build`. See [software.md](driftwood/docs/software.md). CI: [firmware.yml](.github/workflows/firmware.yml) |
| Firmware (nRF9151, Light/SuperNova) | nRF Connect SDK 3.3. See [nrf.md](driftwood/docs/nrf.md). CI: [nrf.yml](.github/workflows/nrf.yml) |
| Hardware | KiCad 10; open the projects under `driftwood/hw/`, `driftwood/light/hw/`, `driftwood/light2/hw/`. Fabrication outputs are generated, not committed |
| Emulator | `emulator/scripts/create-avd.sh`, `build.sh`, `start.sh` (PowerShell versions for Windows). See [emulator/README.md](emulator/README.md) |
| Workers (`hardware/`, `ask-proxy/`, `status/`, `mail/`) | `npm ci && npm test` in the folder; deployed with Wrangler from `main` |
| Website (`site/`) | Node scripts in `site/tools/` build and check the pages; see [site/README.md](site/README.md). Deployed with Wrangler from `main` |
| Phone apps | Android: `cd android && ./gradlew assembleDebug`. iPhone: `cd ios && xcodegen` (from `project.yml`), then open in Xcode. CI: [android.yml](.github/workflows/android.yml), [ios.yml](.github/workflows/ios.yml) |

Official releases are signed with Ocean Live's keys, which are not in this repository. Builds you make yourself
are signed with your own key, so Android will not install them over an official Driftwood (and vice versa).

## FAQ

[Driftwood FAQ: online services and mobile data](driftwood/docs/FAQ.md): what works without the internet, what
needs Ocean Live's servers (navigation and maps need a free Ocean Live sign-in in Driftwood), what happens if Ocean
Live went away, and how much mobile data Driftwood uses.

## What is not here

A few research tools stay private: the tools used to study the head unit during development, and anything that
would put software on a car without the owner going through Android's normal install screen. Signing keys,
secrets, fabrication outputs and vendor datasheets and 3D models are not committed either.

## Licences

* **Code** (apps, firmware, Workers, websites, tools and scripts): MIT, see [LICENSE](LICENSE). The emulator kit has
  its own MIT licence file ([emulator/LICENSE](emulator/LICENSE)).
* **Hardware designs** (KiCad schematics and boards, enclosures, packaging under `driftwood/hw/`,
  `driftwood/light/` and `driftwood/light2/`): CERN-OHL-P-2.0, see [LICENSE-HARDWARE](LICENSE-HARDWARE).
* **Settings icons** (`driftwood/android/icons/settings/`): CC0 1.0, see
  [their LICENSE](driftwood/android/icons/settings/LICENSE).
* The **"Driftwood" and "Ocean Live" names and logos** are not licensed: see [TRADEMARKS.md](TRADEMARKS.md). A fork
  must use its own name and icons.
* Third-party works (libraries, fonts, the 3D car model) keep their own licences; see the website's credits page.

## Security, privacy and feedback

* Security problems: report them privately as described in [SECURITY.md](SECURITY.md), not in a public issue.
* Privacy: [PRIVACY.md](PRIVACY.md).
* Driftwood problems: the report form at https://oceanlive.org/driftwood/report. Everything else:
  [open an issue](https://github.com/JusticeRox98577/Driftwood/issues/new/choose).
* Phone app history: [CHANGELOG.md](CHANGELOG.md).

Copyright (c) 2026 Ocean Live LLC and contributors.
