# SoundSync 1.1 device testing

Install the same v1.1 APK on two Android phones. Use one set of Bluetooth earbuds for each phone and at least six visibly named tracks on the host. Include some 5–10 MB files and one song long enough to give prefetch at least a minute. For transfer and deletion checks, keep copies of the test songs off the guest.

## Functional checks

| Area | Steps and expected observation |
|---|---|
| Pairing | Scan the host QR on the same Wi-Fi. Join again by address and code with camera denied. Try an expired invite and a v1.0/v1.1 pair. The v1.1 phone should show the version update message. |
| Browsing, no audio | Start the host with an empty queue. Join and browse **Host library**, then search by title, artist, or album and change sort. Inspect **Downloaded audio** before and after browsing. Its file count should stay at zero. While connected, import a new song on the host and confirm it appears. |
| Pick and play | From the guest, choose **Play now** on three different previously unseen 5–10 MB tracks. Time from the tap to the start heard on both phones. On each phone, save the **Last song selection to playback** number from Diagnostics. The guest value starts at its request and the host value starts on receipt. Record each file size and whether the song was already cached. |
| Queue requests | Use **Play next** and **Add to queue** from the guest. Check host queue order and then remove and reorder from the guest. Touch and hold the drag handle to move a row. Try the accessible move actions in the row menu. Confirm both queue views converge. |
| Separate permissions | Verify play, pause, seek, next and previous on the guest. Turn playback controls off on the host while leaving editing on, then reverse the switches. Check the applicable controls are disabled with an explanation. Restart the host and verify both choices persist. |
| Scheduling and recovery | Join mid-song, test play, pause, seek, previous, next and invite renewal, then briefly interrupt the guest’s Wi-Fi. Confirm the guest rejoins and catches up. Disconnect the guest earbuds and try **Resume listening**. End the session from the host. |
| Prefetch and deletion | Queue six distinct tracks. During track 1 look for tracks 2 and 3 in the guest queue and the corresponding prefetch and verification entries in Diagnostics. After track 3 starts, track 1 should have a delete entry while track 2 stays available. Repeat with shuffle and repeat-all across a wrap. Skip ahead and confirm the new target takes priority. Verify host staging counts also shrink after cleanup. |
| Keep and clear | With auto-delete on, end the session and check that verified downloads and host staging are cleared. Repeat with auto-delete off and verify files remain. In solo mode, clear the cache in Settings. For a low-space phone, verify the failed queue status and cancel the pending start on the host. |
| Background and accessibility | Rotate in the scanner and queue, use manual entry before granting the camera, then lock the phones and try media controls. Try a call, notification permission denial, a force-stop, and restoring the local queue. |
| Bluetooth calibration | Start the click track in **Adjust earbud timing** and compare one earbud per phone. Use the ±10 ms and ±1 ms controls. To measure audible alignment, record both earbuds with the same microphone and compare click peaks over several repetitions. |

## 30 minutes of stutter testing

1. Enable **Diagnostics** on both phones. Put them near each other and use the same earbuds, tracks, volume and calibration in both runs. Write down the phone models, Android versions, earbuds, and network band. Start with a 2.4 GHz hotspot if possible.
2. Play for **15 minutes**. For the first five minutes, let the queue advance without touching controls. In the next five minutes, use a cold **Play now** request for a 5–10 MB song and do one skip while prefetch is running. In the last five minutes, leave both phones playing with their screens off. Note the elapsed time, track, and phone whenever you hear stutter or a quality change. Export the log from both phones before ending the session.
3. Set the hotspot to **5 GHz** if available. Start a fresh session with the same queue and repeat the same three five-minute blocks. If 5 GHz is unavailable, repeat on the same network and note that the band was unchanged. Export from both phones again.
4. Send the four exported logs, your audible glitch timestamps, the phone and earbud models, and these numbers from each run: underrun count, estimated gap total in ms, total time since audio-buffer writes in ms, speed changes and hard seeks per minute during a glitch, typical and peak drift and RTT, playback speed, active transfer throughput, and song-selection times with byte sizes. The audio underrun duration is a buffer-derived estimate from Media3. It does not measure acoustic Bluetooth dropout time.

The practical target for a typical 5–10 MB cold song is 1–3 seconds from selection to playback. Record the observed numbers. Wi-Fi contention, source access, verification, and each connected phone’s readiness affect that interval.

## Build-machine measurements

The Gradle wrapper completed `assembleDebug lintDebug testDebugUnitTest` with 18 passing JVM tests and zero lint errors. Android Build Tools verified the v1.1 APK signature. The APK installed and its activity launched on the Android emulator. System UI hangs prevented the interactive pairing and playback run.

The production TCP data codec transferred and verified a 7,520,044-byte file in three localhost runs. The measured times were 464 ms, 181 ms, and 200 ms from opening the data connection to successful verification. They cover file transfer and SHA-256 on the same computer. Use the two-phone procedure for selection-to-audio and Bluetooth stutter measurements.
