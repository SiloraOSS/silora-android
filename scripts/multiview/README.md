# Local multiview checks on Android TV

These checks support up to four local channels. The Gradle init script builds the TV module with a separate manifest, source directory, output directory and application ID. Normal builds exclude all three test activities. The probe app has no launcher tile, access to saved Silora playlists or Silo sign-in. Use only the supplied loopback playlist. Never enter provider credentials into the test guide. The probe reuses Silora’s Media3 transport, live load control, error policy, default startup delay and TV memory budget.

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

## MV2 connection checks

Use the same isolated APK, port and cleanup steps above. The second activity uses the production `LiveChannelPlayer`, a synthetic playlist, a fresh local account check on each add, and a muted extra player. Keep the host running. In another shell with the same `ANDROID_SERIAL`, launch the second activity.

```sh
adb shell am start -W -n org.silora.app.mv1/org.siloserver.silo.tv.ui.screens.livetv.MultiviewLimitsProbe
adb logcat -b main --pid="$(adb shell pidof org.silora.app.mv1)" -v monotonic -s SiloraMV2:I SiloraLive:I
```

Wait for `playing 1`. Use `adb shell input keyevent KEYCODE_2` to add B. These digit bindings exist only in the probe.

| Digit | Action |
| --- | --- |
| 1, 2, 3 | Request A, B or C as an additional channel |
| 4 | Try another playlist |
| 5, 6 | Replace the extra with C or B |
| 0 | Remove the extra or cancel its pending check |
| 8 | Retune the primary between A and C |
| 9 | Switch between preview and full screen |

The primary starts with memory rewind enabled, a 50-second buffer target, a three-second startup delay and adaptive buffering off. For separate runs, force-stop the probe and append `--ez rewind false`, `--ez adaptive true` or `--ei verified 3` to the start command. The last flag simulates an explicit per-playlist confirmation for this run only.

Change the simulated account with `curl --noproxy '*' http://127.0.0.1:18761/scenario/full`. Replace `full` with any scenario below. The reported counts are deliberately independent of actual open sockets. Check the host's `open` and `close` events for overlap and retries.

- With `two`, `three` or `stale-low`, add B, request duplicates and try adding C. Replace B with C and then B. Confirm one audio track, no retune of A and a peak of two media requests. Change to `full` before replacing again. The second slot should empty and stay closed.
- With `single`, `full`, `auth-fail`, `rejected` or `server-error`, only A should open. With `unknown` or `missing-active`, require explicit verification. Check that a previously known single-connection limit still wins if the next response omits it.
- With `slow`, let the account check finish after 12 seconds. B should open once. Repeat and remove or retune during the wait to check cancellation. With `timeout`, the provider takes 25 seconds. Check that the request stops at 20 seconds, A keeps playing and B never opens.
- With `slow-tune`, cancel B during the three-second header delay. With `fail-tune`, check one failed request and no automatic retries. Restore `two` before adding again.
- While both are playing, request `/drop-a` or `/drop-b` on the same host. Check that a lost B leaves A alone and a lost A closes B before recovery. Try preview, a primary retune and Home. Check that released requests drain, no third request overlaps and Home returns the host to zero.

## MV3 viewer controls

Use the isolated APK, reverse mapping and cleanup steps above. The third activity opens the production TV guide on a loopback-only playlist with four channels. By default it resets its own fixture preferences on each launch. Channel 1 starts selected. Channels 2, 3 and 4 are favorites and appear in Recents. For clean visual captures, start the host with `python3 scripts/multiview/feeds.py --showcase` to use the included generated scenery. The standard test patterns are better for checking motion.

```sh
adb shell am start -W -S -n org.silora.app.mv1/org.siloserver.silo.tv.ui.screens.livetv.MultiviewControlsProbe --ez preview true --ez rewind true --ez adaptive true
```

- Open the selected channel full screen. From the hidden controls, press OK, Down twice, then move right from Settings past Search to Multiview. Open Current group, Favorites and Recents. Cancel and check that only the original media request exists. Playing channels should be unavailable.
- In Add channel and Change channel, check the current program below each channel, including Playing rows. With `--ez mixed true`, switch playlists. Trail Sports should show Red Canyon Ultra on Horizons and Ocean Challenge on Harbor. The selected channel and sound should stay put while browsing.
- Choose the second channel. Use Left and Right to change sound, OK for actions and Back to dismiss actions. Check each side with Change channel, Remove channel and Full screen. Hold OK to expand directly. After 30 seconds, press Back once. Both requests should have stayed open, with the same positions, focus and sound on return. Back from the split still returns to the original channel if it is present.
- Expand again and leave the picture full screen for 15 minutes. Press a direction partway through. At the original deadline only the background request should close. Press Back and check that only the missing stream opens, after a new account check. Repeat with the other picture selected and in Carousel with three or four feeds. Check that Home closes every request and discards the pending return.
- Relaunch with `--ez keepPlaying false` to disable background playback. Expand a secondary picture and check that only its request stays open immediately. Press Back and check the original order, selection and sound after the other streams reconnect. In either mode, holding OK again in full screen should exit Multiview and keep the selected channel playing with the usual controls.
- Try the MV2 scenarios above. With `unknown`, confirm a limit in the picker and try again, then clear it with Use Auto. A known lower cap must still win. With `fail-tune`, leave the original on channel 1 and try adding channel 2. Check for one failed tune, an explanation and uninterrupted channel 1.
- Repeat with `--ez preview false`. Return to the guide and check the highlighted row and zero requests. With preview on, expect the expanded channel to remain connected. Press Home in split view and check that both requests close.

## MV4 layouts and mixed playlists

Use the same isolated APK and reverse mapping. Stop the previous generator before starting this one. Omit `--showcase` to see each feed’s letter and moving clock.

```sh
python3 -B scripts/multiview/feeds.py --scenario four --showcase
```

In another shell, start the guide. The two extra playlists are optional and independent switches.

```sh
adb shell am start -W -S -n org.silora.app.mv1/org.siloserver.silo.tv.ui.screens.livetv.MultiviewControlsProbe --ez mixed true --ez alias true
```

| Playlist | Limit | Channels 1 through 4 |
| --- | --- | --- |
| Horizons | Four with `--scenario four` | A desert, B lake, C night, D coast |
| Harbor (`mixed`) | Two independent slots | D coast, C night, B lake, A desert |
| Horizons Mirror (`alias`) | Shares Horizons | A desert, B lake, C night, D coast |

Horizons and Harbor reuse all four channel IDs. Both call the first channel Trail Sports. In the four-slot scenario Horizons reports its actual open media count including its mirror. Harbor always reports its own count, even when changing the Horizons scenario. C and D use 720p30, separate tones and the codec chosen by `--b`.

- Start with Horizons 1 and 2 on a fresh profile. In **Side by side**, tap OK and choose **Picture in picture**. The first inset starts at the top right.
- With `--ez mixed true`, open **Add channel** and choose **Outdoors** on Horizons and **All Channels** on Harbor. Switch between playlists and check each group name. Back out, expand a picture, return and repeat in **Change channel**. Exit Multiview completely and check that a new session starts with the guide defaults.
- Tap OK on either picture and choose **Move small picture**. Press Down, Left, Up and Right. Check all four corners, including the main label staying clear of the inset. While moving, both players and video views should stay the same, sound should stay on the same channel and the host should see no new requests.
- Move to the bottom left and press OK. Open **Move small picture** again, move up, then press Back. The small picture should return to the bottom left. With the controls closed, Left or Down should select its sound and Right or Up should select the large picture. Swap positions and switch to side by side and back. Verify that the same corner and sound are retained. Exit Multiview and start another pair. It should open in PiP at the bottom left.
- For cold launches, use the [Carousel command](#carousel-on-tv) with `--ez persist true` each time. Add a third channel, select Carousel, then remove one channel. Check the saved PiP corner. Relaunch as profile 2, verify Side by side, then choose PiP and confirm a different corner. Relaunch profile 1 and check the original corner. Choose Side by side and relaunch profile 1 again. Confirm Side by side opens, PiP still uses the bottom left and the third channel still brings back Carousel.
- Where the TV allows, add Harbor 1 for three pictures, then Harbor 2 for a grid with all four scenes. Move between neighbors, swap positions and remove the selected picture. Expand a Harbor picture. Verify Back restores each playlist’s own pictures even when IDs match. Exit Multiview and check that preview keeps only the surviving channel connected.
- Verify the same stream on Horizons Mirror is disabled while playing Horizons. Run `curl --noproxy '*' http://127.0.0.1:18761/scenario/single` before reopening the guide to limit both aliases together. A second Horizons channel must stay blocked, while Harbor remains independently available.
- Use `/drop-a`, `/drop-b`, `/drop-c` or `/drop-d` on the same host to disconnect a feed by letter across playlists. After Home, check zero open requests and follow the cleanup steps above.

## Carousel on TV

Use the four-channel scenario above with moving clocks. Start once without
`persist` to reset this probe, then use these flags for cold launches.

```sh
component=org.silora.app.mv1/org.siloserver.silo.tv.ui.screens.livetv.MultiviewControlsProbe
adb -s "$ANDROID_SERIAL" shell am start -W -S -n "$component" --ez persist true --ei profile 1 --ez metrics true
adb -s "$ANDROID_SERIAL" logcat -b main --pid="$(adb -s "$ANDROID_SERIAL" shell pidof org.silora.app.mv1)" -v monotonic -s SiloraMV3:I
```

1. In Standard, swap positions and listen to a different picture. At three or
   four pictures, tap OK and choose **Carousel mode**. Confirm the same channel
   has sound in the large picture. Use the D-pad to promote each lower picture
   in one press. Check Right then Left, Down twice with four pictures, held
   keys and rapid reversals. Switch back to **Standard layout** and check the
   original order and current sound.
2. Select Carousel again. Drop to two, exit and press Home. Relaunch with
   `-S` as above and add the third channel. Carousel should return with
   the picture selected before Add still large and audible. Repeat with
   the other picture selected. Wait 15 seconds for the controls to fade,
   then check that a direction wakes them and moves the selection. Repeat
   with `--ei profile 2` for Standard, then revisit profile 1 and explicitly
   select Standard. Verify that choice survives another cold launch. Both
   profiles share the same test account and playlist. Keep the same `mixed`
   and `alias` flags for all launches. Restart the log capture for each PID.
3. Wait for a sample of all players before measuring. With `--ez metrics true`
   the probe samples player and video view IDs, on-screen bounds in pixels,
   view visibility, surface validity, decoder counters, queued time, speed
   and audio format presence every second and at roughly
   50 ms intervals for 300 ms after each fresh direction with three or more
   pictures. Compare `ms` from key-down to the matching `sound` callback for
   first and repeat selections. Compare `aheadMs` (buffered duration) at audio
   enablement, track creation, buffering, readiness and advancing audio.
   `output-created` and `output-released` mark Android audio track events.
   Compare the output encoding and channel count when switching to and
   from AC-3. An old track can finish releasing asynchronously. Check for
   `output-error` and `underrun` events. During an addition, check that the
   new surface becomes valid and renders a frame. A view can have nonzero
   dimensions even if it has no video surface. Check that IDs stay stable,
   frames advance, only the final target gains sound and the server opens
   no new requests.
   Verify zero open feeds after Home. Use SurfaceFlinger or a recording to
   check actual presentation. These samples cannot establish speaker output,
   lip sync or whether a frame flashed blank.

For comparable timing runs, add A through C in order, start on C and press
`← ← ← → → → ← →`. Add D and start on D for
`→ → → → ← ← ← ← ↓ ↓ → ↓ ↓ ← ← →`. This covers every change of
center in one press. Leave about four seconds between presses. Compare each
first visit with the later ones. Run rapid taps and screen recordings
separately so the recorder's load does not affect the timing samples.

### Sports Guide entry

Build the isolated probe with `-PsiloraSportsOrigin=` to disable remote
sports metadata. Start the local server before the probe first loads its
guide. Use a fresh isolated install if it has cached the regular schedule.

```sh
python3 -B scripts/multiview/feeds.py --scenario four --sports
```

The synthetic current hour on Horizons and its mirror includes one NFL
listing on Sky Weather and one NBA listing on Coast Travel. Harbor keeps its
usual schedule. With Carousel saved and the first two channels playing, open
**Add channel → Live events**. Choose the NFL game and its channel. The third
picture should stay below the selected picture. Promote it with the indicated
direction and verify it has sound. Open Live events again and verify that
the same listing is locked as already playing. Add the NBA game for four
pictures. Check Back in each picker and confirm the selected feed stays live
when switching layouts. Never use provider credentials for this check.

## MV5 stalled playback

Start the MV4 generator without `--showcase` so the clocks are visible. Play Horizons 1 and 2 together. Once both clocks advance, run this on the host.

```sh
curl --noproxy '*' http://127.0.0.1:18761/stall-b
```

The generator stops sending B but holds the socket open. Check for a `stall` event with the current B request ID. Allow queued video to drain. Record the time to failure and whether A keeps moving and retains or regains sound. Check for a `close` with the same ID and byte count, and note any retries. A new tune gets a healthy feed. Press Home and verify zero open requests.

Use `/stall-a` through `/stall-d` to stall all **currently open** requests for that letter across playlists. For example, Horizons 2 and Harbor 3 both use B. A successful HTTP response alone does not confirm a match. If the client never disconnects, use `/drop-b` for cleanup and record that closure as forced.

## Mobile Multiview probe

Use a disposable phone emulator, the loopback server and an explicit ADB serial.
This build uses a separate application ID, output directory, manifest and synthetic
profile. No login or playlist entry is needed. Leave off the Gradle init script
for all normal builds.

```sh
./gradlew --no-configuration-cache -I scripts/multiview/mobile.gradle :androidApp:assembleDebug
adb -s "$ANDROID_SERIAL" install -r build/mobile-multiview/outputs/apk/debug/androidApp-x86_64-debug.apk
adb -s "$ANDROID_SERIAL" reverse tcp:18761 tcp:18763
python3 -B scripts/multiview/feeds.py --a aac --b aac --scenario four --port 18763 --showcase
```

In another terminal with the same serial, run the two-player check.

```sh
component=org.silora.app.mobilemv/org.siloserver.silo.android.ui.screens.livetv.MobileMultiviewProbe
adb -s "$ANDROID_SERIAL" shell am start -S -n "$component" --ez pair true
adb -s "$ANDROID_SERIAL" logcat -s SiloraPhoneMV:I
```

After A begins moving, tap the picture to add B. Tap either picture to hear
it. Rotate, repeat and compare the frame and audio events with media opens
on the local server. Back removes B. Home releases both. Check the decoder
and buffer limits on the test device if the second player is refused.
Stop the server, remove the reverse mapping and uninstall only the probe
when finished.

```sh
adb -s "$ANDROID_SERIAL" reverse --remove tcp:18761
adb -s "$ANDROID_SERIAL" uninstall org.silora.app.mobilemv
```

Omit `--ez pair true` for the actual phone controls. Choose **Channel options → Multiview**,
then **Atlas Nature**. Add **Sky Weather** and **Coast Travel** on capable devices.
Rotate and switch audio at each size. Use `--ez mixed true --ez alias true` to
include a different subscription with overlapping channel IDs and a mirror of
the original subscription. The mirror must disable the original stream.
`--ez long true` exercises long channel labels. Check the docked picker over
the schedule in landscape and the sheet above the channel list in portrait.

Launch with `--ez groups true` to start in **Outdoors**. Tap the group name,
press Back and check that the channel picker stays open. Choose **Travel & Weather**
and check that only **Sky Weather** and **Coast Travel** appear. Add one, then
use **Change channel** to switch groups again. Repeat with `--ez ordered true`
to reverse the second group's channel order. Browsing, filtering and canceling
should leave the players and subscription request count unchanged.

Check that **Add channel** stays visible when paused and at the connection,
memory or four-channel limit. On a device with a 96 MiB playback budget,
`--ez rewind true` reserves half for Timeshift and leaves room for two channels.
With four decoders and four connections available, trying a third should
explain how to turn off Timeshift and leave both streams playing.

Use `--ez rewind true` for memory Timeshift, `--ez pip false` to test an
opt-out, and `--ez metrics true` for player identities, frame counters,
audio format presence, speed and playback progress once a second. These
options belong only to the loopback probe. F1 through F4 simulate Media3
decoder reclamation on a visible player in view-tree order. Match the
logged player identity before and after a handoff. With a group playing,
press F5 to take transient audio focus. All pictures should pause and
resume automatically when F6 releases focus. Repeat with F10 for permanent
focus loss. After F6 the group should stay paused until you choose Play.
In both cases verify the same players, requests and speaker selection.
F7 attempts manual PiP. Confirm that both F7 and Home are blocked from
entering PiP during an add or a split.
Home must close every request. Back, Remove or Expand to one playing
channel should restore single-channel PiP with the saved preference intact.

F8 and F9 simulate a profile switch and sign-out in the test identity
barrier. They leave the route on screen to verify that an old profile
cannot resume, even if navigation has yet to dispose its player.
Relaunch the probe to start a new synthetic session.
