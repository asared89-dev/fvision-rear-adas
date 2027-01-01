# FVision Rear ADAS (`com.fvision.adas`)

From-scratch, on-device ADAS for a car headunit's **rear camera** — built for the
FVision/illus-style Unisoc ums512 headunit (Android 10, 1280×720, ARMv7) with a USB
UVC rear camera module (`1902:3241`). It installs **side-by-side with the original
DVR app**, which keeps handling recording; this app adds ADAS on top of the same
video stream. No TF card, dongle license, or network needed at runtime.

## Features

- **Rear collision warning** — ego-lane follower closing from behind: image
  TTC from smoothed box-growth rate fused with GPS speed + estimated gap
  distance (short-gap rule <1.2 s of travel while closing, plus very-close
  low-speed follower rule). Two consecutive confirmations reject single-frame
  box-size spikes; the banner always shows a finite TTC when it can be
  estimated.
- **Overtaking warning** — adjacent-lane vehicles approaching fast or alongside
  (blind-spot), side-aware for the raw rear view (screen-left = vehicle-right).
- **Blind-spot priority tracking** — closest vehicles around the car win:
  same-lane behind (closing-in boosted first), then rear left/right blind-spot
  lanes, then remaining nearby objects. Range limits: ego lane behind 45 m,
  rear-adjacent lanes 35 m, moving non-vehicles 25 m; beyond range the lock is
  removed and the track dropped. Track slots and the HUD snapshot (max 8 boxes)
  keep the nearest objects, and a closer new vehicle evicts the farthest track.
- **Per-side rear radar** — `radarLeft` / `radarRight` report
  `CLEAR / APPROACHING / ALONGSIDE / ENTERING` from lane-relative positions,
  with distance, closing speed, confidence and stale flag; the closest vehicle
  on each side is reported and coasted tracks remain visible briefly.
- **Cut-in prediction** — lateral-velocity based merge prediction.
- **Lane departure warning** — from-scratch detector (8 thin Sobel bands,
  independent left/right candidate selection guided by temporal prediction and
  a calibrated perspective prior, robust **quadratic curve fit** with straight
  fallback, edge-strength noise gate, horizon prior). Supports **curved lane
  lines** and draws the lane as a filled curved area: **blue** while tracking,
  **red** when departing/over the lane, and **no lane visual** when no lane
  is detected. Tolerates **dashed lane lines**
  (including alternating left/right dash phases), shoulder/vegetation clutter,
  brief occlusions and sudden lane shifts, with **auto-calibration** (horizon
  row, lane width, camera mounting bias learned online from a long stable
  sample window, refined slowly after initial lock so a lane change or curve
  cannot drag the calibration). Lane edges are scanned only in a full-width
  **near-field band** across the bottom third of the rear view (a few metres
  behind the bumper, drawn only in that band) - far/horizon clutter is ignored.
  Accepts **wide lanes** up to 640 px, including lanes wider than the screen
  with bottom edges extending off-frame (straight-line fit fallback when too
  few bands support quadratic extrapolation), plus a **manual
  calibration panel** with ruler guide (Horizon / Center shift / Width adj /
  Edge thresh.). Tap-to-mark setup lets you tap the top and bottom of both
  lane lines directly on the video: numbered markers, dashed guide lines and
  the guide horizon show the result, and the lane geometry is applied to the
  manual controls automatically. Only solid detected lane boundaries are drawn
  — the old dashed guide trapezoid was removed.
- **Online-learning LaneAi** — a tiny pure-Java neural net (8→8→1) that
  self-trains on lane-edge candidates every frame and persists across drives.
- **Object detection** — bundled quantized COCO SSD MobileNetV1 (TFLite 2.14,
  XNNPACK requested) with a multi-object tracker: locked tracks coast on
  predicted boxes between scans, and scan rate adapts (200 ms full rate while
  acquiring or while blind-spot/closing traffic is present, 350 ms when only
  locked tracks are coasting). Only vehicles and moving objects are
  tracked/shown; far boxes beyond the priority ranges are never tracked.
- **Mirrored (flipped) rear view** — custom GL renderer mirrors the video
  (GPU shader flip) so screen-left matches vehicle-left; boxes/lane/ruler map
  into the same letterboxed video rect in split-screen.
- **Clean driving UI** — fullscreen video + overlays only; all controls hide
  under a single **Settings** button. Settings controls use a compact
  two-column grid inside a height-bounded scroll view for small split-screen
  panes, so chips and buttons no longer crowd or overlap the top chrome.
- **Visual alerts only (finalized):** banner + chip + box highlighting.
  All sound/ToneGenerator/audio-focus code and UI were removed after testing
  showed this ROM pauses FM radio for any external playback regardless of
  stream/focus.
- **Upright OSD badge** — covers the camera's burned-in (mirrored and
  stale-clock) OSD strip and renders an upright GPS-speed + headunit-clock
  badge in the same corner.
- **Split-screen friendly calibration** — in narrow panes the calibration
  panel docks to the bottom as a compact 2-column grid and shrinks the video
  container so it never covers the video or blocks lane taps.
- **No network/licensing** — legacy dongle activation, key-store commands and
  plain-HTTP licensing code were removed; the app needs no INTERNET permission.

## Architecture

| File | Role |
|---|---|
| `src/com/fvision/localrec/MainActivity.java` | Camera pipeline, HUD, settings, GPS, alerting |
| `…/VehicleDetector.java` | TFLite SSD + multi-object tracker, rear/overtake/cut-in/risk logic |
| `…/LdwDetector.java` | Lane fit, auto-calibration, manual params, diagnostics |
| `…/LaneAi.java` | Online-learning lane-edge classifier |
| `…/OverlayView.java` | HUD canvas: lane, boxes, ruler, banners |
| `…/FlippedYuvView.java` | GL renderer for the mirrored preview |
| `…/FrameFormats.java` | Frame format autodetect (YUV420 identified YV12), fast sampling |
| `src/com/huiying/cameramjpeg/UvcCamera.java` | Camera/native bridge (from original app) |
| `build.sh` | Manual build (aapt2/javac/d8), auto version stamping + APK archive |

## Build

Prerequisites: JDK (`javac`, `keytool`, `jarsigner`), Android SDK build-tools
(`aapt2`, `d8`), Python 3. The Android API-29 `android.jar` is vendored at
`sdk/android-10/android.jar`; TFLite 2.14 jars are in `libs-tflite/`
(`aar/classes.jar`, `api/classes.jar`).

```sh
sh build.sh
# -> build/fvision-adas.apk (signed with local debug key, auto-generated if missing)
# -> releases/fvision-adas-v<version>.apk (archived every successful build)
```

**Versioning:** `VERSION` holds the next build's `versionCode`; `build.sh`
stamps `0.<code>-adas` into the manifest, archives the signed APK to
`releases/`, and bumps the version — so every fix/improvement gets a new
number and any earlier build can be restored with
`adb install -d -r releases/<file>.apk`.

## Install

```sh
adb connect <headunit-ip>:5555
adb install -r build/fvision-adas.apk
adb shell pm grant com.fvision.adas android.permission.WRITE_EXTERNAL_STORAGE \
    android.permission.READ_EXTERNAL_STORAGE android.permission.ACCESS_FINE_LOCATION
adb shell am start -n com.fvision.adas/com.fvision.localrec.MainActivity
```

Debug telemetry: enable **Debug** in Settings (or `adb logcat -s LocalRec`)
for LDW fit diagnostics (`diagB/st/wFit/hzFit/cal%/aiN`), detector timing
(`detect ms=`), and GPS/distance fields.

## Status / limitations

- Live-tuned on the target headunit from Dec 2026; thresholds (detection
  score, TTC/distance gates, lane bands) are starting points for real-road
  tuning — the Debug overlay exposes the signals needed.
- Distance is an apparent-size estimate (~±30%); GPS provides ego-speed only
  (the other vehicle has no GPS).
- Requires the original FVision camera module/USB video providing
  1280×720 YUV420 frames via `libuvccamera-lib.so` (included), plus the
  VSFILE/HWC marker files planted by the app.

## License

MIT — see `LICENSE`. Camera/native binaries (`libuvccamera-lib.so`, VSFILE/HWC
markers) originate from the original FVision app and are included for
interoperability with the target hardware.
