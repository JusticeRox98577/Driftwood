# Send to car

Get a file from your phone into the car: an APK, a photo, a PDF, a map file. Open **Apps → Send to car** (or the
**Send to car** tile in quick settings), scan the QR code with your phone, pick files, and they land in the car's
**Downloads** folder. Nothing opens or installs by itself.

Code: `android/app/src/main/java/org/oceanlive/nova/send/` (rules, HTTP/multipart, local server, received files,
server mode) and `ui/SendToCarActivity.kt` (the screen). Server side: `hardware/src/carsend.ts`.

## Two ways

### Same Wi-Fi (preferred, no server)

While the Send to car screen is open, Driftwood runs a tiny web server on the car:

- It listens only on the car's **Wi-Fi or hotspot address** (a private 10.x, 172.16-31.x, 192.168.x or link-local
  address on a Wi-Fi, hotspot, Ethernet or USB-tethering interface), never on all addresses and never on mobile data
  or a VPN tunnel. The port is random (20000-60999).
- The QR code holds `http://<car address>:<port>/s/<token>`. The token is 128 random bits, made fresh each time the
  screen opens, compared in constant time, and valid for **15 minutes**.
- A code belongs to the first phone that opens it: any other phone is told to scan a new one (tap **New code** on the
  car).
- The link is plain HTTP: the file isn't encrypted on the Wi-Fi, so don't use this on public Wi-Fi.
- Only two requests exist: `GET /s/<token>` (a small upload page) and `POST /s/<token>` (the upload). Any other path
  or token gets a bare 404; there is no listing of anything.
- Limits, enforced on the bytes as they stream in: **500 MB per file, 10 files** per screen session. A cut-short or
  too-big upload leaves nothing behind (files are written under a temporary name and renamed only when whole; one left
  by a power cut is deleted the next time the screen opens). The phone is told when the car couldn't save a file.
- The server stops when the screen closes (or goes to the background) and after 15 minutes. Closing the screen also
  closes every connection already open, and an upload still streaming at that moment is dropped (nothing saved). An
  upload still running when the 15 minutes are up is finished first; new ones are refused.
  The one exception: after you tap **Open** or **Install** on this screen, the server waits up to 3 minutes for you to
  come back, so the page on your phone keeps working.
- A request's headers must arrive within 5 seconds of connecting (slow drip-fed connections are cut), and one device
  gets at most 3 connections at a time.
- An upload is refused ("not enough free space", HTTP 507) unless at least **1 GB** stays free on the car afterwards,
  uploads still running included, and stopped if less is left while it streams; the same check applies to files fetched
  through the internet (they wait on the server until there is room).
- The QR code shows the Wi-Fi address first, then the car's own hotspot, then Ethernet, then USB (a USB LTE dongle never
  comes first). When the car is on more than one network, **Other address** shows the code for the next one.

Your phone must be on the same network: the car on your phone's hotspot (the usual setup in the Ocean), both on the
same Wi-Fi, or the phone on the car's hotspot.

### Through the internet (when the phone isn't on the car's network)

Tap **Get a link**. The car asks `hardware.oceanlive.org` for a one-file upload slot and shows its link
(`https://hardware.oceanlive.org/send-to-car/<token>`) as a QR code. The phone uploads one file (up to **200 MB**)
within **30 minutes**. While the screen is open the car looks for it every 5 seconds (and once a minute for 30 minutes
after the screen closes), downloads it into Downloads, and deletes it from the server. If that delete fails, the car
remembers the file and only retries the delete (it is never saved twice); a file over 200 MB is deleted without being
downloaded. The link disappears from the screen once its file has arrived or its 30 minutes are up (counted from the
server's clock, not the car's).

A download that breaks off is tried again after 15 seconds, 30 seconds, 1 minute and 2 minutes. After 5 tries the car
stops, so a bad connection can't use up your mobile data, and the screen says so: close Send to car and open it again to
retry.

The phone's page tries a part of a big file again by itself, and an upload that broke off can be started over with the
same link while it hasn't expired.

Any Driftwood car can ask for slots. Slot creation is limited to 12 per car, 20 per network and 300 for all cars together
per hour, and every network to 240 other requests a minute. Asking for a new link takes the old one back
(`DELETE /api/car/send/slot`), so an old photo of the screen opens nothing; only an upload already on its way may still
finish. A car proves who it is with its own Send to car secret: 256 random bits made on the car, sent in a header (never in a URL),
never shown on the screen and left out of Android's backups. The server only keeps a hash of it, and a car can only list,
download and delete files under its own hash. The Library ID shown in Settings doesn't open anything here. Driftwood
versions from before this secret can't use the server way any more: update Driftwood, or use the same Wi-Fi.

## Saving, opening, installing

- Files go to `/sdcard/Download` (Android 8.1 asks once for the storage permission; without it they go to
  Driftwood's own `Android/data/org.oceanlive.nova/files/Download`).
- Names are cleaned: no folders, no leading dots (no hidden files), only letters, digits, space and `. _ - ( ) +`,
  at most 120 characters; a name already taken becomes `name (2).ext`.
- Each received file is added to Android's media index, so photos, videos, music and PDFs also show in the car's
  gallery, players and Files app (and drop out again when deleted here).
- A transfer cut off for good (the car switched off) leaves a hidden part file; opening Send to car deletes it once
  nothing has written to it for 10 minutes.
- What the phone says a file is (its Content-Type) is ignored.
- The screen lists what Send to car received (name, size, time) with **Open**, **Install** (APKs) and **Delete**.
  A short "Received <name>" message shows when a file arrives.
- **Install** works only in **Park** (an unknown gear counts as not parked) and always goes through Android's own
  install screen, where you tap Install. Nothing is ever installed silently.

## Privacy

- **Same Wi-Fi:** the file goes from your phone to the car directly. It never leaves the car and nothing is sent to
  Ocean Live.
- **Through the internet:** the file is stored briefly in Ocean Live's Cloudflare R2 bucket
  (`car-send/<hash of the car's secret>/<token>/<name>`), only until the car has downloaded it, and deleted at the
  latest after 24 hours, even if the car never asks for it (the server checks every hour). Nobody but your car can
  list or download it, and the upload link works for one file only.
