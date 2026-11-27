# SoundSync 1.1

SoundSync plays local audio on up to five Android phones over the same Wi-Fi or hotspot. Each listener uses their own earbuds. Pair by QR or enter the host address and code. SoundSync needs no account or internet connection for listening.

## Install and build

Install [SoundSync-debug.apk](dist/SoundSync-debug.apk) on each phone. SoundSync requires Android 8.0 or newer. Update both phones before joining a v1.1 session.

```powershell
adb -s SERIAL install -r dist/SoundSync-debug.apk
```

Use JDK 17 or 21, Android SDK Platform 37.2, Android SDK Build Tools 37.0.0, and the included Gradle wrapper.

```powershell
.\gradlew.bat assembleDebug lintDebug testDebugUnitTest
New-Item -ItemType Directory -Force dist | Out-Null
Copy-Item app/build/outputs/apk/debug/app-debug.apk dist/SoundSync-debug.apk -Force
```

On macOS or Linux use `./gradlew` with the same task names. Preserve the local Android debug keystore to install signed updates over an existing debug build.

## Play together

1. Connect the phones to the same network and pair each phone with its own earbuds.
2. On the first phone, select **Together → Host session**. On the other phone, select **Join session** and scan the QR or use **Enter code**.
3. On the guest, open **Host library** to search the host’s library. Browsing exchanges metadata only. Tap a song and choose **Play now**, **Play next**, or **Add to queue**. A new playback start waits for every currently connected phone to verify the file. The host can cancel a pending start.
4. Playback controls and queue editing are separate host switches. Both start enabled and the host’s choices are saved. Guests can touch and hold the drag handle to reorder a visible queue row. The row menu also offers move actions.
5. Check the queue for local file status and **Settings → Downloaded audio** for bytes and file count. Auto-delete keeps the current track, the previous playable track, and the prefetch window. Turning it off retains staged and downloaded files after the session.
6. Use **Together → Diagnostics** to review transfers and playback and export a text log. Use **Adjust earbud timing** and the click track for Bluetooth calibration.

A session returns to solo mode after Android restarts the app process. The local queue is restored paused. [Protocol](docs/PROTOCOL.md) · [Device checks and 30-minute test](docs/TESTING.md)
