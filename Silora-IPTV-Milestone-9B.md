# Live TV replay qualification on the bedroom SHIELD

December 14, 2026 · Android TV 11 · Pacific time · Dedicated test profile

**Early skip fixed and verified on December 14.** The [signed release retest](#december-14-fix-and-signed-release-retest) passed on the controlled feed and ABC East. 9B remains open for provider two's catch-up checks while that service is offline.

## Test setup

The installed ARM64 IPTV test release matched the signed 9A guide fix. SHA-256 `03a420e75084d4c8f6e16842b23ab84e3f3cb57cd7c7908665ed3f51f2bca89d`. The guide opened on ABC East in the first playlist's Favorites. Preview was on, playback delay 3 seconds, maximum buffer 50 seconds and local timeshift off. One TV, one playback session at a time. Used timing-only Live and Replay diagnostics.

**Passed — automated checks.** All 85 Live TV tests passed with JDK 21. These include archive eligibility, assigned guide data, adjacent programs, seek limits, growing ranges, retry limits and near-live behavior.

## Original failure on the 9A build

**Failed — early program change on a short reported duration.**

1. On ABC East, hold Left at Now and select the 10 AM *GMA3* replay. The guide schedules 60 minutes. The player first reported 58:59.787. The first frame appeared in 2.926 seconds. The program was identifiable after the opening ads.
2. Seek to 58:53.561. The shorter request started at the provider's 58th minute. Playback resumed in 11.681 seconds and reported an end at 59:00.060.
3. Pause at 59:04.330. The player still had 51.763 seconds buffered. Press the 15-second forward button once.
4. Expected 59:19.330 in *GMA3*, still paused. Instead the player opened the 11 AM *Tamron Hall* recording at 00:19.270, still paused. Back restored the original *GMA3* history cell.

**Passed — natural continuation on the same recording.** Reopened *GMA3*, sought to the last selectable point (58:59.786) and let it play. The player continued past 59:00, reported error 1003 at 60:00.073 and used its end-of-program recovery path. *Tamron Hall* started at 00:00 with its first frame in 3.239 seconds. Live returned to ABC East in 3.001 seconds.

**Cause.** In [NowPlayingBanner.kt](androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/screens/livetv/NowPlayingBanner.kt), `skip()` compared the target with the positive media duration and passed the difference to the next program. Here 3,559,330 minus 3,540,060 equals 19,270 ms. Natural completion uses a separate end-of-input path in [LiveChannelPlayer.kt](androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/screens/livetv/LiveChannelPlayer.kt).

**Alignment observations.** The first seconds of *Tamron Hall* still showed GMA footage, followed by the next show's opening. Treat the provider's recorded lead-in separately from the player's handoff. The 3:30 PM *ABC World News Tonight* entry lacked the replay arrow during the first visit. OK explained that the program was unavailable and kept the preview playing.

## Growing recording on ABC East

**Passed — restart and content check.** The 4 PM *Jeopardy!* guide entry matched the live picture. Start from beginning opened at 00:00 and reached active playback in 3.209 seconds. The opening title followed ads. The same contestant and clue seen on live TV around 4:16:51 were visible about 16:33–16:41 into the replay. This checks content identity. Broadcast and playback latency limit the precision of this comparison.

**Passed — paused skips and seek.** Paused at 00:20.893, rewound to 00:05.893 and moved forward three taps to 00:50.893. The rewind displayed a frame in 95 ms and the final forward move in 90 ms. No new media request or unpause occurred. After resuming, a seek to 16:23.647 reached 16:23.656 in 8.889 seconds. The 16:23 marker sat just over halfway across the scheduled 30-minute bar.

**Passed — recording growth and return to live.** After the seek, the first reported window ended at 18:00.537. Two range extensions succeeded. Playback reached 18:54.620 with 51.243 seconds buffered and no recorded stalls or retries. Pressing forward toward live released the replay player before opening the live player. ABC East resumed in 3.001 seconds.

**Passed for the sampled listing — NBC East.** Monday’s 4 PM *News 4 NY at 7* listed the expected local newscast. The live picture showed the News 4 New York studio. Restart opened at 00:00 and played in 3.103 seconds. After ads, the replay showed the Storm Team 4 segment at about 01:15. Sunday’s live schedule mismatch did not recur during this check. Its cause remains unverified.

## Controlled archive checks

Used a temporary local Xtream-compatible feed through an ADB reverse port with preview off. The guide used the channel schedules without XMLTV. The server counted media requests separately, including range reads. The test clock was Monday afternoon, around 4:25 PM.

| Case | Observed result |
| --- | --- |
| One-day retention, positive archive flag, Sunday 4:14–4:44 PM | **Passed.** The start had expired even though the end was still within one day. No replay arrow. OK explained unavailability and sent no media request. |
| Same retention and flag, Sunday 5:14–5:44 PM | **Passed.** The arrow appeared. OK started replay in 461 ms. Back released playback. |
| Recent completed program with no archive flag | **Passed.** No arrow. OK explained unavailability without requesting media. |
| Advertised replay returns HTTP 410 Gone | **Passed recovery.** Unavailable message at 3.100 seconds. Selecting Live started the same channel in 3.000 seconds. |
| Advertised replay returns HTTP 404 Not Found | **Passed recovery.** Unavailable message at 3.088 seconds. Back dismissed the controls, then Back restored the failed listing and released the player. Another recording played successfully. |

**Retry observation.** Each rejected replay made four requests in sequence, the first two almost together, then about one and two seconds later. Requests stopped after the error. LiveChannelPlayer installs its custom load-error policy only for live streams. Consider treating permanent archive responses as final on the first request to shorten the wait.

**Passed — preview-off search.** Filtered to the temporary playlist. “Edge” found only the in-window airing. “Archive” found the two flagged entries and excluded the unflagged one. Search reflects provider eligibility, so a listed recording can still fail when opened. “Short” found the two adjacent replays. Details for the first matched the guide’s channel and 4:12–4:13 PM slot and offered Play catch-up. Searching and opening details made no media requests.

## Independent reproduction and retest criteria

1. Serve two adjacent one-minute archive entries over HTTP with byte ranges. Use a 60-second MPEG-TS test pattern with an on-screen timer. Preserve audio and video timestamps, but move the program clock references in the final two seconds back 30 seconds. Give the second entry normal timestamps.
2. Open the first recording. Media3 reports 29.975 seconds. Play past this point, pause around 35.55 seconds and press forward once.
3. **Failed.** The player opened the second entry paused at 20.577 seconds. The on-screen timer read 20.600. The correct destination was 50.552 seconds in the first entry. This isolates the skip calculation from provider schedule and content differences.
4. **Control passed.** On uninterrupted playback the visible timer reached 50.767 seconds. Playback ended at 59.900 seconds and the second recording began at zero. The local server restarted between the completed download and the next request. No media transfer was interrupted.

### Regression checks

- For a completed program, keep forward skips inside its scheduled slot until the target crosses the scheduled end. Carry only the excess into the next program. Preserve pause state, the near-live guard and recovery when a recording actually ends early. Check the seek marker against known playable footage beyond the reported duration.
- Cover an underestimated duration, an exact boundary and a skip spanning two programs. Repeat the synthetic check and a full-length provider replay on a signed release. For example, a paused skip to 50.552 must stay in the first minute and another 15 seconds must advance to 5.552 in the next minute. Repeat natural continuation and the growing recording check.
- **Blocked.** Repeat the provider checks on the second playlist when catch-up returns. If a live listing differs from the broadcast, compare its replay with the sampled live content before assigning a cause.

### Original run cleanup

The controlled server logged 26 media requests including range reads and rejected requests, with at most one active and all closed. For the real provider, player diagnostics showed sequential releases and opens. Provider-side connection counts were unavailable. Removed the temporary playlist and ADB reverse port. Restored preview, confirmed the original buffer and timeshift settings, and reopened ABC East in the first playlist’s Favorites. Exited Live TV and verified no new player, media request, active media audio or video surface after ten seconds. Cleared both timing log overrides.

## December 14 fix and signed release retest

**Change.** Forward skips now compare the target on the original program clock with the scheduled end. Only the remainder passes to the existing adjacent-program lookup. For a completed, seekable MPEG-TS recording whose estimated end falls short of the schedule, the extractor retains the seek map and lets the player determine the final duration at end of input. Buffered video can extend the selectable range beyond the estimate. The scheduled duration alone does not prove the footage exists. The change leaves the live transport, range-extension policy, natural completion and near-live guard intact.

**Build.** The bedroom SHIELD's installed ARM64 IPTV test APK matched the new minified release, SHA-256 `a5c6bec858e014892b1c37e23b50e9fc9b38e8110032e527d7e2ce70db738d80`, with the same test signing certificate. The debug build and all 1,553 Android TV unit tests passed, including 88 Live TV tests. A regular Silo movie resumed on the dedicated test profile with advancing frames and audio. Back released both.

**Passed — controlled paused replay.** Recreated the one-minute test with the same 29.975-second estimate. The second file contained 62 seconds to exercise a normal fixed seek map. Paused at 7.023 seconds. The marker reached 37.023 seconds and displayed a frame in 92 ms. Forward moved to 52.023 in the first program in 81 ms. Neither seek made another request. The next press opened the second program at 7.023 seconds, still paused. The visible timecodes were 36.967, 51.967 and 6.967.

**Passed — controlled natural handoff.** Let the same first recording run without input. It ended at 60.050 seconds with zero stalls. The next recording displayed its first frame at 00:00 in 304 ms. While playing, forward and rewind both displayed frames in under 100 ms. All 13 controlled media requests closed, with at most one active. Removed the temporary playlist and reverse port and restored preview before returning to ABC East.

**Passed — original ABC East failure.** The 10 AM *GMA3* recording still reported 58:59.787 on open. Sought to 58:59.786. The player resumed in 12.185 seconds and the seek range grew with the buffer. Paused at 59:13.831. Three successive forward skips landed on 59:28.831, 59:43.831 and 59:58.831 in *GMA3*, each in 300 ms or less with no new request. The fourth press opened *Tamron Hall* at 00:13.831. The frame appeared in 6.575 seconds. Playback remained paused across all four presses. Back restored the 10 AM history cell.

**Passed — natural handoff on ABC East.** Reopened *GMA3*, sought to 58:59.786 and let it run. Playback ended normally at 60:00.509 with zero stalls. The previous error 1003 did not recur. The next show displayed its first frame at zero in 3.250 seconds. Selecting Live returned to ABC East in 3.000 seconds.

**Passed — growing recording and near-live return.** Started the current *Wheel of Fortune* from the beginning. Playback began in 3.166 seconds. A network seek to 21:28.580 landed at 21:28.608 in 8.499 seconds. That response initially ended at 22:56.033. A range extension succeeded and playback reached 23:04.455 with 50.648 seconds buffered and zero stalls. Forward skips into the last minute released replay before tuning live in 3.001 seconds.

**Restoration and limits.** Restored the first playlist’s Favorites on ABC East, preview on, 3-second playback delay, maximum buffer 50 seconds and local timeshift off. A full-screen round trip kept the live stream. After exiting, the ten-second check found no new player or stream, media audio or video surface. Cleared the two timing overrides and returned the TV to Home. Real-provider sequencing was checked on the client. The controlled feed supplied server-side counts. The signed fix remains installed. Provider two’s catch-up tests still await service restoration.
