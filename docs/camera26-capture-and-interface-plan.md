# Camera26 capture and interface plan

The Galaxy S24 FE preview build needs a quieter interface, a continuous zoom gesture, and enough capture information to explain what the phone can record. The capture path must preserve the selected format and use the manufacturer processing available to Android apps.

## Reference and interface

Review the iOS 27 camera guide and screenshots. The useful patterns are a viewfinder-first layout, a shutter within thumb reach, swipeable shooting modes, quick lens stops, and a single hold-and-drag zoom gesture. Camera26 will use those interactions with its own graphite controls, silver text, and low-profile glass surfaces. A neutral palette also lets the viewfinder show white balance without a colored surround.

- Keep photo and video controls within one reach of the shutter. Give format information its own compact control and put optional settings in the tools sheet.
- Keep the gallery and camera switch easy to hit. Remove the promotional screen from the capture launch path. Keep project credits in Settings.
- Render Photo, Video, the open zoom dial, and the format picker at narrow and standard widths. Review contrast on bright and dark scenes, label fit, and navigation-bar clearance.

## Zoom and animation

- Keep a single touch target in place as the lens row expands into the zoom dial. One finger can hold, drag, and release without lifting to regrab the dial.
- Render the wheel from touch input. Submit the latest camera zoom request only after the preceding request completes. Apply the final requested position and clear stale requests on camera changes.
- Prefer the hardware-backed viewfinder for normal capture. Keep the texture-backed viewfinder for effects that need it.
- On the S24 FE, try a slow sweep and a fast sweep through the exposed range, pinch while recording, and tap each available lens. Check for a disappearing wheel, jumps, dropped preview frames, and interruption of a recording. Compare repeated sweeps at the phone's current refresh rate.

## Photo and video processing

- Preserve the camera's direct JPEG path and preserve HDR gain-map data when Ultra HDR JPEG is supported by the camera and session. Keep rendered edits on the conventional JPEG path. OEM auto scene processing belongs in the Photo tool sheet on lenses that expose it.
- Offer the video dynamic ranges CameraX confirms for the selected resolution. Use the camera's hardware recording settings and stabilization where available. Show when the recording profile sets the frame rate automatically.
- Compare matched indoor, daylight, and moving low-light scenes with Samsung Camera. Use the same lens, framing, and recording format. Check fine detail, highlight clipping, flicker, stabilization, and audio before declaring a quality improvement on the handset.

## 8K compatibility

- Inspect regular and maximum-resolution output streams for the selected rear lens. Check separately openable main rear camera IDs if the default rear path has no usable 8K profile. Distinguish a missing 7680 × 4320 stream, a frame-rate constraint, an unavailable hardware encoder, and a camera session that rejects the format during setup.
- Keep the format picker accurate and let the user copy a short capability report. The report contains the model and camera formats and can be copied on demand.
- Enable an 8K choice only when the public stream, encoder, and frame-rate requirements can be met. Check the resulting clip for 7680 × 4320 dimensions, frame rate, audio, and rotation on the S24 FE. Record a compatible 4K clip on the same firmware as a control case.

## Delivery gates

1. Build the camera, run the zoom and capture policy tests, and regenerate and verify the UI snapshots.
2. Check the APK signature, package, version, and ARM64 payload. Publish the changes to the draft pull request and attach the tested APK.
3. Capture the handset capability report and review paired samples on the S24 FE. Device-level 8K support, quality, and animation performance depend on this last check.

## Galaxy S24 FE acceptance

| Test | Check on the phone |
| --- | --- |
| Zoom controls | Hold 1×, sweep toward the upper limit, reverse direction and release. Repeat with a short swipe. Check that the wheel opens under the same finger, the viewfinder catches up and the mode remains selected. |
| Photo processing | At 1×, photograph a bright window and a dim interior in both apps. Match framing and exposure. Compare saved detail, shadow noise, and clipped highlights. Inspect the Ultra HDR gain map when the app labels the session Ultra HDR. |
| Video processing | Record the same moving scene at 4K in both apps. Check recorded dimensions, audio, stabilization and detail. Repeat with an exposed 10-bit profile and inspect the saved transfer function. |
| 8K | Open **Video → Formats → Copy camera report**. When 8K appears, record a 10-second clip and inspect its saved dimensions, frame rate, sound and rotation. |

[Apple's iOS 27 camera guide](https://support.apple.com/en-jo/guide/iphone/iph263472f78/27/ios/27) · [iOS 27 controls screenshots](https://www.macrumors.com/how-to/ios-set-up-controls-camera-app/) · [Android camera extensions](https://developer.android.com/media/camera/camerax/extensions-api) · [CameraX video formats](https://developer.android.com/media/camera/camerax/video-capture)
