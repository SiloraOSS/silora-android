# MV1 on Android TV

This is a local two-channel feasibility test. The Gradle init script builds the TV module with a separate manifest, source directory, output directory and application ID. Normal builds do not include this activity. It has no launcher tile, playlist access, sign-in or URL input. The only media URLs point at the two loopback feeds. The probe reuses Silora’s Media3 transport, live load control, error policy, default startup delay and TV memory budget.

## Run the probe

Use the repository's JDK and Android SDK. The host needs Python 3, ADB, and FFmpeg with libx264 and drawtext. Start in the repository root with a TV that is free for testing. Confirm the target device, an unused reverse port and that no previous `org.silora.app.mv1` package is present.

```sh
./gradlew --no-configuration-cache -I scripts/multiview/mv1.gradle :androidTvApp:assembleDebug
adb devices
export ANDROID_SERIAL='your-TV-serial'
adb reverse --list
adb shell pm path org.silora.app.mv1
adb install build/multiview/outputs/apk/debug/androidTvApp-arm64-v8a-debug.apk
adb reverse --no-rebind tcp:18761 tcp:18761
python3 scripts/multiview/feeds.py --a ac3 --b aac
```

Use the matching ABI split for a different TV. In another shell with the same `ANDROID_SERIAL`, launch the probe and capture just its events.

```sh
adb shell am start -W -n org.silora.app.mv1/org.siloserver.silo.tv.ui.screens.livetv.MultiviewProbe
adb logcat -b main --pid="$(adb shell pidof org.silora.app.mv1)" -v monotonic -s SiloraMV1:I
```

The default run allows AC-3 passthrough. To compare decoded 5.1 PCM on a supported TV, stop the probe with `adb shell am force-stop org.silora.app.mv1`, then repeat the launch command with `--ez decodeDolby true` appended. Check the actual `output` events. This uses the adaptive audio renderer at normal playback speed. It does not change any saved setting.

For a release build, use `:androidTvApp:assembleRelease` with the same init script. If no release key is configured, add `-PallowDebugReleaseSigning=true` for local testing. Use the matching APK under `build/multiview/outputs/apk/release/`. If signatures differ, remove only the temporary probe before installing the new one.

A is 1080p30, B is 720p60. Both show an independent clock and play a quiet test tone. Leave a few seconds for the default startup buffer to fill. Keep test audio at a comfortable level.

1. Start with A full screen. OK adds B. Confirm A keeps rendering, no change in A's audio path, two video decoders and only one enabled audio renderer.
2. Alternate Right and Left three times, allowing two seconds per switch. Select B again. Check the outline, speaker, advancing clocks and sound. Check whether the server opened anything else.
3. Run three separate pairs with a fresh generator each time. With AAC/AAC press Back to return to A. With AC-3/AC-3 press OK to expand B. With AC-3/AAC drop the selected B connection from the host using `curl --noproxy '*' http://127.0.0.1:18761/drop-b`. Wait for buffered B to drain. A should recover sound without a new request.
4. After each run check one surviving request, then Home and zero requests. Stop logcat and the generator with Ctrl+C. Keep logs and captures out of Git.

Server open and close events count actual media requests. `video` samples report cumulative rendered and dropped output buffers, playback position and queued time. `frame-gap` identifies scheduled frame release gaps of at least 100 ms after startup. `sound` measures selection to Media3's audio position advancing callback. These are player measurements. Verify speaker output, lip sync and display smoothness separately with a viewer.

On SHIELD, check display timing independently with `adb shell dumpsys SurfaceFlinger --list`. Find the two `SurfaceView` layers for this activity. Sample `dumpsys SurfaceFlinger --latency "<layer name>"` on the device about once a second during the switches. For each layer, deduplicate valid presentation times in the middle column, ignoring zero and pending timestamps. Compare consecutive times after playback starts with the monotonic `select` events. Keep startup buffering separate from audio handoffs. Sample process memory with `adb shell dumpsys meminfo org.silora.app.mv1` before and after adding B.

Remove the temporary reverse mapping and only the test package created above.

```sh
adb reverse --remove tcp:18761
adb uninstall org.silora.app.mv1
```
