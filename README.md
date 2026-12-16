# Framed AutoCam (Android)

Android clone of the iOS **Framed** camera app featuring:
1. **Auto-Frame Scene Scan:** Uses ML Kit on-device object detection + edge-contrast saliency scanning to find the best Rule-of-Thirds composition in the scene.
2. **Smooth Auto-Zoom & Pan Guidance:** Automatically animates camera zoom (`CameraControl.setZoomRatio`) and displays directional guidance arrows to align the shot.
3. **Custom Drag-to-Frame:** Drag anywhere on the viewfinder to draw your own target frame.
4. **Auto-Shutter Lock-On:** Automatically triggers capture once your camera aligns steady with the target composition.
5. **Film Presets:** Built-in Kodak Gold, Portra 400, and Mono Film color matrices saved directly to `Pictures/FramedAutoCam`.

## How to Build APK
1. Open the `FramedAndroidApp` folder in **Android Studio** (Jellyfish / Koala or newer).
2. Let Gradle sync the CameraX and ML Kit dependencies.
3. Connect an Android phone (Android 8.0+ / API 26+) and click **Run** (or **Build > Build Bundle(s) / APK(s) > Build APK(s)**).
