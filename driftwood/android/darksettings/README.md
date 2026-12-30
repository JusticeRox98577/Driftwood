# Dark Android Settings

Two resource overlays (colours and styles, no code) that make Android's own Settings dark on the Ocean's ICC (Android 8.1):

| Flavor | Package | Changes |
|---|---|---|
| `settings` | `org.oceanlive.nova.darksettings` | `com.android.settings` |
| `carsettings` | `org.oceanlive.nova.darkcarsettings` | `com.android.car.settings`, the car's own first page |

There are two because one overlay can change only one app. The colours are written for these apps; nothing of either app is
in here.

Building Driftwood builds both and puts them in its assets (`bundleDarkSettings…` in `app/build.gradle.kts`). By hand:
`./gradlew :darksettings:assembleRelease`.

On the car (`icc/DarkSettings.kt`, `icc/DarkSettingsRunner.kt`):

- Driftwood installs them once it is in Park, through the car's own ADB (`pm install`). No system partition is written.
- Android 8.1 knows a new overlay only after the screen has restarted once. Driftwood never restarts it for this.
- After that `cmd overlay enable` and `disable` work at once and last. Driftwood switches them with its look, never while
  Settings is in front. Settings, Theme, "Android Settings match the theme" turns it all off.

Changing the colours: raise `versionCode` in `build.gradle.kts`, or no car takes the new ones. An update needs no
restart, but Android 8.1 shows its colours only after it was switched off and on once, which Driftwood does.

Signing: Ocean Live's release key when `NOVA_ICC_STORE_FILE` is set (as `tools/icc-release` does), else this computer's debug
key. Android takes an overlay with any signature. One signed with another key is removed and put in place again.

To remove them by hand: `adb shell pm uninstall org.oceanlive.nova.darksettings` and the same for `darkcarsettings`. Removing
Driftwood doesn't remove them.
