# Live TV phone pilot · 3H.1 through 3H.5

December 18, 2026 · Pacific time · [Pilot plan](Silora-Live-TV-Plan.md#3h-phone-pilot) · [Google TV Streamer and bedroom SHIELD](Silora-IPTV-Milestone-9D.1.md)

## Results at a glance

| Area | Automated and emulator results | Still to check |
| --- | --- | --- |
| 3H.1 · Compatibility | Fresh installs, upgrades, phone, tablet and foldable layouts passed. A 2 GiB Android 17 emulator repeatedly killed foreground apps. | Physical handset, particularly one with limited RAM. |
| 3H.2 · Playback | Live, memory Timeshift, archive seeking and two consecutive provider handoffs passed. Fixed stale recording eligibility and missing AC-3 playback. | Audible output and provider-side session counts. Second-provider archive service remains offline. |
| 3H.3 · Interruptions | PiP, screen transitions, calls, audio focus and emulated network changes exercised. Fixed playback after secure unlock. A local server held a stale socket after a network change. | Real mobile network, listening, Bluetooth, calls, battery use and heat. |
| 3H.4 · Isolation | Two profiles and simulated accounts passed. Fixed a brief media reopen while returning to the profile picker on phone and TV. | Include backgrounding and returning with multiple profiles in the pilot. |
| 3H.5 · Regression | All 8,474 repository tests and 48 additional probes passed. Both clients passed the build, lint and supply-chain checks. Regular movie and episode playback passed on the phone emulator and both TVs. | Feedback and rollout decisions are separate. |

## Builds

All candidates below use the existing local test key and the application ID `org.silora.app.iptvtest`. The optimized universal APKs report 1.2.0, version code 2 for `Silora-Mobile-IPTVtest.apk` and 3 for `Silora-TV-IPTVtest.apk`. Use the revision or SHA-256 to identify a build. The version text alone is insufficient.

| Revision | Platform | APK SHA-256 |
| --- | --- | --- |
| `c27aeab1f` baseline | Phone | `9a57c649f870340f70f9fa7843e0d0aba87024ca325d097a1c965899ebdaed1a` |
| `c27aeab1f` baseline | TV | `d113f66cc8303b8cb1df02b581810c947e18c062c15d0a427864524ff7332a43` |
| `7a7bea564` archive fix | Phone | `9bd5397b8fafdc2980ba15becdc74b2fdebf8f27a384d9d9632c67f20458926a` |
| `7a7bea564` archive fix | TV | `ec7ebc087a7f2324e3621442be288395adcd0ef8112bd664df046202b3953b23` |
| `80f1ad26e` audio fix | Phone | `00b0af50c870e22783666f94dd135aec4154a63980e57eb1d1d295a1c63cea09` |
| `80f1ad26e` audio fix | TV | `341da154960afea9a3f1decb668a23bad4c9fc0b1b47fcbcadb1b85da498d833` |
| `faff8a189` unlock fix | Phone | `13b592c9c6fb8dd834aa5af397c282960b8978078d423bd16c788f3aa41f9901` |
| `faff8a189` unlock fix | TV | `0f799675e50eac9d48da74b0372895674467444b2d9ef5e2a7699e1da64f4289` |
| `e6c0e1688` profile fix | Phone | `71c9e4112cee69690e8c2d051b1b1490df70d7de2ce4acfdf2eae28a83e64faa` |
| `e6c0e1688` profile fix | TV | `c81a206ea2f3ca29cdc453e366d0543e0112bc8aa9b9efd7bb4b4711df5d1380` |

The test certificate's SHA-256 is `a06576ffa52dfe4d54f340f17c67527c43bd50d636ae8aa1857e209418e0ffeb`. Checked the APK signature, package, native code and embedded Git revision. Builds and private test fixtures stay outside Git.

**Passed.** Both final APKs contain revision `e6c0e1688ce08ec64263371b19416ecd7dd57b97`, have the same v2 test signature identity and include armeabi-v7a, arm64-v8a, x86 and x86_64. Both passed the 16 KiB ZIP alignment check. The declared minimum API is 24 and target is 36.

Normal navigation used a dedicated Silo account on a running server. The TV comparison used the SHIELD's configured providers. Separate provider trials were authorized for the other devices. Each real test line was limited to one playback at a time, counting preview. Early runs used separately authorized lines without a common timing trace, so overlap between those lines cannot be excluded. For the final candidate, phone, SHIELD and Streamer real playback ran in that order with release checks between devices. Concurrent local players, injected faults and rapid changes used synthetic feeds. Server counts refer to those fixtures unless explicitly labeled. A started media audio track demonstrates playback activity. Listening and physical phone checks are separate.

## 3H.1 · Compatibility and upgrades

| Environment | Check and result |
| --- | --- |
| Small Phone, Android 10 API 29, 720 × 1280 at 320 dpi | **Passed.** Fresh install of the baseline matched the signed hash. Chose Later at the update prompt. Live TV appeared in the profile menu only after opt-in. Added 3,200- and 32-channel synthetic playlists. A manual EPG update made a new guide request and advanced its timestamp. Setup and guide browsing opened no media. Rotated with Search and the keyboard open. Back dismissed the keyboard, preserved the query and restored the group. Long names, missing listings and replay indicators remained distinct. |
| Android 16 API 36, 4 KiB pages, 1080 × 2400 at 420 dpi | **Passed.** Fresh `80f1ad26e` install on a separate phone emulator. Android reported 2,532,072 KiB of RAM. Cold launch took 1,589 ms. Signed in and added 3,200 channels. Saved a Favorite, tuned live, opened the previous recording, paused, resumed and returned to live. Peak one request, zero on exit. App PSS was 143,607 KiB during live playback. The `faff8a189` upgrade kept the playlist. |
| Pixel 7 emulator, Android 17 prerelease API 37, 16 KiB pages, 1080 × 2400 at 420 dpi | **Passed on the 6 GiB run.** Upgraded in place from `fb5ce85b9` (SHA-256 `c85f532f58f516a26591e858f78167c1170779dee46478d9009b93212137e4a1`) to the baseline. Sign-in, playlist, Favorite, selected group, rows 6–16, adaptive off, Timeshift, diagnostics and numbers survived. The regular Silora debug package retained its original hash. Search reached channel 3,198. |
| Medium Tablet, API 37, 16 KiB pages, 2560 × 1600 at 320 dpi | **Passed.** The baseline retained row 10 across rotation and Search row 17 across rotation and return. |
| Foldable, API 37, 420 dpi, 1080 × 2092 closed and 2208 × 1840 open | **Passed.** The 3,200-channel group's scroll position survived the upgrade and both postures. Opening, closing and reopening the device during live playback switched between stacked and split layouts. Controls and guide tabs stayed reachable. One continuous request closed on Back. |

The tablet upgrade to `7a7bea564` retained row 10. Switching from landscape to portrait, entering full screen and rotating back to landscape used one stream and one started media track. Back returned to the split layout. Exiting released playback.

**Failed on a constrained emulator.** On the 2 GiB API 37 Play Store image, the initial prior-build attempt ended during setup. Repeating with `80f1ad26e` yielded three Android low-memory kills, including foreground exits at 184 and 177 MB RSS before playback. There were zero recorded crashes. Android Settings' low-memory exits rose from 9 to 16. The regular debug app also had a foreground low-memory kill. A 4 GiB control on the same image completed sign-in and playback at 113,558 KiB PSS. It retained the playlist on upgrade and played at 143,214 KiB PSS on `faff8a189`. Two background low-memory records at boot included one for the test app and one for Settings. No new kill occurred during use. This image cannot qualify a physical low-memory phone.

## 3H.2 · Live TV, catch-up and Timeshift

**Passed on local media with `80f1ad26e`.** A 15-second initial burst produced a first frame in 0.6 s. The large phone reported 0.970× at a 15.8 s rolling average. It reached 18.1 s with 2.9 s automatic delay. A larger burst brought it back to 1.000× at a 23.6 s average. With 3.3 s automatic delay and 0.0 s manual delay, Live and forward stayed inactive. Rewinding manually enabled both. With Timeshift off and no replay, seeking and restart stayed unavailable.

**Passed with memory Timeshift.** A non-archive channel had over three elapsed minutes. Dragging near the beginning clamped playback to 59.8 s of manual history. The adaptive offset stayed separate. Two rewinds and two returns to Live shared the original request, which delivered 121,679,616 bytes. A 93.65 s control transferred 38,598,656 bytes. Android storage counters for the app increased only 86,016 bytes across the reported periods. The phone passes memory capacity and no disk backend to playback. There was no evidence of rolling video writes. Three stalls totaling 1.8 s followed deliberate seeks. On a channel with catch-up, seeking beyond memory opened the eligible recording. Returning to Live restored the broadcast. Peak one media request and zero after exit.

**Passed on touch.** From Search, selecting a finished one-minute show displayed details without opening playback. Play recording requested archived minute 92 directly. Minutes 93 and 94 followed about 60 s apart. One audio track, serial range requests and no intervening live tune. Back restored the filtered Catch-up results, then the original group. On `faff8a189`, two 30 s skips while paused stayed in the same show, then advanced a show. Back 15 s kept playback paused. The first skip made no new request.

**Passed on the first trial.** The Pixel 7 opened live from a 232-channel group, restarted the airing program, selected a completed recording, paused and resumed, advanced to the next program and returned to Live. Activity went to zero while paused and after exit, including an idle check. Repeated on the audio and unlock builds. The second trial supplied live only.

**Passed on the final build.** The signed upgrade matched the expected hash on API 29 and both API 37 Pixel 7 emulators. Live, restarting an airing show, completed replay, pause and resume, Next and Live passed on the primary trial. Exited at 10:31 PM and confirmed no audio 11 s later. On the five-minute local recording, seeking across rotation preserved 01:35 when paused and progressed from 03:11 to 03:25 when playing.

The automated `GuideProgramTest` covered the exact 45 + 15 second boundary, one millisecond before the end, a paused 5.552 s overshoot and crossing two programs. `ReplayWindowTest` kept 59:04.330 + 15 seconds within an hour. `ReplayExtractorsTest` covered an underestimated duration with buffered footage still available. These logic checks supplement the signed player runs.

**Passed channel changes through the phone browser.** On API 37 at `7a7bea564`, opening a first-provider station from Search started AAC stereo. Back released audio. On API 29 at `80f1ad26e`, leaving library playback and opening the live-only source from All Favorites used one request, with a peak of one and none after exit. The channel-change path here was Back followed by selecting another channel. The phone player has no direct channel-switch command.

### Two natural provider transitions on the final build

**Passed on the 6 GiB API 37 Pixel 7 emulator.** Selected a finished 15-minute NBC East recording from the first provider's filtered Catch-up search results at 10:49 PM Pacific. With preloading off and no further input, the player finished two 15-minute programs and reached 00:18 in the third. Last sampled positions were 14:58 and 14:59. Each following title matched the expected show, displayed Tuning and started at zero. Neither required Reconnect.

| Handoff | Last frame to next first frame | Longest interval just after first frame | Old audio stopped to new audio started |
| --- | ---: | ---: | ---: |
| First to second | 4.087 s | 0.963 s | 4.827 s |
| Second to third | 5.888 s | 1.929 s | 6.640 s |

These are SurfaceFlinger presentations and Android audio events measured within each clock. Of 615 audio samples, 590 had one active media track and 25 had zero. None had two. The 25 PSS samples ranged from 209,003 to 236,900 KiB. Back at 11:19:37 PM returned to the same filtered results. No active audio or video surface 11 s later.

Two earlier attempts stopped at 02:03 and 06:59 when the emulator's networking process errored during another guest's shutdown and the host ended a command session. Only the isolated repeat counts as a complete run.

### Archive eligibility at a program boundary

**Failed on `c27aeab1f`.** On the compact phone, tune during a show, allow it to end and open Catch-up. The synthetic provider initially reported no recording 154 seconds before 9:36 PM. It enabled the archive at the boundary. The live title advanced, but Previous stayed disabled and the completed show was missing after 66 seconds. No second schedule request was issued. The targeted control using the shared guide observer requested the new flag and exposed the recording.

**Fixed in `7a7bea564`.** `PhoneChannelScreen` asks the tuned channel's schedule to recheck the latest ended show on the Catch-up tab. Visible live controls use `PhoneProgram`'s previous broadcast at the playhead, respecting adaptive delay and pause. Timeshift takes priority if it covers the program start. Existing retry intervals and native archive permissions still apply.

**Passed on the signed upgrade.** With the same schedule pattern on a new synthetic playlist, the first response 119 seconds before 9:44 PM lacked the flag. One recheck at +4 s supplied it. By +6 s Previous was enabled and the completed show was first in Catch-up. At +66 s there had been no further recheck. The live stream stayed open. Previous opened the correct recording. The server peaked at one media request and returned to zero on exit.

On `faff8a189`, a fresh lineup with an initial negative response 94 s before the boundary exposed the flag 12 s after the end. The API 37 guest was about 14 s behind the server. A recheck at +14.16 s enabled Previous and showed the correct 30-minute recording. In a separate fixture reset, a stale XMLTV index split the prior program. The phone retried after 60.4 s and allowed the matching recording, keeping Previous disabled across the gap without matching rights.

**Passed on API 29.** With one day of history only the three eligible recordings appeared. An unflagged program and one whose start had expired were both absent. For each of HTTP 410 and 404 on an advertised recording, four serial requests over about 3 s ended in Stream unavailable with Reconnect and Return to Live. No media request or audio remained. Return to Live worked after 410. After 404, Back restored the group and a new attempt played the recording once the fixture served it again.

### Audio without a platform Dolby decoder

**Failed on the baseline and `7a7bea564`.** On the second trial, an MS NOW stream had 1080p AVC and one AC-3 5.1 track. A bounded in-memory media sample confirmed the format after the player had exited. Neither emulator advertised a platform AC-3 or E-AC-3 decoder. With adaptive buffering off, all six samples over about 30 s had disabled Audio and no started track. Enabling adaptive buffering on that same channel produced DD 5.1 and one started track. An AAC stereo control played normally. The surround preference stayed off.

The compact emulator reproduced this on a generated 960 × 540 MPEG-TS stream with one AC-3 5.1 track. Live worked only with adaptive buffering on. Playing the previous five-minute show was silent with either setting. The adaptive renderer registered the packaged decoder. The normal Media3 builder omitted it.

**Fixed in `80f1ad26e`.** Standard Live TV playback can now use the available FFmpeg extension after platform decoding and passthrough. The change covers nonadaptive live playback, recordings, TV replay preparation and secondary Multiview tiles. The adaptive audio sink, preferred layout, buffering algorithm and regular library player are unchanged. The new shared regression test verifies platform-first renderer order.

**Passed on the signed upgrade.** The same compact emulator selected DD 5.1 and started one audio track in all four local cases, live and completed replay with adaptive buffering both on and off. A two-track AAC feed still selected stereo by default and switched to 5.1 on request.

On the real second trial, the same channel played with DD 5.1 selected and adaptive off. One adaptive-on retune showed Reconnecting. Reopening from the list succeeded. With two AAC tracks, a switch to 5.1 and back used one request. An initial caption fixture had in-band data only and no selectable service. After the fixture advertised the service, English CEA-608 displayed the generated cue and Off removed it.

## 3H.3 · Interruptions and network changes

| Scenario | Observed result |
| --- | --- |
| PiP during playback | **Passed on API 29.** Entered and expanded from channel view and full screen during both live and replay. Android reported a pinned task and audio activity. Each transition preserved the request and previous layout. PiP Close reduced the pinned task, media track and request counts from one to zero. |
| Manual pause or permission denied | **Passed.** Home while paused closed the live stream without pinning. Returning opened at the live edge and preserved pause. Denying PiP also suppressed pinning and released the stream. Restoring permission restored PiP. Screen off released live and paused replay. Wake resumed live and preserved the replay pause. |
| Wi-Fi → emulated LTE → Wi-Fi, live | **Passed on emulator.** Default network changed in about one second. The old media request closed before the next opened. Audio returned 13.4 s after Wi-Fi was disabled. Wi-Fi became default again after 6 s with no retune. |
| Same transitions during completed replay | **Passed on the client with a server caveat.** Media resumed with a byte-range request after 1.28 s. The server counted the previous connection for another 10.14 s. Repeating on `7a7bea564`, Android socket sampling showed one established connection, then zero, then one about 0.99 s later. The new request started at byte 6,529,984 after 1.20 s. The server counted the old handler for 9.663 s longer. Audio activity stayed at one. Returning to Wi-Fi took 5.2 s without a new request. The old server socket could affect a line limit. No real provider counter was measured. |
| Replay read timeout | **Passed.** A local 30-minute recording stopped sending bytes. Android closed the socket at 10.001 s. Playback recovered at byte 24,337,344 after another 2.004 s, matching the prior offset plus 17,807,360 delivered bytes. One audio track throughout sampling. Return to Live closed the recording first. |
| Exit while reconnecting | **Passed.** After a dropped live connection and one 503, left the channel at Reconnecting. No more requests, audio or retries for 19 s after service restoration. |
| Closing PiP during retry | **Passed on `e6c0e1688`.** Dropped a pinned live feed. The next request got 503 after 12.63 s. Closed PiP during backoff and restored service. No new request, audio or pinned task for 24 s. An explicit relaunch opened one request and Back closed it. |
| Incoming call on the foldable emulator | **Passed on `80f1ad26e`.** The emulated radio moved from idle to ringing to off-hook and back to idle. The live player's active audio count went 1 → 0 → 0 → 1, with no second media request. |
| A second audio app | **Passed on the same emulator.** A disposable foreground player requested transient focus for 8.5 seconds. Only its track was active at the three samples during the interruption. Silora resumed on release. With permanent focus loss, both tracks were in the started state at the first sample during handover. Only the second was active by the next sample. Silora stayed paused on release. Listening for audible overlap remains pending. |

### Secure unlock on the foldable

**Failed on `80f1ad26e`.** With a temporary PIN on the Android 17 foldable, turn the screen off, wake it and unlock while the Live TV channel view is open. Two live runs and a paused recording each closed the one request on screen off. All three remained blank, with Play disabled, after successful unlock. One live run was still closed after over 40 seconds. Leaving the channel and selecting it again recovered playback.

The activity started 657, 913 and 747 ms before the lock screen cleared. The system sent the unlock notification 43, 14 and 11 ms after that clearance, respectively. In all three cases System UI had a separate UID and the receiver missed the notification. Same-process tests had passed. Android documents the [privileged sender distinction](https://developer.android.com/develop/background-work/background-tasks/broadcasts) and restricts [user-present](https://developer.android.com/reference/android/content/Intent#ACTION_USER_PRESENT) and [screen state](https://developer.android.com/reference/android/content/Intent#ACTION_SCREEN_OFF) notifications to the system.

**Fixed in `faff8a189`.** The screen receiver accepts the three protected system notifications across UIDs. The unlock and lifecycle checks still apply. The only changed entry inside the TV APK was the embedded Git revision.

**Passed on the signed upgrade.** Securely locked and unlocked the foldable during playing live, manually paused live, playing replay and manually paused replay. Each screen-off closed the stream. Each unlock restored the right type of playback with its play or pause state. Peak one request, including serial archive range reads. A simulated call and transient focus loss preserved manual pause. Repeating on a playing recording resumed audio after transient loss. Permanent focus loss left it paused. A separate API 29 test repeated screen off after PiP expansion, live resume and paused replay recovery without a PIN.

## 3H.4 · Account and profile isolation

**Passed on the emulator.** Both local playlists reused numeric channel IDs. Applied a prefix and suffix edit and a one-day history limit to the smaller playlist only. Added channel 1 from each to Favorites. Moved one below channel 2. Combined Favorites retained separate titles and archive rights. The original name found its edited label. Assigning a replay-capable station's guide to a live-only channel changed the title. Playback stayed on the selected live-only stream, Previous and Start from beginning stayed unavailable, and Back closed the request.

**Passed with two Silo test profiles.** The first had six Recents and two Favorites. The second saw all 3,248 channels across four local playlists and the same edited names and guide assignment, with no Recents or Favorites. Channel 1 preceded 2 in that profile. Resetting the assignment and scrolling to row 9 left the first profile's counts, custom order (2 then 1) and position intact. The reset applied to both profiles.

**Passed in automated accounts.** `LiveTvStoreTest`, `LiveTvStoreIntegrationTest`, `EpgSourceStoreTest`, `LiveSearchTest`, `ProgramListingsTest` and `EpgPriorityTest` cover reused IDs, visibility, ordering, stale writes and native channel rights. The phone probes used two simulated accounts on one server, two profiles and two playlists. Favorites, order, Recents and positions were independent. Assignment, reset, display rules and a one-day versus seven-day history window were shared at the intended scope. The tests suspended a refresh during account switch, sign-out and server removal. Each transition cancelled work and rejected late schedule and Favorite writes. Signing out preserved the other account. Removing the server removed both accounts. A separate live-player test verified closure of the owned stream on each identity change.

### Returning to the profile picker

**Failed on the SHIELD with `80f1ad26e` and the API 36 phone with `faff8a189`.** Set profile selection to Every Time, use two profiles and deny PiP on phone. Leave live playback or a recording with Android Home. Confirm zero media requests, then relaunch the existing task from the launcher. The app should stay disconnected until the viewer chooses a profile. On the SHIELD the prior stream opened briefly. On the phone, the live player initialized for 32 ms without a video request. A recording initialized for 54 ms, enough for a 46 ms request and 3,417,088 transferred bytes. No evidence of video or sound reaching a different viewer.

**Fixed in `e6c0e1688`.** The player lifecycle could resume before navigation removed the old route. Both clients check the current profile-selection requirement before starting media. Disposal or another background transition cancels the wait. A retained route can proceed when the account permits it. This controls media starts. Schedule refresh and authentication retain their own rules.

**Passed on the signed phone upgrade.** Repeated on live and replay. Android reported hot launches in 125 and 132 ms with the original process. On each return the original stream had closed, and the player initialization count and server request count stayed unchanged through Later and Who's watching. Zero active media audio tracks.

**Passed controls on API 36.** With Automatic restored, two launches opened one live request each. One resumed playback and the other kept the manual pause. With Android's PiP permission allowed, Home and expansion used the original request and one audio track. Disabling the in-app Picture-in-Picture switch released the stream on Home. A subsequent launch reopened it once.

**Passed on the bedroom SHIELD.** The new TV build kept the same process and task through a return from preview, full-screen live, a five-minute recording and a four-second retry wait. All four produced zero additional media requests or player starts and no audio track or video surface before choosing a profile.

## 3H.5 · Automated and regular playback checks

### Supplemental phone and TV tests

**Passed 48 of 48 on `e6c0e1688` across 42 phone and 6 TV cases.** These disposable Android 15 Robolectric checks used the debug runtime and local HTTP handling. The network probes used stalled responses or injected callbacks. They establish request ownership and policy without claiming decoded frames or sound. They are separate from the checked-in suite. The original 29 passed on `80f1ad26e`. After adding the profile dependency, two temporary test modules initially lacked the tracker binding. Adding the production tracker to their test setup cleared all eight setup failures.

| Cases | What passed |
| --- | --- |
| 4 catalog and persistence | Account isolation, profile and playlist scope, search rights, cancelled refreshes, Smart versus fixed three seconds and saved adaptive off. |
| 4 player ownership | Switching profile, switching account on one server, signing out or removing that server disposed the live route and closed its only request. |
| 4 screen and lock | Playing and manually paused live and catch-up closed on screen off. They stayed closed while locked, responded once to duplicate unlock events and closed on disposal. |
| 5 retries | Live 403 stopped after one request. Live 503 recovered. A growing recording reopened at 35 s after four 503s. Exiting during live or replay retry prevented further requests for 30 simulated seconds. |
| 5 archive checks | One stale request per selected broadcast, no replay without the flag, no duplicate after reopening the tab, no new request with zero archive days or a confirmed recording. |
| 7 recovery limits | With play intent and with pause, manual Reconnect tried 31.201 s, then 61.201 s and 91.201 s before stopping. A new explicit retry could start another budget. Timeouts, changed failure reasons, program boundaries, near-live and exit prevented inappropriate skips. All 28 loopback requests closed in each run. |
| 6 unlock delivery | Lock, pause, second screen off, stopped owner, disposal and registration limited to the three protected notifications. |
| 7 phone and 6 TV profile returns | Pending choice on entry or return, cached TV preview, live, paused recording, disposal, second background transition, screen off and retained profile. Negative controls that omitted the flag reopened the recorded phone stream and cached TV preview. |

### Secure unlock and interruptions on the final build

**Passed on the upgraded foldable.** Repeated the four PIN cases on the 1080 × 2092 display. The 30-minute recording advanced from 6.352 s before lock to 17.035 s at the post-unlock sample. A paused recording measured 19.951 s before lock and 19.606 s afterward, a 345 ms difference. The app preserved pause. Live reopened once per unlock. Replay made sequential range requests. There was one stream at peak. The phone stayed paused through a second call and transient focus interruption. It resumed after the same interruptions while playing. The first permanent focus-loss sample showed two started tracks, the next only the other player, then none on release.

The host foldable emulator had exited with a socket error between the earlier four-case run and the final install. Restarted the same guest without clearing data, unlocked it, installed the matching APK and repeated the checks. One swipe on the inner display did not open the PIN pad. Switching to the cover display allowed PIN entry. After the tests, removed the disposable PIN and helper, restored the device posture and verified zero open requests and zero audio before shutdown.

### Repository checks

**Passed.** The initial debug suite had 8,473 tests. The audio renderer check brought the final count to 8,474, including 310 in Live TV packages and 27 in related Live TV storage, preference and settings suites. All six modules ran again with Gradle test caching disabled. There were no failures, errors or skips.

| Module | Tests on `e6c0e1688` |
| --- | ---: |
| android-shared | 2,960 |
| androidApp | 1,079 |
| androidTvApp | 1,585 |
| libass-bridge | 18 |
| shared | 2,799 |
| silora-updates | 33 |

Both `scripts/test-check-build-supply-chain.sh` and `scripts/check-build-supply-chain.sh` passed. No changes were made to verification policy or lint baselines. The optimized builds still emit the existing R8 warning for Compose's `SkipToLookaheadElement` constructor. That warning was present before the pilot fixes.

Both debug builds succeeded. Both release-vital lint tasks reported no new issues and filtered 131 errors per app through existing baselines. Debug lint reported zero unfiltered errors. Android shared had 923 warnings, phone 1,084 warnings and 8 hints, TV 1,098 warnings and 16 hints. Existing baselines filtered another 210, 212 and 206 errors respectively. An intermediate debug lint invocation during edits to the phone channel screen crashed in Compose's transition detector. Full reruns on the audio, unlock and profile revisions passed without suppression.

### Regular Silora

**Passed on the compact phone.** On the audio build a movie advanced while paused from 32:24 to 32:54 and an episode from 03:19 to 03:49. Each stayed paused until Play and entered and expanded PiP. Both the unlock and profile builds passed again. On the final run, the movie advanced from 34:28 to 34:58 and the episode from 05:11 to 05:41. One media audio track during playback and none after returning Home. Returning to a live channel opened one media request and one track. Both closed on exit.

**Passed on the bedroom SHIELD with the final candidate.** Resumed an episode and a movie from Continue Watching. While paused, Fast Forward and Rewind moved the episode 05:42 → 06:12 → 06:02 and the movie 35:04 → 35:34 → 35:24. Both had moving frames and one started audio track after resuming. Stop removed each surface and track. Zero IPTV player initializations during library playback. Returning to Live TV started one preview at 3,001 ms. The library session stayed idle. Exit released all playback.

**Passed the in-place TV regression.** The [TV comparison](Silora-IPTV-Milestone-9D.1.md#final-candidate) covers guide navigation, preview, ten tunes, rapid changes, Favorites, Search, catch-up and fault recovery by build. On the SHIELD, the original and edited versions of a synthetic channel name each returned the same single result. A one-day history showed only the eight recent half hours. A seven-day limit exposed a deliberately isolated December 14 listing. Back returned to Now. The same preview stayed open and exit left no app audio, surface or request ten seconds later. The personal playlists kept their existing rules.

## Coverage to carry forward

- **Physical phone pending.** Repeat live, replay, PiP, secure lock, calls, interruptions and manual pause with a real handset. Listen for missing, doubled or out-of-sync sound. Connect and disconnect Bluetooth headphones. Check layout and process survival on a device with limited RAM.
- **Network and power pending.** Repeat the handoffs on real Wi-Fi and cellular service. Check the provider's concurrent count and release times where available. Check battery and heat in normal use. A plugged-in emulator reporting a fixed 25 °C cannot answer either question.
- **Provider coverage pending.** The second service supplied live video but currently lacks catch-up. No claim about that provider's recording support or either provider's server-side release behavior.
- **Separate decisions.** Leave 3H.6 open for phone testers' feedback. The Android TV beta review and the four one-hour MV5B sessions have separate criteria.

## Cleanup

The controlled mobile feeds reached zero before shutdown. Removed the five disposable guests used for the layout and provider runs, their AVD data and the temporary SDK. The other Android 16 and foldable checks used isolated guests as well. The temporary screen lock, audio-focus helper, network, posture and PiP overrides were local to the test environments. Existing AVDs and the host's ordinary SDK were left alone. No uploads or distribution changes.
