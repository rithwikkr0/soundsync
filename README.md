# SoundSync (v1.1)

**SoundSync** is an offline-first Android application (Kotlin + Jetpack Compose + Media3) for hosting and joining synchronized local audio sessions across up to five Android phones over a shared Wi-Fi network or mobile hotspot — no accounts, cloud servers, or internet connection required.

---

## Features

- **Solo & Shared Playback**: Import local audio tracks via Android Storage Access Framework (`ACTION_OPEN_DOCUMENT`) or MediaStore indexing, manage a persistent playback queue, shuffle/repeat, and play via a foreground `MediaSessionService` powered by Media3 `ExoPlayer`.
- **Host & Join Over Local IPv4 LAN**: Host starts a TCP control and data server (`LanHost`) on a private IPv4 interface (`192.168.x.x`, `10.x.x.x`, `172.16–31.x.x`) with protocol version negotiation (`SESSION_VERSION = 2`).
- **QR Pairing, Short Codes & Deep Links**:
  - Host generates a 560×560 QR code (`TogetherScreen.kt`, ZXing `QRCodeWriter`) encoding `soundsync://join?v=1&host=<ip>&port=<port>&token=<32hex>&name=<name>` alongside a rotating 6-digit manual code.
  - Guests can join by scanning the QR (`Scanner.kt` using CameraX + ML Kit Barcode), entering `host:port` + 6-digit code, pasting an invite URI (`ManualJoin`), or opening a `soundsync://join?...` deep link (`MainActivity` `ACTION_VIEW`).
- **Verified Audio Transfer & Prefetch Window**: Independent TCP data sockets (`0x53534431`) stream chunked audio with real-time SHA-256 verification (`TransferStore`), prioritizing the active track and prefetching the next two tracks in host queue order (`TransferWindow`).
- **Clock Synchronization & Bluetooth Calibration**: Monotonic nanosecond `PING`/`PONG` clock estimation (`Timing.kt`) schedules coordinated start deadlines ahead of playback and applies gentle ±0.5% speed drift corrections, paired with per-device ±1 ms / ±10 ms Bluetooth earbud timing calibration (`CalibrationAudio.kt`).
- **Host Governance & Diagnostics**: Separate persisted host toggles for guest playback controls and guest queue editing, plus exportable session diagnostics via `FileProvider`.

---

## QR Scanning, Camera Permissions & Session Join Flow

Inspected from `AndroidManifest.xml`, `ui/Scanner.kt`, `ui/TogetherScreen.kt`, `ui/SoundApp.kt`, `session/Protocol.kt`, and `session/LanTransport.kt`:

1. **Camera Permissions (`AndroidManifest.xml`, `ui/Scanner.kt`)**:
   - Declares `android.permission.CAMERA` and optional camera hardware features (`camera.any`, `camera`, `camera.autofocus` with `required="false"`).
   - `ScannerScreen` checks `PackageManager.FEATURE_CAMERA_ANY` and runtime `Manifest.permission.CAMERA`, requests permission via `ActivityResultContracts.RequestPermission()`, re-checks on `Lifecycle.Event.ON_RESUME`, and offers an **Open settings** button when permanently denied (`shouldShowRequestPermissionRationale == false`) plus a **Manual or paste** fallback button.
2. **QR Scanning (`ui/Scanner.kt`)**:
   - Binds CameraX `Preview` (`PreviewView.ImplementationMode.COMPATIBLE`) and `ImageAnalysis` (`STRATEGY_KEEP_ONLY_LATEST`) on the back camera with an optional torch toggle.
   - Processes frames with Google ML Kit (`Barcode.FORMAT_QR_CODE`) and debounces duplicate reads for 2 seconds.
   - Validates scanned payloads through `Invite.parse(raw)` (requiring `soundsync://join`, `v=1`, private IPv4 host, port `1..65535`, and 32-char hex token).
3. **Session Join Flow (`ui/SoundApp.kt`, `session/LanTransport.kt`)**:
   - On Android API 37+, `withNetwork(...)` checks and requests `Manifest.permission.ACCESS_LOCAL_NETWORK` before hosting, opening `"scan"`, or joining.
   - After QR scan, manual `host:port` + 6-digit code entry, or deep-link handoff, `SoundApp` navigates to **Together** and calls `PlaybackService.joinGroup(...)`.
   - `LanTransport` connects to the host's TCP port, writes `ProtocolCodec.CONTROL` (`0x53534331`), and sends `HELLO` with guest ID, nickname, credential, and `protocol = 2`. The host validates invite/capacity/rate-limit/version and returns `WELCOME` with a private reconnect key.

---

## Tech Stack

- **Language & UI**: Kotlin, Jetpack Compose (Material 3), Navigation Compose
- **Media**: AndroidX Media3 (`ExoPlayer`, `MediaSessionService`)
- **Camera & QR**: AndroidX CameraX (`camera-core`, `camera-camera2`, `camera-lifecycle`, `camera-view`), Google ML Kit Barcode Scanning, ZXing Core
- **Persistence & Async**: Jetpack DataStore Preferences, Kotlin Coroutines, `org.json`
- **Build System**: Gradle 9.6.0 (AGP 9.5.3, Kotlin Compose plugin)

---

## Prerequisites & Configuration

- **JDK**: 17 or 21 (verified with Eclipse Adoptium JDK 21)
- **Android SDK**: Platform `android-37.2` (`compileSdk = 37`, `minorApiLevel = 2`, `minSdk = 26`, `targetSdk = 37`) and Build Tools `37.0.0`
- **Network Access**: Required on first build for Gradle dependencies (Google Maven / Maven Central)
- **Signing**: Uses the standard Android debug keystore (`~/.android/debug.keystore`) for debug builds. No external API keys, backend URLs, or `.env` configuration are required.

---

## Build & Verification

```powershell
# Assemble debug APK, run Android Lint, and execute JVM unit tests
.\gradlew.bat assembleDebug lintDebug testDebugUnitTest --console=plain
```

### Verification Status (Recorded)

| Check | Status | Details |
|---|---|---|
| **APK Build & Lint** (`.\gradlew.bat assembleDebug lintDebug`) | **Passed** | Built `app/build/outputs/apk/debug/app-debug.apk` (`versionCode=101`, `versionName=1.1`) with zero lint errors. |
| **APK Signature** (`apksigner.bat verify --print-certs`) | **Passed** | Verified signed with Android Debug certificate. |
| **JVM Unit Tests** (`.\gradlew.bat testDebugUnitTest --rerun-tasks`) | **Passed (18 / 18)** | All 18 tests across `QueueOrderTest`, `CatalogTest`, `GuestControlsTest`, `LanTransportTest`, `PlaybackDiagnosticsTest`, `PrefetchBoundaryTest`, `ProtocolTest`, `TransferTest`, and `TimingTest` passed (0 failures, 0 errors, 0 skipped). |
| **QR Camera Scanning Flow** | **Not Tested** | No instrumented `androidTest` or physical camera scan test was executed; `ProtocolTest` covers `Invite.parse` / `Invite.manual` parsing only. |
| **Second Physical Phone Join & Sync** | **Not Verified** | No physical Android devices were attached (`adb devices` empty). Localhost TCP handshake/transfer is covered by `LanTransportTest`, while physical Wi-Fi/hotspot and Bluetooth earbud sync remain unverified (see [docs/TESTING.md](docs/TESTING.md)). |

### Install Debug APK

Download the pre-built APK from GitHub Releases or copy `app/build/outputs/apk/debug/app-debug.apk` after building:

```powershell
adb install -r SoundSync-v1.1-debug.apk
```

---

## Known Limitations & Documentation

- Session traffic uses plaintext TCP on a trusted local IPv4 Wi-Fi network or hotspot (see [docs/PROTOCOL.md](docs/PROTOCOL.md)).
- Process restart returns a session to solo mode while restoring the local queue paused.
- Live camera QR scanning and multi-phone Bluetooth acoustic drift require physical devices per [docs/TESTING.md](docs/TESTING.md).
- See [docs/AUDIT.md](docs/AUDIT.md) for the rebuild architecture history.

---

## License

This project is licensed under the [MIT License](LICENSE).
