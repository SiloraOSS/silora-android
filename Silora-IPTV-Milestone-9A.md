# Live TV reliability on the bedroom SHIELD

December 14, 2026 · Android TV 11 · Dedicated test profile

**9A passed after the rapid guide selection fix.** The original build sometimes opened the previous row. The signed test release passed all 100 rapid selections in the controlled retest. No crash, persistent hang, observed stream overlap or retry after exit occurred.

## Guide fix and retest

In [LiveGuide.kt](androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/screens/livetv/LiveGuide.kt), Up and Down change the cursor immediately. OK could still use the previous frame's channel, listing and archive permissions. OK now acts immediately when the selection matches the cursor. Otherwise the guide saves the target and checks it once after recomposition. It discards the press if the channel or time no longer matches or the grid has lost focus. No timer was added.

Built the TV debug and minified ARM64 IPTV test release variants with JDK 21. All 85 Live TV tests passed again. Release vital lint found no new issues. The locally signed release used the same test certificate and package as the original. The installed APK matched SHA-256 `03a420e75084d4c8f6e16842b23ab84e3f3cb57cd7c7908665ed3f51f2bca89d`.

| Check on the fixed build | Result |
| --- | --- |
| Original reproduction | Passed six rapid changes between ABC East and West in US Entertainment. With preview off, Down and OK opened West full screen and Up and OK opened East. Back released playback. |
| Controlled feed, preview on | Passed 50 alternating Down/OK and Up/OK pairs on Test 1 and 2 without listings, then 50 on Test 3 and 4 with listings. Each pair was one ADB command. Each opened the expected stream exactly once and reached active playback before the next pair. |
| Controlled feed, preview off | Both rapid pairs opened the correct channel directly in full screen. Returning to the guide closed each request. |
| Future listings and history | Rapid selection opened ABC West's future details and played CBS East's replay on provider one. The lab showed Next Test 4, denied replay for Past Test 3, and played Past Test 4. Back restored the corresponding history cell. |
| Request ordering | The complete 100-pair run, including two starting tunes and one replay, recorded 103 opens and 103 closes. Peak concurrency was one. The shortest gap from close to next open was 29 ms. No live stall or reconnect occurred in that run. |

Excluded preliminary runs interrupted by the local feed process stopping. The retest used ADB key events on the bedroom SHIELD. The hour-long viewing and fault tests below were performed on the original build. The second provider's replay remains a 9B check.

Removed the lab playlist and port mapping. Restored the first playlist's Favorites on ABC East, preview on, 3-second delay, 50-second maximum, timeshift off and the unset timing log level. All 123 player initializations across the retest session had matching releases. Ten seconds after exit, there was no new media open, playing audio track or test video surface.

## Original build and setup

The installed ARM64 release APK for `org.silora.app.iptvtest` matched the local artifact. Version 0.0.0 (3), APK signature scheme v2, Android debug test certificate. SHA-256 `f4619e2466912efb7d5fdda569b84556a71afeb20cead921a4343051ed8f4819`. The latest Live TV source commit at test time was `04f2347da`. The plan was at `b2ec9db87`.

The first playlist opened in its own Favorites on ABC East. Preview was on, playback delay 3 seconds, maximum buffer 50 seconds and local timeshift off. The live timing log level was unset. Enabled only `SiloraLive` at DEBUG. Used the test app on this TV alone. The second provider's replay outage belongs to 9B.

**Passed — automated checks.** All 85 tests in the TV Live TV package passed with JDK 21, including 17 covering recovery policy, player recovery, load control and RAM timeshift.

```sh
./gradlew :androidTvApp:testDebugUnitTest --tests '*.livetv.*' --offline
```

## Tuning

Times run from the player's initial tune event to active playback. An earlier decoded frame can still be covered by the startup delay. Buffer depth is the playable video ahead at that same event.

| Ten completed tunes per set | Median start | Slowest | Median buffer | Buffer range |
| --- | ---: | ---: | ---: | ---: |
| Cold preview, then alternate ABC East and West | 3.001 s | 3.004 s | 15.62 s | 9.93–19.47 s |
| Ten more guide switches between East and West | 3.001 s | 3.003 s | 15.78 s | 12.90–25.03 s |
| BBC News on playlist two, then nine Recents switches with ABC West | 3.001 s | 3.001 s | 23.10 s | 13.23–40.28 s |
| Hold Right ten times with the banner hidden, alternating the same two channels | 3.001 s | 3.003 s | 18.25 s | 10.55–40.28 s |
| After the hour, exit and reopen on West, then alternate West and East | 3.001 s | 3.004 s | 12.31 s | 10.42–19.21 s |

**Passed — baseline and completed tunes.** All 50 starts had one successful media open each. The player logged a release before each replacement. There were no stalls or reconnects during the changes. Checks of Android's audio and video state found one playing media track and one video surface. These are client observations. Only the controlled server can measure request overlap directly.

**Failed on the original build — rapid guide selection.** With ABC West playing in the first playlist's US Entertainment guide, issue Up and OK back to back in the same ADB `input keyevent 19 23` command. On the fifth attempted change after baseline, West expanded full screen and no new tune started. Back returned to West. Sending Up and OK separately completed the switch to East. The table counts completed tunes only.

To reproduce independently, enable preview on the controlled playlist and start on Test 2. Use Up then OK from Test 2 and Down then OK from Test 1. Wait for playback before the next pair. If the old preview expands, dismiss the banner and return to the grid before continuing.

| Input | Result in the paired comparison |
| --- | --- |
| `input keyevent 19 23` or `input keyevent 20 23` | 4 of 6 switched. Pair 2 missed Down and pair 6 missed Up. The server received no new video request on either miss. |
| Separate key commands with 250 ms added between commands | 6 of 6 switched to the expected stream ID. |

This reproduced with ADB input. Frequency on a physical remote was not measured.

**Passed — preview transitions.** Ten trips from the West preview to full screen and back kept the same player without a new media open. Opening groups and changing to the second playlist's guide kept West playing until BBC News was selected.

**Passed — lifecycle and Search.** Five exits and re-entries in each preview mode. With preview on, an NBA search kept the request open. Back restored the row. Exiting 1.385 seconds into a new tune released the player before it started. With preview off, guide navigation and NBA search opened no player. OK started full-screen playback and returning to the guide released it. No player survived an exit.

## Extended viewing

**Passed — 60 uninterrupted minutes.** ABC West stayed full screen from 2:13 to 3:13 PM Pacific, crossing from *General Hospital* to *Eyewitness News 3PM*. The same process had one playing media track and one video surface at every checkpoint. No stalls or reconnects occurred. Across the full tune the player reported one open, 727 buffer samples averaging 17.28 seconds ahead (minimum 7.73), and a longest completed read of 12.01 seconds. Back to the guide kept the stream. Exiting released the player and left zero playing audio tracks and video surfaces.

| Minute | Played (s) | Ahead (s) | App PSS (MiB) |
| ---: | ---: | ---: | ---: |
| 0 | 7.0 | 17.0 | 290.3 |
| 5 | 307.0 | 16.8 | 303.8 |
| 10 | 607.0 | 16.7 | 298.1 |
| 15 | 907.1 | 17.4 | 259.6 |
| 20 | 1207.1 | 13.6 | 257.0 |
| 25 | 1507.1 | 20.7 | 246.9 |
| 30 | 1807.2 | 20.6 | 243.9 |
| 35 | 2107.2 | 22.1 | 241.8 |
| 40 | 2407.2 | 12.2 | 241.6 |
| 45 | 2707.3 | 20.4 | 241.7 |
| 50 | 3007.3 | 15.9 | 241.2 |
| 55 | 3307.4 | 21.0 | 267.2 |
| 60 | 3607.4 | 21.6 | 262.8 |

## Controlled feed

Used a temporary six-channel Xtream playlist through ADB reverse. Served synthetic H.264 video and AAC audio in MPEG-TS at 800 kb/s with four seconds of initial data, then real-time pacing. Counted media GETs independently of account, lineup and guide calls. Recorded server-side opens and closes using only time, synthetic channel number, fault type and active count. The installed APK was unchanged.

| Check | Result |
| --- | --- |
| Five bursts of four Channel + or − presses | Passed. Four selections took 2.28–2.54 seconds from first to last. Only the last played. All 20 handoffs closed the prior request before opening the next, with at least 21 ms between them. One audio track and video surface at each check. |
| Truncated read | Passed. Sent ten seconds of video with a longer advertised length. Buffered video played for another 7.03 seconds after the read failed. Recovery used the same channel and played 66 ms after retry began. |
| Unexpected clean end | Passed. Played through the supplied ten seconds. Same-channel playback resumed 68 ms after retry began. |
| Stalled read | Passed. Stopped sending bytes and kept the socket open. The buffer drained, playback stalled 13.13 seconds and the read timed out at 20.00 seconds. Playback resumed 70 ms after retry began. |
| Temporary 503 while tuning | Passed. The next request succeeded. Playback began 3.001 seconds after the original tune, preserving its startup deadline. |
| Sustained 503 | Passed. One initial request plus five retries. Player waits were 0.5, 1, 2, 4 and 8 seconds. The sixth failure showed Channel unavailable. No further open during ten seconds of observation. |
| Retry reset | Passed. After one 503, played 38 seconds before the next interruption. The next wait was 0.5 seconds again. Unit tests cover the 30-second threshold. |
| RAM timeshift | Passed. Repeated the truncated read with timeshift on. Playback reached 9.94 seconds before recovery, then resumed 73 ms after retry began. |
| Cancel pending retries | Passed. During separate four-second waits, changed channels, returned from full screen to the preview-off guide, and exited Live TV from the preview-on guide. The old request never reopened. |
| HTTP 401, 403, missing channel (404) | Passed. One request per response, no retry. Channel unavailable appeared and the next working channel played. |
| Rejected login and expired subscription | Passed. Simulated auth rejection and authenticated but expired status separately. Both prompted checking credentials and subscription status. Active status allowed setup. |

The local server process stopped during preliminary runs. Excluded incomplete traces from overlap measurements. The complete burst and recovery run recorded 57 opens and 57 closes with peak concurrency one. The separate guide comparison recorded 11 opens and 11 closes, also peaking at one. Audio checks used Android's active audio tracks. They cannot identify brief stale content by ear.

## Cleanup

Removed the temporary playlist and port mapping. Rechecked preview on, 3-second delay, 50-second maximum and timeshift off. Restored the first playlist's Favorites with ABC East playing and verified the group checkmark. Exited to the Android TV launcher and restored the unset timing log level. The session recorded 114 distinct player initializations and 114 matching releases. Ten seconds after the final exit there was no new open, playing audio track or test app video surface. No provider-side connection counter was available.
