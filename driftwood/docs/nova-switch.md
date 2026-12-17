# Nova Switch: moving a car from a test Nova to the public Nova 1.0.0

Some cars that are not the owner's ended up with a Nova **test build** (0.1.x, signed with the owner's test key).
The **public Nova** (1.0.0, signed with Ocean Live's release key, certificate SHA-256
`b291a3d8389cf9b05338a49ce4774bf80caf3141aa91cea52ec63038569c2cdd`) can't be installed over it, because Android
refuses an update signed with a different key. Test Nova can't fix this itself either: the only way is to remove it
first, and once it is removed nothing of Nova is left to carry on.

**Nova Switch** (`android/switcher`, app `org.oceanlive.novaswitch`) is a tiny helper app for that gap. Test Nova
installs it and hands it the public Nova APK plus a few safe settings. Nova Switch then removes the test Nova,
installs the public one, hands the settings over, and removes itself. Android's own screens ask before each change.

## What the person in the car sees

On screen the public build is called "the regular Nova" and the test build "the test copy of Nova".

| # | Screen | Tap |
|---|--------|-----|
| 1 | Test Nova (in Park only): "Move to the regular Nova" card, then "Switch now?" (what Android will ask). Android's install screen for Nova Switch. | **Switch**, **Yes, switch now**, **Install** |
| 2 | Nova Switch: what this is ("a test copy of Nova that no longer gets updates … your basic settings come with it. The car stays usable. Stay in Park: about 2 minutes"), then step 1 of 2. Android asks "Do you want to uninstall this app?" | **Remove test Nova**, then **OK** |
| 3 | Nova Switch carries on by itself, step 2 of 2. Android asks "Do you want to install this application?" | **Install** |
| 4 | Public Nova opens by itself as soon as it is installed and takes its settings. | – |
| 5 | Public Nova removes Nova Switch (contract below). If it can't, the Nova Switch screen offers **Finish**, then **OK**. | – |

On the normal path that is Install, Remove test Nova, OK, Install. "Not now" on step 2 goes back to test Nova.

## Order of the steps

The ICC has no SystemUI, so there is no Back or Home key; the car's physical Home button goes to the car, not to
Android, and Fisker's home comes up by itself at every start and when the car leaves Park. The only on-screen
Back/Home are Nova's own floating buttons, and they go away when test Nova is removed. So Nova Switch does
everything that could need a detour *before* it removes Nova, and has its own ways back in the gap (below):

1. **Hand-over** (test Nova starts Nova Switch). Nova Switch copies the APK into its private files and checks it:
   - the size and SHA-256 Nova gave;
   - the package is `org.oceanlive.nova`;
   - exactly one signing certificate, equal to Ocean Live's release certificate;
   - versionCode at least 10000000 (1.0.0).

   Before any of that, the APK URI must come from test Nova (Security below); otherwise the hand-over is ignored and
   nothing changes. If any check fails, nothing is kept and nothing is removed. Settings are copied only from a URI
   that passes the same source check, and only the allow-listed keys are kept. A new, valid set replaces the staged
   one; anything else leaves it as it was.
2. **Install permission.** If Android doesn't yet let Nova Switch install apps, it asks for that first: the
   "Install unknown apps" page for itself, while Nova's floating Back is still there.
3. **Remove test Nova.** Not while the car is known to be moving. First the kept APK is checked again. Then
   Android's uninstall dialog opens (`ACTION_UNINSTALL_PACKAGE`; `ACTION_DELETE` if that is missing; Nova's app
   page in Settings if both are). Nova Switch removes only an installed Nova that is signed with a pinned test
   certificate, is a user app (not part of a Nova OS system image) and isn't Ocean Live's; for any other Nova it
   says "a different Nova … Nova Switch doesn't change it". The step stays "removing" while the dialog is up; only
   Android's answer with test Nova still installed counts as a cancel. "Install by itself next" is saved, not kept
   in memory.
4. **Install public Nova** starts by itself as soon as Nova is seen gone (also after the process died meanwhile,
   and on the Settings-page fallback). It uses a PackageInstaller session for `org.oceanlive.nova` only, and
   Android's install screen asks. On success Nova Switch checks that the installed Nova is signed by Ocean Live and
   **opens it straight away**: that takes it out of Android's stopped state, so its boot receiver, service, home
   setting and settings pick-up run now. If some other Nova got in, it stops and does nothing more.
5. **Settings** wait in Nova Switch until public Nova asks for them, once.
6. **Finish.** Public Nova removes Nova Switch; otherwise the Nova Switch screen's Finish wipes everything it kept
   and asks Android to remove it.

The step is saved after every change (`Store.kt`, `commit()`). When Nova Switch is killed or the car restarts, it
looks at what is installed and picks up from there (`Flow.reconcile`).

### Getting back to Nova Switch in the gap

In the gap (test Nova removed, public Nova not installed yet) the car has no Nova, and nothing on the ICC leads
back to Nova Switch by itself. These do (none of them while the car is known to be moving):

- **Home entry.** `HomeAlias` (MAIN + HOME + DEFAULT on the switch screen) is on from the hand-over until public
  Nova is in, and off otherwise (`Flow.homeOn`, `Pm.setHome`). Test Nova makes it the car's home before the
  hand-over (contract below), so whatever asks Android for the home screen gets Nova Switch. It is turned off once
  public Nova is installed, and public Nova sets itself as home again.
- **Car start.** The boot receiver turns the home entry and the gap watch back on and opens the screen, and again
  after 15 s and 45 s (alarms), so it ends up above Fisker's home. If public Nova is installed but was never opened,
  it opens public Nova instead.
- **Gap watch** (`GapService`, a foreground service from "removal asked" until public Nova is in): brings the screen
  back 4 s after the screen comes on or the car is unlocked, when test Nova is seen removed from Settings' app page,
  and as soon as the install permission is turned on.
- **Launcher entry**, if Fisker's home lists third-party apps.

**Known limit:** if none of these work on a car (Fisker's home isn't a HOME resolver or doesn't come up through the
HOME intent, and car sleep only suspends Android, so no BOOT_COMPLETED), a cancelled install followed by Home or
leaving Park can leave the car with no Nova and no reachable Nova Switch until Android restarts. The car checks
below must pass before rollout.

### Drive and Park

Android's uninstall and install dialogs are system apps, so the car's driving lock lets them through in Drive;
Nova Switch isn't on Fisker's allow-list, so it is covered in Drive. So:

- test Nova starts the hand-over **only in Park** (it reads the gear reliably, from the car's log). Without LocalAdb
  (port 9250 closed) there is no log: Nova then has only the Car API's gear, which in Park reads 0 or the last gear
  on this car, so the card shows only when the Car API happens to read P (101). Otherwise it waits for Park for good:
  such cars are **not covered** (fail safe; Nova reads no parking brake). Check what a car without LocalAdb reads in
  Park before counting on them;
- Nova Switch never asks Android for anything and never brings its screen back while the car is known to be
  moving (`CarSpeed`, the Car API's speed). It can't read Park itself: the Car API's gear reads 0 or the last gear
  while standing in Park on this car (Nova's `HeadUnit.gearOf`), and the car's log needs ADB, which Nova Switch
  hasn't got. Standing still in Drive therefore isn't caught by Nova Switch; the screen says "Stay in Park".

## Fallbacks

| Problem | What happens |
|---------|--------------|
| The APK fails a check | Nothing is removed. The screen says why. Nova can try the hand-over again. |
| No "Install unknown apps" page for one app | The screen gives the path (Settings, Apps, Special app access, Install unknown apps, Nova Switch, Allow) and opens Android Settings. This happens before anything is removed; Nova's floating Back button leads back. |
| Install permission off in the gap (reset after it was given) | The screen says so and opens the setting; the gap watch brings Nova Switch back as soon as Allow is on, otherwise the next car start does. |
| Uninstall dialog missing | The screen opens Nova's app page in Settings and says "tap Uninstall, then OK"; the gap watch brings Nova Switch back once Nova is gone, and the install starts by itself. |
| Uninstall cancelled | Back to step 1. Nothing is lost. |
| Install cancelled or failed | "Install Nova" again. The APK stays in Nova Switch until Finish. If the person left Android's screen open, the button shows that screen again. |
| Home pressed or Park left in the gap | The home entry, the gap watch and the next car start bring Nova Switch back (see the known limit above). |
| Car switched off in the gap | The boot receiver reopens Nova Switch at the next start (at once, after 15 s and after 45 s). |
| Public Nova installed but not opened (car switched off first) | Nova Switch opens it right after the install; otherwise the boot receiver opens it at the next start. |
| The kept APK is damaged before removal | Nothing is removed; "open Nova and try again" (a new hand-over). |
| The kept APK is damaged in the gap | The screen says Nova wasn't installed and to contact Ocean Live (oceanlive.org). |
| A different Nova is installed (not the pinned test one, not Ocean Live's) | Nova Switch doesn't touch it. |
| Settings not taken | Public Nova starts with its defaults. Nothing breaks. Finish warns once before it drops them. |
| Public Nova dies before it saved the settings | They are lost (served once, then wiped here), and public Nova starts with its defaults. Accepted: no personal data stays behind in Nova Switch. |
| Settings older than 7 days | Wiped, not served: checked at every screen and every car start, not only when asked. |

## Settings that carry over

The full list is in `switcher/.../logic/SettingsFilter.kt`, `ALLOWED`. It holds two groups:

- **The driver-profile set**, which was made portable and secret-free (`profile/ProfileModel.kt`):
  - theme, dock tabs, dock height, units, media source;
  - floating-button anchor, map day/night;
  - route favourites and recents, reserve, stop minutes, minimum kW, caution, top speed.
- **Harmless car-local switches:**
  - cluster on/display and the lights left off;
  - Nova at start, FiPilot at start, climate AUTO at start;
  - climate strip, drive overlay, Nova as home, free memory at start;
  - Hey Nova, natural voice and its name;
  - dashcam basics.

Each key has a type and a range. Anything else is dropped. Route favourites and recents are places (home, work,
recent destinations): personal, though not secret, and they stay on the same car. Nova Switch keeps them only as
lists of JSON objects (at most 32) and only until they are served, Finish, or 7 days. Public Nova must still check
each entry's fields itself. **Never** carried over:

- API keys and tokens: chargers `ocm_key`, copilot `token`, ABRP, box pairing, profile sessions;
- `installId`;
- update state and channel;
- grants and autoSetup;
- boot and crash ids;
- developer and diagnostic switches;
- drive history.

The dashboard look (`bb_prefs`) is left out of v1.

Format, the same in both Nova builds:

```json
{"v":1,"prefs":{"nova":{"theme":"ocean","units":"km"},"nova_route":{"favourites":"[...]","reserve":15}}}
```

## Security

- **Hand-over source** (APK and settings): the START activity is exported and can't tell who started it, so each
  URI is checked instead:
  - the scheme must be `content`. A `file://` URI is refused: Android ignores its "authority" and opens the path,
    so any app could name one of test Nova's providers and point at its own world-readable file;
  - the authority must be exactly `org.oceanlive.nova.files` (test Nova's FileProvider), not its exported
    `org.oceanlive.nova.update` or `org.oceanlive.nova.cardata`;
  - Android must say that authority is served by the installed `org.oceanlive.nova`, which must not be a system app
    and must be signed with a pinned test certificate (`-PnovaSwitchTestCerts=<sha256>[,…]`, or env
    `NOVA_SWITCH_TEST_CERTS`). A certificate hash is public, not a key.

  A hand-over that fails this is ignored: nothing is replaced or wiped, also in the "ready" step.
- **APK**: then trusted only after its own checks: hash, package, the pinned release certificate, the version. The
  SHA-256 and size come in intent extras, so on their own they authenticate nothing against a local app; they count
  only because the URI's source is checked. The real guarantees are that source check plus Ocean Live's certificate,
  the package and versionCode ≥ 10000000. Janus (CVE-2017-13156, v1-only APKs) is fixed on the ICC (security patch
  2021-10-05); still, publish public Nova with a v2 signature (`apksigner verify -v` shows "v2 scheme: true").
- **A release build must pin the test certificate(s)**: `assembleRelease` fails without them
  (`checkNovaSwitchTestCerts`). Only a **debug** build (debug key, which test Nova never accepts as Nova Switch)
  may go without, and then takes any non-system, non-Ocean-Live Nova as the test Nova.
- **Removal**: only the installed Nova signed with a pinned test certificate (user app, not Ocean Live's).
- **Screen**: the switch activity has its own empty task affinity (`taskAffinity=""`), so another app can't slip a
  look-alike screen into its task (task hijacking). Android's install and uninstall dialogs are system screens.
- **Settings out**: `SettingsProvider`, authority `org.oceanlive.novaswitch.settings`. It answers only
  `call("get")`, and only when all of these hold:
  - the calling uid maps to exactly `org.oceanlive.nova`;
  - that app is signed by Ocean Live;
  - the step is "public Nova installed".

  It serves the settings once and then wipes them. query, insert, update and delete do nothing.
- The boot receiver is exported, but BOOT_COMPLETED is a protected broadcast and the receiver checks the action. The
  delayed-reopen receiver and the gap watch are not exported.
- Nova Switch never installs anything but `org.oceanlive.nova`. It never removes anything but `org.oceanlive.nova`
  (pinned test certificate, user app) and itself. It has no INTERNET permission, no adb client, no overlay and no
  sharedUserId.

## Contract for the Nova side (other jobs)

**Test Nova (0.1.x)**:
1. Decide it is not the owner's car. The server should make this call (see below); also refuse on a Nova OS image,
   and on a car marked by hand as the owner's (Developer tools, "This is the owner's car": a switch is then ignored
   and logged as "switch ignored: owner override"). Whenever the server sends a switch, the update row says
   "Updates paused: this car isn't on the private list", so an owner's car that drops off the list is noticed.
   Show the card **"Move to the regular Nova"** (the same words as Nova Switch's screen) and start only **in
   Park** (Nova's own gear, from the car's log).
2. Download Nova Switch (new server target, e.g. `nova-switcher`). Check its size and SHA-256, that the package is
   `org.oceanlive.novaswitch`, and that its certificate is `b291a3d8…`. Install it through Android's screen, the
   same way as `CoastPlayInstall`.
3. Download public Nova from `app-icc-public` and check its SHA-256.
4. If LocalAdb is up, run:
   - `appops set org.oceanlive.novaswitch REQUEST_INSTALL_PACKAGES allow` (saves the "Install unknown apps" detour);
   - `pm grant org.oceanlive.novaswitch android.car.permission.CAR_SPEED` (if it is a runtime permission there);
   - `pm enable org.oceanlive.novaswitch/org.oceanlive.novaswitch.HomeAlias`, then
     `cmd package set-home-activity org.oceanlive.novaswitch/org.oceanlive.novaswitch.HomeAlias` (the same route as
     `Setup.makeNovaHome`), so the home screen is Nova Switch while the car has no Nova. If the person taps
     "Not now", test Nova may set itself as home again.

   The first two run once Nova Switch is installed; the two home commands run **last**: after the settings file is
   written and after the final Park and offer checks, right before the start below (`SwitchFinish`). If the start
   fails, test Nova turns HomeAlias off again and, if Nova was the home before, makes Nova the home again. At its
   next start test Nova does the same when it made HomeAlias the home and Nova Switch has since turned it off or is
   gone ("Not now", a refused hand-over); while HomeAlias is on, a move is running and the home is left alone.
5. Write the public APK and the settings JSON into a dedicated `switch/` folder in its files. Build the settings
   with the same allow-list, from the prefs, never a blind copy.
6. Declare a FileProvider limited to that folder (test Nova has none today):

```xml
<provider android:name="androidx.core.content.FileProvider" android:authorities="org.oceanlive.nova.files"
    android:exported="false" android:grantUriPermissions="true">
    <meta-data android:name="android.support.FILE_PROVIDER_PATHS" android:resource="@xml/switch_paths" />
</provider>
<!-- res/xml/switch_paths.xml: <paths><files-path name="switch" path="switch/" /></paths> -->
```

7. Start Nova Switch (it accepts only `content://org.oceanlive.nova.files/…`):

```kotlin
val apk = FileProvider.getUriForFile(ctx, "org.oceanlive.nova.files", apkFile)          // files/switch/
val json = FileProvider.getUriForFile(ctx, "org.oceanlive.nova.files", settingsFile)
val i = Intent("org.oceanlive.novaswitch.START").setPackage("org.oceanlive.novaswitch")
    .putExtra("org.oceanlive.novaswitch.SHA256", sha256Hex)
    .putExtra("org.oceanlive.novaswitch.SIZE", apkFile.length())
    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
i.clipData = ClipData.newRawUri("apk", apk).apply { addItem(ClipData.Item(json)) }   // item 0 APK, item 1 settings
ctx.startActivity(i)
```

**Public Nova (1.0.0)**, on its first start:
1. Check that `packageManager.resolveContentProvider("org.oceanlive.novaswitch.settings", 0)` belongs to
   `org.oceanlive.novaswitch` and that the package is signed `b291a3d8…`.
2. Call `contentResolver.call(Uri.parse("content://org.oceanlive.novaswitch.settings"), "get", null, null)`.
3. Read `"json"`, apply only allow-listed keys with type checks, and re-sanitise (for example
   `Telltales.sanitize`). Check every entry of the favourites and recents lists field by field: Nova Switch only
   checked that they are JSON objects. Save them right away (they are served once).
4. Redo Grants/AutoSetup through the shell, if it is there, and set itself as home again if "Nova as home" is on
   (Nova Switch's home entry is already off by then).
5. Remove Nova Switch: `pm uninstall org.oceanlive.novaswitch` through LocalAdb (no tap; the owner should confirm
   this is fine under the "no installs through ADB" rule), or `ACTION_UNINSTALL_PACKAGE` (one OK).

**Server**:
- the "switch" signal per car: never the owner's car, decided by the server and not by the client alone;
- the `nova-switcher` target, with size, sha256 and signer, like the other `NOVA_MANIFEST_TARGETS`.

## Build, sign and publish

```sh
cd android
./gradlew :switcher:testDebugUnitTest          # pure-logic tests (APK checks, steps, allow-list, caller checks)
./gradlew :switcher:assembleDebug              # debug APK, debug key: for trying it out only
# release, Ocean Live's key (same env as the public Nova; keys come from R2 through tools/icc-release.sh, never git):
NOVA_ICC_STORE_FILE=… NOVA_ICC_STORE_PASSWORD=… NOVA_ICC_KEY_ALIAS=… NOVA_ICC_KEY_PASSWORD=… \
  ./gradlew :switcher:assembleRelease -PnovaSwitchTestCerts=<owner test cert sha256>
apksigner verify --print-certs switcher/build/outputs/apk/release/switcher-release.apk   # must show b291a3d8…
```

Sign it with Ocean Live's release key, the same as public Nova, so that test Nova and public Nova can both pin it.
Do not use the owner's test key: that would make the public world trust the leaked key. Publish it as its own
server target (`nova-switcher`) with the usual release tooling. Without the `NOVA_ICC_*` variables the release
build comes out unsigned.

## Check on a car before rollout

Run these through LocalAdb. Nova Switch picks its own path at runtime either way.

```sh
pm resolve-activity -a android.intent.action.UNINSTALL_PACKAGE -d package:org.oceanlive.nova
pm resolve-activity -a android.settings.MANAGE_UNKNOWN_APP_SOURCES -d package:org.oceanlive.novaswitch
appops get org.oceanlive.nova REQUEST_INSTALL_PACKAGES
cmd package resolve-activity -a android.intent.action.MAIN -c android.intent.category.HOME   # is Fisker's home a HOME resolver?
dumpsys package permission android.car.permission.CAR_SPEED                                  # normal or runtime?
cat /proc/uptime    # before and after locking the car / letting it sleep: does car sleep reboot Android?
```

Not checked on the ICC's Android 8.1 build yet, and the flow depends on them:

- **Does car sleep reboot Android** (uptime drops) or only suspend it? If it only suspends, BOOT_COMPLETED never
  comes, and the gap relies on the home entry and SCREEN_ON/USER_PRESENT.
- **Is Fisker's home a HOME-intent resolver**, and does it come up at start and when leaving Park through the HOME
  intent? If not, the home entry doesn't help.
- **Does the boot reopen end up above Fisker's home** (are 15 s and 45 s enough)?
- `getPackageArchiveInfo(GET_SIGNATURES)` returns the v2 signer for a v2-only, ~100 MB public APK. (Nova Switch's
  release build is signed v1 as well, so the bundled helper reads either way; `tools/icc-release` signs public Nova
  v1 + v2 too.)
- How long the SHA-256 takes twice over ~100 MB on the Atom (hand-over and before removal).
- Harman's PackageInstaller sends STATUS_FAILURE_ABORTED on Cancel, and its confirm screen starts from a background
  receiver.
- Nova Switch gets the Car API speed (permission granted).

Then one full dry run on a spare build: install a test-signed Nova, run the switch, and at each step tap Cancel,
press Home, shift out of Park, and lock the car.

Port 9250 (LocalAdb) may not be open on every leaked car. Without it, there is one more detour ("Install unknown
apps") and one more OK (removing Nova Switch).
