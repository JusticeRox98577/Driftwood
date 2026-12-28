# Driftwood

Driftwood is a launcher and companion app for the Fisker Ocean's centre screen (the head unit, "ICC"), made by
Ocean Live. It replaces the stock home screen with its own: navigation, media, live car data (battery, charging,
climate, tyres), driver-display directions, an app store, quick settings and a voice copilot. It runs as an
ordinary Android app on the head unit and updates itself over the air.

This folder of the [Driftwood monorepo](../README.md) is the **public source** of Driftwood and of Ocean Live's hardware: the Android app, the firmware,
the board and enclosure designs, the install key (Driftwood Shell) and the design docs. It is published so that
owners can see exactly what Driftwood does on their car, and so others can build on it.

## Licence

* **Code** (the Android app, firmware, tools and scripts): MIT, see [LICENSE](../LICENSE).
* **Hardware designs** (`hw/`, `light/` and `light2/` hardware: KiCad schematics and boards, enclosures,
  packaging): CERN Open Hardware Licence v2, Permissive (CERN-OHL-P-2.0), see [LICENSE-HARDWARE](../LICENSE-HARDWARE).
  Firmware and scripts inside those folders are MIT.
* **Settings icons** (`android/icons/settings/`, drawn in the app by `ui/Icons.kt`): CC0 1.0, see
  [their LICENSE](android/icons/settings/LICENSE).
* The **"Driftwood" and "Ocean Live" names and logos** are not licensed: see [TRADEMARKS.md](../TRADEMARKS.md).
  A fork must use its own name and icons.

Fisker, Harman and TomTom software is not in this repository, and this project is not affiliated with them.

## What is not here

A few research tools stay private: the tools used to study the head unit during development, and anything that
would put software on a car without the owner going through Android's normal install screen. Signing keys,
fabrication outputs (Gerbers, STL meshes; regenerate them with the scripts in each hardware folder) and vendor
datasheets and 3D models (fetch them from the vendor) are not committed either. The ICC emulator kit is in
[../emulator/](../emulator/).

## Where to start

| Area | Where |
| --- | --- |
| Driftwood app (Android, Kotlin/Compose) | [android/](android/), [docs/nova-app.md](docs/nova-app.md), [docs/driver-display.md](docs/driver-display.md), [docs/icc-nova.md](docs/icc-nova.md) |
| Driftwood Shell (USB install key) | [tools/nova-key/](tools/nova-key/) |
| Updates and signing | [docs/updates.md](docs/updates.md) |
| Driver-display directions | [docs/icc-cluster-nav.md](docs/icc-cluster-nav.md) |
| Car data through the VHAL bridge | [docs/vhal-confirmed.md](docs/vhal-confirmed.md) |
| Hardware design overview | [docs/nova-design.md](docs/nova-design.md) |
| Boards (KiCad 10) | [hw/](hw/README.md) |
| Nova Light | [bring-up](docs/light-bringup.md), [research build: mapping the car's CAN networks](docs/light-research.md) |

Many file and package names still say "Nova", Driftwood's earlier name.

## Hardware products

| Product | What it is |
| --- | --- |
| Nova Light | Cellular CAN reader: vehicle data and cloud telemetry |
| Nova Flare | Center-screen takeover for Nova Light owners; plugs in front of the Light, which keeps doing cloud and cellular |
| Nova Quasar | Nova Flare with an LTE Cat-4 modem for streaming without a phone |
| SuperNova | All in one: screen takeover, CAN reader, telemetry, LTE-M + Cat-4, remote commands |

## Reporting problems

Use the report form on the Ocean Live website: https://oceanlive.org/driftwood/report

Copyright (c) 2026 Ocean Live LLC and contributors.
