# SoundSync for Android

This first development build contains the local library, a solo playback service and a separately tested group clock calculation. Group hosting, invites, transfers and synchronized audio are pending.

## Build and install

Open this directory in Android Studio with JDK 21 and Android SDK 36 installed. The first build requires access to Google Maven, Maven Central and Gradle's distribution server. From PowerShell run:

```powershell
.\gradlew.bat assembleDebug lintDebug testDebugUnitTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Solo listening check

1. Import two MP3s using **Import songs**. Confirm titles and durations. Search for part of a title and restart the app to check persistence.
2. **Play** on a library row starts a new solo queue with that track. **Queue** appends a track. Open **Queue** to jump to a title or remove an entry. **Library** returns to search.
3. Drag the slider to seek. Check **Prev**, **Next**, **Play**, **Pause** and **Shuffle** with both tracks queued.
4. Pair earbuds in Android settings. Lock the phone with a track playing and test Android's media controls. Disconnect the earbuds and check that audio pauses.
5. Move or delete an imported file. Try playing it, then use **Import songs** to select the file at its new location.

The queue is temporary. Titles and persisted URI grants survive application restarts when supported by the document provider.

## Clock check

Run with a JDK from the project root:

```powershell
javac -d "$env:TEMP" app/src/main/java/com/rithwikkr0/soundsync/sync/SessionClock.java checks/ClockCheck.java
java -cp "$env:TEMP" ClockCheck
```

Each guest can estimate host time from up to twelve four-timestamp exchanges. The median offset among the three lowest-delay samples limits the effect of a delayed packet. The check exercises asymmetric delay, late joining, future start times, pause and track end. This code is independent of the solo player. Physical audio synchronization and Bluetooth delay remain unmeasured.
