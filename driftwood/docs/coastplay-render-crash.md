# CoastPlay render crash on the Fisker Ocean (EGL_BAD_ACCESS), notes for CoastPlay's maintainer

Written from the Driftwood side, 2026-12-16. Nothing here is taken from CoastPlay's source; the CoastPlay
behaviour below is described from what the 26.12.14.0304 build does when it gets Driftwood's broadcasts.

## What the car recorded

- Head unit: Fisker Ocean ICC, Android 8.1 x86_64 (build `FISKER_MY23_R9.4.6`, virtualised GPU), main screen
  1080x1920, no SystemUI.
- CoastPlay `com.coastplay` 26.12.15.1658 (versionCode 263491658). It went on the car at about 16:58 car time
  on 2026-12-15 (the package installer was still in the task list at 16:55).
- Four native crashes between 17:01 and 17:07 the same evening, all in the foreground and all the same:
  - thread `RenderThread`, SIGABRT
  - abort message `Failed to set damage region on surface 0x..., error=EGL_BAD_ACCESS`
  - stack: `EglManager::damageFrame` <- `OpenGLPipeline::draw` <- `CanvasContext::draw` <- `DrawFrameTask::run`
    (libhwui). No CoastPlay frames: HWUI aborted while drawing one of CoastPlay's own windows.
- The crash store does not say which window. CoastPlay has at least three HWUI windows on this car: its main
  activity (`CarPlayHostActivity`), the drive window ("CoastPlay drive", an application overlay holding a
  SurfaceView), and the cluster presentation.

## What the error usually means

HWUI asks the driver for the buffer age and then sets the damage region before each frame. With the Mesa-style
drivers on this kind of x86 unit, `EGL_BAD_ACCESS` there means the frame started on a surface the driver no longer
had a buffer for: the window's surface was destroyed or replaced under a frame that was already being drawn, or a
second producer was attached to it. The usual causes are a window removed or re-added while its render thread is
mid-frame, a window that changes displays, or a surface that two renderers write to. Android's lifecycle normally
prevents all of these, so an abort like this points at how the app adds and removes its windows and moves its
video output, not at another app's windows.

## What Driftwood was doing around CoastPlay

Checked in Driftwood's code (2.0.0 public build and the commits before it):

- **No window of Driftwood's touches CoastPlay's surfaces.** Its floating buttons are accessibility overlays and
  its quick-settings strip is never shown over CoastPlay. Its drive overlay and climate strip are Driftwood's own
  windows. The climate strip is on display 1, and CoastPlay never has a window there.
- **CoastPlay never changes displays because of Driftwood.** Every launch of CoastPlay from Driftwood (dock,
  Apps, Home tile, Store, swap button, climate-strip shortcuts) uses CoastPlay's own launcher intent with the main
  display (0) named explicitly. CoastPlay was on display 0 in the task list taken at 16:55. Nothing in Driftwood
  moves, resizes or reparents another app's task.
- **No kills.** The "free memory on start" `am kill` loop runs once per car start, in Park. Android's `am kill`
  leaves alone a process that is on screen. A crash in a running RenderThread is not a kill. Driftwood
  force-stops only the package installer.
- **`wm overscan`**: when an app without its own bottom-strip layout (CoastPlay included) comes to the front,
  Driftwood sets a bottom overscan so apps end above the climate-strip housing. When Driftwood or Fisker's screens
  come back, it resets the overscan. That is a normal display-size change: every window on display 0 is laid out
  again at the new size. HWUI handles this every day on rotation. It is listed here because it happens each time the
  front app switches between Driftwood and CoastPlay.
- **Drive-window broadcasts** (`com.coastplay.action.SHOW_DRIVE_OVERLAY` / `HIDE_DRIVE_OVERLAY`, explicit,
  foreground): Driftwood sends SHOW when the swap button picks CoastPlay outside Park, or when the car's lock covers
  CoastPlay. While the window is up it sends SHOW again **every 3 seconds** as a keep-alive. It sends HIDE when
  the owner goes back to Driftwood or Fisker. Back in Park it starts CoastPlay's activity and then sends HIDE.
  Driftwood counts an *unknown* gear as not parked, because this ICC often can't read P. So with no gear
  reading, the keep-alive runs even when the car is actually standing still and CoastPlay's own activity is on
  screen.
- **Grants**: `pm grant` for CoastPlay's dangerous permissions and `appops set com.coastplay SYSTEM_ALERT_WINDOW
  allow` run after CoastPlay is installed or updated, and again when Driftwood starts. If nothing changed, they do nothing.
  Right after an update, the overlay permission can change while CoastPlay is starting.

## What CoastPlay does with those broadcasts (26.12.14.0304, observed)

- A SHOW while the drive window is already up re-lays out the drive window's video view. If the video decoder is
  not on the drive window's surface at that moment, CoastPlay moves it there ("taken back on Nova's
  heartbeat"). If CoastPlay's activity has taken the video back in the meantime, the decoder output can therefore
  switch between the activity's surface and the drive window's surface every 3 seconds.
- HIDE gives the video back to the activity and removes the drive window with `removeViewImmediate`.
- The drive window is added with hardware acceleration on, so HWUI draws it on CoastPlay's RenderThread, even
  though it only shows a black background behind the SurfaceView.

The crashing 26.12.15.1658 build was not available to check. Any change between those two builds in how the drive
window or the video surface is handled is the first place to look, because the crashes began three minutes after
it was installed.

## Suggestions

1. Find out which window aborts. `adb logcat -b crash -b main` around a crash, with the `CoastPlay-Drive` lines
   and Driftwood's drive log (Settings, Developer tools), shows whether a SHOW, HIDE or window add/remove came
   just before. If the crash happens with Driftwood's swap button turned off, Driftwood's broadcasts are ruled out.
2. A repeated SHOW should not move the decoder while CoastPlay's activity is resumed and showing the video.
   Treat it as a "still there?" check only.
3. Add and remove the drive window on the same thread, and don't remove it while the decoder or a frame still
   targets it. Move the decoder off first, then remove the window on the next loop.
4. The drive window could be added without `FLAG_HARDWARE_ACCELERATED`. A black background behind a SurfaceView
   doesn't need HWUI, and this takes one window off the RenderThread.
5. Driftwood can stop the keep-alive while the gear is unknown and CoastPlay's activity is the front app, if that
   turns out to be the trigger. It is left as it is for now because no log ties it to the crash, and the
   keep-alive is what brings CoastPlay's window back after a crash or update while driving.

## Not related, in the same crash store

At 17:13 Prime Video (`com.amazon.avod.thirdpartyclient` 3.0.417.1681) crashed with `ActivityNotFoundException`
for its own `ThirdPartyPlaybackActivity` when Play was pressed. It has nothing to do with CoastPlay or this render
crash.

`ActivityNotFoundException` for an explicit component means Android has no declaration of that activity in what
is installed. One possible cause is an install of the base APK without the split APK that declares the playback
screen; that is a guess, not a finding. Points against it, or against a simple reinstall fixing it:

- The single-file Prime APK the owner has (3.0.484.274788) declares `ThirdPartyPlaybackActivity` in its main
  manifest. The installed 3.0.417 file wasn't found to compare.
- Driftwood's Store says no Prime app newer than 3.0.74 works on this car (x86, Android 8.1, no ARM translation:
  newer builds are ARM-only or need Android 9) and points to primevideo.com in Firefox instead. A reinstall with
  all splits may find no x86 split, or install and still not play.

To check on the car (read-only):

- `pm path com.amazon.avod.thirdpartyclient`: a base-only install lists just `base.apk`; split installs list
  `split_*.apk` too.
- `dumpsys package com.amazon.avod.thirdpartyclient | grep -i ThirdPartyPlayback`: no match means the playback
  screen isn't declared in what is installed.
