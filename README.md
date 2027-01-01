# LocalCam 0.1 — foreground-only Wi-Fi camera preview

A small native Android test project for a phone owner to intentionally share their live camera preview with a nearby browser on a **trusted private Wi-Fi network**. It is not a remote monitoring system.

## Build status
- 24 local JVM checks passed: private subnet restriction, fresh 128-bit link, authorized viewer and heartbeat, single viewer, frame delivery, stopping and expiry.
- Android manifest/resource XML and embedded browser JavaScript were syntax checked.
- The Android SDK and Gradle were unavailable in the authoring environment. The Android Activity has **not been Android-compiled**, the APK has **not** been built, and a physical phone/browser test remains necessary.
- Native Android API 26+; compile/target 35. No external Android app libraries.

## Build
Use JDK 17, Gradle 8.9, Android SDK platform 35 and build-tools 35.0.0. In Android Studio, open this folder and build a debug APK; from a configured terminal:
```sh
gradle --no-daemon :app:assembleDebug
```
Expected output: `app/build/outputs/apk/debug/app-debug.apk`.

A GitHub Actions workflow (`.github/workflows/build-apk.yml`) builds and uploads a debug APK artifact on push or workflow dispatch. Extract this ZIP into a new repo, with `settings.gradle`, `app/`, and `.github/` at the repository root. Check the workflow result before downloading the APK artifact. No APK is included in this ZIP.

## First test (once the APK is built)
1. Install the debug APK on your own Android phone. Connect both devices to the same trusted private Wi-Fi.
2. Open LocalCam. Confirm that everyone who might be visible has consented. Tap **Start camera preview** and grant the camera permission when requested. Tap Start again after permission is granted if needed.
3. Check the local preview. You can switch between front and back before sharing.
4. Tap **Share for 5 minutes** and confirm. The phone visibly indicates camera sharing and shows a temporary viewer URL.
5. Type the full URL exactly as shown in the other device's browser. Tap **Watch live preview**. Keep LocalCam open on the camera phone. If the router isolates Wi-Fi clients, the preview will not connect.
6. Tap **Stop camera and sharing** on the camera phone. Check that the browser disconnects.
7. Repeat and verify switching apps, locking the phone, losing Wi-Fi, and the five-minute timeout stop the session.

## Privacy and limitations
- The camera permission, visible phone preview, consent confirmation, and explicit sharing button are required. The app has no background/boot receiver, foreground service, microphone permission, recording, cloud, remote enablement, or stored media.
- The listener binds only to a detected private IPv4 Wi-Fi address; clients on a different subnet are rejected. The random URL is replaced every session. Only one stream may be active per session. A person who knows the URL can connect, so keep it private.
- **The LAN HTTP stream is not encrypted.** Use only a trusted private network and avoid sharing sensitive scenes. Do not expose it to the internet, forward its port, or run it on public Wi-Fi. The URL is a short-lived access secret, not proof of viewer identity.
- Camera preview and stream are released when the app loses foreground focus, the user stops it, the preview surface is destroyed, Wi-Fi changes, or the session expires. Android/phone-specific behavior needs real-device verification.
- Approximately 3 JPEG frames/second at low preview resolution to keep resource use modest. The viewer has no remote camera controls. It contains no recording function.
- Android camera compatibility, preview orientation, actual battery use, and browser MJPEG behavior vary by device and have not been tested on physical hardware.
