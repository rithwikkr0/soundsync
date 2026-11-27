# Phase 0 audit

The available source is a partial native rewrite. It has a single Compose activity, an imported-file library with URI grants, an ExoPlayer inside a MediaSessionService, and a standalone Java clock estimator. It declares the two media foreground-service permissions and has a name resource and vector icon. It has no WebView, scanner, TCP server, MediaStore library, or group playback. The workspace did not contain the v0.3 artifact or its matching source, so the historical APK findings could not be checked here.

The original folder did not have Git metadata and Windows refused new files and directories in it. Commit 04739fb preserves all 13 available project files in a writable local checkout.

## Rebuild plan

Keep a single Android app module. Separate the Compose UI and state from the media catalog and preferences. Let the playback service own the player and host or guest session. Keep LAN framing, file transfer, and the monotonic timeline independent of the UI so they can run in JVM checks.

The first phase covers the solo player. Subsequent phases add pairing, transfer, scheduling and calibration, then lifecycle handling and the final test and packaging pass.

## Risks to verify

- Camera focus, hotspot routing, and client isolation vary between devices and networks.
- A monotonic timeline measures player synchronization. Earbud output timing requires a physical measurement.
- Foreground playback, background restrictions, noisy audio, and focus interruption need coverage on Android devices.
- A queue can contain slow or stale document-provider URIs. File verification and transfer readiness must precede coordinated playback.
- Android 17 requires Nearby devices authorization for direct LAN sockets when targeting API 37.

## Phase history

| Phase | Commit | What changed and how it was checked |
|---|---|---|
| 0. Audit | `2274161` | Audited the 13-file snapshot in `04739fb`. The legacy clock harness passed five checks. Gradle assembled the legacy source after moving it to a writable local checkout. |
| 1. Solo player | `f7a0ca4` | Rebuilt the app module with Compose, Media3, library, queue, theme, launcher resources, and the Gradle wrapper. The APK assembled, installed, and reached onboarding. The first lint run flagged a splash attribute that required API 27. |
| 2. Pairing | `03fdab9` | Added the LAN server, invite code, QR scanner, manual and deep-link routes, and devices screen. Fixed the API 26 splash issue. Assembly and three protocol tests passed. |
| 3. Transfer | `5e34f21` | Added independent file sockets, SHA-256 verification, storage checks, prefetch, and shared queue ordering. Assembly and eight protocol, transfer, and queue tests passed. |
| 4. Synchronization | `2db589b` | Added monotonic clock estimation, transport scheduling, drift correction, diagnostics, and the calibration track. Assembly and 11 tests passed, including the host and guest fake-clock loopback. |
| 5. Lifecycle | `db74816` | Added reconnect, foreground session behavior, locks, audio focus, queue recovery, and settings. Assembly, lint, and tests passed. The emulator indexed and displayed two local tracks. |
| 6. Delivery | See Git history | Hardened transfer retries, added a real localhost socket test, updated the Gradle toolchain for SDK 37.2, and prepared the signed debug APK and device checklist. |

The v0.3 APK and physical phones were unavailable. The [test checklist](TESTING.md) covers the remaining hardware checks.

