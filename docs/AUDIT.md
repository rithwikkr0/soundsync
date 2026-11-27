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

