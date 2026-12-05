# Camera26 rebuild

## Reference findings

Apple’s current Camera guides document swiping between modes, holding a zoom stop to expand a dial without lifting, pinching the viewfinder, and pinning frequently used tools above the frame. QuickTake starts with a shutter hold, changes zoom with an upward slide, and can be locked by releasing to the right. Apple’s materials guide treats clear glass as a control layer over visually rich content. Camera26 uses original geometry, symbols and layout with those interaction patterns.

Samsung lists a 50 MP wide, 12 MP ultrawide, and 8 MP telephoto for the S24 FE SM-S721B, plus 7680 × 4320 at 30 fps in the product’s camera specifications. These figures describe the phone and stock recording. The public Camera2 stream map, dynamic range profiles, and hardware encoder limits must be collected from the handset to establish third-party support.

CameraX provides OEM photo extensions and public JPEG, Ultra HDR and RAW output capabilities. API 35 Camera2 can query supported output combinations on compatible devices. The official Android samples use separate configurations for constrained high-speed recording, RAW and effects. GPU rendering can apply a runtime shader to an available camera image. SurfaceView may bypass the UI compositor, so the glass draws from bounded asynchronous copies while the recording stream stays direct.

Sources

- [Apple iOS 27 Camera basics](https://support.apple.com/en-jo/guide/iphone/iph263472f78/27/ios/27)
- [Apple iOS 27 Camera overview and QuickTake demonstration](https://support.apple.com/en-me/guide/iphone/iph9bbc8619e/27/ios/27)
- [Apple Camera controls in iOS 27](https://support.apple.com/en-gb/guide/iphone/iphfed2c4091/27/ios/27)
- [Apple’s materials guidance](https://developer.apple.com/design/human-interface-guidelines/materials)
- [Samsung Lebanon S24 FE specifications](https://www.samsung.com/lb/smartphones/galaxy-s/galaxy-s24-fe-mint-256gb-sm-s721blgcmea/)
- [CameraX extensions](https://developer.android.com/media/camera/camerax/extensions-api)
- [Camera2 characteristics](https://developer.android.com/reference/android/hardware/camera2/CameraCharacteristics)
- [Camera2 session support queries](https://developer.android.com/reference/android/hardware/camera2/CameraDevice.CameraDeviceSetup)
- [Android camera samples](https://github.com/android/camera-samples)
- [Android GPU shader guidance](https://developer.android.com/develop/ui/views/graphics/agsl/using-agsl)
- [Android preview rendering](https://developer.android.com/media/camera/camerax/preview)

## Audit and implementation order

| Area | Finding in 2.2.0 | Implementation priority |
| --- | --- | --- |
| Shutter and recording | Waiting for up or cancellation discarded touch movement. An OEM extension and max-detail session deliberately omitted VideoCapture, so QuickTake could fail immediately. | Own the shutter pointer through release, distinguish slide-to-zoom from slide-to-lock, route pinch above the input surfaces, and open a temporary video session when necessary. Drive recording state from encoder events. |
| Zoom and lifecycle | UI input and CameraX requests were already decoupled, but pinch, focus, mode swipe and the shutter used separate overlapping handlers. Switching a standalone ID restarts the camera. | Use a root two-finger gesture and keep direct input independent of single-finger animations. Keep digital zoom inside the current session during recording. Preserve OEM logical lens behavior. |
| Glass and animation | Opaque shaded pills used fixed color ramps. The preview commonly lives in a separate hardware surface. | Add a bounded live backplate with GPU refraction, local blur and adaptive contrast on compatible surfaces. Use neutral, low-contrast controls and an original design. Maintain the existing capture-grade surface options. |
| Photos | The direct JPEG path preserves full quality. App styles and portrait segmentation can require a large decoded bitmap. RAW was unavailable as a selectable output. | Reuse the direct camera pipeline. Expose DNG only when the binding supports it. Preserve OEM extensions and Ultra HDR. Keep software edits opt-in. |
| Video | The standard Recorder and native 8K Camera2 path already encode directly. The format list alone cannot prove a particular recording works. | Rank format discovery from public stream, profile, encoder and session data. Measure saved files. Keep 8K truthful and resolve recording state from real events. |
| S24 FE verification | No physical handset is attached to this workspace. | Provide a copyable public camera and encoder report, an objective comparison protocol and pass/fail results from available tools. |

## Device acceptance protocol

1. Collect the capability report with current firmware. Repeat from wide, ultrawide, telephoto and front. Record the supported, selected and actual saved profile separately.
2. Compare matched stock and Camera26 photos using the same lens, light, framing, and resolution. Include a color reference, high-contrast daylight, dim static scenes, people and motion. Measure exposure clipping, luminance noise, fine texture retention, and capture latency. Compare OEM-assisted and DNG output separately.
3. Record 4K at the options the phone exposes. Try native 8K only when a compatible session is exposed. Use sustained clips, verify dimensions, codec, color metadata, timestamp-derived rate, audio duration and end-of-clip synchronization, and repeat after a warm start.
4. Try hold, upward drag, pinch, secondary finger release, drag-to-lock, cancel, background, and stop. Cross the lens thresholds during an unlocked preview and use the same active session during capture.
5. Measure FrameTimeline with Perfetto at the phone’s selected refresh rate. Compare first preview, tap-to-capture, recording start, slow drag and fast zoom sweeps. Run once with clear glass and once with reduced transparency. Include preview and recorded-frame timing, GPU load and thermal conditions. Compare a sustained recording against Samsung Camera.
6. Verify an install using the final APK and run the same checks after revoking camera and microphone permissions. Reopen from background and check Gallery entries and incomplete-recording cleanup.

The production device qualification depends on data collected on the handset. Workspace screenshot rendering and unit tests cannot establish 8K availability, stock quality parity, or measured 120 Hz performance.

## Engineering decisions and coverage

- The capture and viewfinder stay on CameraX for regular stills and video. The constrained 8K path uses Camera2 and a hardware MediaRecorder surface. Both paths keep recording frames out of the UI shader pipeline. The report distinguishes an advertised encoder from a camera stream or session that can feed it.
- On supported firmware the video picker intersects published stream timing, CameraX session frame-rate ranges and hardware encoder constraints. High-speed-only ranges are included in the report. They require a dedicated constrained session before becoming recordable options.
- The optional DNG path obtains raw sensor output from CameraX in a still-only session. It remains separate from edited images and OEM scene extensions. Camera26 asks for native Ultra HDR JPEG during extensions only when the extension-enabled camera advertises it. Standard capture and the existing photographer-selected controls remain available.
- Burst merging needs aligned source exposures, motion rejection and controlled comparisons. Applying synthetic denoise, contrast or sharpening to every capture would provide no evidence of a quality gain. The rebuild uses OEM processing where it is exposed and leaves custom edits opt-in. [HDR+ research](https://research.google/pubs/burst-photography-for-high-dynamic-range-and-low-light-imaging-on-mobile-cameras/)
- The glass uses a downsampled preview surface with a bounded sampling rate, refraction at the edge, a five-tap blur and luminance-dependent shading. It uses a neutral fallback when the preview runs in a texture, the app records or the user disables sampling in Settings. The main viewfinder and recorded files retain their original processing paths.
- The on-device report includes the public and physical IDs, sensor sizes, standard and maximum resolution stream maps, timing, high-speed capabilities, stabilization modes, extensions, dynamic ranges and hardware encoder support. Its saved-video section reports dimensions, track format, duration and measured presentation cadence for up to 180 samples. It does not use filenames or media URI values in the copied report.
- Turn on **Camera Settings → Measure performance**, recreate the interaction, then tap the format control at the top of Video and select **Copy camera report**. That adds median and p95 window frame timing and missed deadlines. Window timing describes the UI. Use Perfetto FrameTimeline and saved-media timestamps for sustained thermal, preview and recording analyses. [Perfetto FrameTimeline](https://perfetto.dev/docs/data-sources/frametimeline)

## Interface review

| Interaction | Reference behavior | Camera26 implementation |
| --- | --- | --- |
| Shutter | Tap for still. Hold in Photo to record, slide up to zoom and release right to lock. | One pointer owns the hold through release, with a second-finger pinch path and an explicit lock target. The recording indicator follows the recorder start event. |
| Video | Enter Video, choose a supported format, start and stop from the shutter, and track time. | Dedicated format card, encoder-driven start state, timer, zoom and format-dependent stabilization controls. |
| Zoom | Lens stops, pinch and a hold-expanded dial. | User-visible stops come from the active logical and available standalone cameras. Updates follow the finger. CameraX requests coalesce while the previous capture request completes. |
| Primary controls | Tools close to the finder with an uncluttered preview. | Flash and extension controls sit in neutral glass controls. Capture, mode and review controls use a separate bottom rail. |
| Tools | Exposure, timer, aspect, photographic styles and other context-specific options. | Retains working controls, adds DNG for supported unedited Photo sessions, and offers a low-overhead glass setting. |
| Media review | Open the last capture from its thumbnail. | Reviews the saved file inside the app. Gallery remains available for additional format support. |
