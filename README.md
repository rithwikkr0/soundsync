# SoundSync

SoundSync plays local music on up to five nearby Android phones. Each person listens through their own earbuds. One phone hosts the queue and the others join over the same Wi-Fi or hotspot. The app needs no account or internet access during playback.

## Install and build

Install [SoundSync-debug.apk](dist/SoundSync-debug.apk) on two Android 8.0 or newer phones. In a development environment, enable USB debugging and run the install command for each connected device.

```powershell
adb -s SERIAL install -r dist/SoundSync-debug.apk
```

Build with JDK 17 or 21, Android SDK Platform 37.2, Android SDK Build Tools 37.0.0, and the included Gradle wrapper. The first build downloads dependencies from the configured Gradle and Maven repositories.

```powershell
.\gradlew.bat assembleDebug lintDebug testDebugUnitTest
New-Item -ItemType Directory -Force dist | Out-Null
Copy-Item app/build/outputs/apk/debug/app-debug.apk dist/SoundSync-debug.apk -Force
```

On macOS or Linux use `./gradlew` with the same Gradle task names. Debug builds use Android's local debug keystore at `~/.android/debug.keystore`. Preserve that keystore to install an update over an existing build signed by the same key.

## Host and join

1. Connect both phones to the same Wi-Fi or use one phone's hotspot. Pair each phone with its own earbuds.
2. On the host, open **Library**. Select songs from the library or use **Import files**, then tap **Add to queue**.
3. Open **Together → Host session**. On the second phone, open **Together → Join session** and scan the QR. **Enter code** accepts the displayed host address with port and six-digit code.
4. Wait for the guest's transfer to finish, then tap a track in **Queue**. The **Now playing** screen has the play, pause, seek, and skip controls. If a guest is slow, **Start without waiting** starts the host and ready guests.
5. Open **Adjust earbud timing** on each phone. Start the click track on the host. Compare one earbud from each phone and adjust one phone's timing until the clicks align.
6. End the session from the host's **Together** screen. Guests can leave independently. **Settings** controls whether SoundSync keeps transferred songs.

Guest transport controls are off by default. The host can enable them in **Together**. Android 17 requires **Nearby devices** for direct LAN access. On routers with client isolation, try a shared phone hotspot. If Android kills the SoundSync process, reopen the app and start or join a fresh session. The local queue is restored paused.

See [Protocol](docs/PROTOCOL.md) and [Two-phone test checklist](docs/TESTING.md).
