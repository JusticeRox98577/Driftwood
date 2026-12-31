# Dark Android Settings

Resource overlays (colours and styles, no code) for the Ocean's ICC (Android 8.1). They make Android's own Settings dark, and
its installer (install, uninstall and permission questions) a popup with large keys, away from the lowest edge of the screen:

| Flavor | Package | Changes |
|---|---|---|
| `settings` | `org.oceanlive.nova.darksettings` | `com.android.settings` |
| `carsettings` | `org.oceanlive.nova.darkcarsettings` | `com.android.car.settings`, the car's own first page |
| `files` | `org.oceanlive.nova.darkfiles` | `com.android.documentsui`, Files: dark, with large keys above the lowest edge |
| `fileslight` | `org.oceanlive.nova.lightfiles` | Files as Android has it, with those keys |
| `installerdark`, `installerlight` | `org.oceanlive.nova.installerdark`, `….installerlight` | `com.android.packageinstaller`, with a dark and with a light look |

One overlay can change only one app. The colours are written for these apps; nothing of either app is
in here.

A style of an overlay finds another one by its number in the app it changes, so `installer-ids.txt` holds the numbers of
Android 8.1's installer. Driftwood compares them first and leaves an installer with other numbers alone.

Building Driftwood builds them and puts them in its assets (`bundleDarkSettings…` in `app/build.gradle.kts`). By hand:
`./gradlew :darksettings:assembleRelease`.

On the car (`icc/DarkSettings.kt`, `icc/DarkSettingsRunner.kt`):

- Driftwood installs them once the car isn't known to drive, through the car's own ADB (`pm install`). No system partition is written.
- Android 8.1 knows a new overlay only after the screen has restarted once. Driftwood never restarts it for this.
- After that `cmd overlay enable` and `disable` work at once and last. Driftwood switches them with its look, never while
  Settings is in front. Settings, Theme, "Android Settings match the theme" turns it all off.

Changing the colours: raise `versionCode` in `build.gradle.kts`, or no car takes the new ones. An update needs no
restart, but Android 8.1 shows its colours only after it was switched off and on once, which Driftwood does.

Signing: Ocean Live's release key when `NOVA_ICC_STORE_FILE` is set (as `tools/icc-release` does), else this computer's debug
key. Android takes an overlay with any signature. One signed with another key is removed and put in place again.

To remove them by hand: `adb shell pm uninstall org.oceanlive.nova.darksettings` and the same for `darkcarsettings`,
`installerdark` and `installerlight`. Removing
Driftwood doesn't remove them.
