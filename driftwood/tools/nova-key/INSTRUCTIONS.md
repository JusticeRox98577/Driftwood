# Driftwood Shell: how to use it

You need: the car in **Park**, the car **online** (Wi-Fi or its own connection), about 5 minutes.

1. Plug Driftwood Shell into the diagnostic USB port in the passenger footwell, a normal full-size USB-A socket. With a home-made key, plug the cable into the car first, then the board into the cable. The other USB ports won't work.
2. Files opens by itself on the key (no "open with" window). Give it a few seconds.
3. The Files app shows **Driftwood Setup.apk**. Press and hold it, open the ⋮ menu, choose **Copy to…**, pick the car's storage, open **Manual** and tap **Copy**. Then open **Manual**, tap **Driftwood Setup.apk**, then **Install**. (Android won't install straight from the key.)
   If Android says it isn't allowed to install apps from this source: tap **Settings**, switch it on, go back,
   tap **Install**.
4. Tap **Open**. Driftwood Setup shows **Install Driftwood**: tap it. It downloads Driftwood and checks it comes from Ocean Live.
5. Android asks once more: tap **Install** (and allow Driftwood Setup in Settings if asked, as in step 3).
6. When it says **Driftwood is installed**, tap **Open Driftwood** and follow its setup. Unplug the key.

**Nothing opens in step 2?** Open the **Files** app by hand and look for **Driftwood Shell** under the drives. If it
isn't there, or it's listed but won't open, unplug, wait 5 seconds and plug it in again, in the diagnostic port.
**A window asks which app to open it with, or nothing happens at all, on a key from before?** That key still has
the old firmware: re-flash it with `driftwood-shell.uf2` (see README.md, "Flashing a key").
**Download fails?** Check the car is online, then tap **Try again**. Driftwood itself can also be downloaded on any device at **oceanlive.org/latest**.

The key only holds the small Driftwood Setup app and never changes anything on the car by itself. Driftwood updates itself
from then on.
