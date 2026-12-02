# Dashphonera

A dash cam app for your phone. It records the road (rear camera) and the cabin (selfie camera) with sound into a
rolling buffer (5 minutes by default, 1–30 in Settings). **Save** keeps the length you saved last time; shorter lengths are one more tap away. Saving shows progress and can be cancelled. When your car connects, Dashphonera offers to start
recording. On Android Auto you get the recording status, a Save button and the list of saved clips. You can also
record a clip by hand: press **Start recording**, press **Stop recording** later, and everything in between is saved.

Dashphonera follows Android's and Android Auto's rules. It doesn't work around the background camera limits, show
anything over other apps, or play video on the car screen.

## Screenshots

<p>
  <img src="store/screenshots/1_live.png" width="19%" alt="Live view while recording">
  <img src="store/screenshots/2_player_pip.png" width="19%" alt="Clip player with the face cam as picture-in-picture">
  <img src="store/screenshots/3_player_split.png" width="19%" alt="Clip player with road and cabin split screen, speedometer and minimap">
  <img src="store/screenshots/4_export.png" width="19%" alt="Export options">
  <img src="store/screenshots/5_settings.png" width="19%" alt="Settings">
</p>

Live view, the player with the face cam as picture-in-picture, the split-screen layout with speedometer and minimap, export, and settings.

## How it works

| Part | What it does |
|---|---|
| Rolling buffer | Each camera writes back-to-back 1-minute MP4 segments (cut on key frames, no gap between them). Segments older than the buffer (+2 min margin) are deleted, so storage stays at about 1.3 GB with both cameras. |
| Save | One tap saves the length you used last; next to it are the other lengths up to the buffer length, also one tap. In Android Auto: *Save (last length)* and *Save (whole buffer)*, and *Cancel saving* while it runs. Saving closes the segments being written, hard-links the chosen minutes and joins them into one MP4 per camera, trimmed to the exact length (no re-encoding). Saving after the drive saves the end of the drive. |
| Manual recording | **Start recording** (phone app, or *Record* / the *Start recording* tile in Android Auto) marks the moment and stops the buffer from deleting anything. **Stop recording** saves everything since the mark as one clip (no length limit other than storage), and the buffer goes back to rolling. Auto stop is paused meanwhile, and pressing the general **Stop** during a manual recording saves the clip instead of discarding it. The clip starts at the first key frame after you pressed the button. |
| Cameras | Camera2 → OpenGL → H.264 (resolution and frame rate per camera in Settings; defaults road 1080p 30 fps, cabin 720p 15 fps; bitrate follows resolution × frame rate, ~10 Mbit/s for 1080p30). The camera size closest to the chosen resolution is used. Road 1440p and 4K need the cabin camera off, since Android only guarantees ~1080p per camera with both running. Video stabilization is off (a fixed mount doesn't need it, and it costs a lot of heat). When Android reports the phone is warm or hot, frame rates drop to about 3/4 (warm) or 1/2 (hot) of your setting and come back when it cools (can be turned off). Both cameras at once only works on phones that support concurrent cameras; other phones record the road only (the Settings tab tells you which). |
| Sound | One microphone, written into both cameras' files. |
| Starting | When the car's Bluetooth connects, a notification asks "Start the dash cam?" on the phone and in Android Auto. Tapping it on the phone opens Dashphonera and starts recording. Android Auto doesn't show notifications posted before it is running, so the offer is posted again on the car screen once Android Auto has started (for up to 3 minutes after the Bluetooth connection, as long as Android keeps the app alive). Opening Dashphonera on the car screen also starts recording. You can always press Start in the app. |
| Buffering vs. stopping | Recording is always the rolling buffer: nothing is kept until you press Save. The app and car screen say whether this recording stops by itself (it saw Android Auto) or runs until you press Stop (started on the phone without Android Auto). |
| While recording | A foreground service with an ongoing notification (Save / Stop) keeps recording with the screen off. Android also shows its own camera and microphone indicators. A "Dash cam recording" alert shows on the phone and in Android Auto. |
| Auto stop | Once Android Auto has been disconnected for 10 minutes **and** the car hasn't gone faster than 20 km/h in that time (GPS), recording stops. A short disconnect or driving on keeps it going. Recordings started without Android Auto are never auto-stopped, and neither is a manual recording. All three numbers are adjustable. |
| Android Auto | IoT category, template screens only: status, Save, Start/Stop, Start/Stop recording (manual clip), saved clips list. Clips are watched on the phone. |

## Why it doesn't start fully by itself

Android doesn't let an app start the camera or microphone from the background. A camera foreground service has to be
started while the app is in use ([Android docs](https://developer.android.com/develop/background-work/services/fgs/service-types)).
So recording starts from something you tap: the "Start the dash cam?" notification, Dashphonera on the car screen,
or the app itself.

Opening Dashphonera on the car screen is a user action, but it's up to Android whether that counts as "in use" for the
camera. If Android refuses, the car screen tells you so and the phone shows a "Tap to start" notification. Start it
on the phone before you drive off.

## Setup

1. Build and install: `./gradlew assembleDebug`, then `adb install -r app/build/outputs/apk/debug/app-debug.apk`.
2. Open Dashphonera → **Settings** and grant the permissions: camera, microphone, location (for the speed used by
   auto stop), notifications, Bluetooth (to recognise your car).
3. Tick your car under *Your car (Bluetooth)*. With nothing ticked, any device that identifies as car audio or
   hands-free counts.
4. **Android Auto (sideloaded builds):** in Android Auto's settings, tap *Version* about 10 times to unlock developer
   settings. Then ⋮ → *Developer settings* → turn on **Unknown sources**. Dashphonera then shows up in the car's
   launcher. Release builds only accept Google's own Android Auto hosts.

## Watching and exporting clips

- The player plays both cameras together, in sync: **Road**, **Cabin**, or **Both** (one big, the other as a small face cam in the corner; tap it to swap). Switching never restarts playback.
- **Export…** makes a video to save to the gallery or share: face cam in a corner (choose the big camera and the corner), split screen (stacked, or side by side for portrait recordings), or one camera. The two-camera layouts are rendered on the phone; the sound is copied unchanged.
- Long-press a clip (or tap *Select*) to pick several and delete them together.

## The clip player

- **What you see is what Export makes.** Layout buttons: one camera, face cam, split stacked, split side by side; plus swap cameras, speedometer and route map. For split screen, choose the frame: Original (both pictures whole) or 16:9, 9:16, 1:1, 4:5 (each picture cropped around its middle).
- **Face cam** has rounded corners, a soft shadow and a thin light border, in the preview and in the exported video. Drag it (or the speedometer) to snap it to another corner; drop one on the other to swap them.
- **Timeline** like a video editor: a video track (frames), a speed track and an audio track (waveform) under one playhead. Drag anywhere to scrub; drag the red handles with arrows to choose the part to export.
- **Minimap:** GPS positions are recorded with the video. The minimap draws the shape of the road you drove from those positions (no map tiles, nothing downloaded): grey road, the part already driven in red, the car as a dot. Drag it to another corner; tap it to select (resize) and switch between *follow* (a few hundred metres around the car, moving with it; start and end shown as arrows on the edge) and *whole route*. It is drawn into exports too.
- **Place names:** the clip list shows where each clip was recorded ("Stockholm", or "Stockholm → Uppsala"), looked up once from the first and last GPS fix with the phone's built-in geocoder and saved with the clip.

## Speed, lenses and settings

- **GPS speed** is logged every second while recording and kept with each saved clip. The player draws it as a graph above the timeline (tap the graph to jump there), and a **speedometer** can be shown on the video and burned into exports.
- **In / out:** drag the tall [ and ] handles on the timeline to choose the part to export. The speed shape behind the timeline (no numbers) makes hard braking and sudden acceleration easy to spot. Drag the face cam and the speedometer to snap them to another corner.
- **The player layout is the export layout:** one camera, face cam (choose the full camera and the corner) or split screen. *Export this layout* renders exactly what you see.
- **Rear lens:** Settings lists the rear lenses your phone lets apps use (for example *Ultra-wide 0.7x* on a Pixel, reached the same way as in the camera app: by zooming below 1x on the combined rear camera).
- **Buffer length:** 1 / 2 / 5 / 10 / 15 / 30 minutes or *Custom* (1 to 120). Default 5.
- **Performance:** Settings shows how much of this phone's video encoder your choices need, and while recording the measured frame rates, Dashphonera's CPU and memory, frame drawing time, heat headroom and power draw. GPU load and the camera/encoder hardware are not visible to apps.
- **Changing settings while recording** applies right away. Changes that alter the picture (orientation, resolution, cameras, sound) ask first, because the recording restarts with an empty buffer; you can save the buffer first.

## Notes and limits

- Saved clips live in the app's own storage (`Android/data/ture.dashphonera/files/clips`) and are **deleted if you
  uninstall the app**. Use *Save to gallery* (Movies/Dashphonera) or *Share* for anything you want to keep.
- If the app crashes mid-recording, the segment being written (up to 1 minute) can't be recovered.
- Wired Android Auto without the car's Bluetooth won't show the "start" notification. Open Dashphonera on the car
  screen or press Start on the phone.
- **How the phone is mounted** defaults to *Automatic*: when recording starts, the phone checks which way is up and records upright (portrait or landscape). If the phone lies flat at that moment it can't tell and records landscape; pick a fixed setting in that case.
- Publishing: Android Auto has no category made for dash cams. IoT is the closest fit, but Google's review could still
  refuse it. For your own sideloaded copy this doesn't matter.

## Code map

- `record/`: the pipeline (`CameraSource` → `CameraRenderer` → `VideoEncoder` → `SegmentWriter`), plus
  `AudioEncoder`, `DashRecorder` (which ties them together), `ClipSaver` and `ClipStore`.
- `service/`: `DashcamService` (foreground service, Android Auto connection, GPS, auto stop), `AutoStopPolicy`,
  `CarBluetoothReceiver` (the "start the dash cam?" offer), `CarOfferWatcher` (repeats the offer once Android Auto is up) and `Notifications`.
- `car/`: Android Auto screens (status, clips list).
- `ui/`: phone app (Compose): Dash cam (with live view), Clips (player, share, gallery, delete), Settings.
- Unit tests: `./gradlew testDebugUnitTest` (auto-stop rules, buffer and clip selection).

## Icon and store assets

The icon is a rear-view mirror with a red record dot: an adaptive icon (`res/mipmap-anydpi/ic_launcher.xml`, with background, foreground and monochrome layers for themed icons) plus a matching notification icon (`ic_notif`). `store/play_icon_512.png` is the 512x512 Play Store icon.
