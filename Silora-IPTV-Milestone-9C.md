# Live TV profile isolation and library playback

December 14, 2026 · Bedroom SHIELD · Android TV 11 · Pacific time

**Passed for the agreed scope.** Used two profiles under one dedicated Silo test account on the TV. Separate accounts, sign-out and server removal were exercised in automated tests only. No real account was signed out or removed.

## Setup

The installed signed ARM64 IPTV test release matched the local 9B APK at commit `cafd4e487`. SHA-256 `a5c6bec858e014892b1c37e23b50e9fc9b38e8110032e527d7e2ce70db738d80`. Preview started on, local timeshift off, playback delay 3 seconds and maximum buffer 50 seconds. The first profile opened on ABC East in the first playlist’s Favorites. The second profile initially opened global All Channels.

## Bedroom SHIELD

| Check | Observed result |
| --- | --- |
| Live TV to Home | The Home shortcut released the live player. Active media audio and video surfaces both dropped to zero before library playback. |
| Movie | Resumed *The Matrix*. Paused at 31:21 and advanced to 31:51 while paused. Video and audio resumed. After exit the details screen offered resume at 32:08. |
| Episode | Resumed *Dexter: Resurrection* S2E1 from Continue Watching. Paused at 03:03, rewound to 02:53 and resumed moving video with audio. After exit, active media audio and surfaces returned to zero. Both titles advanced the test profile’s viewing history. |
| Return to Live TV | One preview opened and reached playback in 3.001 seconds. Opening the profile menu preserved playback. Selecting Switch Profile released the player before the profile picker appeared. |
| Second profile | It tuned from the saved provider login without setup. Navigation Help appeared on first visit and was dismissed. Global Favorites was empty. |
| Shared playlist, separate preferences | Added a temporary local playlist on the second profile with preview off. Favorited Alpha and moved it below Bravo and Charlie in the test group. Played Alpha, then Bravo. Recents showed only Alpha while Bravo was playing. |
| Cold restart | Stopped the test app after releasing playback, relaunched and selected the second profile. The test group reopened in Bravo, Charlie, Alpha order. Alpha remained a favorite and appeared in Recents when Bravo played. Browsing with preview disabled opened no stream. |
| Long names | The focused long channel name scrolled in the standard row. With two-line names enabled, its first line stayed fixed while the second scrolled. |
| First profile again | The original playlist’s Favorites reopened on ABC East. The temporary playlist was shared, with empty Favorites and the original Alpha, Bravo, Charlie order. Global Favorites still contained only ABC East. The visible Recents row matched the original nine tiles in order and contained neither test channel. |

The local test server stopped between checks while no video request was active. On the first profile the temporary playlist offered Try Again. Restarting the server and choosing Try Again restored the group without a video request. The real playlists stayed available.

## Automated account and playback checks

JDK 21 ran 89 Live TV tests and 40 shared Android tests with zero failures or skips.

```sh
./gradlew --offline :androidTvApp:testDebugUnitTest --tests '*.livetv.*' \
  :android-shared:testDebugUnitTest --tests '*.RegistryPairingAuthPortTest' \
  --tests '*.PlaybackSessionLifecycleTest'
```

The new [LiveTvStoreTest](androidTvApp/src/androidUnitTest/kotlin/org/siloserver/silo/tv/ui/screens/livetv/LiveTvStoreTest.kt) case `signingOutOneSavedAccountPreservesTheOtherOnTheSameServer` creates two saved accounts using the Android registry and token manager. Both reuse the profile ID, provider login and channel ID. It verifies isolation on switch, rejects a stale write, signs out the second account and runs the file purge. The first account retains its playlist, favorites, recent channel and cached lineup. Removing the test server and purging clears the remaining playlist and cache and rejects a delayed write.

These checks exercise local account storage and transitions. Pairing a second real login and driving the TV sign-out screens remain untested.

## Connections and restoration

Eight live tunes completed, each with one media open and zero reported stalls. Client traces showed each release before the next tune. The local server counted three media opens, three closes and a peak of one active. Real-provider server counts were unavailable.

Removed the temporary playlist and ADB reverse port. Restored standard rows, preview on, both starting guide groups and the first profile on ABC East. The original provider logins stayed saved. Exited Live TV and checked again after ten seconds. No player reopened, no new media request appeared and active media audio and video surfaces were zero. Cleared timing diagnostics and left the SHIELD on Home.
