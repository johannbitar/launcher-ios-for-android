# iOS Launcher for Android

An iOS-style launcher for Android — home screen, dock, control center and lock
screen that feel like an iPhone, rebuilt natively for Android with Kotlin and
Jetpack Compose. No ads, no trackers, no gimmicks.

Two apps live in this repo:

- **`:launcher`** (`net.adnan120hz.launcher`) — the iOS-style home launcher.
- **`:camera26`** (`net.adnan120hz.camera26`) — an iOS 26 style camera app,
  shipped as its own APK and bundled with the launcher experience.

## Changelog

### Camera26 2.3.1

- The ARM64 release keeps the package ID and signing certificate used by 2.3.0, so a working 2.3.0 installation can be updated in place.
- Photo can open before the video format probes run. Video and Time-lapse wait for the active lens’s formats, and QuickTake restores Photo when a temporary recording session cannot start.
- Zoom presets animate in logarithmic zoom space. CameraX takes one sample per display frame and keeps only its newest pending hardware request. The dial stays open during a pinch, and glass readbacks pause during direct zoom.
- Glass controls sit over the viewfinder, with a quick aspect control, an updated mode selector and a matching zoom wheel.
- Photo preserves the selected lens and can use an Ultra HDR still-only session where simultaneous video would prevent HDR. Max Detail and DNG prioritize the largest eligible still stream. Up to three still requests can be pending, and native file writes use a separate worker from photo edits.
- Camera Settings offers a native Fast shutter path on supported JPEG sessions and an Automatic tone option that saves a separate copy for eligible backlit SDR photos. The report includes actual CameraX capture and save callback timings.
- Supported SDR 4K and 1080p profiles offer an optional higher bitrate. A separate Camera2 mode offers 1080p/120 only on a lens that reports a constrained high-speed session and a matching hardware encoder. Actual recorded cadence appears in the camera report.
- The distributed APK is a single ARM64 package signed with APK Signature Schemes v2 and v3.

### Camera26 2.3.0

- QuickTake supports shutter-hold zoom, slide-to-lock, and pinch with a second finger.
- Live glass uses a downsampled hardware viewfinder sample for refraction, blur and adaptive shading. Settings include a reduced-effects option and opt-in window frame timing.
- Compatible lenses can capture DNG and use Ultra HDR with supported OEM extensions. Video Formats can copy the public camera and encoder inventory and inspect the last saved clip.
- The signed release targets the existing Camera26 preview package for an in-place upgrade with the matching certificate.

[Rebuild research, audit and S24 FE qualification protocol](docs/camera26-rebuild.md)

### Camera26 2.2.0 preview

- The viewfinder opens directly with compact graphite controls and a swipeable mode rail. Hold a zoom stop and drag in one gesture. The camera receives the latest zoom request as soon as it can apply it.
- Unedited photos use the camera's Ultra HDR JPEG when the camera and session support it. The Photo tools include manufacturer auto scene processing on supported lenses.
- Video offers the lens's compatible HLG, HDR10, and HDR10+ profiles. The 8K path also checks exposed main rear camera IDs and validates saved clip dimensions before publishing to Gallery.
- Open the format picker in Video to see the 8K status and copy the camera report.

[Plan and Galaxy S24 FE acceptance checks](docs/camera26-capture-and-interface-plan.md)

### Camera26 2.1.0

- Standard photos use CameraX's quality capture mode and save the JPEG directly. HDR, Night, and Max Detail appear when the selected camera exposes those capabilities.
- The video format panel shows the selected lens's supported resolutions and frame rates. Devices that expose a compatible 10-bit HLG profile can record HDR video.
- The rear camera can record 7680 × 4320 through Camera2 when both the camera stream and hardware encoder support it. This varies with the device and firmware. Software gyro stabilization stays at 1080p or below at 30 fps.
- The zoom wheel follows the drag directly and uses the range reported by the active camera. A standalone lens switch is available from its zoom button while the camera is idle.
- The camera controls use new translucent surfaces and a dedicated zoom button. The debug build installs as a preview alongside the original app.

Build the camera with JDK 17 and Android SDK 36. The screenshot tests also use the Android SDK 35 platform for their renderer. CameraX 1.6.2 uses Android's current manufacturer extension interface for HDR and Night capture.

```sh
./gradlew :camera26:assembleDebug :camera26:verifyPaparazziDebug
```

Run hardware acceptance on the target Galaxy after building. Compare an indoor photo and a night photo at 1×, drag the wheel through the available lens stops, and record supported 4K and 8K clips. Check the saved dimensions, audio, and orientation in Gallery.

### Kamera iOS (camera26) 2.0.0 — 2026-10-04

Latest fix round (fix11, from on-device testing of the previous build on an
entry-level realme):

- **ACTION / software-EIS no longer gets stuck on entry phones.** Pipeline
  teardown is fully asynchronous (it never parks the UI thread on a latch),
  encoder start runs off the main thread, the first-frame watchdog fails a
  pipeline only on proven total death (zero frames after 3 s), and a failure
  now hands over in order — the camera is released first, the CameraX
  fallback binds onto the free camera, and the failure notice appears only
  once the replacement image is on screen. A "Preparing EIS…" progress chip
  covers the spin-up instead of a frozen dark viewfinder. Worst case to a
  usable image stays far below the 10-second ceiling; the typical path is
  sub-second.
- **40x zoom dial lag fixed.** Crop-region (`SCALER_CROP_REGION`) applies are
  quantised, identical rects are never re-sent, applies are capped at ~25/s
  with a trailing flush that still lands the final settled rect exactly — the
  full 1–40x range is unchanged, only the per-frame rebuild churn is gone.
- **CONFIG is now a real pro mode.** Wider, clearly visible ranges
  (saturation 0.0–2.0, contrast 0.4–1.8, gamma 0.5–2.0, full-strength unsharp
  and denoise), presets (Default / Natural / Vivid / Tajam / Malam) that
  differ measurably, applied for real to every captured photo on every
  performance tier (neutral = byte-identical fast path). Unit tests measure
  the effect on synthetic images (saturation, edge energy, shadow lift);
  the blur reference no longer materialises a second full-resolution bitmap.
- **Zoom gestures can't switch modes anymore.** While the zoom dial is
  active, horizontal drags are zoom gestures only; the mode carousel moves
  exclusively from its own pill.
- **Top pill always has its glass background.** The shared pill brush now
  carries the same opacity discipline as the bottom strip (~88%/84% alpha)
  instead of washing out over bright previews.
- **16:9 keeps its black bands.** Photo mode at 16:9 uses the same
  letterbox path as 4:3/1:1, so the top black band (top pill) and the bottom
  control strip stay put on tall screens; the ⤢ button still expands to
  full-bleed.

All builds are debug-signed CI artifacts; device verification of this round
is ongoing.

## Planned feature set

- Home screen that mirrors the iOS layout (~90% look and feel), with an
  icon grid, iOS-style dock and wallpaper-aware dock adjustments
- **Liquid Glass dockbar** that updates live when settings change
- **Control Center in two styles** — iOS 18 and iOS 26 (Liquid Glass)
- **App Library** with categories and search, plus a search button on the
  home screen
- **iOS-style lock screen** — customizable clock (color, blur, glass),
  sliders, and widgets
- Smooth open/close animations with real motion blur, in two flavours:
  iOS 18 style and iOS 26 fluid style
- Two icon packs (iOS 18 style and iOS 26 style, including dark mode),
  redrawn by hand — no Apple assets
- **Dynamic Island** overlay (asks for the overlay permission)
- Optional "reduce glass" mode = classic iOS 18 look and better battery life
- Performance tiers: entry-level (reduced glass), midrange (balanced),
  flagship (full effects) — tuned so animations stay smooth on every tier

## Special unlock: Dynamic Island (follow gate)

One special feature — the **Dynamic Island iOS 26 UI** — starts locked.
During onboarding, a follow-gate step asks the user to follow the developer
on TikTok; a "Saya sudah follow" (I followed) self-confirmation unlocks it
(the flag is stored persistently). Following cannot be verified
automatically — TikTok exposes no way to check it — so this is an
honor-system confirmation by design.

## Layout standard

Every screen follows one tidy layout standard: consistent page padding and
spacing, aligned grids and rows. No cluttered or uneven screens.

## Lock screen honesty note

Android does not let a third-party app replace the system lock screen
(keyguard). The iOS-style lock screen here is a **display layer shown
right after your real Android lock** (PIN/pattern/fingerprint) opens —
the same approach every iOS lock-screen app on Android uses. Your system
lock stays fully in charge of device security; the fingerprint/face
prompt on this layer only dismisses the visual layer. This is stated
again inside the app (Settings › Layar Kunci iOS).

## Open/close animation honesty note (v0.7.0)

**Opening** an app is fully ours to shape: the launch uses
`ActivityOptions.makeScaleUpAnimation` anchored at the tapped icon's
real bounds, the tapped icon spring-squashes and fades into the growing
window (iOS 26 style), and the home surface zooms back slightly with a
progressive, downscale-capped blur (per performance tier) behind it.
The returning icon spring-lands at 122% → 100% when you come home.

**Closing** an app is different: Android owns the exit window flight
for third-party launchers. No third-party app can force the system to
shrink another app's window back into a specific icon — that is a
platform limit, not a missing permission, and developer-mode flags do
not change it. What we do control, we use: our own home layer
sharpens/unblurs with a spring on return and the icon the app was
opened from plays the landing spring. We do not claim more than the
platform allows.

## Style rule (binding, v0.7.0)

- **iOS 18 style = absolutely no Liquid Glass anywhere** on that
  surface: flat, solid, classic skins.
- **iOS 26 style = Liquid Glass always on** on that surface.
- The global Liquid Glass switch OFF drops every surface to the solid
  iOS 18 family — there is no "iOS 26 but glass missing" state.

## Dynamic Island (v0.7.0)

Real data only, no decoration states: clock, charging state with the
real battery percentage, a running countdown, and the currently
playing track (title + artist, tap the pill to play/pause) — all from
live system/media sessions; a state with no real data behind it is
never shown. The island is user-tunable in Settings (size, width,
horizontal/vertical offset) with a live preview, sliders apply while
you drag, values persist, and a reset returns it to the iOS-style
center-top default.

## Status

**v0.7.0 — the big build.** Everything from phases 0–5 (paged home,
Liquid Glass dock, App Library + search, Dynamic Island overlay,
hand-drawn iOS 18/26 icon packs with dark variant, custom icon shapes,
per-app custom icons from the gallery, live manual dock-glass tuning,
iOS lock layer with clock customization and BiometricPrompt unlock),
plus this build:

- **Open/close motion rebuilt**: spring-driven icon launch (squash +
  fade into the system window zoom anchored at the icon), progressive
  downscaled home blur + slight zoom-out behind the window, and a
  spring landing on return. Honest platform limit for the exit flight
  is documented above.
- **Control Center redesigned from reference screenshots**: iOS 26
  glass squircle connectivity module, squircle music card, two big
  circles (orientation lock, Do Not Disturb) and two tall draggable
  brightness/volume capsules; iOS 18 renders the same real layout in
  flat classic skins. Every control is real: torch toggle, brightness
  (with the system grant), media volume, orientation-lock write, DND
  interruption filter, system panels for Wi-Fi/Bluetooth/airplane
  (Android forbids third-party toggles), live media controls, and
  shortcuts that only appear when the target app exists.
- **Icon pack redrawn** (15 kinds, both styles + dark): thicker, more
  faithful glyphs, real device clock, plus the launcher's own icon.
  The launcher itself now appears in the grid and App Library as
  "iOS Launcher" and opens launcher Settings; the OEM-settings hide
  rule never applies to it.
- **Liquid Glass in the app's own UI** (Settings cards, icon context
  menu) when glass is on; flat solid iOS 18 when off.
- **Dynamic Island is tunable & data-real** (see above).
- **Anti-lag & adaptive**: icon bitmap cache, raster downscale cap,
  cached media-session lookups, and a grid that adapts icon size and
  spacing to the device's width/height.

Builds are debug artifacts from CI; on-device verdicts pending.

## Building

APKs are built by GitHub Actions (`.github/workflows/build-apks.yml`):
`launcher-debug-apk` and `camera26-debug-apk` are uploaded as workflow
artifacts. Locally:

```bash
./gradlew :launcher:assembleDebug :camera26:assembleDebug
```

Requires JDK 17 and Android SDK 35. minSdk 29, targetSdk 35.

## Credits

- **Developer: Adnan.120hz**
- GitHub: https://github.com/adnan120hz
- Website: https://adnan120hz.vercel.app
- TikTok: https://www.tiktok.com/@adnan.120hz?_r=1&_t=ZS-9AElXliY2Me

This project is not affiliated with Apple Inc. All icons and artwork are
original redraws; no Apple assets are used.
