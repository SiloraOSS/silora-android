# 9D.1 · Google TV Streamer qualification

December 18, 2026 · Pacific time · [Test plan](Silora-Live-TV-Plan.md#9d1-google-tv-streamer-qualification) · [Phone pilot and build checks](Silora-IPTV-Milestone-3H.md)

## Results by qualification area

The nine areas below combine runs on the signed beta, the replacement builds and the explicitly identified isolated probes. See the individual results for build and device scope. The formal TV beta decision remains open.

| Area | Result and remaining coverage |
| --- | --- |
| Installation and upgrade | **Passed.** Fresh ARM32 install and in-place updates on Google TV. ARM64 upgrade with existing playlists on SHIELD. |
| Guide and remote | **Passed with ADB keys.** The two TVs returned to the correct row in both sweeps. **Failed label fit** on the Streamer's player at 115% text size. Physical remote feel and a layout review are pending. |
| Live playback | **Passed.** Smart startup, adaptive on and off, controls, stereo, surround selection, captions, tracks and diagnostics. Listening through the output hardware is pending. |
| Catch-up and recovery | **Passed** on controlled media and the first service. Recovery limits also passed in a separate probe. Second-provider replay and provider-side session counts are pending. |
| Timeshift | **Passed** Off and Memory, plus real storage on SHIELD. **Pending** on the Streamer for folder selection. Removable storage and full-length retention remain open. |
| Backup and restore | **Passed in isolated stores.** Two-device transfer, picker and simulated missing-picker paths. A device with no file chooser remains pending. |
| Multiview | **Passed short local checks** through four decoders. Review first audio-switch picture gaps and 60 fps variation. Forced decoder loss and MV5B remain open. |
| Extended viewing and recovery | **Passed as agreed** in two segments, 45 + 20 minutes. The fixture stopped between segments. The same beta passed the follow-up tunes. |
| Regular Silora | **Passed** movie and episode resume, pause, seek and return to live on both TVs with the final build. |

## Test conditions

Tested the beta from `c27aeab1f` and [local replacements](Silora-IPTV-Milestone-3H.md#builds) from `80f1ad26e` and `e6c0e1688` as optimized, signed universal builds of `org.silora.app.iptvtest` 1.2.0 (TV code 3). All support ARM32 and ARM64. The two phone-only fixes changed just the TV APK's embedded revision relative to their respective parents. The other 710 entries matched byte for byte after decompression. The audio and profile fixes affect both platforms. Results below identify the build used.

| Device | Initial state |
| --- | --- |
| Google TV Streamer | Android 14, API 34, Ethernet. Only 32-bit ARM advertised. The app ran as `armeabi-v7a` on the ARM instruction set. The device reported 3,962,200 KiB RAM, 1,411,556 KiB available, 512 MiB heap class, 15 GiB free of 24 GiB. Physical 3840 × 2160, effective 1920 × 1080, 320 dpi, system text 115%. HDMI audio policy included PCM, AC-3, E-AC-3 and DTS. Originally dreaming. Regular Silora 1.2.0 (33), code 860010419, already installed. No IPTV test package. |
| Bedroom SHIELD | Android 11, API 30, Ethernet, ARM64 process with ARM32 support, 1920 × 1080 at 320 dpi, 3.7 GiB free. Existing test app with two saved playlists, preview off and an explicit three-second startup delay. |

We used the dedicated Silo account and ADB remote key events. A started Android media track verifies audio activity. Only a listener can judge the sound. ADB event timings include command overhead. A physical remote and HDMI listening checks remain pending.

The local fixture had 520 channels, XMLTV and native listings, live MPEG-TS and byte-range archives. The default video was 960 × 540 at 24 fps with AAC, a nine-second burst, then about 3 Mb/s. The server tracked concurrent video requests separately from listings and artwork. Preloading was off. Faults and simultaneous Multiview sources were local. The two dedicated trials were available separately from the SHIELD's subscriptions with the owner's approval. Real playback was serialized per line. Early tests on separately authorized lines lacked a common timing trace, so overlap between lines is unknown. The final candidate used one real stream at a time across devices, in order from phone to SHIELD to Streamer, with release checks between them. Provider session counters were unavailable.

## Install and startup

- **Passed on the Streamer, fresh install.** The installed hash matched the beta. The first activity reported 2,074 ms, with 2,187 ms total ADB wait. The update prompt offered Later. Signed in and explicitly opted into Live TV, then added a local playlist through the normal UI. Smart, adaptive buffering at 22.5 s and 0.970×, Timeshift off, surround preference off and preloading off were the initial playback choices.
- **Passed on the SHIELD, upgrade.** The existing 1.2.0 code 3 APK had SHA-256 `c0484efad95cec26033151bbc7633d1fa5db7c1600057e554fa412c80282b6d8`. The beta update matched the signer and installed hash and preserved first-install time, profile, two playlists, the selected Favorite, channel numbers, preview off and the explicit startup delay. No preview started with that setting. Later was available on both launches.

## Guide comparison

**Passed on the beta.** With preview playing, selected the same local group, seven standard rows, logos and numbers enabled, genre strength 50% and darkness 20%. Sent 24 Down presses from row 1, then 24 Up. Repeated in the same group. Both TVs landed on 25 and returned to 1 in both passes. Each Down pass brought 22 new rows into view. Neither trace showed a waiting state during the sweeps. The fourth channel deliberately had no listings.

| Measurement | Streamer | SHIELD |
| --- | ---: | ---: |
| Initial observed wait including the empty channel | up to 563 ms | up to 197 ms |
| First / repeat Down, including separate input commands | 5.116 / 4.482 s | 18.592 / 17.819 s |
| First / repeat Up, same method | 4.717 / 4.376 s | 18.560 / 17.870 s |
| Background schedule requests, first / repeat Down | 17 / 0 | 21 / 0 |
| Captured frames checked for an empty third row | 582 | 1,885 |
| Entire third-row label or listing area blank | 0 frames | 0 frames |

The captures checked for loss of text in the channel and program areas. They cannot rule out every single-frame artifact. The command timings do not measure the frame rate or input latency of a physical remote.

## Live tuning and buffering

**Passed on the beta.** Alternated two channels with Down + OK and Up + OK in a single input command. Checked the resulting station, Android audio activity and advancing video presentation times after each start. The first frame can decode while Smart is holding playback. The playing measurement starts at the app's initial open. Each controlled tune opened exactly one media request.

| Ten completed tunes | Streamer | SHIELD |
| --- | ---: | ---: |
| Correct channel with motion and audio activity | 10/10 | 10/10 |
| Playing, median / slowest | 3,002 / 3,003 ms | 3,001 / 3,004 ms |
| First decoded frame, median / slowest | 297 / 390 ms | 156 / 172 ms |
| Median buffer at start | 11.291 s | 11.029 s |
| Stalls / retries / peak media requests | 0 / 0 / 1 | 0 / 0 / 1 |
| Larger source burst, playing / queued | 1.536 s / 20.309 s | 1.318 s / 19.157 s |

The shorter bursts reached Smart's three-second deadline. A 19-second burst on the Streamer and 18 seconds on the SHIELD crossed its 15-second queue threshold first. Three sets of four rapid alternating changes on the Streamer returned to station 1 with one request at a time. On the SHIELD, four Channel Up presses and four Channel Down presses ended on 5 and 1. Only the last tune in each burst reached playback.

On the Streamer, adaptive playback selected 0.970× at 32.048 s with a rolling mean of 12.100 s. It returned to 1.000× at 393.335 s when that mean reached 22.510 s. On the SHIELD it slowed at 32.056 s with 11.894 s mean. At 160.055 s the SHIELD had 15.751 s ahead. The Live and forward buttons remained disabled after about four seconds of automatic delay.

### Extended viewing on the Streamer

The controlled source rotated its 30-minute program at 9:30, 10:00 and 10:30 PM. The beta's player process stayed up across both observation windows. At each sample there was one media request, one active audio track and advancing frames. The table shows the last player telemetry sample at each collection time, so the position is approximate. Dropped-frame counters are cumulative within each tune. PSS is Android's proportional share of memory.

| Segment | Minutes | Position (s) | PSS (MiB) | Ahead (s) | Rolling average (s) | Dropped frames |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| First | 0 | 31.7 | 244.6 | 12.14 | 12.1 | 0 |
| First | 5 | 322.8 | 264.3 | 21.13 | 20.8 | 0 |
| First | 10 | 621.0 | 261.3 | 22.88 | 23.0 | 0 |
| First | 15 | 926.1 | 251.0 | 22.86 | 23.0 | 0 |
| First | 20 | 1226.1 | 250.1 | 22.98 | 23.0 | 0 |
| First | 25 | 1521.2 | 249.2 | 22.97 | 23.0 | 0 |
| First | 30 | 1821.2 | 249.6 | 22.96 | 23.0 | 0 |
| First | 35 | 2121.3 | 249.1 | 22.93 | 23.0 | 1 |
| First | 40 | 2421.3 | 249.2 | 22.92 | 23.0 | 2 |
| First | 45 | 2721.4 | 250.0 | 23.0 | 23.0 | 2 |
| Second | 0 | 138.4 | 249.2 | 15.51 | 15.0 | 0 |
| Second | 5 | 426.0 | 265.4 | 22.85 | 23.0 | 0 |
| Second | 10 | 726.1 | 250.1 | 22.83 | 23.0 | 1 |
| Second | 15 | 1026.1 | 254.5 | 22.95 | 23.0 | 2 |
| Second | 20 | 1326.1 | 252.4 | 22.93 | 23.0 | 2 |

**Passed as a split run by agreement.** Counted the first 45 minutes and another 20 minutes, totaling 65 observed minutes. The first samples were at 9:26–10:11 PM, the second at 10:17–10:37 PM. Each segment recorded zero stalls and reconnects and two dropped frames. The sampled reserve from minute 10 onward averaged 22.94 s and 22.90 s respectively. No steady PSS growth was visible. The second segment began after playback had already resumed. Automatic delay approached ten seconds, with the displayed rolling mean steady at 23 s.

**Fixture interruption between segments.** Both local servers and the first sampling process exited with status 143. The app stayed in the same process. After the reserve ran out it retried after 0.5, 1, 2, 4 and 8 seconds, then displayed Network I/O. The ADB tunnel was intact. Restarted the host feeds separately and changed channels away and back. Playback resumed at 10:15 PM, reaching playing in 3,002 ms. This was recovery by retuning after the source returned. There was no uninterrupted one-hour trial and no claim of automatic recovery after retry exhaustion. The four MV5B endurance runs remain open.

**Passed the ten-tune repeat on the same beta.** The Streamer's median and slowest player starts were again 3,002 and 3,003 ms. First frame median 281 ms and slowest 317 ms. Median queue 11.291 s. All ten had motion and one audio track, with ten new requests in total and no overlaps, stalls or retries. A short manual pause enabled forward and Live. Returning to live worked. Saved a local Favorite with long OK. Stay in the exit prompt kept the same station and request. Leave closed the request, audio track and surface.

## Final candidate

**Passed upgrade on both TVs.** The installed TV APK matched the [final candidate](Silora-IPTV-Milestone-3H.md#builds) on each, preserving the first-install time. On the Streamer Android classified the post-install launch as warm at 1,658 ms and an explicit cold launch at 860 ms. Later led to the existing profile choices. The selected group and first channel returned with preview, diagnostics, numbers and genre colors still enabled.

**Fixed profile-return regression.** On the bedroom SHIELD with Every Time selected, background the beta replacement `80f1ad26e` with Home, verify closure and reopen it via the launcher. Before any profile choice, the former viewer's channel briefly made a request again. The tested live requests lasted 12–192 ms. One received 3,465,216 bytes. A recording also reopened for 65 ms. A separate case during a sustained 503 cancelled its retry on Home, then briefly reopened on return. No playing event or persistent stream followed. The [same problem on phone](Silora-IPTV-Milestone-3H.md#returning-to-the-profile-picker) confirmed a shared lifecycle issue. With `e6c0e1688`, a guide preview, full-screen live, replay and 503 backoff all stayed closed through the update prompt and profile chooser. Same task and PID, no new requests or player starts.

**Passed on the Streamer after the full-screen comparison.** Home left zero active requests 82 ms after the key command returned. Relaunching took 243 ms and opened profile selection. Chose the test profile, returned to the guide and started the same local channel. Sleep left zero requests at the 566 ms check. Wake brought back profile selection. Both cases retained the same process with zero new player initializations, media requests, audio tracks or surfaces for at least ten seconds at the chooser.

**Passed two-profile isolation on the Streamer.** After removing the trials and the Multiview playlist, the two dedicated profiles shared the single remaining 520-channel local playlist. The first saved stations 1 and 15 as Favorites and watched 15. The second returned to station 5 in All Channels. Its Favorites showed station 1 alone and its visible recent channels began with 5, with no 15. Returning to the first profile restored station 15 in Favorites alongside 1. Playing 1 showed 15 in its recent channels. Every profile change closed the previous request before another was opened.

**Passed remote guide comparison.** Repeated on both TVs with a local input helper sending 24 key events per direction, 35 ms held and 125 ms between keys. Each device went 1 → 25 → 1 twice. Each sweep had zero waiting rows, with a continuous preview. Timings include starting the helper. The captures cover samples of these sweeps, including the first down and up pair. No frame lost the full third-row text area.

| Four batches on the final candidate | Streamer | Bedroom SHIELD |
| --- | ---: | ---: |
| Down, first / repeat | 7.954 / 6.561 s | 5.385 / 5.162 s |
| Up, first / repeat | 7.523 / 5.924 s | 5.232 / 5.059 s |
| Schedule requests on first / repeat Down | 22 / 0 | 0 / 0 |
| Frames sampled | 591 | 1,001 |

| Ten completed tunes on the final candidate | Streamer | Bedroom SHIELD |
| --- | ---: | ---: |
| Correct channel with moving video and audio activity | 10/10 | 10/10 |
| Playing, median / slowest | 3,002 / 3,004 ms | 3,001 / 3,002 ms |
| First frame, median / slowest | 301 / 345 ms | 152 / 192 ms |
| Median queue | 11.333 s | 11.093 s |
| New requests / peak concurrent | 10 / 1 | 10 / 1 |
| Stalls / retries | 0 / 0 | 0 / 0 |

**Passed burst, Favorite, Search and Recents.** On the final Streamer build, each of three sets of four rapid alternating changes ended on station 1 with a moving surface and one started track. Twelve requests, peak one. A 19 s burst crossed Smart's queue threshold and started in 434 ms with 15.957 s ahead. The SHIELD went up four channels, then down four, reaching 5 and 1. Streamer long OK offered Remove from Favorites on the saved channel. With preview enabled, Search found the intentionally empty station without a retune. Back restored station 1. Down from full-screen station 1 wrapped to 520. Holding Right for 780 ms returned to 1, and the recent list showed 520. Preview-only tunes had not populated that history.

**Passed additional guide checks with preview off.** The edited and original names both returned the single edited channel. Searching for its program matched the guide's title, station and 11:00–11:30 PM slot. Back restored the cell. Holding Left at Now moved to one earlier recording. Repeated Left stopped four hours back, the earliest recent half hour in the one-day window. The isolated 100-hour-old listing stayed hidden. Browsing and Search made no playback requests. The [SHIELD comparison](Silora-IPTV-Milestone-3H.md#regular-silora) includes the seven-day control. On the intermediate SHIELD build, six batches of 24 guide presses returned to the original row without a loading indicator. Rewind paged from 1 to 8 and Fast Forward back to 1. Holding OK on the playlist and refreshing both sources reported 520 channels and one guide update. The active preview kept playing.

**Observed on the Streamer at 115% text.** The Live label was clipped to “Li” in the control row on both live and replay. The button remained operable when enabled. No scaling override or device setting change was made. See the [deferred layout check](Silora-Live-TV-Plan.md#tv-player-labels-at-larger-system-text-sizes).

### Time to moving video

**Passed ten additional full-screen changes per TV on `e6c0e1688`.** With preview off, Smart startup and adaptive buffering on, alternated Channel Up and Channel Down on the same local nine-second burst feed. Each tune opened one new media request. Concurrency peaked at one per device. Every check found advancing video, one started audio track and no stalls or retries.

The previous tables measure the player's Playing event. Here the clock starts at the player's live initialization. For each change, paired the device wall and monotonic clocks and cross-checked against system date and uptime. The offsets varied by less than 1 ms per TV. Counted motion at the first of three consecutive SurfaceFlinger presentations with gaps of 16–85 ms, starting the search two seconds into Smart's three-second hold. This excludes the initial still frame. The results exclude remote transport and TV panel processing.

| Measurement | Streamer | Bedroom SHIELD |
| --- | ---: | ---: |
| First decoded frame, median / slowest | 334 / 430 ms | 178.5 / 233 ms |
| Playing, median / slowest | 3,002 / 3,003 ms | 3,001.5 / 3,003 ms |
| Sustained motion, median / slowest | 3,297.5 / 3,307.1 ms | 3,076.3 / 3,094.9 ms |
| Median queue at start | 11.349 s | 11.093 s |
| Dropped frames across ten samples | 17 | 13 |
| Time of each Nerd statistics sample | 14.72–16.39 s | 15.93–16.64 s |

The Streamer took about 221 ms longer at the median to show sustained motion. The drop counts cover startup and the first seconds of each tune. The table rounds presentation times to the nearest millisecond.

| Switch | Station | Streamer presentations (ms) | Dropped | SHIELD presentations (ms) | Dropped |
| ---: | ---: | --- | ---: | --- | ---: |
| 1 | 2 | 3,305 / 3,322 / 3,372 | 2 | 3,093 / 3,126 / 3,176 | 1 |
| 2 | 1 | 3,302 / 3,335 / 3,369 | 1 | 3,075 / 3,125 / 3,158 | 1 |
| 3 | 2 | 3,297 / 3,331 / 3,381 | 2 | 3,079 / 3,112 / 3,162 | 2 |
| 4 | 1 | 3,282 / 3,316 / 3,366 | 2 | 3,075 / 3,108 / 3,158 | 2 |
| 5 | 2 | 3,276 / 3,309 / 3,359 | 1 | 3,095 / 3,145 / 3,178 | 1 |
| 6 | 1 | 3,290 / 3,340 / 3,374 | 2 | 3,064 / 3,097 / 3,147 | 1 |
| 7 | 2 | 3,307 / 3,340 / 3,374 | 2 | 3,065 / 3,098 / 3,148 | 1 |
| 8 | 1 | 3,298 / 3,331 / 3,381 | 2 | 3,063 / 3,113 / 3,146 | 1 |
| 9 | 2 | 3,304 / 3,337 / 3,370 | 2 | 3,078 / 3,128 / 3,162 | 1 |
| 10 | 1 | 3,282 / 3,315 / 3,365 | 1 | 3,078 / 3,111 / 3,161 | 2 |

### Catch-up and fault recovery

**Passed on the Streamer, final signed app.** Start from beginning on the airing half-hour block took 500 ms to play. A paused skip moved 47.500 s → 77.500 s → 62.500 s with seek frames after 164 and 138 ms. Seeking another 200 s opened a new window, ready after 2 s. The first stall landed on the outgoing request, so it did not test recovery. Repeated after that connection had closed. The fixture held the incoming response open without delivering data. The read timed out at 10.002 s. The app reached ready at exactly 462.500 s after 13.326 s, still paused without a skip. Previous opened the completed half hour at 00:00 in 502 ms. Next returned to the airing show at 00:00 in 484 ms. Both preserved pause. Live returned to the broadcast in 3.002 s.

**Passed on live.** Dropping the live request let the reserve drain. The first retry after 500 ms restored motion in another 136 ms, about 13.08 s after the drop. Forced 503s on a new station. The fourth request had started as the guide exited. The final summary cancelled the pending four-second backoff. No new request, audio or surface remained over the next ten seconds. Peak one request throughout.

**Passed in a separate recovery test app.** A local-only build with its own package exercised real Media3 decoding on the Streamer and injected parser-error callbacks. While paused at 10 s the first manual reconnect targeted 10 s. Subsequent simulated failures produced 40 s and 70 s, then stopped. Another manual attempt stayed at 70 s. Injecting a timeout produced no content skip. The next explicit reconnect still delivered 70 s. Playback progressed to 72.190 s. Reusing an old callback after disposal did not reopen the stream. Six logical opens generated 24 serial HTTP requests including range checks. Peak one, zero after exit. Removed the probe. This demonstrates the recovery policy with controlled callbacks. The signed app test above supplies the real socket timeout.

### Backup and restore

**Passed with isolated test packages on both TVs.** No existing default backup or probe was present. The bedroom SHIELD generated a 1,226-byte encrypted backup from one synthetic playlist and two Favorites in custom order. Matched its hash on transfer. No personal provider or Silo login was copied. The Streamer probe placed the file in Downloads and launched a new process for each step. Damaged bytes and an incorrect password were rejected. Reading the preview left the destination empty.

The Streamer resolved Open document to Android's chooser. Selected the installed file manager for this invocation and chose only the transferred file. The picker returned a URI. Repeating and pressing Back returned none. In the simulated missing-picker path, the Downloads prompt defaulted to Cancel. Cancelling kept the destination empty. Continuing reached the password prompt. An incorrect entry showed the expected error. Back followed by a restart again found an empty store.

Using the default filename after restart, the isolated restore read the correct file and verified both Favorites, their order and an empty second profile. Another restart verified persistence. The probes used the production backup code with separate stores. Neither signed app's actual playlist collection was used as a restore target. Removed the newly created file and helper on each TV. The Streamer has an installed file chooser, so a completely pickerless TV remains a separate coverage gap.

### Timeshift and audio

**Passed Off on the Streamer.** With Timeshift off, starting from the beginning and requesting a prior half hour used provider replay. Entering Storage launched the TV framework's document stub and returned without a folder. Timeshift correctly remained Off. Android offered a single-file chooser, but only the stub handled Open document tree. **Pending on this device** for a real folder and removable storage.

**Passed on the bedroom SHIELD with Memory, `80f1ad26e`.** A station without archive access never offered Previous or Start from beginning. A 200 s backward seek clamped to the beginning of the roughly 33 s history. Position reached 5 ms in 53 ms. Live returned to the local edge in 243 ms. No retune. After one partial and one full minute on the short-show station, Previous and Next moved 59.738 s apart locally in 238 and 261 ms. On the final SHIELD build the post-burst sample showed 11.9 s ahead at 1.000×, one dropped frame and no stalls or reconnects. Statistics did not retune. A 503 on a new channel led to one 500 ms backoff and a frame at 648 ms, then normal playback at Smart's deadline.

The SHIELD's `80f1ad26e` build retained platform DD 5.1 passthrough on the AC-3-only source with adaptive off in live and replay. In the multitrack fixture the caption service became selectable once the transport advertised it. Enabled and read the generated CEA-608 cue, then turned it off. Switching from stereo to the six-channel AAC track caused a 100 ms stall. Selecting 426 × 240 and then Auto returned to 640 × 360. The video changes reopened streams sequentially.

**Passed on the Streamer with Memory.** Set preview off, adaptive off and Debug logging off, leaving Nerd statistics on. Enabled two-line and scrolling names. Removed the synthetic prefix and suffix, switched the playlist's past-days limit to one day and refreshed the guide. Six numbered rows showed the edited labels. The selected station's program times matched the refreshed feed. No playback request while browsing. The initial tune logged no Live trace. With the statistics panel open, six samples from 22.6 through 69.6 s of stored history showed 12.1–12.2 s ahead, 1.000×, no automatic slowdown, no dropped frames, no stalls and no retries. The source and Smart setting matched the earlier adaptive-on comparison. A 15 s rewind and Live used the original request.

**Passed the Streamer Memory checks on the final candidate.** With the whole preceding minute in memory, Previous moved from Story 64 to 63 and Next went to 64. The live HTTP request stayed open through both changes and the return to Live. On the station with no replay, Start from beginning and Previous were unavailable. A long backward seek clamped at 04:45 within the program with about 24 seconds of local history. Live and rewind kept one request. Each return to the preview-off guide left no active surface, audio track or media request.

**Passed internal storage on the SHIELD, final candidate.** Used a new folder and the 30-minute setting on the non-archive station. Paused across the 11 PM boundary. The player held 50.602 s ahead while the writer continued through three 32 MiB segments. Seeking to the earliest available point at 27:20 of the previous show read byte zero from disk after 121,896,960 bytes written. This exceeded the 96 MiB memory budget. A new frame appeared after 74 ms and ready at 75 ms, still paused. Resume restored motion and audio on the same request. The first writer closed at 133,824,512 bytes with 418 disk block reads.

Live took 3,000 ms on a new request. Changing channels took 3,002 ms. Peak one, no stalls or retries. Exiting emptied the folder. Restored Off and forgot the location, checked removal of the persisted and temporary permissions, then removed the disposable folder. External USB and full retention duration remain pending.

**Passed the Streamer track comparison.** The multitrack channel began on stereo. Track 2 selected AAC 5.1 with six-channel PCM output. Enabled captions, read a numbered CEA-608 cue on the image, then disabled them. Selecting 426 × 240 and switching back to Auto at 640 × 360 kept the same connection. After all switches the panel reported three stalls totaling 0.9 s, no dropped frames or retries. In the AC-3-only control, the final candidate used 5.1 passthrough on live and completed replay with adaptive buffering off. The initial archive fixture advertised 30 minutes while its file held 610 s. Four end-range reads returned zero bytes and the player showed unavailable. Remuxing enough footage for the declared duration fixed the fixture. The same half hour then played through both guide selection and Previous, one active request and one audio track.

### Crossing program boundaries

**Passed delayed archive detection after a mid-program tune on the Streamer.** On the final build, started partway through a 30-minute program. Memory held only its last two minutes. The provider fixture's initial answer 142 s before the end and its boundary answer just before the end both said the recording was unavailable. Previous Program was still disabled 56 s into the next show. The provider returned a positive flag at +59 s and the button was enabled at +60 s. The original live request remained open throughout these checks. Selecting Previous closed it and opened the correct recording at 00:00, including two serial range checks. Peak one. No retune or guide restart was needed to see the change.

**Passed on SHIELD, beta.** With Timeshift off, the first schedule check at the controlled boundary returned a positive flag. Previous became selectable and played from 00:00 in 295 ms. Paused skips moved 00:09.970 → 00:39.970 → 00:24.970. The injected read stall timed out in 10,001 ms. Recovery delivered 03:44.970 at 12,063 ms, preserving pause. On the subsequent build, forced 503 responses during a seek to 02:49.158 left Reconnect focused with no remaining request. Retrying during the outage made no automatic skip. After service returned, a second press produced the frame at exactly 02:49.158 in 2,309 ms, still paused.

**Passed two natural archive handoffs on SHIELD, beta.** With preloading off, Stories 62 → 63 → 64 opened 60.359 and 60.344 s apart at 00:00, with no stalls or retries on the first two. Both skip buttons worked on the third. Back restored the original listing and Back again followed Now. Searching for a deliberately empty station kept the original preview. It continued into three more programs during Search.

**Passed two natural archive handoffs on the Streamer, final build.** Opening a completed one-minute slot from the guide with preview off started Story 56. The next two recordings arrived automatically 60.53 and 60.80 s apart. All three had moving frames and one started audio track. Both skip actions remained available on Story 58. The three range-capable recordings used nine serial HTTP requests in total. Live opened the broadcast.

### Real providers

**Passed primary live and catch-up on the SHIELD, beta.** ABC East decoded its first frame in 1,793 ms. Smart released at 3,002 ms with 11.268 s queued. Adaptive reduced speed at 32.122 s with 11.378 s average and returned to normal at 299.544 s with 22.506 s average. The next 34 five-second samples averaged 23.489 s queued. Forward and Live remained disabled.

**Observed an archive publication delay.** Jimmy Kimmel Live! ended at 9:37 PM Pacific. Previous was disabled after the transition to Nightline. The player queried the schedule six times between +4.56 s and +350.88 s. The guide also showed no recording while the earlier news was playable. Separate metadata samples on the trial line still showed no archive flag after 16 min 51 s and a positive flag at 27 min 9 s. This bounds the change on that line. It does not establish when the recording became playable on the SHIELD. The [cache policy](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/ScheduleEntry.kt) allows one-minute rechecks for the first 15 minutes, then returns to ordinary refresh intervals. Keep real late publication on the watch list.

Restarting the airing show took 4,894 ms. While paused, skips went 00:07.912 → 00:37.912 → 00:22.912 with frames after 192 and 78 ms. Seeking to 03:42.912 opened a fresh window, ready after 9.621 s. Pause survived. A completed 35-minute program played after 3,759 ms. Previous went to the preceding two-hour show and Next came back in 3,062 and 2,780 ms respectively. Live returned after 2,525 ms with 17.968 s queued.

**Passed secondary live on SHIELD, beta.** On a UK news station the first frame took 1,911 ms and preview started at 3,001 ms with 15.438 s queued. Expanding to full screen kept the same request. One active stereo PCM track and moving video. Twelve samples averaged 50.576 s ahead with no stalls or retries. The second provider has no working archive service. Its replay checks remain pending.

**Passed primary replay on the final SHIELD candidate.** After the phone released the test slot, a cold launch returned to ABC East in combined Favorites with preview off. With the owner's fixed three-second buffer and adaptive off, the first frame took 1,745 ms. Playback began at 3,001 ms with 12.745 s queued. Back released the player. The previously missing Jimmy Kimmel Live! recording three slots back was now available. It opened at 00:00 in 3,064 ms with duration 01:01:03.076. Both skips and Previous and Next were available. The replay player used three range requests and closed before Live returned in 3,001 ms. Across the three sessions video advanced with one audio track and no reported stalls or retries. This later check establishes playback after publication. The exact publication time is unknown.

### Multiview

**Passed the short local layout and release checks on the Streamer.** The signed candidate used the repository's four-channel H.264 generator on a separate test playlist. Only local channels participated. Began on A (1080p30, AC-3 5.1), added B (720p60, AAC stereo), swapped positions and picked inset layout. Added C and D (both 720p30, AAC). The player used a large picture and two smaller ones, then a four-channel grid. There was no Add action with four pictures. Four MediaTek AVC decoders were present. No active decoder was taken back. Forced decoder reclamation and genuinely lower-memory TVs remain pending.

SurfaceFlinger presented these approximate rates while the selection was stationary. Each stage had a single started media audio track. The reported PSS samples include the entire app.

| Layout and sample | A / B / C / D (fps) | PSS (KiB) |
| --- | --- | ---: |
| Two, 5.25 s | 30 / 60 | 227,272 |
| Swapped and inset, 3.1 s | 30 / 60 | 231,657 |
| Three, 5.22 s | 30 / 59.36 / 30 | 249,245 |
| Four, 10.49 s | 30 / 52.75 / 30 / 30 | 269,045 |
| Four, repeat 14.1 s | 30 / 58.53 / 30 / 30 | 288,009 |

The four initial media requests stayed open through layout and sound changes. Back returned to A and closed B, C and D. Re-added B. Home closed both within 1.69 s of the command returning. Reopening to the profile picker took 278 ms and created no media request. A fresh pair released within 1.75 s of sleep. Both checks found zero audio and surfaces. Wake returned to profile selection with zero playback requests. The process ID stayed the same. Sampled PSS after sleep was 103,041 KiB. These checks do not count toward MV5B.

**Observed a short picture pause on the first sound switch.** With real-time input and no initial data burst, two runs with A on Dolby passthrough and B on AAC recorded maximum frame gaps of 933 and 950 ms on B. With adaptive enabled and Timeshift off, the corresponding maximum was 933 ms. With both feeds on AAC it was 917 ms. The largest gap during a four-way selection cycle was 567 ms. No retunes. Samples while switching showed either zero or one started track and settled on one.

Isolating each key press showed a 1,000 ms gap when first moving sound to the newly added B. The next five selections measured 283–350 ms on the picture gaining sound. Six switches on an already playing pair measured 317–383 ms.

**Follow-up with controlled startup data.** Used the same AAC pair with a locally paced 6 Mb/s TS source. With no initial burst, first selection into B had a 950 ms display gap. With 1.5 s of data supplied up front the gap was 250 ms. With 7 s supplied it was 350 ms. The next selections in those checks showed 317–350 ms. These are frame gaps, not measurements of audio latency. The result points to the secondary picture's initial reserve as a factor. Both pictures resumed without a reconnect. Consider the startup tradeoff during a later viewing review before adding any delay. Holding OK expanded B, closed A and kept B's request. Back returned to the correct guide row with zero requests. The three local generator sessions closed all 7, 3 and 10 of their requests, respectively.

### Regular Silora

**Passed on the final signed Streamer build.** Selected the dedicated library test profile and used Continue Watching. A movie and episode both resumed. While paused, forward and back produced 35:27 → 35:57 → 35:47 on the movie and 06:03 → 06:33 → 06:23 on the episode. Resuming restored one active audio track and advancing frames. Stop returned the session to idle and removed the app's surface and audio. No IPTV player initialized during these sessions.

Returning to the guide kept the library session idle. Opening the selected local channel produced exactly one player and request. The first frame decoded in 275 ms. Smart started in 3,002 ms with 11.333 s queued. Debug logging was enabled, Nerd statistics absent from the tools, and opening the tools left the request intact. This complements the earlier statistics-only check. The [bedroom SHIELD and phone results](Silora-IPTV-Milestone-3H.md#regular-silora) include the same workflow and phone library PiP.

### Provider checks on the final Streamer candidate

**Passed ABC East on the first trial.** The Streamer used the first trial after phone and SHIELD playback had ended. On ABC East, the first frame decoded in 1,757 ms. Smart started in 2,879 ms with 17.157 s queued. After 32.249 s the rolling mean was 19.699 s and playback slowed to 0.970×. Normal speed returned at 103.315 s with a rolling mean of 22.506 s. Forward and Live stayed disabled despite approximately 2.1 seconds of automatic delay. One media open with zero stalls or retries.

**Observed the normal-speed transition.** SurfaceFlinger video presentations averaged 57.99 fps over the five seconds ending one second before the switch and 60.00 fps over the five seconds beginning one second afterward. The largest presentation interval in the two seconds centered on the switch was 49.97 ms. The clock calibration shifted 8 ms across the capture. The initial setting was 0.970×. This does not test 0.950× or establish whether the switch is perceptible.

**Passed restart of an airing show.** Start from beginning on Live with Kelly and Mark released the live player and started the recording after 3,545 ms. The initial reported media duration was 53:05.182 while the program timeline showed one hour. An immediate motion probe after the first playing event was inconclusive. The next check showed advancing frames and one active track. Both skip buttons were enabled. While paused, 00:15.260 → 00:45.260 → 00:30.260 produced frames after 187 and 355 ms without new media requests. The scheduled duration and currently available content stayed distinct.

Seeking another 200 seconds required a network read. Four range requests and 14.798 s later, the new window was ready at 03:50.260 with pause preserved. The reported media duration had grown to 54:05.229. Resume returned moving video and one track. The completed previous program opened at its beginning in 3,207 ms. Next returned to the airing recording in 4,259 ms, now reporting 55:05.302. Live returned in 2,760 ms with 20.521 s queued. The outgoing player released before each replacement. No recorded stalls or retries. Back left zero started tracks and surfaces.

**Passed preview-off guide sweeps on the first trial.** Two rounds of 24 Down and 24 Up presses moved 1 → 25 → 1 both times. The batches took 1.838, 1.626, 1.746 and 1.722 s including 300 ms of settling time. No loading placeholders at the four stops. No playback started while browsing.

**Passed the 11:36 PM live boundary.** On ABC East the one-hour program gave way to the next 30-minute slot. Previous remained available at −16, +8, +75 and +138 s. Start from beginning for the new show was unavailable at +8 s and enabled by +75 s. Video advanced with one track through the change. One media open, no retries or stalls, 68 samples averaging 20.227 s ahead over the entire tune. Adaptive playback slowed at 32.048 s and returned to normal at 225.202 s. Back released the player, track and surface before the next trial.

**Passed second-provider live playback.** Selected station 2 in UK News with preview and Timeshift off. The first frame decoded in 1,997 ms and Smart started after 3,003 ms with 2.522 s queued. The source then delivered a burst. Thirteen samples averaged 35.957 s ahead, ranging from 33.239 to 38.284 s. Video advanced with one PCM track at the 17, 35, 52 and 65 s checks. The archive controls were disabled. Exiting closed the only player with one media open, zero retries, zero stalls and no remaining track or surface. No second-provider replay was attempted.

## Restoration and remaining checks

**Bedroom SHIELD restored.** The final local feed saw all 11 requests close, including the initial station. The SHIELD retained the updated IPTV app, its original two enabled playlists and regular Silora. Restored ABC East in combined Favorites, the three-second delay, standard rows, original sidebar state and preview, adaptive buffering, Timeshift and Nerd statistics off. Removed the synthetic playlist, disk folder and grant, test helpers, temporary diagnostics, backup and port mapping. The final check found no app media sessions, audio tracks, video surfaces or requests. The SHIELD was asleep again.

**Google TV Streamer restored.** Both trials were removed through playlist management. Signed out of the dedicated account and confirmed the sign-in screen. The regular playback service still had an idle session in state NONE with no started track, surface or media request. Removed the temporary test package that had been absent before the run. No test media session, probe, temporary backup, clock helper or test port mapping remained. Regular Silora's APK matched its initial SHA-256 `0f610fe3b30a1af15afe40825f0b259fb323d34b7bc723f5ba174b9c828cd0f3`. Direct screensaver control required root. The normal idle timer was shortened temporarily and restored to 600,000 ms. Verified the original Dreaming state and 1.15 font scale.

**Local feeds closed.** Before the host interruption, the Streamer server logged 28 closes for 29 requests and the SHIELD server logged 99 for 100. Both processes ended with their final request still open. The replacement servers recorded 134 of 134 and 76 of 76 closes, respectively. The additional 11 SHIELD timing requests closed as well. Each single-player server peaked at one request. Stopped the local servers after verifying zero outstanding test playback. These counts do not measure the providers' accounting.

**For the review.** Repeat the clipped label and folder-picker checks in [Observations](Silora-Live-TV-Plan.md#observations). Ask viewers to judge the first Multiview sound switch, audio sync, physical remote feel and any visible change on return to normal speed. Include a lower-powered box and Wi-Fi. Retain the original beta and local candidate as distinct builds. No rollout decision, public APK change or upstairs SHIELD activity was part of this run.
