# Two-phone test checklist

Use two Android phones, one pair of Bluetooth earbuds per phone, and at least three local tracks on the host. Use two different earbud models if available. Install the same APK on both phones. Enable optional playback notifications if you plan to test background controls.

| Test | What to check |
|---|---|
| Library and solo playback | Grant music access. Search by artist and title, sort by recently added, import a file, and try Play now. Deny music access on a fresh install and verify the file picker still works. |
| QR and deep link | Host over Wi-Fi, then scan with SoundSync on the guest. Separately open the invitation link on a phone with SoundSync installed. Confirm the link appears on the join screen and can connect. |
| Manual and denied camera | Deny Camera access. Select Enter code or paste invite. Type the host's displayed IPv4 address with port and six-digit code. Verify a bad code shows a useful error. |
| Invite renewal and capacity | Connect a guest. Renew the invite. Try the old invite from a fresh guest connection, then use the current invite. Set the limit to one and confirm a second guest is rejected. |
| Transfer and late join | Start without the track on the guest. Observe transfer progress, play, then join mid-song. Compare the guest play position with the host. Join again with the same local file or retained cache and check that a second download is skipped. |
| Shared transport | Play, pause, resume, seek, next and previous on the host. Confirm the guest follows. Enable guest controls and repeat from the guest. Disable them and verify that guest commands leave the host timeline unchanged. |
| Queue and prefetch | Test move up/down, shuffle, repeat one and repeat all. Wait through a natural track transition. Verify the listener can go back to the previous track. Use one large file and Start without waiting to check that the slower device catches up. |
| Bluetooth disconnect | Disconnect the guest's earbuds mid-song. Confirm the guest stays quiet and the host continues. Reconnect the earbuds and tap Resume listening. |
| Audio focus | Interrupt the guest with a call or another audio app. Check that the host keeps playing and the guest can resume. Take a short call on the host and check synchronized pause and resume behavior. |
| Network drop | Disable Wi-Fi briefly on the guest, then reconnect within a minute. Check Reconnecting and that playback returns in sync. Repeat with one phone's hotspot. Switch the host's network and rejoin with the new invite address if required. |
| Background and rotation | Rotate during a session, turn off the screen, and use the notification or lock-screen controls. Swipe the task away and reopen it. Force-stop separately, then reopen and verify a safe return to solo mode with the local queue intact. |
| Low storage and cleanup | Use a guest device with less free space than a test song (plus 16 MiB reserve). Verify the guest and host see the storage error. Test leaving, ending the session, retain files, and Clear downloaded audio. |
| Host ends session | End the session on the host. Confirm the guest sees the notice and playback stops. Try joining again with the old invite. |
| Calibration and measurement | Start the click track from the host and compare one earbud per phone. Apply +/−10 ms to get close, then +/−1 ms. For a measurement, record both earbuds through the same microphone and compare the two click peaks over several repetitions. Record the range and median and compare with the 40 ms target. |

## Verification on the build machine

The Gradle wrapper completed `assembleDebug lintDebug testDebugUnitTest` with 12 passing JVM tests and zero lint errors. Lint reported dependency update notices and skipped an incompatible set of optional checks shipped by AndroidX Lifecycle. Android Build Tools verified the APK signature.

- The fake-clock loopback exercises the production host and guest timeline code. It checks future starts, late catch-up, ordered transport, and drift correction. The localhost socket test exercises authentication, invite renewal, capacity, reconnect credentials, and control traffic during a data transfer.
- An Android 16 emulator hosted a session. A local test peer joined using the displayed manual code, exchanged clock frames, retrieved the queue and timeline, downloaded 1,504,044 bytes, and independently matched SHA-256.
- On the same emulator, the Android guest opened a deep link, requested the audio on a separate socket, verified it, and played it. When a local test host dropped the control socket, the guest reauthenticated, reused the verified file, and resumed playback. A host BYE returned the guest to solo mode and removed the cached audio with auto-delete enabled.
- The delivered APK installed as an update on the emulator, used Media3's foreground transport notification in the background, and responded to Android's media pause command. The scanner offered manual entry before camera permission, and the manual form stayed open after landscape rotation.
- The guest diagnostics classified the emulator's player position as in sync during the smoke check. Audible Bluetooth timing, physical QR reliability, calls, and OEM background behavior still require device checks.
