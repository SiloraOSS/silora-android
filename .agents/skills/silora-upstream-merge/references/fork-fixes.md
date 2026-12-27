# Silora fork preservation checklist

Updated December 27, 2026. This is the source/test map for active IDs in
[FORK_DIFFERENCES.md](../../../../FORK_DIFFERENCES.md), not a separate approval
list. Required behavior and status belong in that manifest. Recheck these
pointers against current code when integrating upstream; do not use an old
implementation or merge log to create a new product requirement.

For Kotlin paths below:

- Shared models/APIs: `shared/src/commonMain/kotlin/org/siloserver/silo/`.
- Android helpers: `android-shared/src/androidMain/kotlin/org/siloserver/silo/common/`.
- Phone UI: `androidApp/src/androidMain/kotlin/org/siloserver/silo/android/`.
- TV UI: `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/`.

## TV navigation sounds (`tv-navigation-sounds`)

Keep Compose’s built-in sounds for default focus moves. Use Android’s
direction effects in `TvNavigationSound.kt` for app-handled moves after
focus or the guide cursor changes. Keep the Interface & EPG preference
in `LiveTvExperiment`, with playback and preview muting scoped to the
Live TV views. On SHIELD, check four-way moves, blocked input, playback
shortcuts, and the preference on and off while video is active. Verify
idle guide navigation and the SHIELD’s own System Sounds setting too.

## Android 11 Bluetooth media queue (`android-11-bluetooth-media-queue`)

`SiloPlaybackService.kt` removes `COMMAND_GET_TIMELINE` from Media3's
notification controller on API 30. Media3 uses that connection's commands for
the platform media queue as well. Keep the timeline available to the app's
own controllers. After changing Media3, check that an Android 11 platform
controller sees an absent queue during playback and that system play/pause,
resume, and returning to details still work. Check for an AVRCP crash in
`com.android.bluetooth` during repeated playback exits on a SHIELD. Verify
queue publication on a device with a different Android version before
promoting the workaround beyond the IPTV test build.

## Diagnostics report destination (`diagnostics-server-default`)

`DiagnosticsSettingsStore.kt` shares the device default with the send-time
policy and the initial `DiagnosticsUiState` in `DiagnosticsPresentationModels.kt`.
Keep `ServerDestinationMigration` registered in `DiagnosticsModule.kt` so it
runs before phone or TV reads the diagnostics preferences. Keep the migration
marker stable so choosing **Silo Diagnostics** again survives later launches.
`DiagnosticsCoordinator.kt` uses cached context for offline Settings only when
it matches the selected destination. Verify the default, upgrade, restart, and
original report binding with `DiagnosticsSettingsStoreTest` and
`DiagnosticsCoordinatorTest`. If upstream changes destination storage or
profile eligibility, exercise a real legacy preference and a later explicit
choice under the new account key. A default destination or a migrated device
preference must not grant a child permission to upload. Preserve upstream
ownership, consent and offline identity checks along with the fork’s
destination match.

## HEVC level limits (`hevc-levels`)

Preserve **Ignore HEVC Level Limits** as an On/Off setting, enabled by default.
On omits HEVC level bounds in capability reports; Off reports the decoder's
levels. Other capability checks remain in force. This differs from Edrock's
numeric level picker and must not become a fixed 6.2 override.

Keep the integer key `player.hevc_level_override`: saved zero means Off,
positive legacy numeric levels mean On, and new writes use 0/1. Keep it
local-only and scoped to the profile. Follow `PlaybackSettingsKeys.kt`,
`PlayerSettingsStore.kt`, `AndroidPlayerSettingsStore.kt`,
`MediaCodecCapabilitiesProbe.kt`, and `IgnoreHevcLevelLimitsBinder.kt`, plus
both startup bindings and Playback → Advanced on phone and TV.
In the phone app, keep the Decoder section in the shared Advanced list in
`SettingsPages.kt`. Check both the phone screen and split pane. Confirm the
switch appears only in Advanced and retains its value after reopening.

The binder retains the last applied value and resubscribes after transient
`IOException`s with exponential delay capped at 30 seconds. Preserve that
recovery behavior from `6167211f7`, including later preference/profile changes.

Diagnostics always retain the hardware's reported HEVC levels, independent of
this switch. Keep the cached `rawProbe()` path used by
`MediaCodecCapabilitiesProbe.diagnosticsSnapshot()` separate from `probe()`'s
playback/download adjustment. Matt approved this subset of edrock `c8cfcfc538`
on November 16, 2026; it does not adopt the numeric override or picker.
`MediaCodecCapabilitiesProbeDiagnosticsTest` exercises the real probe and
Android diagnostic adapter across on/off/on changes, preserving other decoder
bounds and playback evidence after diagnostic reads.

## Night Mode (`night-mode`)

Preserve the default-off toggle, local per-server/profile preferences, player
and settings controls, and compressor/limiter tuning. Show inactive tuning
rows as disabled and skip them during TV focus navigation. Follow
`NightModeParameters.kt`, `AudioNormalizationController.kt`,
`AudioNormalizationEffect.kt`, player factory and service integration,
settings stores, and phone/TV Playback settings. Verify the TV player’s
Audio menu remains available for Night Mode on a single-track title.

The effect follows the audio session and channel count, releases its resources,
and falls back on devices without `DynamicsProcessing`. While enabled, it uses
decoded PCM and blocks passthrough, offload, and tunneling; turning it off
restores current output preferences. Preserve the source attribution and
`THIRD_PARTY_NOTICES.md`. Use the observed sink path for audio delay, with the
existing Night Mode PCM fallback before that path is available. Follow the
controller tests and signed-device checks in the
[Night Mode guide](../../../../docs/playback/night-mode.md#automated-validation).

## Shared Sports Guide (`sports-guide`)

Keep this entry until both apps provide equivalent local matching, privacy
and playback behavior. Verify the following after upstream changes.

- **Data boundary.** Keep the hosted address outside Git. For both apps,
  `android-shared/build.gradle.kts` reads `sports-origin.txt` from
  `SILORA_SIGNING_DIR` (default `../silora-signing`). Verify that
  `scripts/build-local-release.py` passes the resolved signing directory
  even in a separate checkout. Check explicit ports in `SportsMetadataTest`.
  `-PsiloraSportsOrigin` takes precedence. An empty override or missing
  configuration keeps discovery local. Keep requests independent of
  Silo, IPTV, account headers and viewing data. Only the IPTV test package
  may use the fixed loopback HTTP origin. Keep a date-only query and
  the `X-Silora-Sports` header for AEW and racing. In `SportsGuideState.kt` and
  `SportsMetadata.kt`, use the runtime package name on phone and TV.
  Send `3-iptvtest` only for `org.silora.app.iptvtest` and `3` for all
  other packages. If a readable response omits the v3 acknowledgment,
  retry the corresponding v2 format for 15 minutes to preserve AEW. Reject responses marked `X-Silora-Diagnostics: 1`
  outside the test package. Check `SportsMetadataTest` and the service's
  `diagnostics_test.go` with `SPORTS_DIAGNOSTICS` both on and off.
  Verify that the gateway forwards the existing header unchanged, that
  both variants get normal AEW coverage with diagnostics off, and that
  only the test variant gets samples with diagnostics on. Keep synthetic
  responses out of real day caches. Older clients retain their lineup. Keep redirects off
  and the API key outside Android. `SportsMetadataTest` covers partial
  and stale days, bad rows, empty responses and cancellation. Keep connection
  recovery for date GETs. Check that the two-minute poll refreshes after the
  service closes idle sockets. Browsing must not tune a stream or poll
  subscription usage.
- **Clocks in channel names.** In `SportsDiscovery`, `SportsMatcher` and
  `SportsFeedTime`, compare strict team labels with the start of their own
  matching EPG titles. Require three distinct scheduled games in one playlist
  and scan to agree on an offset. Discard mixed offsets. Keep explicit zones,
  guide conflicts, competing fixtures and date checks authoritative. Apply the
  offset only to an otherwise unambiguous scheduled team feed. In
  `SportsGuideState`, recheck the selected row and reuse only current clock
  evidence from `SportsSchedule`. Never infer the full slate from early results.
  Run `SportsMatcherTest`, `SportsDiscoveryTest`, `SportsCatalogTest` and
  `SportsScanTest`. Verify a ranked matchup with no EPG on its own channel
  appears in the first and final lists without a time warning. A learned
  offset must never remove an otherwise eligible channel from the full
  list. Check coverage starting 30 minutes before puck drop and make
  sure a second scheduled matchup still blocks ambiguous choices.
- **Starting soon.** In `SportsPresentation.kt`, keep timed events with
  scheduled or unknown status in **Starting soon** through 9:59 after the
  start. At 10:00 use **On the schedule**. Fresh live status and explicit
  delays, postponements, cancellations or finals take priority. Stop the
  early tune warning at the scheduled start. Check `SportsPreferencesTest`
  and `SportsScanTest` on both sides of the cutoff. In `SportsGuideState.kt`,
  wake the display at the cutoff without forcing a channel scan or score
  request. Verify the phone and TV guides and both Multiview pickers.
- **Live game omissions.** Keep the shared service's bulk score request and
  two-minute refresh. In `../silora-sports-service`, verify `guide.go` and
  `upstream.go` against `missing_scores_test.go`. A fresh bulk response can
  omit a game. Check up to six eligible individual records per date using
  only the schedule IDs. Require the original league, teams in order, start
  and ID. Ignore stale details and never infer a live game from kickoff alone.
  Keep these lookups off the Android clients.
- **Motorsports.** Keep the date and season in `RaceSession` separate
  from feed coverage in `SportsFeed`. Check `SportsRaceSessionTest` for
  local midnight, unconfirmed starts, testing days, numbered sessions,
  Fast Friday and sprint qualifying. A race has no opponents or team scores.
  Keep `SportsRaceNames.kt` and `SportsRacing.kt` shared by the shortlist,
  XMLTV, original slot and group scans. Run `SportsRacingTest` and
  `SportsCatalogTest` with legacy NASCAR names, an Xfinity-sponsored Cup
  race, F1 FP2, MotoGP Q1, overlapping IndyCar sessions, no service and
  a reused qualifying slot. Check local-to-scheduled selection, canceled
  events, midnight date changes and coverage conflicts at tune time.
  In `SportsPresentation.kt`, `SportsPrivacy.kt` and `SportsMotorPresentationTest`
  check the six series, session-first titles, aliases, hide-scores protection
  and per-feed coverage. In `TvSportsGuide`, `TvSportsDialogs`, `PhoneSportsCards`
  and both Multiview pickers, verify the helmet, grouped feeds, early warning,
  hidden channels and disabled choices. Keep Time TBD out of Live now and
  Starting soon. A changed coverage time must invalidate the pending choice.
- **Wrestling.** Keep AEW shows separate from team games and UFC or
  boxing cards. Check `SportsWrestling`, `SportsDiscovery`, `SportsReconcile`
  and `SportsGuideState` for matching and revalidation by title, episode
  and time. Run `SportsWrestlingTest` and `SportsCatalogTest` with and
  without a schedule. Keep Dynamite and Collision separate at the same
  start time. Exclude replays, generic slots and unrelated promotions.
  Verify Wrestling → AEW, search by show and promotion, and score-free
  rows in `TvSportsGuide`, `PhoneSportsCards` and both Multiview pickers.
  Check filtering and search in `SportsPreferencesTest`.
- **Channel matching.** Default existing and new profiles to Strict (0)
  in `SportsPreferences`. Check `SportsFuzzyDiscoveryTest` for allowlisted
  broadcasts, alternative wording (1), a single typo (2) and league-qualified
  truncation (3). Keep `SportsFuzzyMatcher` local, limited to unique scheduled
  team pairings with an exact opponent and corroborating time. Check
  `SportsDiscovery` and `SportsGuideState` for matching level changes during a
  scan, cache reuse and selection rechecks against effective guide rows
  (`SportsCatalogTest`). Preserve sorting and grouping in `SportsPresentation`
  and `SportsPreferencesTest`. Check Channel matching in `TvSportsDialogs`
  and `PhoneSportsPreferences`, including both Multiview pickers. Verify ≈
  and its accessibility description in the normal channel rows on TV and
  in `PhoneSportsCards`. Exact results stay unmarked at every level.
- **NCAA basketball.** In `SportsMatcher` and `SportsLocal`, treat “Women”
  and “Women’s” as team qualifiers only for `WNCAAB`. Keep them out of
  generic broadcast labels. Run `SportsMatcherTest`, `SportsDiscoveryTest`
  and `SportsFuzzyDiscoveryTest` with channel names and EPG listings alone
  and together. Check same-school men's fixtures, campus names, ambiguous
  listings and offline duplicates. In `../silora-sports-service/catalog.go`,
  `liveProgress` converts `Q1` and `Q2` to `1H` and `2H` only for `NCAAB`
  (4607). Check `progress_test.go` and `SportsPreferencesTest` for both
  halves, halftime and overtime with the game clock on and off. Preserve
  quarters for `WNCAAB` (5789) and the NBA.
- **Discovery.** `SportsCatalog` uses `XmlGuideIndex.scanTitles`, PM4 order,
  gap filling, assignments and cached provider rows. Share successful XML
  windows only inside one playlist scan. Match original names and
  playlist-scoped keys, display viewer labels. Align `SportsMatcher`,
  `SportsLocal`, `SportsFeedTime`, `SportsDiscovery` and `SportsReconcile`
  with their shortlisting rules. Check both sides of regional alternatives,
  campus and gender qualifiers, ranks, accents, superscripts and explicit
  competitions. Keep the ampersand and “and” equivalents in the shared
  name index. Exercise domestic and European aliases in both directions.
  Check short names against similarly named and reserve teams. Verify the
  late showing and campus controls in `SportsDiscoveryTest` and test
  the same aliases in `SportsPreferencesTest` search. Keep doubleheaders and scheduled legs distinct from
  repeated showings. Reject condensed coverage such as “Mini - A vs B”
  in `SportsMatcher` and local discovery, including without a schedule.
  Keep warmup, overtime, game-over and leading “Upcoming:” or “Ended:”
  notices from creating matches while retaining their guide slots.
  In `SportsLocal.localPair`, reject a written date occupying either side
  of a pairing, including when stripping the channel number would turn
  “20 Dec” into “Dec”. Run `SportsDiscoveryTest` on channel names, guide
  titles and descriptions. Keep the 49ers, 76ers and scheduled games
  with dates after the matchup.
  In `SportsMatcher`, keep explicit headings such as “MNF” and “Prime Feed”
  compatible with exact short names at Level 0. Headings alone cannot
  identify a game. Preserve the original channel text.
  Check `SportsDiscoveryTest` for notice rejection and `SportsCatalogTest`
  for a single Monday night fixture with both playlists’ feeds through
  selection before and after kickoff. Pass `SportsMetadata.confirmedLiveGames`
  through `SportsGuideState`, `SportsDiscovery` and `SportsMatcher` for
  initial matches, full scans, cached results and tune validation. Keep
  verified team feeds when a fresh live status outlasts a listing, even
  after local midnight. Recheck final, stale and unavailable status.
  In `SportsCatalog`, use `EpgRow.primaryProviderProgram` only for the
  matching numbered NFL slot. Without live confirmation, restore coverage
  through contiguous same-slot offline or same-game overtime notices only
  until the original XMLTV end. Preserve assigned sources, ordinary EPG
  rows and replay exclusions. See `SportsCatalogTest` and `SportsDiscoveryTest`.
  For coverage starting more than 15 minutes early, require a dedicated
  event slot, exact zoned kickoff and the same two opponents in the
  guide title. Check stale dates,
  overlapping and expired slots in `SportsMatcherTest`. Replay the full
  XMLTV schedule through discovery and tune validation in `SportsCatalogTest`.
  In `SportsFight` resolve segment evidence per station,
  including replay loops, changes of opponent and midnight rollover.
  In `SportsFightTest` separate plain UFC slot runs within one playlist
  and trailing separators from isolated offline cards and named segments.
  Keep UFC Freedom, Fight Night and regular UFC numbers separate even
  when station labels repeat the promotion before the full title.
- **UI style.** In `TvSportsGuide` and `TvSportsDialogs`, check the active
  palette on event rows, the channel picker, options, favorites, filters
  and bout lists. Keep `SportsButton` and focusable bout rows on
  `TvNavigationSurface` (see `ui-style`). Check a selected option, an
  enabled filter and a favorite after focus moves. Event titles, scores,
  badges and channel details should stay legible on light and dark fills.
  Unavailable Multiview feeds must stay focusable without allowing tuning.
  Use `TvMarqueeField(navigationStyle = true)` for the Sports Guide and
  Live TV Search fields. Keep OK to open the keyboard. In
  `PhoneSportsCards`, check live status contrast in the list and details.
  Compare Amber with Default and Silo. Run `TvSportsPreferencesTest`,
  `TvMultiviewSportsTest`, `PhoneSportsGuideTest` and `PhoneMultiviewSportsTest`.
- **Channel choices.** In `SportsChannelOrder`, rank already matched feeds
  across playlists by matching league event, other event, team, national,
  regional sports and local affiliate. Preserve ties and classify from
  original names and each playlist's own groups. In `SportsPreferencesTest`
  verify NFL slots ahead of DAZN for the same game, even when DAZN appears
  first or an NFL slot credits DAZN. Check group-only slot numbers, conflicting
  leagues, team and network names, and playlist grouping. Keep matching,
  fuzzy markers and tune validation independent of ranking.
  Keep the per-profile Local affiliates setting
  in `SportsPreferences`. Check `SportsPresentation` counts, playlist
  filters and Only events with channels in all three modes. Collapsed
  groups mixed results and shows local-only feeds directly. Show at end
  lists them individually. Hide also excludes them from tune validation.
  Exercise `SportsPreferencesTest`, `TvMultiviewSportsTest` and the shared
  rows in both regular pickers and Multiview Add and Replace. Expanding
  the group must never select a stream or bypass an unavailable state.
- **Channel sorting.** Keep Default across playlists. When two or more
  playlists have visible matches, expose Sort in `TvSportsDialogs` and
  `PhoneSportsCards`. Save `SportsChannelSort` per profile. In By playlist
  use the configured order and apply the same ranking and affiliate rules
  inside each section. Key headings by playlist ID. Preserve the main
  playlist filter. Keep collapse state local to the event. Use the
  playlist's group name in channel rows and protect scores in that text.
  Drop a generic match reason if space is tight on mobile. Keep timing
  warnings, broadcast segments and Multiview restrictions visible.
  Test overlapping IDs, late matches, focus, profile isolation and locked
  choices in `SportsPreferencesTest`, `TvMultiviewSportsTest` and
  `PhoneMultiviewSportsTest`.
- **TV guide return.** Keep the rechecked feed in `TvLiveScreen.playSelection`.
  Use `tuneInProviderGroup` when the feed is outside the current provider
  group or the viewer started in All Channels or Favorites. Back from the
  player returns to the same event, then to the feed in the regular guide.
  Run the `sportsGuideGroup` cases in `LiveTvCacheReturnTest` and check
  `sportsGuideOpensOnlyTheChosenFeedAndReturnsToTheSameEvent`.
- **Session.** Keep the Sports Guide filters, calendar and last complete
  matches in the current Live TV visit. In `TvLiveScreen` close details on
  Back. Key `LiveSportsVisit` by `LiveTvStore.sportsVisitKey` within the
  navigation entry. Across Settings and Playlists keep just the filters
  and date pages in `SportsGuideState.Session`. Recheck the rebuilt lineup
  and clear any unavailable playlist filter.
  In `PhoneLiveRoute` let `PhoneBrowse` reopen its `PhoneSportsVisit`.
  Keep the Multiview Add and Replace filters separate from the main guide.
  Check `MultiviewControls` and `PhoneMultiview`. In `LiveTvCacheReturnTest`
  and `PhoneSportsGuideTest` check the NFL filter through playback and the
  regular guide. Check defaults in a new session and leave the existing
  profile preferences intact.
- **Playlist and EPG refresh.** In `SportsGuideState.observe`, request a
  check per enabled playlist on entry, resume and Refresh in the guide and
  Multiview Live events. Keep this independent of score polls and matching.
  Run shared `PlaylistGuide.observeSportsChecks` alongside the regular
  checks in TV `PlaylistGuide.LoadGuide` and mobile `PhonePlaylistReader`
  while resumed. In `PlaylistRefreshes.check`, reuse each successful catalog
  and enabled XMLTV source for four minutes. Preserve Off, retry delays,
  shared downloads and startup triggers. Run `PlaylistRefreshesTest`.
  Hold the playlist response and open a cached game, then release only
  the lineup. Verify updated names and tuning while XMLTV is still held,
  including when the regular guide started the download. Check that the
  final EPG updates the open game without losing focus. Revalidate a
  pending tune against any replacement inputs.
- **Freshness.** In `SportsGuideState` reuse a complete `SportsRead` for up
  to 240 seconds from the original scan start. Reopening cannot extend it.
  Keep previous rows visible on expiry, coalesce slow reads and restart
  incomplete work. In `SportsDiscovery` track the next relevant program,
  game or fight segment boundary. Invalidate on reader, provider listings,
  assignment, lineup, group, date, clock, fixture or status changes and
  manual refresh. Re-read each selected feed before tuning. A conflicting
  listing overrides the channel label. Publish only checked timed candidates
  early and show **Checking listings...** (`sports_checking_more`) as the
  scan continues. Keep playlist-only suggestions separate on mixed boards.
  Run `SportsScanTest`, `SportsCatalogTest`, `XmlGuideIndexTest` and
  `LiveSearchTest`. Verify 239 and 240 seconds and a manual refresh.
- **Mobile refresh feedback.** In `PhoneSportsPreferences` and `PhoneSportsGuide`,
  tapping Refresh changes the toolbar title to **Refreshing...** for at least
  one second and until both the calendar request and channel scan finish.
  Keep `SportsBoard.updating` in `SportsPresentation` and `SportsGuideState`
  independent of whether cards are visible. Preserve empty-only loading on TV.
  Run `PhoneSportsGuideTest` and verify unchanged scores, slow replies and
  repeated taps in the guide and Multiview. Automatic polls keep the title.
- **Tuning during a scan.** In `SportsGuideState`, a manual refresh or
  four-minute deadline starts discovery without discarding unchanged
  competitors needed to validate a single selection. Keep
  `SportsRead.tuneEvidence` separate from permission to skip a scan.
  Re-read the selected channel. When inputs change, let a playlist matchup
  proceed if its row independently confirms the same event. An event feed
  naming both opponents can confirm an untimed local game without guessing
  a time zone. Keep cross-channel checks for team-only feeds and fight
  segments. Check `TvSportsTuningTest` with another playlist blocked and
  `SportsCatalogTest` with a conflicting program, changed assignment,
  cancellation and timed rematch.
- **Scores.** Keep `SportsCalendar` on the original two-minute schedule
  for active dates. Resample time on reply and retain stale and rollback
  protection. In `SportsPresentation` update scores, periods and bout
  results without rematching channels or interrupting a pending choice.
  Accept optional `period` and `clock` on `SportsEvent`. Show a verified
  period or Halftime with a fresh, visible live score. Default
  `SportsPreferences.showGameClock` off. When enabled, append only the
  reported NFL or NCAA football time (0:00–15:00) to Q1–Q4. Never count
  down locally. Disable the switch while scores are hidden and preserve
  the saved choice in `TvSportsDialogs` and `PhoneSportsPreferences`.
  Check `SportsMetadataTest`, `SportsPreferencesTest`, `TvSportsPreferencesTest`
  and `PhoneSportsGuideTest`. Verify lists, details and both Multiview
  pickers with clocks on, off or unavailable and unchanged kickoff times.
  In `TvSportsGuide`, keep scores and periods centered across mixed
  channel counts. Check 1, 9, 34 and 116 channels at 100% and 115% text
  size in the TV list and Multiview picker.
- **Privacy.** Keep Only events with channels on by default. Show scores
  when a loaded profile has no explicit Hide scores value, including older
  profiles. Hide results until loading succeeds and during delayed viewing.
  Keep the preferences and team and fighter IDs in `LiveTvStore` behind
  the sign-out barrier. Distinguish channel favorites,
  school programs and shared club IDs. Check `SportsPreferencesTest` and
  `TvSportsPreferencesTest`. Prepare safe search terms off the UI thread.
  Mask scores and fight outcomes in search, favorites, accessibility,
  program information and sports-origin tiles, including after expansion.
  Protect delayed playback and pauses in `LiveChannelPlayer` and
  `PhoneChannelScreen`. Scheduled time alone never establishes live status.
- **Navigation.** Preserve `LiveNavigationSidebar`, `TvLiveScreen`,
  `TvSportsGuide` and `TvSportsDialogs` on TV. Test larger text, existing
  previews, focus, Back and explicit selection in `LiveTvCacheReturnTest`.
  On mobile preserve `PhoneLiveHome`, `PhoneBrowse` in `PhoneLiveRoute`,
  `PhoneSportsGuide`, `PhoneSportsCards` and `PhoneSportsPreferences`.
  Check rotation, fold transitions, touch, single-channel PiP and Back in
  `PhoneSportsGuideTest` and on devices. A wide pane must show the first
  visible or restored event’s feeds before a tap. Resizing to portrait must
  leave the sheet closed unless the viewer explicitly selected an event.
- **Multiview.** `MultiviewSportsDialog` and `PhoneMultiviewPicker` use local
  hints. The existing `LiveMultiview` owner checks MPEG-TS, subscriptions,
  decoder and memory limits at selection. Verify stale slots, survivor
  audio, exit, Home and PiP rules. In `LivePictures`, keep score preference
  reads in a stable composition group and retain the Media3 Android 14
  surface workaround. Check primary PlayerView continuity through
  1 → 2 → 1 and failed additions on a Streamer. Run `MultiviewSportsTest`,
  `TvMultiviewSportsTest`, `PhoneMultiviewSportsTest`, `PhoneMultiviewReturnTest`
  and `LiveMultiviewTest`. Keep `MultiviewSources.hideSportsScores` in
  a stable composition group. Check the preview instance on entry, pause
  and Back. Count stream opens as well as simultaneous connections.

## Phone Live TV (`phone-iptv`)

Live TV milestone numbers below refer to the plan and reports in
`../silora-livetv-plan/`, relative to the Android repository root.

Check `siloraSettingsItems` in `SettingsScreen.kt` on phones and tablets.
The Experimental switch defaults off and switches independently of Watch Party
in General → Features. Verify that Settings search also finds Live TV and that
the profile menu entry remains available independently of Watch history. Keep
`AppNavigation.kt`, `ProfileMenu.kt`, `Routes.kt` and `AndroidModule.kt` wired
to the phone [Live TV package](../../../../androidApp/src/androidMain/kotlin/org/siloserver/silo/android/ui/screens/livetv/).
`PhoneLiveRoute` checks the opt-in, persistent Silo session and identity generation
before creating the catalog. Preserve account cleanup and the independent
profile and playlist positions in `LiveTvStore` and `GuideBrowseState`.
Keep TV controls and layout in the TV module, as described in `tv-iptv`.

Keep **Back up** and **Restore** in `PhoneLiveRoute.kt` beside Playlists.
`PhoneBackupDocuments.kt` registers Android document pickers above the route
in `AppNavigation.kt`. After profile selection check server, account, profile
and the opened store. Only the encrypted export or scoped file reference may
survive leaving Live TV. In `PhoneBackupPage.kt`, use the protected playlist
editor and the shared `LiveTvStore` preview before committing. Rebuild affected
readers in `PhoneLiveCatalog.kt`, including assignments on matching logins.
Exercise TV → phone → TV, wrong passwords, skipped playlists, profile changes
during file selection and rollback. Run `PhoneLiveBackupTest` and the
`tv-iptv` backup tests. Keep phone background audio and statistics local.
Skip TV storage Timeshift, individual hidden channels and remote shortcuts.

Pass `ProfileAwayTracker.selectionRequired` from `PhoneChannelScreen` to
`PhonePlaybackLifecycle`. Wait before restoring media and check the keyguard
again after waiting. With PiP and Background audio off, select Every Time, leave an active
recording with Home, and reopen from the launcher. Verify zero media requests
until a profile is chosen. Preserve the previous position on an allowed
return and cancel pending starts on screen off or disposal.

For mobile background audio (3J), keep the device opt-in in
`PhoneLivePreferences` and `PhonePlaybackSettings`. Start the private phone
`PhoneLiveService` only from an established, visible single channel. It projects
`PhoneLiveAudio` under its own Media3 session and notification 1003. Leave
the library and Cast services and media-button entry point alone. Use only
the bundled Silora mark via its local resource URI. An audio-less successor
may go straight to ENDED. Verify that known silent video cannot advance
the archive or trigger retries, and that empty transitional tracks remain
eligible for recovery. No tune arguments, provider artwork, station labels
or program titles belong in system controls. Keep the immutable launch action
free of playback parameters. Verify a previous session cannot restart or stop
a later one. Test `PhoneLiveAudioTest`, `LiveTvStoreTest` and
`ProfileLaunchPreferencesTest`. Check profile changes, playlist removal, Cast
handoff, transient and permanent focus loss, noisy route loss and the two-minute
hidden pause deadline, including sleep. Revoke playlist access during initial
buffering as well as playback. Disconnect Bluetooth while a delayed start
is silent, including when catch-up returns to live. Keep the device callback
scoped to the opt-in player. Check explicit audio and subtitle choices on
an automatic archive boundary, without copying a disabled video renderer.
A failed foreground source must not restart through Home or lock. Keep
the `PhoneMultiview.kt` picker visit in `PhonePlaybackUi` so a service cannot
own old guide readers. In `PhoneChannelScreen.kt` and `PhoneChannelSchedule.kt`,
retain only the tab and each scrolled program's start time and offset in
`PhonePlayback`. Check both Live and Catch-up after destroying a hidden
Activity and tapping the media card. A changing schedule should restore
the program by time as XMLTV and provider rows arrive, leave expired rows
behind and honor manual scrolling or Back to Now. Discard the position when
promoting a different channel. A lost recording or an audio-less successor
must not hold the background slot. Disable or remove a playlist
while listening, unlock and try the old row. Check there is no new request
or stale guide. Verify a removed playlist cancels old tap actions. Confirm Stop dismisses a pinned Activity without
exposing the browser in PiP. Keep `PhonePipVisit` in `PhonePlayerLifecycle.kt`
scoped to the opted-in, started screen. Android 8 can clear the window flag
before Stop. Verify X ends listening before and after locking in PiP. Expanding
then pressing Home with PiP denied should still allow background listening.
Verify the same TS request through lock, Home and PiP, including the denied
PiP path, replay, and return after Activity destruction. In `LiveLoadControl`
keep the preceding video keyframe inside the current allocation for opt-in
phone playback, including a promoted tile. Test `LiveLoadControlTest` and
check AudioFlinger for a stable track, advancing frames and no flushes or
underruns on return. Recheck this when updating Media3. Replayed audio
counts towards recovery even if a successor had no video surface.
A user exit or identity
change must cancel the tune, any retry, the notification and the update guard.
Keep `LiveTvStore` playlist ownership checks and `ProfileAwayTracker` wired
through `AndroidModule`. Check that hidden listening keeps a profile active
and a pause starts its ordinary away interval. Repeat split-player release
checks with this setting enabled. Keep TV behavior unchanged.

`PhoneLiveHome`, `PhoneLiveCatalog`, `PhonePlaylistReader`, `MobilePlaylists`,
`MobilePlaylistDetails`, `MobilePlaylistForms` and `MobileEpgSources` reuse the
shared encrypted store, refreshes and provider. Keep credentials out of saved
instance state, diagnostics and screenshots. Never send Silo authentication
to a provider or provider credentials to another guide. Run `LiveTvStoreTest`,
`EpgSourceStoreTest` and `ServerScopedJsonStatePurgerTest`. With two simulated
providers sharing IDs, check scope selection, update cancellation, disabling,
profile changes, cold restore, deletion and sign-out. Browsing and setup
must open no video. Keep the phone resources in `res/values/phone_live*.xml`.
In `MobilePlaylistForm`, check the eye on Add and Edit. Show a stored
password only on request with the original server, username and blank draft.
Display it separately from the editable field. Verify clearing a replacement,
changing identity, confirming, submitting and leaving the app all remask it.
Preserve the secure window, disabled state saving and masked XMLTV URL.
`MobilePlaylistDetails` reads `PhoneLiveCatalog.cachedSubscription`.
On returning from **Channel Name Formatting** or EPG sources, verify no
account request. Follow the same subscription cache rules as `tv-iptv`.

Keep `PhoneChannelBrowser`, `PhoneChannelRow`, `PhoneChannelLogo` and
`PhoneChannelSchedule` separate from TV focus handling. Preserve channel keys,
group-relative numbers during filtering, disabled sources and guide eligibility.
In `MobilePlaylistDetails`, place **Genre colors** below **Channel Name
Formatting** and above Move up or Move down. Check that `MobileEpgSources`
only manages guide sources. Save through `PhoneLiveCatalog.setGenreColors`.
Verify independent choices on two playlists after reopening the app and
after disabling and re-enabling a playlist. While disabled, its switch
shows the saved value and ignores taps. In `PhoneChannelRow`, read
`guide.playlist.genreColors` for browsing and search. When the old phone
switch is on, call
`LiveTvStore.migratePhoneGenreColors` once per account before loading the
catalog. The first phone build with the shared field wrote false even
when colors were on. In `LiveTvStoreTest`, verify those rows inherit the
choice once, new playlists default off and an explicit off survives relaunch.
In `PhoneChannelRow`, composite `onBackground` at 5% over the 28% program
genre tint. Check that a missing genre or disabling genre colors leaves the
row transparent. Keep the thin progress bar without the TV elapsed fill or
focus outline.
Use the provider-only memory cache for logos. Verify Back, guide gaps, missing
artwork, a program change, local day boundaries, long titles, unavailable
catch-up and a large lineup. Opening a future listing or changing tabs must
not tune the channel again.
In `PhoneChannelScreen`, pass the most recent completed broadcast to
`GuideSchedules.listings(checkArchiveAt = …)` on the Catch-up tab. For visible
live controls, follow `PhoneProgram`'s previous show at the delayed playhead
unless Timeshift already covers its start. Test a mid-show tune whose archive
flag arrives after rollover. Check the tab and Previous without a retune,
including unchanged false flags, no archive days and confirmed listings.
Preserve the bounded retries in `ScheduleEntry` and the native channel check.

For 3F,
keep `PhoneLiveSearch` and `PhoneSearchState` scoped to the active browser.
Check keyboard dismissal, group and playlist filters, and Back from live
and replay results with overlapping IDs in two playlists. Search must
retain the list position and leave the home playlist selection alone.
`PhoneChannelActions`, `PhoneChannelEditor` and `PhoneGuideAssignment` use
`PhoneLiveCatalog` for writes. Verify single and batch Favorites, ordering
by arrows and position, discard, and assigning and restoring a guide.
Keep profile order separate from account-wide playlist and guide edits.

Keep `PhoneLiveHome` and `PhoneGroupManagement` on the same per-profile
`ChannelGroupLayout` keys as TV. Load layouts in `PhoneLiveCatalog` and
save only changed playlists with one `LiveTvStore.saveGroupLayouts` call.
In `PhoneChannelGroups`, apply each provider's order and visibility to
both its own list and All Playlists. Keep the combined shortcuts independent,
and leave Recently Watched, Sports Guide and the full catalog available.
Check duplicate IDs, a partial refresh, and a newly added group.
Long-press a group to hide it or start an edit. Hide all and recover through
Manage or the playlist picker. Switch playlists before Save, then repeat
with Discard. In `PhoneGroupReorder`, check both scroll edges, numbered
moves and Reset order while some groups are hidden. Verify persisted order
after a restart and changes between folded and open layouts. In
`PhoneMultiviewReturnTest`, check hidden bookmarks and the visible return
destination when All Channels is hidden. Run `ChannelGroupLayoutTest` and
`LiveTvStoreTest` for the shared storage contract.
Check **Rename channel** in `PhoneChannelActions` and **Rename group** in
`PhoneGroupManagement`. Keep `ProvidePhoneChannelData` around the whole
visit. In `PhoneRenameDialog`, test a replacement, Cancel and Restore default
on phone, tablet and both fold layouts. Verify the name in the group editor,
channel browser, Favorites, Recently Watched, search, player and Multiview.
See the shared `ChannelManagement.kt` and display rules under `tv-iptv`.

Preserve the phone layout in `PhoneChannelScreen`, `PhonePlayerControls`,
`PhoneTimeline` and `PhoneFullScreenOverlay`. The selected channel owns
`PhonePlayback` and one `PhoneVideoSurface`. Do not key playback on layout,
guide refresh or sheet visibility. Account exit and leaving the player release
the active transport. Keep the shared player controls and black fades, the
explicit full-screen action, the icon-only restart with its accessible name,
and no brightness gesture. In full screen, keep `PhoneLivePill` immediately
left of Info, or next to Exit when there is no listing. Give the current
program title the full content width in `PhoneFullScreenOverlay`. On wider
layouts, keep the format badges to the right of Up next above the timeline.
The title should keep its width during tuning and after the badges load.
Check that tapping LIVE while behind returns to live playback. On very narrow
screens, verify audio and subtitle options remain accessible through
`PhonePlayerMenu` when the buttons no longer fit. Preserve the embedded
player's layout.
Limit Cast and pairing overlay suppression to the
open Live TV player. Check `PhonePlayerTools`, `PhonePlayerStatistics`,
`PhonePlaybackSettings` and `PhoneLivePreferences` for track overrides, missing
badges, private statistics, Smart startup, manual pause, device defaults and
safe playback history. Keep `PhonePlaybackSettings` aligned with the shared
Smart deadline and queue threshold. In `PhoneLivePreferences`, default adaptive buffering
to on and preserve a saved Off. Check that the adaptive target and speed pickers only
appear when enabled, survive a toggle and restart, and reach `PhoneTune.openLive`
on first tune and retry. Keep the same defaults and thresholds as `tv-iptv`.
Check that `PhonePlayback` uses the shared `AdaptiveLiveAudio` DD+ Atmos
(JOC) policy and one-time decoder fallback for adaptive live tunes.
Verify `PhonePlayback` uses `standardLiveRenderers` for replay and
nonadaptive live audio. Test an AC-3-only channel and its replay on an
emulator without a platform Dolby decoder. Verify sound with adaptive
buffering off and on, including when the surround preference is off.
Repeat phone rotation, pause, audio, gesture and
release checks on one local stream before a provider test.

For mobile Multiview (3I), keep a single `LiveMultiview<LiveTile>` across
phone tunes, with `LiveMultiviewAudio` managing all sound changes. Keep
single-attempt tile requests isolated from the catalog connection pool.
Follow the shared `TileTimeshift.release` checks under `tv-iptv` when
removing or replacing a mobile picture.
Run `scripts/multiview/mobile.gradle` with the loopback feeds after Media3,
audio or lifecycle changes. Check both pictures through rotation, only
one audible track, no retune and zero streams after exit. Keep probe
activities and fixtures out of regular and signed builds.

Check phone admission and verified limits with `PhoneLiveCatalog`,
`PhoneMultiviewLimit` and `LiveLoadControlTest`. Respect queued data and
rewind allocations. Confirm and reset per playlist, group aliases by
subscription and never poll counts on browse or sound changes. Low-RAM
phones can share a 24 MiB budget between two pictures. Active low memory
allows only the original stream.

Keep `PhoneMultiviewPicker` and `PhoneMultiviewGrid` on the phone. When
`PlayerChrome.kt` changes, check the Channels and Sports tabs still use
`PlayerType.Segment` and the playlist limit uses `PlayerActionPill` with
`showLabel = !compact`. Verify the icon retains its accessible name. Run
`PhoneMultiviewBoundsTest` plus the phone probe. Check the docked picker
above the schedule, portrait and landscape, folding and split screen.
Retain players by channel identity, keep controls off the hinge and
show the selected speaker independently of the primary. Keep **Add channel**
available even at capacity. Check the reason against `LiveLoadControl.tileLimit`
and `PhoneMultiviewSubscriptionTest`, including the Timeshift budget, shared
subscription limits, the two-picture low-RAM cap and the four-picture maximum.
Use the phone probe with `--ez groups true` and the four-channel fixture. Switch
groups for Add and Change channel, verify the playlist’s saved order and check
that browsing preserves the active players, guide position and connection counts.

In `PhoneMultiviewGrid`, keep the 30-second idle timer separate from the
single-player timer. Respect Android's recommended timeout. Check the header,
labels, speaker, menu buttons and inactive outlines fade over 600 ms. Leave the
audible outline at 85% RGB and 16% opacity. Keep video surfaces, caption
space and playback unchanged. With the phone probe, tap a silent picture,
a gap and a hidden button after separate fades. Each first tap should only
restore controls in 100 ms. Check the next tap switches sound or opens the
intended menu and resets the timer. Verify the accessible wake action and
keep controls visible during tuning, pause, options, pickers and errors.

Check `PhonePlayback.promote`, `PhoneMultiview` and `PhoneMultiviewReturnTest`
when changing player or navigation ownership. Remove or replace A while
listening to B, expand a channel from another playlist and return from a
filtered search. Expect the survivor’s original request, identity and guide,
one focus owner, fresh memory rewind on promotion and the 2.5-second
release wait before replacement. Include failure of another tile during
the account check in `LiveMultiviewTest`. Keep `PhonePlayback` on the shared
`MultiviewSources.account` path for the 20-second check described in `tv-iptv`.

For 3I interruptions run `PhoneMultiviewPipTest` and
`PictureInPictureActionsTest`. Confirm the add clears the mobile
coordinator synchronously in `PhonePlayerLifecycle`. Test Home during
a check, tuning, replacement and recovery. Verify zero players until
return, only one on return, and no entry on a stale profile. Check
runtime rejection in `SiloPictureInPictureCoordinator` on low-RAM
Android even when the package manager advertises the PiP feature.

For 3I qualification keep the phone's qualified catalogs lazy in
`MultiviewSources`. Run `MultiviewSourcesTest` for both lookup paths.
Open the picker from a one-channel Favorite. Check the full playlist,
long names, filtering, same-name channels from different playlists,
TalkBack isolation and limit dialogs on a separating hinge. In the phone
probe use F5/F6 for a transient interruption and F10 for permanent loss.
The latter needs Play on the grid. Keep playback delayed after resuming
and require Live before creating another split from one delayed picture.

When adjusting `PhoneLiveCatalog`, retain the validated provider and its
known cap on setup and same-login edits. Exercise `PhoneMultiviewSubscriptionTest`
with missing usage, mirror logins and an account change. A confirmation
cannot drop below the number already watching on that subscription.
A retry in `PhonePlayback` must share the original startup buffer deadline.

Shared `ReplayTsExtractor` must finish reading the first and last timestamps
even if every response contains a longer archive. Run `ReplayExtractorsTest`
with delayed range reads and verify Start from beginning on an airing show.
After the initial seek map is available the loader must see further growth.
Keep unknown lengths, completed recordings and byte overlap checks intact.

For 3G check `PhonePlayerLifecycle.kt` against the PiP callbacks in
`MainActivity.kt`. Live TV uses its own `LocalLivePictureInPicture` coordinator.
Solo video uses the coordinator in `PlayerActivity.kt`. Check that browsing
leaves the solo video playing in its window and tuning a channel closes it.
Both activities must retain PiP support in the phone manifest.
Use rendered, playing video and the existing setting. Keep the same surface
in PiP. Hide the guide, dialogs, controls and messages until expansion.
Keep library service actions out of Live TV, then check they return in the
library player with `PictureInPictureActionsTest`. Verify disabled and
denied PiP, screen off, unlock, audio focus loss, pause through reconnect,
and exit during retry. On a network handoff compare client request lifetimes
with server socket counts. A dropped network can delay server cleanup.

Test a secure PIN lock while playing live and while a recording is paused.
The activity can restart while the keyguard is still up. System UI can
send `ACTION_USER_PRESENT` under its own UID. Keep the lifecycle receiver
in `PhonePlayerLifecycle.kt` limited to the three protected screen and
unlock actions and able to receive that broadcast. Verify no stream
while locked, one player after unlock and no restart after leaving.

Keep the same full-program clock in `PhoneProgram` and `PhoneTimeline` across
all three player layouts. Recheck the moving live edge at touch release.
Use `ProgramSeekRange` with local history first and only the tuned channel’s
archive credentials and availability. Retain the shared `ReplaySession`,
`ReplayWindow` and `ReplayRequest` logic for bounded seeks, retries and
adjacent shows. Do not infer seekability from guide duration. In `PhonePlayback`
close the transport before replacing a tune. Cancel pending starts on stop
and restore the archive position and pause state on return. Keep preloading
disabled. The opt-in `LiveTimeshift` has a bounded memory budget and no storage
destination. Do not expose TV folder or history settings on phones.

Use the shared recovery position for phone resume, including a failed
recording with a discontinuous clock. Verify the skip message while buffering
and the recovery limits described under `tv-iptv`.

Run `ProgramSeekRangeTest`, `GuideProgramTest`, `LiveTimeshiftTest` and
`ReplayWindowTest`. Repeat 3E
with completed and growing recordings, a missing archive, a delayed seek
during rotation, two handoffs, timeout and reconnect. Verify that exit and
backgrounding release media and that no two requests overlap.

## Android TV IPTV prototype (`tv-iptv`)

In `TvMainShell.kt`, keep `TvServerOfflinePill` out of the focus tree when
`inLiveTv` is true. Keep `ServerReachabilityMonitor` running. With the IPTV
feed still available, take Silo offline during full-screen playback. Check
OK, channel changes and Back to the guide. The retry prompt should appear
on Home, disappear on re-entry to Live TV and clear on Home after recovery.
Run `TvLiveTopMenuTest`, `LiveTvCacheReturnTest` and `ServerReachabilityMonitorTest`.

Pass `ProfileAwayTracker.selectionRequired` through `TvMainShell`,
`LiveNavigation` and `TvLiveScreen` to `LiveChannelPlayer`. Check its current
value at resume, before creating a player. With Every Time and two test
profiles, return from Home using the launcher during preview, full-screen
live and catch-up. The old channel must make no new requests. Verify an
allowed same-profile return still opens once and a second exit cancels
any wait. Keep standalone Multiview checks independent of a Silo login.

Preserve BR1 and BR2 in Settings → Live TV → General. Keep `ProvideLiveTvBackupPicker` in
`MainTvActivity` above navigation so Android file selection can return through
the profile picker. In `TvMainShell`, resume `PendingLiveTvRestore` only for
the selected account and profile. Check `LiveTvBackupPicker.kt`,
`LiveTvBackupSettings.kt` and the General rows in `TvSettingsScreen.kt`. Test
Save to Downloads on Android 10+ with just the D-pad as some document pickers
require a keyboard to reach Save. The shared `LiveTvBackupFile`
authenticates the versioned encrypted file before `LiveTvBackup` validates its
contents. In `LiveTvStore`, keep export and preview read-only, bind confirmation
to the signed-in profile and current data, and preserve existing credentials,
unrelated playlists and other profiles. Run `LiveTvBackupFileTest`,
`LiveTvBackupStoreTest` and `LiveTvStoreTest`. Repeat the BR1 checks
with the signed TV test app. Never substitute plaintext or an install-bound
key for the portable file.

For BR2, keep
the authenticated envelope compatible with BR1. Only show categories present
in the payload. Check `LiveTvBackupEpg.kt` for source priority, assignments
and schedules. Check the shared `LiveTvBackupSettings.kt` model and TV
`TvLiveTvBackupSettings.kt` adapter against `LiveTvExperiment`,
`TvRemoteShortcutsStore` and `TvProfilePreferences`. Keep the review scoped to
account, profile and TV. Require explicit Playback selection and a new location
in `LiveRewindSettings.kt` for restored storage Timeshift. Test both versions,
skipped playlists, Favorites and order separately, guide priority after refresh,
and rollback across preference stores. Include `LiveTvBackupEpgTest` and
`TvLiveTvBackupSettingsTest` alongside the BR1 tests.

For phone interoperability keep the strict JSON fields and encrypted envelope.
TV exports every remote button, including defaults. `PhoneLivePreferences`
exports an empty shortcut map, so `LiveTvBackupSettings.includesTvControls`
is false. In `LiveTvExperiment.restoreChange` apply only channel numbers and
portable playback values from these files. Preserve focus behavior, guide
layout, preload, storage rewind and remote mappings. Keep checked preference
writes and rollback shared in `LiveTvPreferenceChange.kt`. Run
`TvLiveTvBackupSettingsTest` and `PhoneLiveBackupTest` with the store tests.

Repeat BR3
on disposable accounts. Keep `BackupTarget.matches` at picker return and
`LiveTvStore.matchesOwner` after the store opens. Profile IDs can repeat across
accounts. Run `LiveTvBackupPickerTest` for missing pickers, denied reads and
interrupted Downloads writes. Publish only after a successful close and a
cancellation check. On failure, delete only the pending MediaStore entry
created by this export. Never delete a user-selected document. Repeat
`LiveTvBackupStoreTest` for signed-out sessions, damaged files, repeat imports
and EPG replacement. Verify guide refresh, live and replay after a restart.

For BR4,
keep `LiveTvBackupDownloads.kt` limited to one exact published default in
primary Downloads. Verify encrypted bytes before publication and keep the old
file when replacing. Test collisions and rollback in `LiveTvBackupPickerTest`.
In `LiveTvBackupSettings.kt` keep Cancel focused before lookup. Distinguish a
missing picker from an empty result. Check the TV manifest, `MainTvActivity`
and `LiveTvBackupPicker.kt` for a granted content URI, a .silora display name
and the same account checks and confirmation as the picker. The Downloads
lookup and Open with Silora must work without requesting All files access.

Keep **Choose where to save** and **Restore** in `LiveTvBackupSettings.kt`
on the same `LiveStoragePicker.kt` browser as Timeshift and Recordings.
Backups go directly to shared folders so they survive uninstall. Keep the
Android file picker optional. Check the manifest and resolve OPEN_DOCUMENT
and CREATE_DOCUMENT separately, filtering out the Google TV stub.
`LiveTvBackupStorage.kt` creates exclusive dated copies and verifies the
encrypted bytes. Recheck the volume and relative path before opening the
file again for review. Allow .silora files at the root and on read-only
drives for restore. Keep writes inside a chosen subfolder on a writable
drive. Never convert an external file URI into a local selection.
Run `LiveBackupStoragePickerTest`, `LiveTvBackupStorageTest`,
`LiveTvBackupPickerTest` and `LiveStorageTest` for D-pad navigation,
password and review, USB removal, invalid paths, collisions and cancellation.

Following 3A, keep the
Android code in `android-shared` independent of TV resources and remote input.
The channel models in [GuideLineup.kt](../../../../android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/GuideLineup.kt)
and the [catalog reader and writer](../../../../android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/PlaylistCatalog.kt)
are shared. Keep `ChannelKey` serializable for Compose and scoped by playlist
and stream ID. Keep the existing account path, TVC v1 bytes and checksum.
[PlaylistCatalogTest](../../../../android-shared/src/androidUnitTest/kotlin/org/siloserver/silo/common/livetv/PlaylistCatalogTest.kt)
reads an old TV catalog and checks the output byte for byte. Run it alongside
`LiveTvStoreTest` and `LiveTvCacheReturnTest`. Build both Android apps and
compile the separate Multiview probe after package changes. For phone access see `phone-iptv`.

In the same shared package, keep `GuideProgram.kt` and `ReplayRequest.kt`
on the original program clock. Schedule timestamps are Unix seconds and
player offsets are milliseconds. Preserve `GuideGenre.kt` IDs and tag priority.
`ProgramListings.kt` normalizes overlapping listings and strips archive
authorization from clipped fallback intervals. Keep the tuned channel as the source
of archive times. In `ProgramSeekRange.kt`, use the buffered live edge for
the marker and manual delay, and wall time for archive availability.
Run `GuideProgramTest`, `ProgramListingsTest` and `ProgramSeekRangeTest`
under `android-shared/src/androidUnitTest/kotlin/org/siloserver/silo/common/livetv`.
Keep the cursor in `GuidePosition` and remote handling in `LiveBannerState`
on TV. Verify these interactions in the TV `GuidePositionTest`.

Keep guide source validation, update rules and indexing in
`android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv`.
`EpgSource` and `PlaylistUpdatePolicy` preserve the encrypted settings payloads.
`XmlGuideIndex` handles plain and gzipped XMLTV. Keep `GuideIndexData` internal
and preserve both the v1 full index and `GuideTitleSnapshot` formats.
`EpgIndex` resolves source priority and `LiveSearchQuery` matches titles.
Share provider requests, account storage and refresh coordination. Each app
supplies its HTTP client, lifecycle and navigation.
Run the shared `EpgSourceTest`, `PlaylistUpdatePolicyTest`, `EpgPriorityTest`,
`XmlGuideIndexTest` and `GuideIndexCompatibilityTest`. The compatibility samples
come from the TV writer before 3A.3. Reopen them without regenerating them.
On upgrade, check offline listings, time zone offsets, priority changes and
search. Interrupt a refresh and verify that the old files still open. When
only one source fails, verify that the others can publish independently.

Keep `XtreamProvider.kt`, its typed errors, subscription and connection checks
in shared `common.livetv`. Require a dedicated client from the app.
`LiveTvHttpClient.kt` supplies the TV identity. Keep Silo authentication and
provider credentials out of external guide requests, including interceptors.
Run shared `XtreamProviderTest` and `ExternalGuideRequestTest` for expired
accounts, missing limits, encoded paths, XMLTV privacy and cancellation.
Check live-only HLS, MPEG-TS replay and the TV User-Agent on hardware.

Keep `LivePlaylist.kt`, `LiveTvStore.kt` and `ScheduleEntry.kt` in shared
`common.livetv`. Supply encrypted preferences and the current registry
generation from the app. Keep TV navigation, legacy transport lookup and
the Favorites editor adapter in TV. Test `LiveTvStore.open` with superseded
and temporary identities. Run shared `LiveTvStoreTest`, `EpgSourceStoreTest`
and `ServerScopedJsonStatePurgerTest` alongside TV `LiveTvStoreIntegrationTest`
and `LiveTvCacheReturnTest`. Repeat 9C for account and profile isolation.

Keep `GuideSchedules.kt`, `PlaylistGuide.kt`, `PlaylistRefreshes.kt` and
`LiveSearch.kt` in shared `common.livetv`. Share a refresh coordinator
between the two TV entry points and cancel the last reader on departure.
The app decides when to start work. The TV `PlaylistGuide.LoadGuide` effect
and `playlistRefreshes()` supply that lifecycle. Run shared `LiveSearchTest`,
`PlaylistRefreshesTest` and `EpgSourceRefreshTest` plus TV
`LiveTvCacheReturnTest` for cold and warm starts, cancelled queries, source
priority and simultaneous updates.

On TV and phone, keep `ChannelNames` in `LivePlaylist.kt` and apply
`LivePlaylist.channel` to each playlist’s catalog, saved rows and retained
tunes. Persist the provider name in catalog files, Favorites and Recents.
Search both labels. Open **Channel Name Formatting** in TV `ChannelNameEditor`
or phone `MobilePlaylistDetails`. Check that `US ;` preserves the space and
leaves USA Network intact. Clear the rules and check the guide, player,
search and Multiview picker again.

Keep `LiveNames.kt` scoped to the active profile and keyed by playlist plus
stream ID or local group key. Use a separate scope for combined shortcuts.
Load the display overrides once per visit and after playlist edits. Keep
catalog rows, player keys, Favorites, Recents, EPG assignments and sports
matching on the provider data. Only `SportsPresentation` applies display
overrides to matched feeds, before score hiding. Check overlapping IDs,
provider refresh, playlist removal and a change to prefix rules. Search by
the custom and original channel names. Hold OK in `GuideChannelMenu` or
`GroupManagement`, then test `TvRenameDialog` with a remote. Verify Save,
Cancel and Restore default return focus to the edited row without a retune.
Check `LiveSearchTest`, `LiveTvBackupStoreTest` and `SportsPreferencesTest`.

`PlaylistUpdatePolicy` separates past days (Automatic, 1, 3, 7 or 14)
from days ahead. Keep `GuideRange` filtering consistent in `XmlGuideIndex`,
`GuideSchedules`, `LiveSearch`, `PlaylistRefreshes` and `LiveTvStore`. Narrow
then expand a playlist’s range with a cached index. Preserve current shows
and require the original stream’s archive flags. Run `ChannelManagementTest`,
`LiveSearchTest`, `LiveTvStoreTest`, `PlaylistUpdatePolicyTest`,
`PlaylistRefreshesTest`, `XmlGuideIndexTest` and TV `GuidePositionTest`.

In TV `LiveGuide.kt`, only the selected history row requests an archive
recheck. In `NowPlayingBanner.kt`, pass the previous program's start through
`LiveBannerState.kt` to `LiveChannelPlayer.kt` while live controls are open
and Timeshift lacks the start. Use the playback position, including any delay.
Keep the archive check independent of guide browsing in `GuideSchedules.kt`
and authenticate against the tuned stream even with assigned EPG
text. In `ScheduleEntry.kt`, recheck missing archive flags if the cached
schedule predates the end of the show. Allow one follow-up check per minute
while the show remains selected during the first 15 minutes after it ends.
Preserve failure backoff and normal cache timing elsewhere. Run shared
`GuideProgramTest` and TV `LiveTvCacheReturnTest` for the open details dialog,
including a delayed provider response. Check `ProgramSeekRangeTest` and
`LiveRecoveryPlayerTest` for complete and partial Timeshift coverage, rollover
with controls open and a newly confirmed recording. Rechecking must never
open another video stream. In TV `LiveGuide` and `LiveChannelPlayer`,
use `GuideProgram.canRequestArchive` for manual playback from the guide
and `sourceForJump` for both Previous and Next. Keep native start matching, retention,
the live guard and local Timeshift priority. A false archive flag can still
produce a playable response. Keep strict checks for automatic continuation
and preload. In `ReplayPreload.kt` and `ReplaySession.kt`, check a refused
or empty first open and verify the unavailable state instead of auto-advance.

Keep `ChannelTransport.kt`, `LiveHls.kt`, `LiveTune.kt`, `LiveRecovery.kt`
and `LiveMultiview.kt` in shared `common.livetv`. Keep playback URLs private
and let each app supply the client and player release callback. Cancel the
active transport before releasing the decoder and primary reservation.
Check shared `LiveTuneTest`, `LiveRecoveryTest`, `LiveHlsTest` and
`LiveMultiviewTest` and TV `LiveRecoveryPlayerTest`. Count opens and releases
across preview, full screen, rapid changes, recovery and backgrounding.

Keep playback option values, adaptive and manual delay, track selection,
decoded audio, Timeshift storage and Multiview audio in shared `common.livetv`.
TV supplies the audio route, playback budget, storage grants and UI.
Check shared `LiveLoadControlTest`, `AdaptiveLiveBufferTest`,
`AdaptiveLiveAudioTest`, `LiveAudioTrackSelectorTest`, `LiveMultiviewAudioTest`,
`LiveTimeshiftTest` and `RewindStorageTest` with TV `LivePlayerToolsTest`,
`LiveTvExperimentTest` and `GuidePositionTest`. Verify stereo and surround,
Smart and fixed delay, Live after a rewind, failed storage and clean shutdown.
Check that the adaptive delay alone leaves Live and Forward disabled.

Keep `ReplaySession.kt`, `ReplayPlayback.kt`, `GrowingReplaySource.kt`,
`ReplayExtractors.kt`, `ReplayPreload.kt` and `ChannelTrace.kt` in shared
`common.livetv`. Preserve the original time base on retries and seeks and
reject delayed callbacks after a tune changes. Check shared `ReplayWindowTest`,
`GrowingReplaySourceTest`, `ReplayExtractorsTest`, `ChannelTraceTest` and
`LiveAudioMonitorTest` alongside TV `LiveRecoveryPlayerTest` and
`GuidePositionTest`. Repeat the controlled 9B cases with preloading off.
Keep data preloading bounded and cancel it before a replacement request.

Keep the shared `ReplayCheckpoint` independent of logging. A deliberate seek
resets it. Only manual Reconnect arms `ReplayReconnect` for repeated media
errors. Verify the exact saved target, then at most two 30-second advances,
with one transport at a time. Preserve the live and program boundaries.
Run `ReplaySessionTest`, `ReplayReconnectTest` and `ReplayMediaFailureTest`.
Check the signed build too. Media3 can wrap an AC-3 parser exception as
generic I/O and R8 can rename or inline the parser. Check that a rendered
frame stuck with `STUCK_BUFFERING_NOT_LOADING` can advance only during
an active decoder retry. Standalone stalls, ordinary I/O, HTTP and
timeout failures must never trigger a skip.

Repeat the 3A.10 checks
after shared playback or packaging changes. The TV host captures the existing
preloader in the callback in `LiveChannelPlayer.kt`. Keep the eligibility and
cancellation checks in `ReplaySession.kt`. Verify that the TV-only private
`LiveTune` in `TvLiveScreen.kt` holds lineup selection while the shared
`LiveTune` owns the connection. A phone build uses its own opt-in entry and never starts provider
requests at app launch. Keep the TV player in the TV module.
Retest saved profile separation and ordinary library playback after an in-place
upgrade using the matching IPTV test signing certificate.

The two-channel MV1 experiment in `scripts/multiview/README.md` uses local
MPEG-TS feeds and a separate test package. Keep its manifest and source set
exclusive to builds with `-I scripts/multiview/mv1.gradle`. After Media3,
transport or build changes, check that the probe can still add and expand a
second picture without retuning the survivor, that only one audio renderer is
active, and that both requests close on exit. Normal TV builds exclude both probe activities.

MV2 uses the real `LiveChannelPlayer` for preview and full-screen tests. Keep
one `LiveMultiview` owner across both and through bounded primary recovery.
Only an explicit add checks `XtreamProvider.connections`. Count the original
once, reserve the extra while checking and recheck after releasing a tile.
Preserve the verified cap on same-lineup edits only. The extra `LiveTile` in shared `common.livetv`
shares the remaining `LiveLoadControl` budget after rewind and has no audio
focus or retry loop. Check immediate secondary replacement, primary retune,
Home during preparation, a full account and a stale reply in the local MV2
probe. Verify `LiveMultiviewTest`, `LiveLoadControlTest`, `XtreamProviderTest`,
`LiveTvStoreTest` and `LiveRecoveryPlayerTest` after playback or storage changes.
Do not expose the probe's controls or fixture in the normal app.

The provider and alias logic in `MultiviewSources` lives in shared
`common.livetv`. TV supplies the existing All Channels cap and lazy lineup
loader. Test with `MultiviewSourcesTest` in the TV module.

Exercise `ReplayTsExtractor` with a growing replay on the TV. Each HTTP
range read can report a larger total. Confirm the player reaches byte zero
again without repeatedly seeking to the moving end. Run `ReplayExtractorsTest`
and verify pause and seeking on a completed program as well.

MV3 and MV4 expose Multiview only through full-screen live MPEG-TS
`LivePlayerTools`. Keep `MultiviewControls`, `MultiviewPanels`, `LivePictures`
and the `MultiviewSources` picker in `TvLiveScreen` together. Check the
`MultiviewGroups` selector in both Add channel and Change channel. Browse
enabled playlists and groups without tuning, moving guide selection or
updating history. Verify saved order, groups beyond the All Channels limit,
the metadata fallback when category IDs are missing, retry and Back. Preserve
the last group chosen for each playlist across Add, Change and temporary
full screen. Use playlist keys and group IDs even when labels or order change.
Check canceling the first picker and exiting the split both reset these choices.
Keep the selected tile's own lineup when expanding for channel surfing. Keep original
channel keys and names when recalling a picture from another playlist. Verify and clear limits
via `LiveTvStore.saveConnectionLimit` with its account generation guard.
Group aliases via `XtreamProvider.sharesSubscription`. Test overlapping IDs
on independent accounts and the lowest limit across mirrors. Count local
reservations even when active_cons is zero. Keep provider checks off the
browsing path and wait for transport release before reusing a slot.

Use `XtreamProvider.multiviewConnections` in `LiveMultiview.kt` for both
`MultiviewSources.account` and the single-playlist fallback in `LiveChannelPlayer`.
Allow 20 seconds per fresh account request, including the HTTP read. Keep the
separate five-second wait for the promoted player to become ready. Run
`XtreamProviderTest` and check the MV2 `slow` and `timeout` scenarios in
`scripts/multiview/README.md`. Verify cancellation and refusal on a full account.

For Add channel and Change channel, pass the selected playlist’s
`GuideSchedules` from `MultiviewControls` to `MultiviewPicker` in
`MultiviewPanels.kt`. Use `listings(localOnly = true)` for visible rows
to honor EPG assignments and source priority without polling providers.
Check title changes at program boundaries, gaps, score hiding, long titles,
the Playing label and D-pad focus across groups, Favorites and Recents.
Run `MultiviewPickerTest` and check matching IDs on two different playlists.

For temporary TV full screen, keep the selected player and the background
surfaces attached in `LivePictures`. In `MultiviewControls`, the menu and
hold-OK share one expansion. Holding OK again exits to the visible player. Bypass the
15-second wake press here. Back in `TvLiveScreen` should reveal the existing
pictures, including the selected sound, swaps and inset corner. After 15
minutes regardless of input, or immediately with background playback off,
promote a selected secondary using its existing transport and release only
the other players. Preserve playlist-qualified order, sports origin and the
original Back destination. Reopen missing channels serially through
`LiveMultiview.add` on return. Cancel on exit and profile change. Check
`MultiviewCarouselControlsTest`, `MultiviewCarouselLayoutTest` and the
[MV3 probe](../../../../scripts/multiview/README.md#mv3-viewer-controls)
with either the primary or a secondary expanded. Exercise a DVR handoff
with both. Taking the expanded primary should show the surviving pictures
without an error. Taking a hidden primary should preserve the expanded
picture and the original Back destination if readmission succeeds.

Check the default-on Playback switch in `LiveTvPlaybackRows` and
`LiveTvExperimentTest`. Keep the v2–5 JSON shape. `TvLiveTvBackupSettings`
uses the extensible TV map for `playback_keep_multiview_playing`. Only
restoring Playback applies it. Older files and phone exports omit the entry
and keep the destination value. Verify both values, rollback and category
selection in `TvLiveTvBackupSettingsTest`.

Keep Carousel TV-only under `tv-iptv`. Standard is the default for three
pictures and the grid. Save explicit changes with `LiveTvStore` per account
and profile. In `MultiviewControls` and `MultiviewPanels`, offer Carousel
above Swap positions and offer Standard in Carousel. Verify the same manual
order and sound after switching back. Leave both two-picture layouts
independent of the Carousel preference.

In TV picture-in-picture, keep **Move small picture** separate from **Swap
positions**. `LivePictures` maps `InsetCorner` to physical edges even in RTL.
`MultiviewControls` previews the corner without changing channels or sound.
Confirm with OK and cancel with Back. Store the two-picture layout and last
confirmed corner together via `LiveTvStore.saveTvMultiviewPair`. Load with
`tvMultiviewPair` when opening the picker. Default to Side by side and put
the first inset at the top right. Retain the corner across swaps and layout
changes. Verify cold launches with two profiles, return from three pictures,
a refused third channel and sign-out cleanup with `LiveTvStoreTest` and
the controls tests below. Keep the main label clear of the inset.
During playback, check that arrows
toward the inset select its sound on either axis. Test all corners, player
and surface continuity, and losing the inset while moving it with
`MultiviewNavigationTest`, `MultiviewCarouselControlsTest`,
`MultiviewCarouselLayoutTest` and the [MV4 probe](../../../../scripts/multiview/README.md#mv4-layouts-and-mixed-playlists).

Use `MultiviewCarousel` for movement and the right-hand survivor on loss.
`LivePictures` keeps the surfaces on the same channels during rotations.
Preserve fixed video buffers, reduced motion, the center announcement and
score hiding. During a glide, use the animated bounds for the labels too.
In particular, check Down on both TVs. The arrows and names should return
as the pictures settle, without crossing onto a different channel.
Test Left and Right from every position, Down twice at four,
rapid reversals and held keys. Keep focus immediate and give sound only to
the final destination. Rotation and layout changes must never check provider
capacity or start a transport. On loss, cancellation or replacement, check
the original and the active picture independently. Preserve the
`LiveMultiview.add` handoff before releasing an accepted replacement.
Guard a pending primary transfer until `LiveChannelPlayer` claims it.
Keep the lineup unchanged while checking admission. Give an admitted
player a visible lower slot. When a third picture starts Carousel, keep
the selected picture large and audible through the first frame. Try OK
on either member of the pair, including the inset. A fourth addition or
replacement still takes focus and sound on its first frame. A direction
on that frame takes priority. Verify a real surface on both TVs. Hidden
surfaces can leave a playing tile without any frames. On primary loss,
cancel unstarted account checks but keep already admitted players, even
if awaiting a frame. Test an unrelated loss during replacement, Back
after replacing the original and Home during a handoff.

`LiveTile.select` opts into the short `LiveLoadControl` audio handoff only
on a Carousel rotation to a playing secondary. `LiveMultiviewAudio.finishHandoff`
starts the timer just before enabling the new track, after the previous
renderer has stopped. Only the last selection can start it. Cancel a pending
request on pause, removal of its target or promotion. Require a fresh audio
and video selection at normal speed, one immediate rebuffer and at least the
normal startup reserve before resuming. Preserve ordinary recovery for
underfilled queues, later stalls, Standard, the primary and phone. Run
`LiveLoadControlTest` and `LiveMultiviewAudioTest`. Compare first and later
sound switches on both TVs with the MV5B findings.

Run `MultiviewCarouselTest`, `MultiviewCarouselControlsTest`,
`MultiviewCarouselLayoutTest`, `LiveTvStoreTest` and `LiveMultiviewTest`.
Use the [isolated Carousel checks](../../../../scripts/multiview/README.md#carousel-on-tv)
for cold launches of two profiles, stream and player identity, motion and
audio timing. Recheck a stalled center, a lost lower channel and promotion
without retrying the old primary. Keep the fixtures out of the regular app.

Use 45% black for compact `MultiviewTileLabel` backgrounds in
`MultiviewPanels`. Check the score under a label in PiP, grid and Carousel.
Keep `MultiviewIdle` shared by the guide's Back handler and the player.
With no dialog open, wait 15 seconds and check that only the audio outline
remains. In `LivePictures`, reduce its RGB values to 85% and opacity to 16%
while idle. Video brightness, position and playback stay unchanged.
A direction wakes and acts in one press. In Carousel, restart the short
audio delay on each move, even when two presses between frames return to
the same picture. Consume OK and Back through release on wake, including
repeats. Check normal actions on the second press.

When removing a secondary picture, keep transport cancellation in
`LiveTile.close` and dispatch the idle source close in `TileTimeshift.release`
to I/O independently of the cancelled tune. TLS shutdown can write to the
socket. In-flight reads and promoted writers own their own close. Run
`LiveTimeshiftTest.removedOrFailedUnpromotedTilesCloseTheOnlyConnectionOnce`.
On TV add an HTTPS stream via Live events, switch to picture-in-picture,
change the active audio and press Back. Verify the original keeps playing.

`LiveLoadControl` divides the post-rewind budget among up to four players.
`LiveMultiviewAudio` switches sound with one focus owner. Keep swaps purely
visual. When promoting a `LiveTile`, retain the open transport and decoder,
rebind the remaining players, and let `TileTimeshift` start rewind on that
same source. Restore normal buffering when the last secondary closes. Run
`LivePlayerToolsTest`, `LiveMultiviewAudioTest`, `LiveTimeshiftTest`,
`MultiviewSourcesTest`, `MultiviewPickerTest`, `MultiviewNavigationTest`
and the MV2 tests above. Exercise `MultiviewControlsProbe` using the
[local four-channel fixture](../../../../scripts/multiview/README.md#mv4-layouts-and-mixed-playlists).
Check preview on and off, PiP, three pictures, grid, swapping, replacement,
a failed tile, Back and Home. Count media requests on the loopback host.
Keep all three test activities out of normal builds.

In `TvMainShell`, share the signed-in, opt-in Live TV action between the profile
menu and `TvTopMenuBar`. Place Live TV immediately after Home, before the first
available library. Home is the default startup screen. Run `TvLiveTopMenuTest` and check
that OK opens the guide, Leave returns to the previous screen and a temporary
handoff session hides both entries. In `TvLiveScreen`, keep the exit
confirmation inside `ProvideTvPlayerChrome` so its surface, text and
focused action follow the active UI style. Check Stay on open and Left/Right
between Stay and Leave in a custom style. In Arabic and Hebrew, verify that
the TV shell mirrors while the guide, sidebars and Multiview still follow the
physical D-pad directions. See `LeftToRight` around `LiveTvRoute` in `TvMainShell.kt`.

In `TvSettingsScreen`, keep the four `LiveTvSection` entries in order.
General contains playlists, startup, exit confirmation and diagnostics.
Playback owns buffering, preloading, audio selection, skipping and Timeshift.
Interface & EPG contains guide behavior and appearance plus the audio badge.
Recordings uses the same right pane as General. Keep the Live TV header,
rail and fourth menu position. Focus **Enable recordings** first. While
off, dim all other rows, skip them on the D-pad and avoid probing storage.
Checking storage or changing padding must leave an unset destination unset.
`DvrSettingsRows` shares storage checks
and review with `DvrStorageSettings`. Save valid inline choices immediately
with the current review token. Keep focus on the edited row and always
confirm a locked-profile permission change or a change to existing timers.
Cancel must keep previous values and release any unused grant. Keep Save
and Cancel on the separate first-use editor. Run `DvrSettingsPaneTest` for
delayed profile loading, PIN consent, affected timers, Back and focus.
Check OK on each section and Back from a picker, the last row and the section
menu. Back from a section must refocus its menu row. Left then Right through
the rail must restore the same control. Preserve all saved preferences.

Keep the same `TvStartupScreenRow` under General → Startup and Live TV →
General. Preserve the stored Home and Guide values in `LiveTvExperiment`.
For Fullscreen, `LiveTvRoute` and `TvLiveScreen` restore the authorized
profile’s most recent eligible channel at the live edge, using the owning
playlist’s current catalog. Preserve the visible lineup, playlist-specific
Favorites/All Channels and channel stepping. Back at Now reuses the player
for preview on and closes it for preview off. Never restore archive,
Timeshift delay or Multiview here. Exercise `LiveTvExperimentTest` and
`LiveTvCacheReturnTest` with duplicate IDs, stale history, missing listings,
late profile selection and a failed tune. Check Home when Live TV or all
playlists are disabled and normal guide fallback when history is unusable.
See `tv-startup` for request ownership.

In `TvLiveScreen`, use `GuideLoading` while restoring the lineup. Delay only
the spinner. Reserve the Channel groups button for empty results and show
errors immediately. Check manual and startup entry frame by frame. Run the
slow-provider case in `LiveTvCacheReturnTest` to verify Left and OK open groups.

Keep the standard `LiveGuide.kt` header local to the TV guide. Use
15 sp semibold for the group, a softer playlist label, 30 sp semibold for
the title, 16 sp for channel and time and 17.5 sp for the synopsis. Check
`GuideProgress` on a current listing and verify it disappears in gaps,
history and future listings. Keep the date for other days. Preserve seven
rows in the standard layout and `LiveTitle` on other Live TV screens.

Pass the displayed `Category` from `TvLiveScreen` to `LiveGuide`. Keep
`GuideGroupHeading` left-aligned in group · playlist order. Append the
localized All playlists label only in combined All Favorites and combined
All Channels. Look up missing group IDs in the highlighted channel’s own
playlist catalog. Honor group renames and omit an unknown group. Check the
heading in both combined views, single-playlist Favorites and All Channels,
and a direct group with `LiveTvCacheReturnTest`. Include the same stream ID
in two playlists. With preview on and off, check long group
names and move focus away from the playing channel. Keep the filled favorite
star at the far end of the row and its space empty for other channels.

In combined All Channels and All Favorites, use the channel display name by
itself beside the airtime below the title. Keep the playlist in the standard
group heading and in the compact channel heading when the sidebar and
preview are open. Use `LiveTvCacheReturnTest` to check both combined views.

In `LiveGuide`, `categoriesOpen && options.showPreview` selects the compact
header. Allow two title lines between the channel and time. Fit the synopsis into the
remaining height. Press Left at Now, then Right. Check short and long titles,
missing descriptions and long channel names. Check that the channel and
time each stay on one line and that the grid and preview stay in place.
With preview off, opening Channel groups should keep the standard header.

Keep paging in the focused `LiveGuide` grid, outside both editors. Rewind
(89) pages up and Fast Forward (90) pages down by default. **Interface & EPG →
Reverse guide paging** swaps them. Keep it off by default, persist it per TV
in `LiveTvExperiment`, include it in Guide backups and update `GuideNavigationHelp`
to match. Move immediately, then every 400 ms until release. On a partial page,
land on the first or last channel. Only loop on the next step if enabled. Check both directions,
release, guide time, preview and focus in `LiveTvCacheReturnTest`. Verify
persistence and restore in `LiveTvExperimentTest` and `TvLiveTvBackupSettingsTest`.

In `LiveGuide`, keep OK bound to the cursor at activation. If a direction
and OK arrive before recomposition, consume the pending press once on the
matching channel and time. Discard it if the selection moves or the grid
loses focus. Test `input keyevent 19 23` and `input keyevent 20 23` with
preview on and off. Check rows with and without listings, future details,
and replay eligibility on the selected channel. See the 9A report.

For guide history, preserve the distinction between following the clock and
free scrolling in `GuidePosition`. In `LiveGuide`, tap Left at Now for groups.
The first hold enters history one listing back and ignores repeats until
release. Check that a subsequent Left press and hold scroll normally.
Cross Now in both directions, change rows
and verify Back repins. In `TvLiveScreen`, tap Back after browsing several
hours ahead with Right alone. Verify the grid returns to Now on the same row
without retuning. At Now a short Back press opens Channel groups on the
selected row. A second Back from groups opens the default-on confirmation.
Check both remote Back and system Back. Stay is focused first. Stay and Back
keep the highlighted group, playback and guide selection. Leave releases
playback and exits. Disabling **Confirm before leaving Live TV** skips the
prompt from groups. Back from navigation still returns to groups.
Check `GuideNavigationHelp`, `LiveTvCacheReturnTest` and `LiveTvExperimentTest`.
In `LiveGuide`, keep the ruler clock on local time as the date follows the
browsed window. Check minute changes, 12/24-hour formats and both row heights.
For catch-up entered
from history, keep the original time and viewport in `replayReturn` across
seeks and changing programs. Back restores free scroll on the tuned channel.
Another tap repins at Now. Choosing Live or changing channels clears the saved
time. Run `GuidePositionTest` and check both gestures on a TV.
Read archive days from both Xtream lineup paths. Match API replay flags to
XMLTV by start time. In `XtreamProvider`, convert the panel's local start
to `YYYY-MM-DD:HH-MM` for `replayUrl`. Preserve the minutes and the
scheduled stop for completed programs. Check `XtreamProviderTest` for retention, credentials and
starts at :00, :30 and :35. Compare the opening video of consecutive programs
within the same hour on a TV, including Start from beginning.
Keep the archive URL inside `ChannelTransport`. Check ended and in-progress
programs, the Live action, failure recovery and player release on exit.
In `NowPlayingBanner`, use `GuideProgram.progressAt` for both the normal
and focused bars. At 13:59 of a one-hour show the marker belongs about 23%
across, even with only 15 minutes recorded. Use `seekLimit` for the last
selectable instant. A growing stream may play past the duration reported
when it opened. Check that focusing the marker still starts at the playhead.
In `LiveChannelPlayer`, a playing, growing recording that runs out within
60 seconds of the broadcast returns to live. A forward skip or confirmed
forward seek into the same interval also goes live. Verify an earlier end
or read failure reopens at the saved program minute and remaining offset.
Never use a network error alone to go live. Check the threshold while paused.
Check `ReplayRecovery` for bounded retries and large seek errors after
buffering. Verify pause preservation and cancellation on a new seek, Live,
a channel change or leaving Live TV. Use one stream on the TV.
After a terminal mid-program catch-up failure, `LiveChannelPlayer` offers
Reconnect in the Restart slot in `NowPlayingBanner`. Verify
the controls open with Reconnect focused and one OK press reopens the same
archive at the saved program position even when duration is unknown.
Check `LiveRecoveryPlayerTest` for the failed whole-program fallback.
Preserve normal end-of-program continuation and the separate Live action.
In `LiveChannelPlayer`, keep the 20-second read timeout on the live
MPEG-TS client only. Test a 12-second pause between bursts while video
is buffered and cancel a blocked read on exit. For a device check, enable
`log.tag.SiloraLive` at DEBUG before tuning. Compare `ChannelTrace` read
waits, opens, buffered time and playback state, then restore the tag.
Keep the independent **Nerd statistics** and **Debug logging** switches
off by default in `LiveTvExperiment`. Pass them through `TvLiveScreen` to
`LiveChannelPlayer`. The first adds a `LivePlayerTools` shortcut and
`LiveNerdStatistics` overlay. Back returns to that button. A mapped **Show
nerd statistics** long press also enables counters at tune time for live
channels, promoted tiles and catch-up. Keep the button hidden when its
switch is off.
Back from `LiveBanner.ShortcutStatistics` returns directly to video. Verify one
request sequence, no pause, visible-only refresh and no logcat output
from statistics alone. Debug logging enables both trace tags at INFO.
Preserve the existing per-tag DEBUG overrides. Capture only safe error
categories and HTTP status codes in `ChannelTransport` before redaction.
Keep counters across retries and reset them on a new tune. Run
`LiveRecoveryTest`, `LiveRecoveryPlayerTest`, `LiveTimeshiftTest` and
`LiveTvExperimentTest`. Verify live and catch-up on a TV with both
settings independently enabled and disabled.
In `ReplayPlayback.kt`, keep `replayLoadControl` exclusive to catch-up.
Reuse `PlaybackBufferPolicy` for the memory budget and reserve forward
playback before retaining up to two minutes for short rewinds. Check
`GuidePositionTest` for the budget, the five retry delays and the seek
guard. During a TV check enable `log.tag.SiloraReplay` at DEBUG only for
the test. Restore the previous level afterward. Confirm a buffered rewind
renders without another request. Keep credentials, names, URLs, headers
and raw exceptions out of the trace. `GrowingReplaySource` can extend a
growing MPEG-TS recording on the loader thread. Close each request before
the next and check the returned byte range and 4 KiB overlap. A growing
range with a changed overlap gets one bounded search in a fresh snapshot
from a nearby minute. Keep the full match mandatory, carry over unread
bytes and reset the underlying URL on extractor opens. Preserve the
exclusions for timestamp probes, bounded reads and completed shows. Run
`GrowingReplaySourceTest` with matching, unchanged, shifted and changed
recordings and check the fallback on a TV.
For a network seek, `ReplayWindow` moves the provider-local start minute
and caps a growing request at five minutes beyond now or the scheduled
stop, whichever comes first. A bad partial response can fall back to the
program start once per open. Verify the next retry or distant seek tries
the short URL again. Keep the guide, banner, skip buttons and
recovery on the original program clock. Check the year rollover in
`ReplayWindowTest`, the local seek bounds in `ProgramSeekRangeTest` and
the replay window mapping in `GuidePositionTest`.
Keep **Skip forward interval** under Live TV Playback. `LiveTvExperiment`
stores 15, 30 or 60 seconds on the TV and defaults to 30. In `NowPlayingBanner`,
use this interval for the Forward label, local video and catch-up. Rewind keeps
its own interval. Verify persistence in `LiveTvExperimentTest`.
In `NowPlayingBanner`, keep the near-live check first. Use
`ReplayRequest.nextProgramOffsetMs` for forward skips on the original
schedule, even after a partial seek. A short TS estimate must not change
programs early. In `ReplayTsExtractor`, compare the estimate plus the window
offset with the scheduled length. Keep short seekable maps open until EOF
so buffered video can extend the marker. Keep completed requests out of
the growing range loader. Run `GuideProgramTest` and `GuidePositionTest` and repeat the paused
skip, marker and natural handoff checks in the 9B report.
Run `ReplayExtractorsTest` and verify `ReplayExtractors.kt` with the bundled
Media3 version. A growing TS keeps its seek map, with the first snapshot's
duration available to the banner and the final duration left open until EOF.
Play more than a minute past that first estimate with no stuck playback
error. Check a buffered rewind, a distant forward seek, seeking
before the new start, restart, a paused seek, replay continuation and
a growing archive.
Use `SiloraReplay` to count requests between the seek and the first frame.
In `LiveChannelPlayer`, both natural completion and skipping past the end
must continue catch-up on the tuned channel. Use `GuideSchedules` for that
playlist even when the banner is hidden or the preview is playing above a
different group. Check adjacent programs, a growing recording, a missing
archive and an explicit Live press during a refresh. Check pause and the
remaining skip time across the boundary. A playback error can count as
completion only after video rendered and playback reached the end of an
aired program. See `GuideProgramTest`.

Keep **Preload next catch-up show** on by default on TV. Use
`DEFAULT_PRELOAD_NEXT_REPLAY` for both `LiveGuideOptions` and `LiveChannelPlayer`.
Verify a saved Off choice survives a restart and a Playback restore.
In `LiveChannelPlayer`, only schedule it after a complete
archive has reached EOF and closed its main response. Ignore the TS tail probe,
partial reads and growing snapshots. Keep the existing `GuideSchedules.nextReplay`
and 60-second guard. In `ReplayPreload.kt`, use the same `ReplayMedia` for both
paths. Prepare data in memory with Media3's `DefaultPreloadManager`. A second
paused player interrupted passthrough on SHIELD. Build the compatible player
only after releasing the old player. Verify natural handoff, retained diagnostics,
retry policy after adoption, and cleanup on rejection, timeout, pause, seek,
channel change and exit. Run `LiveTvExperimentTest`, `GuidePositionTest` and
`ChannelTraceTest`. Use `SiloraReplay` to check for preload start, ready and
handoff in order, no repeat open at the boundary and no preload events when
disabled. Recheck completed and still-airing shows after Media3 updates.

Keep the device-local **Settings → General → Experimental → Live TV** toggle off by
default in every build. `LiveTvExperiment` controls both the profile menu and
the Live TV route independently of Watch Party. Disabling Live TV preserves
provider credentials and favorites. `LiveTvExperimentTest` exercises the
settings row and persistence. Keep the Live TV category in `TvSettingsScreen`
behind that toggle, including the category fallback. Run `TvSettingsCategoryTest`.
Keep **Playback → Timeshift** opt-in. Retain the existing
`live_tv_local_timeshift` preference across the rename and keep it independent
of adaptive buffering. `LiveTimeshift.kt` gives Media3
a seekable TS reader over one live connection. Preserve the absolute byte
positions, video timestamp index, decoder preroll and RAM cap shared with
`tvPlaybackBudget`. Use `LiveTimeshiftTest` for wraparound, eviction, one
open across seeks and fallback. On a TV check 15-second skips while playing
and paused, a non-archive channel, Live, preview continuity and an older
archive seek. Count HTTP opens with `SiloraLive` and `SiloraReplay`. Release
the ring on exit. Verify the original 75-second rewind after switching it off.
Preserve Off as the default and migrate enabled TVs to Memory without writing
video to disk. For Storage, use `DEFAULT_REWIND_HISTORY_MINUTES` (120) in
`LiveGuideOptions`, `LiveChannelPlayer` and `RewindStorage`. Preserve saved
30- and 60-minute limits, including during restore. Check these defaults in
`LiveTvExperimentTest` and `TvLiveTvBackupSettingsTest`.
Keep the same themed `LiveStoragePicker.kt` in `LiveRewindSettings.kt`,
`DvrStorageSettings.kt` and the backup flows above. Discover mounted local drives in shared
`LiveStorage.kt`. Bind a direct location to the volume ID and a validated
relative path. Reject ambiguous drives, traversal, hidden folders, Android
app data and symlinks. Never use a drive root as a destination. For
Timeshift and recordings, Default folder uses
private internal storage or the matching USB app directory. Check write,
seek, read and deletion before changing the selection. Preserve the TV
manifest query for `OPEN_DOCUMENT_TREE` and offer a real picker separately.
For Android 11+ sideloaded TV APKs, keep the optional All files access
action on the drive list and after a rejected shared folder. The TV
`build.gradle.kts` gates both `src/androidSideload/AndroidManifest.xml`
and `BuildConfig.ALL_FILES_ACCESS_SUPPORTED`. Verify the merged manifest
includes `MANAGE_EXTERNAL_STORAGE` on sideload and dev APKs and omits it
on bundles and the Play release channel. Require an explicit action
after explaining the app-wide grant. Try the package settings first,
then the general access list. Refresh from Android on resume. A permission
change alone must never save a folder, enable Timeshift, write a backup
or start a restore.
Verify the Google TV stub leaves Browse usable, Back cancels in-flight
checks and saved locations survive relaunch in `LiveStorageTest`,
`LiveTvExperimentTest` and `DvrNavigationTest`. Verify D-pad navigation and
both UI styles on a TV.
Keep the system picker handler in `MainTvActivity` above navigation so it
survives the profile prompt. In `RewindFolder.kt`, only
`INTERNAL_REWIND_FOLDER` selects private `noBackupFilesDir` storage. Unlink
those segments before writing. Resolve direct folders on the original
volume at each rotation. Require persisted local read/write access for
Android trees. The SHIELD rejects writes after unlink on mounted volumes,
so remove each name after the last write. Recover only the exact recorded
temporary file or document after an interruption. All paths encrypt blocks
with an in-memory per-tune key and retain read descriptors until eviction.
Close all files on release. Keep the 512 MiB reserve. `RewindStorage.kt` serializes IO
outside the RAM lock and bounds retained segments per tune. Keep folder
URIs and exception messages out of logs. Run `RewindStorageTest` for 30, 60 and
120 minute limits, rotation, older reads and fallback on drive failure.
On TV, verify actual disk reads beyond RAM, paused seeks, return to live,
cleanup on exit, relaunch with the saved folder, and USB removal. A missing
drive must never silently select internal storage. Leave HLS and catch-up
on their own playback paths.
Keep **Transport method** in `PlaylistDetails` and `PlaylistManager`. Save it
in each encrypted `LivePlaylist` row in `LiveTvStore`. Read the old device flag
from `LiveTvExperiment` via `LiveTvAccount` only for rows missing a transport.
Default new and replacement playlists to MPEG-TS. Check `LiveTvStoreTest`,
`LiveTvExperimentTest` and `LiveTvCacheReturnTest` for migration and independent
changes. `TvLiveScreen` must follow the tuned playlist across preview, full screen,
favorites and recall. `MultiviewSourcesTest` checks that HLS aliases still count
toward connection limits while only MPEG-TS playlists can supply tiles.
`XtreamProvider.streamUrl` selects .m3u8 only for opted-in live playback.
`LiveHls` bounds and masks playlist addresses, follows relative paths after
redirects and cancels the tune's requests together. Check `LiveHlsTest` and
`LiveRecoveryPlayerTest` for URL privacy and fallback to one direct TS stream.
Check playback beyond several playlist refreshes, direct audio, preview handoff,
HLS window rewind in `NowPlayingBanner`, archive restart and return to live.
Keep the MPEG-TS ring and all replay URLs separate from the HLS window.
Keep the versioned `Silora TV/<version>` User-Agent in `liveTvHttpClient` for
`XtreamProvider` API and guide requests and `LiveChannelPlayer` live and
catch-up requests. `LiveRecoveryPlayerTest` checks it on both HLS and MPEG-TS.
Keep `LivePlaybackBuffer` in shared `LivePlaybackOptions.kt` and persist the
startup choice in TV `LiveTvExperiment`. Check the Smart default for missing
or invalid values and preserve saved choices, including the old 3-second
default, with `LiveTvExperimentTest`. Keep **Maximum buffer size** separate
under Playback. Preserve `live_tv_buffer_seconds` and all four `LiveBufferSize`
choices (30, 50 by default, 70 and 90 seconds). Pass the saved choice through
`TvLiveScreen` for live and catch-up, including preloaded recordings. Verify it
in `LiveNerdStatistics` and retain the 30-second limit for secondary Multiview
tiles. Check memory limits and loading with `LiveLoadControlTest` and verify
Playback backup and restore of `bufferSeconds` in `TvLiveTvBackupSettingsTest`.
Keep `LiveLoadControl` scoped to a single tune. In `LiveChannelPlayer`,
prepare immediately. Smart releases on 15 seconds
queued or 3 seconds elapsed from tune start, including preparation and retries.
Keep its stored value (-1) distinct from fixed 3 seconds. Use the shared
values for both settings hints and `ChannelTrace`. Fixed delays wait until
`awaitStart` reaches the elapsed-time deadline. A full buffer must never
shorten that wait. Verify `smart-ready` and `smart-deadline` against the first
`playing` event. Compare startup and sustained reserve separately.
Cancel on retune or disposal. Keep the frame hidden and Recents unchanged
until playable. Preserve local seek and rebuffer thresholds, RAM limits
and `replayLoadControl` startup.
Compare 5 and 10 seconds with `SiloraLive` diagnostics. Check playing time,
reserve, stalls and HTTP opens. Switching between preview and full screen
must reuse the player. Check Tuning, Buffering and Seeking labels and verify
that `SiloraReplay` uses the maximum independently of the live startup choice.
Keep Adaptive buffering on by default in `LiveTvExperiment` and preserve
a saved Off on upgrade and restore. Check D-pad
focus on the two conditional pickers in `TvSettingsScreen` and verify
persistence with `LiveTvExperimentTest`.
Verify both settings round-trip in Playback with `TvLiveTvBackupSettingsTest`.
Keep the original BR2 values in `LiveTvBackupSettings` for omitted fields
(22.5 seconds and 0.970×). Verify with `LiveTvBackupStoreTest`.
Run `AdaptiveLiveBuffer` in `LiveChannelPlayer` only for live tunes with the setting enabled.
Pass the chosen target and speed on tune, retry and promotion from Multiview.
Use `LivePlaybackOptions.kt` for the two targets (25 seconds by default or
22.5 seconds) and speeds (0.950× by default or 0.970×). Preserve saved
choices on both TV and phone. Slow playback when
the 30-sample mean drops more than 2.5 seconds below the selected target.
Return to 1× at the target, on pause, seek, stall or loader limit. Keep the three-second
headroom and roughly 90-second delay cap per connection. Verify playhead progress
before crediting adaptive delay separately from pauses and rewinds in
`LivePlaybackDelay`. Only manual delay drives the live OSD counter, Live and
Skip Forward in `NowPlayingBanner`. Use total delay for program timing, Timeshift
and `LiveNerdStatistics`. Keep the live marker in `LiveBannerState` and
`ProgramSeekRange` at the buffered edge and archive eligibility on wall time.
Local returns to Live preserve the adaptive reserve. Retunes reset both delays.
Keep `AdaptiveLiveAudio.kt` separate from library playback. Share the DD,
DD+ and DD+ Atmos (`AUDIO_E_AC3_JOC`) check between `shouldDecode` and
`retryWithoutDecode`. Require a local decoder and either stereo or verified
5.1 PCM at the source sample rate. Run `AdaptiveLiveAudioTest` for the JOC
layout, sample rate and single retry checks. On a real DD+ Atmos feed,
verify six-channel PCM via AudioFlinger, the output and average in Nerd
statistics, and normal passthrough with adaptive off and in catch-up.
Preserve `standardLiveRenderers` in `AdaptiveLiveAudio.kt` for the
nonadaptive branches in `LiveChannelPlayer`, `LiveTile` and `PhonePlayback`,
and the `ReplayPreloader` builder in `ReplayPreload.kt`. Register the
available FFmpeg extension after platform renderers. Check the order with
`AdaptiveLiveAudioTest`, an AC-3-only channel without system decoding, and
a stereo alternative. Verify Dolby passthrough on supported TV outputs.
Run `AdaptiveLiveBufferTest`, `ProgramSeekRangeTest`, `GuidePositionTest`
and `LiveRecoveryPlayerTest`.
Compare identical bursts on a TV with the option off and on. Check the
program clock, Live, local rewind, preview transitions, reconnect, channel
switch, catch-up at normal speed and one active media request at most.
Keep live reconnects in `LiveChannelPlayer` and `LiveRecovery`. Disable
Media3 loader retries on both live paths. Let queued video drain on a
dropped read, then close the connection and reopen at the live edge.
Keep retry classification inside `ChannelTransport` so the player never
receives a provider address. Run `LiveRecoveryTest` for the five delays,
30-second budget reset, cancellation, read failures and permanent errors.
`LiveRecoveryPlayerTest` counts HTTP requests on both live paths. Keep
live length unknown to Media3 even if the server sends Content-Length.
A TS duration probe can otherwise request a second stream at a byte offset.
Check preview and full screen with a controlled feed. Verify one active
request, the original startup deadline, fresh RAM timeshift data and no
retries after switching channels or exiting. Leave archive recovery alone.
Check the device-local `LiveGuideOptions` defaults and persistence after
relaunch. Verify Up from the first row wraps to the last and Down returns
to the first in `LiveTvCacheReturnTest`. Disable looping and verify focus
stays at each boundary. Repeat in Reorder Channels while browsing and while
carrying a channel. Verify that a move across the boundary keeps the channel
picked up and preserves the relative order of the other rows.
Keep the header free of focus targets. A short Back press from a different
guide time returns to Now. **Hide Channel** takes the old Jump to Now menu slot. With preview off, browsing groups must not start a player. OK on
a current listing opens full screen, and Back from playback releases the
stream. In `LiveGuide`, hiding logos should reclaim the name column space.
Keep **Show channel numbers** on by default in `LiveTvExperiment`. Use
the one-based row in the ordered group, including the reorder draft.
Never use provider IDs or viewport positions. Check persistence in
`LiveTvExperimentTest` and group changes, reordering and wrapping to
10,000 in `LiveTvCacheReturnTest`. In `LiveGuide`, center the number in
the measured width of three tabular digits and fit longer numbers inside
that space. Keep the 6 dp gaps on either side of the logo. Switch between
two- and three-digit group sizes and verify the number's center, logo
and channel name stay put. Check that 10,000 displays in full and hiding
numbers frees the space for names.
Hiding clocks and arrows must leave replay eligibility intact. Check every
combination of two-line names and scrolling. In `LiveGuide`, keep the channel
column, ruler and grid aligned at 250 dp for one line and 272 dp for two.
Keep the two-line column 22 dp wider when adjusting both layouts.
With numbers and logos on, check a row with a visible catch-up clock and a
long name such as `CINEMAX ACTION HD EAST`. With two-line names and scrolling
off, at least `CINEMAX ACTIO` must fit before the automatic ellipsis.
In `LiveGuide.kt`, apply `fadeGuideTitle` only to program text in `GuideCell`.
Check a long title beside one that fits in Outline, Outline + and Solid.
Only the overflowing title fades, on the right for left-to-right
text and on the left for right-to-left text. Check narrow cells and move
focus across rows and times. Preserve the marker, shading, full title in
accessibility text, and `GuideChannelName` ellipsis and marquee behavior.
Fit guide logos inside 42 × 30 dp without stretching them. Check wide and
square logos beside channel numbers and long names.
In `TvLiveScreen`, keep 12 dp guide side margins with preview
on or off. Check that the preview aligns with the right edge of the grid
and returns to the 48 dp Search margin when Search opens. Keep the focus
outline and program cells aligned at both row heights. Record a focused
long name, then change rows and open the sidebar to verify scrolling stops.
Use the normal signed TV build. Preserve the signed-in account and profile
guard in `LiveTvRoute` inside `TvMainShell`. Keep the old outer route in
`TvAppNavigation` for saved stacks. The shell must let the guide handle
Up, Back and long presses. Check `LiveNavigationSidebar` with a second tap
of Left from groups. In `Shortcut`, keep the auto-sized labels measured at
their expanded width behind a start-aligned clip while only icons show.
Only the shortcut should announce the label. Verify opening, closing and
reversing the slide with a live preview, including long labels. Check a
release trace for repeated text layout during the 200 ms animation.
Check the active profile's avatar and visible Movies and Series libraries.
Keep `focusRestorer()` on the `CategoryList` in `TvLiveScreen` to prevent
a brief focus on the first visible group from starting a second scroll.
Repeat Left → Right and Left → Back midway down a long list. Check the
highlighted group's screen position, then return to the original guide
cell without retuning. Run the Leanback check in
`LiveTvCacheReturnTest.returnOpensGroupsAndFavoritesWhileProviderIsBlocked`.
Dismiss the profile
menu back to its shortcut. Open Settings with Live TV selected and check
`LiveGuideVisit` reopens at Now on the tuned channel with the new layout.
Check preview off, disabling Live TV, and player release on tab changes.
Check that **Search** above Live TV in `LiveNavigationSidebar` opens
`LiveSearchScreen` with the full **Live TV Search** title. In `TvLiveScreen`,
use the same tuned player and preview space as Sports Guide for both Search
entry points. Keep the field and filters beside the picture with
`liveGuideHeader`, then span the screen with the tabs and results. Check
both row heights and a full-width header with preview off or no tune.
Preserve keyboard and remote focus. Use `rememberTvVoiceSearch` from
`TvVoiceSearch.kt` for both Live TV Search entry points. Verify Right from the
field reaches the microphone, then Clear. Without a recognizer, skip the
microphone. Only OK on the microphone should start recognition. Check a
nonempty result updates the same query with the playlist filter intact,
cancellation and empty results keep existing text, and no result auto-tunes.

Keep `PlaylistButton` and `SearchButton` in `LiveSearchScreen.kt` on the
sidebar’s `TvNavigationSurface` (see `ui-style`). Open **All playlists**
with two playlists enabled. Move Down and verify the strong fill follows
focus while All playlists keeps the quieter selected fill and border. OK
filters the same query and returns focus to the button. Reopen on the
selected playlist, move to another choice and press Back. The selection
and results should stay put. Check a long name with **Include hidden
channels** visible. Check the selected tab while focus is on a result.

Run shared `LiveSearchTest` and `XmlGuideIndexTest`. Check that search uses the
uncapped enabled catalogs, follows assigned listings and keeps identically
numbered streams in different playlists separate. Scan the saved title
index off the main thread using the same channel order as the original build. Confirm past listings with the target stream's
schedule before offering replay. Check the playlist filter, current and
upcoming details, playback from results and Back to the guide on hardware.
Run `LiveTvCacheReturnTest` and `TvShellFocusStateTest`. Check that enabling
Live TV adds the destination and disabling it removes the destination.
The `livetv` TV screen
owns the provider session. Xtream calls go directly to the provider, and
Media3 receives a credential-free URI. Check `XtreamProviderTest` for request
encoding and safe errors. On a one-connection subscription, switch repeatedly,
verify Back restores the same stream in the preview, then leave Live TV or
background the app and verify that another player can tune.
Keep `LiveTvStore` in the existing encrypted `AndroidServerRegistry.accountScopedKey`
namespace. Explicit sign-out and server removal sweep those slots. Migrate the
old login into the ordered encrypted playlist list in one edit. Share playlist
order, names and enablement by Silo account on this TV. Preserve favorites,
history and channel order per profile and provider lineup on password rotation.
Keep TV sidebar visibility and order in `ChannelGroupLayout` and
`LiveTvStore` under the current profile and lineup, with a separate combined
layout. Remove each playlist's layouts across profiles when removing that
playlist. Keep the encrypted envelope unchanged. In `LiveTvBackup` and the
TV restore preview, payload 3 offers **Group visibility and order** separately
from channel order. Older payloads leave layouts alone. Payload 4 adds
**Custom channel and group names** as an independent profile choice.
Payloads 1–3 and unchecked names leave existing names alone. Verify a
names-only restore with an unmatched playlist and a stale preview. Run
`ChannelGroupLayoutTest` and `LiveTvBackupStoreTest`.

In `TvLiveScreen`, use `ChannelGroups` for sidebar rows and visible return
destinations, including Sports Guide, Recents and restart. Keep the catalog
complete. Check `GroupManagement` and `PlaylistUpdateMenu` with both hold
and ordinary OK. Verify hiding all groups, recovery on a collapsed playlist,
and independent combined rows. In `GroupEditor`, move hidden and visible rows
to both ends, place with OK or Back, save with Back and reset order without
changing visibility. Verify the preview stays connected, a visibility edit
does not save an order, and a refresh preserves edits by ID. Repeat the
navigation and playback return checks in `LiveTvCacheReturnTest`.

Keep **Manage Visibility** in the guide itself, beside **Reorder Channels**
in the channel hold-OK menu. Leave the group sidebar unchanged. In
`GuideChannelMenu`, `LiveGuide` and `GuideEditor.Visibility`, preserve
the highlighted stream, time and preview as hidden rows reappear in order.
Check the eye after the catch-up clock, crossed eyes and dimmed listings,
OK to toggle, paging and Back to Save or Discard. A clean Back should exit
directly. In an all-hidden list, reopen the editor from the empty guide.
In `TvLiveScreen` and `PlaylistGuide.allChannels`, check the one-step hide,
combined views, the visible row limit, channel surfing, wake and restart.
Preserve saved Favorites, history, order, playback and guide assignments.
Run `LiveTvStoreIntegrationTest`, `LiveTvCacheReturnTest` and `MultiviewSourcesTest`.

Use `ChannelGroupLayout.hiddenChannels` for each playlist and profile.
In `LiveSearchScreen` and `LiveSearch`, exclude hidden rows before program
limits and replay checks. In `SportsGuideState` and `SportsPresentation`,
filter counts, affiliate rows and selectable feeds including Multiview.
Check a game with only hidden matches under **Only events with channels**.
Keep **Include hidden channels** off by default and independent per screen
and profile. `TvLiveScreen` saves Search through `LiveTvStore`. Sports Guide
uses `SportsPreferences` for both display and tune checks. Verify opposite
choices on two profiles after closing Search, resetting filters, leaving Live TV
and restarting the app. Toggle each off and check again. Verify the crossed
eye, explicit tuning and returning to a visible guide row. Run
`LiveSearchTest`, `SportsPreferencesTest` and `TvSportsPreferencesTest`.
Backups with hidden streams use payload 5 and an independent restore choice
in `LiveTvBackupSettings`. Keep exporting payload 4 without hidden streams.
Check that older or groups-only restores leave individual visibility intact
in `LiveTvBackupStoreTest`.

In `TvSettingsScreen` keep **Playlist layout** in **Interface & EPG**.
`LiveTvExperiment` defaults to One at a time. Preserve a saved Stacked
choice. Older backups without `onePlaylistAtATime` still restore Stacked
when Guide is selected. Verify with
`LiveTvExperimentTest` and `TvLiveTvBackupSettingsTest`. In One at a time,
`PlaylistSelector` and `GroupEditor` share the order in `ChannelGroups`.
Keep the sidebar header as a single focus target above a divider. Its
arrows gain circles on focus without moving the name. On each Left or Right
tap that switches playlists, check that the matching arrow brightens and its
glow fades, including on repeated taps and in right-to-left layouts. With
only one choice, hide the arrows and highlight the divider on focus.
Check `PlaylistName` with similar names in both views. Verify that “SigmaStreams”
and “SigmaStreams Plus” fit at default text size, and that longer names
keep their suffix when the middle is truncated.
Test playlist cycling with and without combined groups, one playlist,
hidden groups and provider failures. Describe Hold Left in the One at a time
settings footer. Keep the divider directly below the name in both focus
states. In `PlaylistSelector`, use `GuidePress` to switch on a Left tap or
open navigation on a hold, never both. Test key repeats and a down/up
pair without repeats. Right or Back from the
menu returns to the same name. With one choice Left still opens navigation
immediately. Hold OK on a provider name for its update and group menu.
Check Left to navigation, Right to the unchanged grid and reopening on the
active group in `LiveTvCacheReturnTest` and on a TV remote.

Keep **Loop channels and groups** enabled by default. Preserve the existing
`LiveGuideOptions.loopChannels` preference and backup field.
In `CategoryList`, check Up and Down at both ends
of a list longer than the screen. Include collapsed headers in Stacked.
In One at a time, Up on the pinned name reaches Playlists at the bottom.
Down returns to the name, then Down or OK enters the first row. Repeat
after switching playlists and back. With looping off, verify that focus
stops at both ends in each layout. Check that wrapping
never retunes playback. Only a group row can become selected after the focus delay.

Keep **Interface & EPG → Change channel groups on focus** off by default
and independent of **Show channel preview**. In both layouts, `CategoryList`
waits 250 ms while a different group has focus. Skip headers and utility
rows. Cancel on focus loss, navigation or a modal. Use the same `selectGroup`
path as the first OK to save the selection and reset the grid to row one. Keep focus
in the sidebar and leave the playing stream alone. Verify Favorites, All Channels
and a named group with automatic selection enabled and disabled. Keep the
selected state accessible. The first OK keeps focus on the row, including
when automatic selection has already selected it.
The next OK on that row or Right closes the sidebar and focuses the grid.
Moving focus away or opening a group menu starts a new pair of OK presses.
In `LiveTvCacheReturnTest`, check quick scrolling, Right and two OK presses
into the selected group, and held Back returning to the tune.
Preserve the existing `live_tv_guide_preview_groups_on_focus` preference
and the `previewGroupsOnFocus` backup field for `changeGroupsOnFocus`.
Check `LiveTvExperimentTest`, `TvLiveTvBackupSettingsTest` and
`LiveTvBackupStoreTest` for persistence, restore and defaults.

In both playlist layouts, `CategoryList` and `LiveNavigationSidebar` share
`TvNavigationSurface` in `ui/components/TvNavigationSurface.kt` with
`TvTopMenuTab` in `TvTopMenuBar.kt`. Move from the active group
to another row, then Left to Live TV and Up to Search. Focus takes priority
even on a selected row. With automatic selection off, verify that the
selected group and Live TV retain the top menu’s selection fill and border
when focus leaves them. Right should restore the previous row. Check the
collapsed icons and expanded labels. Preserve the existing remote actions.
Keep the guide grid’s separate program focus preference intact.

Keep **Scroll long channel group names** off by default and independent of
channel name scrolling. In `TvLiveScreen` and `GroupEditorList`, use
`guideNameMarquee` from `LiveGuide` on the focused label only. Check both
layouts and group editors with two long names and a short name. Allow
1.2 seconds for movement, then move focus or open a menu. Verify the old
label resets, icons stay fixed and the playlist header keeps its sizing.
Check `scrollGroupNames` persistence and Guide backup defaults with
`LiveTvExperimentTest`, `TvLiveTvBackupSettingsTest` and `LiveTvBackupStoreTest`.

Exercise `PlaylistManager` from Settings and the guide’s category sidebar.
In `ProviderForm`, check D-pad Right and Left between the password and eye,
and OK to show or hide. On Edit, only show a saved password on request
with the same login and an empty draft. Keep it out of the editor. Changing
accounts, switching between saved and typed passwords, submitting or leaving
the app must hide it. Keep the setup window and Edit dialog secure, and
exclude credential fields from saved state. Check enabled
playlists in saved order, all disabled, duplicate logins, removal across profiles and
sign-out in `LiveTvStoreTest` and `LiveTvCacheReturnTest`. Keep the two sets
of update controls in `PlaylistDetails`. `PlaylistUpdatePolicy` is per account
and playlist. Both intervals offer 16 hours and default to 24 hours. Startup
switches default off. Verify progress, channel totals, source failures and
session results under Connection limit, with last success times across restarts.
Keep `EpgProgressLine` in `PlaylistDetails.kt` directly below the EPG action
in `UpdateGroup` and in the guide menu's `PlaylistUpdateSummary`. In Settings,
check that a previous channel result and the Move buttons cannot push the
count below the screen. Keep Back to cancel on the manual action and leave
completed results below Connection limit. `XmlGuideIndex.build` counts complete
XMLTV programmes before channel and date filtering. `XtreamProvider` passes
the callback for both provider and external feeds, including gzip.
`PlaylistRefreshes.loadGuide` samples one shared count per refresh every
250 ms and includes the latest total when each source finishes. Run
`EpgSourceRefreshTest`, `PlaylistRefreshesTest` and `ExternalGuideRequestTest`.
Pause a feed mid-download in both TV entry points. Check the count advances
before completion, survives reopening the guide menu, resets on retry and
leaves multi-source progress, cancellation and failure messages intact.
On success, keep the final `guide.listings` and `guide.sources` in
`PlaylistUpdateSummary` on both TV screens. Check that feeds with 12,345
and 7,655 entries show **EPG Updated - 20,000 listings - 2 sources**.
Also check **1 listing** and **1 source** for a single-entry feed.
Keep the 376 dp width specific to `PlaylistUpdateMenu` in `PlaylistRefresh.kt`
so the sample total fits one line. Other `GuideActionMenu` callers keep the
320 dp default in `GuideChannelMenu.kt`.
Keep Guide days ahead at All available for existing and new playlists. Check
1, 3, 7 and 14 days in shared `XmlGuideIndexTest`, `LiveTvStoreTest` and `LiveSearchTest`.
Apply the future start cutoff to each XMLTV import, individual schedules,
combined listings and search. Keep whole programs and past listings. Verify
`LiveTvStore` retains old files on failed changes, honors interval Off and
rejects late writes from the previous range. Check first use, repeated entry,
overdue work and simultaneous requests
in `PlaylistRefreshesTest`. Keep the activity-scoped `PlaylistRefreshes` shared
between Settings and Live TV. Run the automatic checks from the resumed guide,
never a background alarm. When both updates are due, use the newest complete
catalog for XMLTV even if the playlist request fails. Use each successful
file's own timestamp and back off failed requests independently.
Verify `PlaylistCatalog` preserves group membership, provider order, archive
days, mappings and reusable artwork across restarts in `PlaylistCatalogTest`
and `LiveTvLineupFilesTest`. Keep signed logos in memory. Check focus,
single-stream continuity and distinct failure states on Android TV. Leave
individual Xtream schedule reads and replay authorization independent.

Keep **EPG sources** on the playlist details screen in both entry points.
Default to the existing provider guide. Store source URLs only in the encrypted
account slot. Verify masked entry, list order, disable, re-enable and removal
in `EpgSourceManager`, `LiveTvCacheReturnTest` and `EpgSourceStoreTest`.
Keep the existing provider file and isolate external indexes by playlist and
opaque source ID. Check plain XML, gzip, stale writes, partial failure, retry
timers and account cleanup in shared `ExternalGuideRequestTest` and `EpgSourceStoreTest`
and `EpgSourceRefreshTest`. Verify external requests carry no provider credentials.
Use `EpgIndex` after manual channel assignment. The grid, details, banner
and Search must agree on overlapping times. Never use disabled titles or
an external feed to generate a playback URL or authorize catch-up. Test
inclusive end times, gap filling, search and the tuned channel's archive in
shared `ProgramListingsTest`, `EpgPriorityTest` and `LiveSearchTest`. Recheck SHIELD cold startup and
disk usage with several large feeds.

Keep `PlaylistDetails` reachable through both routes. Check D-pad focus,
Back, cancellation and removal confirmation. On both platforms, read
`LiveTvStore.cachedSubscription` when showing details. Show **Not checked
yet** until playlist setup or a channel update supplies a result. Reuse
the account response from `XtreamProvider.playlistSetup` during setup,
login edits and `PlaylistRefreshes.loadChannels`. Cache only status,
expiration as Unix seconds and maximum connections per account and lineup.
Keep these out of backups. In `PlaylistRefreshesTest`, verify no additional
account calls on navigation or EPG updates, and preserve the last result on
network failure. Never use the cache for playback eligibility or Multiview
admission. Keep `XtreamProvider.connections` fresh for each new tile.
Test expired, rejected, missing and malformed fields in `XtreamProviderTest`.
In `LiveTvStoreTest`, check invalidation after login changes and removal and
check `LiveTvLineupFiles.updateTimes` for the channel and XMLTV snapshots
across profiles, failures, account changes and playlist removal.
In `LiveTvExperiment` and `TvSettingsScreen`, keep **Show combined channel
groups** on by default under **Interface & EPG**. In `TvLiveScreen`, turning
it off hides only the top-level **All Favorites** and **All Channels**.
Keep **Playlists** and both groups inside each expanded playlist. Check
startup, return from Settings, D-pad focus and restoring the switch in
`LiveTvCacheReturnTest` and `LiveTvExperimentTest`. A hidden selection
should open the corresponding playlist group without overwriting saved order.
In `TvLiveScreen`, hold OK on an expanded or collapsed playlist header to
open `PlaylistUpdateMenu` in `PlaylistRefresh.kt`. Reuse the channel menu’s
key handling and the existing `PlaylistRefreshes` reports. Check that the
opening hold never starts a request, a short press still toggles the group,
and Back preserves header focus and an active refresh. Verify each action
targets the named playlist and EPG is unavailable with no enabled sources.
See `LiveTvCacheReturnTest` and `PlaylistRefreshesTest`.
Keep **Guide inactivity timeout** in Live TV guide settings. Verify the
10-minute default and **Off** in `LiveTvExperimentTest`. In `TvLiveScreen`,
time the foreground grid and both sidebars from the last input. Clear the
sidebar when expanding the tuned preview, without selecting a highlighted
group or retuning. In `LiveChannelPlayer`, keep the countdown composed
through buffering and reconnects. Wait for playing video if the deadline
passes during recovery. Check input during recovery, focus loss and disabled
previews in `GuideInactivityTimerTest`.
With favorites in only one playlist, verify the other playlist’s empty
message refers only to that playlist. Global Favorites should still show the
saved channels. Each All Channels view has a 10,000-channel cap. Keep the full catalog
for groups, logos and search. In `TvLiveScreen`, use `PlaylistGuide` per
enabled subscription and `ChannelKey` for cursor, editor, recent tiles and
player identity. Collapse a playlist without losing the tuned preview.
Test two providers with the same numeric stream and group IDs, different
schedule and archive data, and one unavailable provider. Check toggling a
favorite updates both views while channel order stays independent. Migrate
legacy orders and histories in `LiveTvStore`. Keep one 20-channel history
per profile. Verify switching and replay on real subscriptions as well as
the simulated cases in `LiveTvCacheReturnTest` and `LiveTvStoreTest`.
Keep group and visited-channel snapshots in `tv_live_lineups` under the local
server/account and provider lineup. Include that root in
`ServerScopedJsonStatePurger`. Verify that `LiveTvCacheReturnTest` can open
groups and favorites during a stalled refresh and browse after a network failure.
Check the sidebar heading and guide status text against the active TV style’s
background. `LiveColumn` supplies its matching content color.
Preserve the group and Favorites entry points to `LiveGuide`. Load visible
rows first, then prefetch one screen in each direction with two background
requests. In `GuideSchedules`, share `get_simple_data_table` requests for
each stream. Reopen the last full guide before the network refresh.
`GuideIndexData` stores rows, search titles, ordinals, mappings, block offsets
and history flags in one file. Keep the version, bounds, CRC and 192 MiB
limit. In `LiveTvStore`, validate a synced file off the UI thread before
`LiveTvLineupFiles` publishes it by rename within the same directory.
Scope it to the server, account, lineup and source. Keep the old file on
cancellation, a malformed or empty feed, or low storage. Check both
`PlaylistRefreshes` and `GuideSchedules` on restart with the provider offline.
Verify descriptions and genres after scrolling, search beyond 24 hours,
changed channel IDs and manual assignments. Only Xtream can authorize replay.
Check cleanup and late writes with `ServerScopedJsonStatePurgerTest` and
`LiveTvStoreTest`. Use `GuideTitleSnapshot` to fill the grid while the
full guide opens.
Store times, titles, genre IDs and mappings, capped at 4 MiB per playlist
for 24 hours. Keep the two-hour TV span in sync with `GuidePosition`.
`GuideSchedules.prefetch` checks the elapsed slice when the cursor already
has a title. Use only a bounded local lookup for holes there. Preserve
`XmlGuideIndex` and `GuideTitleSnapshot` compatibility, the 48-item large
schedule preview in `LiveTvLineupFiles` and the grid-only title fallback in
`EpgRow` and `ScheduleEntry`. Do not grant archive access or change non-grid
results. Check `EpgPriorityTest`, `GuideIndexCompatibilityTest`,
`GuidePositionTest` and `LiveTvStoreIntegrationTest`. Compare the row and
left-edge states in `SiloraGuide` on page jumps. Honor manual EPG assignments.
Skip background requests when local titles cover the browsed time.
Keep the one-minute disk miss limit for elapsed title gaps. When titles
cover the cursor and elapsed slice, skip saved schedule reads for nearby
offscreen rows, even on catch-up channels. Visible rows still restore the
actual stream's replay flags, including when the guide source is assigned.
Check `LiveTvStoreIntegrationTest.coveredRowsLoadSavedReplayFlagsOnlyWhenVisible`
and `coveredCursorPrefetchChecksTheSavedLeftEdgeWithoutRequestingProviderGaps`.
Let visible rows with titles settle for 350 ms before fetching
details. Check the first visit, restart, rapid reversals and page jumps
with `SiloraGuide` logging. Verify title-only rows in `XmlGuideIndexTest`
and `LiveTvCacheReturnTest`, plus account isolation in `LiveTvStoreTest`.
Restore saved listings through `LiveTvStore` and
`LiveTvLineupFiles` by server, account, playlist and stream. Check cold
starts, stale listings, failed refreshes, playlist removal and repeated
stream IDs in `LiveTvCacheReturnTest` and `LiveTvStoreTest`. To count disk
hits and network requests, enable `log.tag.SiloraGuide` at DEBUG for the
test and restore the original value afterward.
From `GuideChannelMenu`, open `AssignEpgDialog` on a 4K channel. Check the
prefilled search, source group, EPG ID, Back and Use default. Search the
uncapped playlist from `XtreamProvider.guideLineup`. Preserve the original
stream ID for playback, logos and history. In `GuideSchedules`, switch the
XMLTV and Xtream listings together in the guide and `NowPlayingBanner`.
Only matching starts from the original channel may supply replay data.
Keep assignments in `LiveTvStore` per account and playlist across profiles
on the TV. Test reset, cold restart, duplicate stream IDs and playlist
removal with `LiveTvCacheReturnTest`, `GuidePositionTest`, `ProgramListingsTest`,
`XmlGuideIndexTest` and `LiveTvStoreTest`.
In `PlaylistDetails`, put **Genre colors** beside **Enabled in Silora**
in Management to keep subscription details in view. Press Down then Right
from Edit playlist. Keep it out of `EpgSourceManager`. Disable the switch
when the playlist is disabled and keep its value. Verify D-pad selection
and per-playlist persistence through `PlaylistManager.saveItem` in
`LiveTvCacheReturnTest`. In `LiveTvStoreTest`, verify that `LivePlaylist.fromForm`
defaults genre colors to off for new playlists and preserves the saved
choice when editing the same lineup. `rememberLiveTvStore`
passes `LiveTvExperiment.legacyGenreColors` to `LiveTvStore.open` for existing
playlists without the field. Leave that legacy key read-only for other accounts.
In All Channels and All Favorites, check alternating rows with identical stream
IDs and opposite settings, including focus. Verify dialog persistence in
`LiveTvCacheReturnTest`, account isolation in `LiveTvStoreTest` and selective
EPG restore of mixed choices and older BR2 files in `LiveTvBackupStoreTest`.
Under **Interface & EPG**, keep **Program focus**, **Genre markers** and
**Genre fills** independent. In `LiveGuideOptions`, default to Outline and
both switches on. Verify a missing or unknown style falls back to Outline
and saved Outline + and Solid choices survive a restart.
Check all four combinations in `LiveTvExperimentTest` and Guide category
restore in `TvLiveTvBackupSettingsTest`. In `LiveTvBackupSettings.Guide`,
set `plainOutline` for Outline and `solidFocus` for Solid. Reject both flags
set together. Keep the original backup meaning of two absent flags so
Outline + restores correctly even after the TV default changes.
In `TvSettingsScreen.LiveTvGenreRows`, always show both switches and both
percentages. Enable all four only when `LiveTvStore.hasGenreColors()` finds
an enabled playlist using colors on the active account. With none, keep
the playlist hint readable and check Down from Program focus skips all
four rows to Player OSD Style, then reaches Show codec in audio badge.
Check Up in reverse. Change the
last qualifying playlist in General → Playlists and recheck on return.
With fills off, keep both values editable and preview the fill without
changing either switch. **Genre color strength** ranges from 0–100% and
defaults to 25%. **Genre color darkness** ranges from 0–50% and defaults
to 20%. Only dark themes use darkness when rendering the guide.
In `TvSettingsScreen.GenreColorDialog`, open each row and verify focus starts
on that slider. Keep `TvDialog(initialFocusIndex = null)` so an action button
does not take focus on open. Left/Right adjusts sliders in 5% steps and OK
saves. Press Down past the sliders to reach the buttons. **Reset to default**
previews both defaults from `LiveGuideOptions`. Verify Save applies the
preview and Back cancels it.
Check upgrades and persistence after disabling colors in `LiveTvExperimentTest`.
`GuideGenrePreview` reuses `GuideCell` and `guideFocusStyle` for live feedback.
In `guideProgramColor`, darken only the base RGB before blending with neutral.
Keep Entertainment (including game shows) muted red in `LiveGuide.cellColor`
with base `#B43C28`. Compare focused and unfocused cells beside untagged listings.
Check the previous palette at 0% darkness, neutral at 0% strength, and
unchanged light themes regardless of the saved darkness.
In `LiveGuide`, check both sides of Now with focus on a tinted program.
In `LiveGuide` and `GuideGenrePreview`, use `GuideFocusStyle.usesOutline`
for the moving 2 dp border and an 11% wash on dark themes or 15% on light
themes. For both outline styles keep the channel name, number and clock
in the theme accent. Only Outline + draws the channel gradient behind the
rows using the same `outlineBounds` as
`GuideFocus`. Compare Outline on the identical channel and check that its
background matches the unfocused rows while the program stays outlined.
Use `emphasizedRow` only for styling. Keep input, accessibility and the
header on the actual selection. Record held Down and Up on SHIELD and
compare the gradient and border centers frame by frame during scrolling,
reversals and first/last page transitions. Check immediate OK and paging
in `LiveTvCacheReturnTest` and `GuidePositionTest`. Solid paints directly
below the selected title and marker in `GuideCell`, including gap selection.
In `GuideTrack`, select the Solid program using its full listing interval
and keep its fill on the clipped cell. Record Left in guide history and
check that the incoming program has its fill while the viewport animates.
Keep `FontWeight.Normal` on both focused and unfocused listings. Move Left
and Right between a short title and a fading one in Outline, Outline + and
Solid. Verify that the highlight moves and the letters stay in place.
Verify contrasting onPrimary text and marker in Silora Blue and Midnight Cinema.
Check markers at zero strength, untagged programs and mixed playlist opt-outs.
Preserve elapsed shading of 7.5% for dark tints, 16% for neutral dark cells,
62% for light themes and 9% of onPrimary for Solid. Align `GuideNowLine` with
the dot on `GuideRuler`. Check sidebar dimming and both channel editors.
`GuideGenre` IDs are persisted. Read previous title snapshots
without genre bytes and per-stream JSON without genre IDs. In `XmlGuideIndex`
match repeated program categories and keep past tags separate from listings.
In `GuideSchedules` preserve genres by start time across cache refresh and
manual assignments. Use only program metadata from XMLTV or Xtream, never the
playlist group or another channel's archive tags. Verify `LiveGuide` colors on
adjacent sports and news cells, neutral gaps and unknown tags, focus, elapsed
shading and rapid scrolling. Run `XmlGuideIndexTest`, `XtreamProviderTest`,
`GuideProgramTest`, `ProgramListingsTest`, `LiveTvStoreTest` and `LiveTvExperimentTest`.
Match the full XMLTV feed by `epg_channel_id` for groups and favorites.
Preserve the session-scoped `XmlGuideIndex` and its background reads.
`GuideSchedules.listings` seeds the focused and ordinary rows from the
same bounded cache of decoded XMLTV programs, keyed by resolved guide ID.
Keep provider archive permissions separate. In `LiveGuide`, keep vertical
movement synchronized at 158 ms and horizontal movement at 179 ms.
Record repeated Up and Down presses on XMLTV-only listings and check the
third row and its neighbors frame by frame for a transient “No listing”.
Run
`XmlGuideIndexTest` for channel mapping and local-midnight boundaries.
Render timestamps in the TV’s time zone. In `TvLiveScreen`, check that changing
channels in full screen moves guide focus to the new channel at Now on return.
Check `GuidePositionTest`, `XtreamProviderTest` and the
real-lineup checks in `Silora-IPTV-Milestone-3.md`. Keep the tuned channel
separate from the cursor. In `LiveGuide`, Left at the live edge opens
`CategorySidebar`. In `TvLiveScreen`, keep the sidebar and guide on the
same animated offset. Only the header narrows around the fixed preview.
In `LiveGuide.kt`, keep the channel and group labels on the same
`headerLabelStyle`. The title gap depends only on preview visibility
(9 dp with preview, 3 dp without). Press Left and Right at Now with
a short title and one that wraps in Channel groups. Check the first
line’s baseline before, during and after the slide in both channel
name layouts. A second line should grow downwards.
Check that channel names, the time ruler and the grid slide together,
the current cell stays visible and the player keeps running. Check Right
restores the same cell and OK selects Favorites, All Channels,
or a single group. Default All Channels to provider
order, including channels without EPG IDs. Reuse the streamed guide lineup
and its account-scoped cache. Check `LiveTvCacheReturnTest`, `GuidePositionTest`
and `LiveTvStoreTest`. On a fresh `LiveGuideVisit`, enter the EPG directly
at Now. Restore the profile’s selected category key from `LiveTvStore`,
including the playlist and provider group ID. Test global and playlist
Favorites and All Channels, a cached group, disabled or removed playlists
and first use with no history. Sidebar focus alone must leave the selection
intact. Check a single live tune on the last full-screen channel, even if
the saved group excludes it. On entry, focus the last watched channel
when present and the first channel otherwise. In `TvLiveScreen`, keep
`LiveBrowser.select` distinct from `reopenGuide`. A different category
starts with a fresh `GuidePosition` at Now on the first ordered row, even
when it contains the playing channel. Keep `LiveTune` intact. Dismissing
the sidebar or selecting the same category preserves the cursor. In
`LiveTvCacheReturnTest`, check Favorites, All Channels and a provider
group with the playing channel on row 12. Hold Back without tuning,
then return from full screen and verify focus returns to row 12.
In `LiveGuide`,
use `firstGuideRow` from `GuidePosition.kt` to keep two channels above
focus until the final page fills. Test both ends with looping on and off.
Wrap only on a press past an end. Keep short lists in order. Verify that
the names and cells scroll together under a steady third-row outline in
the guide and both editors. Check a carried channel and jumps to either end.
Run `GuidePositionTest` and `LiveTvCacheReturnTest` for position and return.
With channel preview off, restore focus only. Verify Back and Left at Now
both open the sidebar, even when exit confirmation is disabled.
`LiveChannelPlayer` keeps one player and video surface while the guide
switches between preview and full screen. For Milestone 4, verify a fresh
OK tap tunes another channel in the preview and a second tap expands it.
A release from the category sidebar must never tune the new first row.
Keep Back handling above both views in `TvLiveScreen`. Holding Back should
expand the preview exactly once, even while browsing a different group.
Verify that `LiveTune` keeps the original channel list and the player
preserves replay position. With the banner hidden, Back from live playback
focuses the tuned channel at Now using the same third-row rule. Check future listings and duplicate stream IDs across
playlists in `LiveTvCacheReturnTest`. Repeat with history and preview off.
For Recents, keep an explicit Multiview origin or matching playback or guide
lineup. For a history-only match, use `tuneInProviderGroup` in `TvLiveScreen`.
Resolve the stream ID in its own playlist’s catalog and require a listed group.
Save and expand that group. Restore the ordered lineup for channel stepping
during full-screen playback without retuning. Check the `sportsGuideGroup`
cases in `LiveTvCacheReturnTest` with overlapping stream IDs and preview off.
If the browsed group excludes the tune, preserve a valid original group.
In `TvLiveScreen`, share `fallbackGroup` between `expandPreview` and
`reopenGuide`. Fall back to the tuned playlist’s Favorites only for a matching
channel key, otherwise use its All Channels view. A held Back press and the
guide inactivity timeout must save the return group before the viewer
ever reopens the grid. Serialize group saves so a pending browse cannot
overwrite the destination. Stop the app in full screen, relaunch and verify
the playing row in the playlist’s Favorites or All Channels. Test the
same favorite from both groups with combined groups hidden.
Stopping directly in the guide must still preserve the browsed group.
In `LiveTvCacheReturnTest`, run both `holdingBackBeforeRestart` tests,
`returningToARecalledFavoriteUsesItsOwnPlaylistFavorites` and
`favoriteWithSameStreamIdOnAnotherPlaylistDoesNotChangeAllChannelsFallback`.
In `PlaylistGuide`, keep a recalled channel
visible without exceeding the 10,000-row limit or changing the cached catalog.
In `TvLiveScreen` and `LiveGuide`, reserve the 16:9 preview before playback
starts. With `standardPreview`, keep seven 43 dp rows and the 304 × 171 dp
preview. Use `StandardGuideTop` for both the preview and the program
details. Keep 19 dp above them and 9 dp before the time ruler. Check the
bottom focus outline and both editor footers. Check five tall rows with a
288 × 162 dp preview on the SHIELD. With preview off, the grid reclaims the space.
Keep footer instructions only while editing. Check `GuideNavigationHelp`
on the first populated grid and via the last action in `GuideChannelMenu`.
Verify both preview modes, OK and Back, focus restoration and playback.
Keep dismissal in `LiveTvStore` per account and profile on each TV. Run
`LiveTvCacheReturnTest` and `LiveTvStoreTest` and check a cold relaunch.

Hold OK to open `GuideChannelMenu`. Keep the dialog’s key filter ahead of
its clickable rows. Continue holding OK after the menu opens, then release.
The first action must stay focused and favorites must stay intact until a
fresh press. `LiveTvCacheReturnTest` sends repeats to the dialog window
after the grid detects a hold. Check vertical focus skips unavailable
listing actions. Keep `GuideEditor` in the grid, ahead of the guide and
preview shortcuts. Verify temporary checks, category-wide select and clear,
Save and Discard, adjacent swaps and jumps to either end. Keep the preview
running and the browsing time fixed. In `LiveTvStore`, save ordered stream IDs
per profile, lineup and category. Apply them after reading the shared cache
or refreshing the provider. Check new and missing IDs and profile isolation
with `LiveTvStoreTest`. Reopen Favorites, All Channels and a provider group
on the SHIELD after saving.
In `LiveGuide`, always show the clock beside channels with archive days.
For a past program that can request archive access, use the plain title
and place the accessible history icon after the airtime where live
progress appears. Check the header on replayable and unavailable past
listings and on a live listing with progress and minutes remaining.
`GuideTrack` shows plain program titles. Ignore the retired clock preference
on upgrade and restore. Keep the legacy `showCatchUp` field in Guide backup
exports for readers that require it. Keep per-program archive checks in the
selection, details and playback controls. Check
`LiveTvCacheReturnTest.justEndedShowRechecksOnlyTheSelectedChannelAndUpdatesOpenDetails`
for a channel clock with the old preference off, a plain past title and a
catch-up action that becomes available when the provider start arrives even with the flag off. In `GuideProgramDetails`, check past, current
and future entries with a different channel playing. Check the logo, timing, description, available
actions, Back to the highlighted cell and no retune on open. No listing
should still allow channel actions. Keep the library player shortcut
handler out of Live TV. Check `LiveTvCacheReturnTest` and
repeat the remote sequence with a signed TV build. Verify both sizes, Back, and release
on route exit and Home on the SHIELD. On a fullscreen tune, check
`NowPlayingBanner` against the tuned channel’s schedule and Media3 format.
In `LiveChannelPlayer`, keep full-screen playback status in a separate
upper-left overlay. Record restart and a seek. Verify that buffering leaves
the timeline in place and does not reopen a hidden banner. Keep the guide
preview caption inside the rounded preview. Fade the normal live label
2.5 seconds after video renders. Recheck channel changes, replay, recovery
and buffering statuses and return from full screen with the same player.
Verify automatic dismissal and pause/resume. Share `LiveBannerState`
between `TvLiveScreen` and `LiveChannelPlayer`. Back closes the innermost
panel first, hides the banner, then returns to the guide. Check the remote
and system dispatcher. In `LiveGuide`, measure each press from its own first
down event. `LiveTvCacheReturnTest` covers a quick OK sharing downTime with
a held arrow, delayed release delivery and an intentional hold.
In full-screen live TV, `NowPlayingBanner` shows the time range and minutes
remaining beside the channel name and up to three description lines during
`LiveBanner.Info`. Keep the progress bar and controls in the full OSD.
Keep **Player OSD Style** in Live TV → Interface & EPG in `TvSettingsScreen`.
Verify Refined when `LiveTvExperiment` has no saved choice or an unknown
value. Switch to Classic, restart, reopen the picker and check Back cancels.
Test both choices in `LiveTvExperimentTest` and `TvLiveTvBackupSettingsTest`.
Round-trip `LiveGuideOptions.playerOsdStyle` through the Guide category using
the `guide_classic_player_osd` entry in the TV map for Classic. Still read
`LiveTvBackupSettings.Guide.classicPlayerOsd` from early DVR backups.
An absent flag in a TV backup means Refined. Restoring Playback alone
or importing a phone backup must leave the local style in place.

Pass the choice from `TvLiveScreen` through `LiveChannelPlayer` and from
`DvrPlayback` to `LivePlayerPanels.kt`. Keep one `TvPlayerChrome.VideoScrim`
backdrop around the banner and `LivePlayerTools` in every theme. In Refined,
leave 100 dp above the content when space permits. Reach 15% black at 43 dp
and 60% at 108 dp, then darken smoothly to 96.5% at the bottom. In Classic,
keep 36 dp above the banner and 60 dp above Player tools. Check that both
reach 70% black in the first 25 dp, including during the transition and
with the track picker open. Below that fade, interpolate between the banner
(84% halfway down and 95% at the bottom) and tools (94% at the bottom).
In both styles keep the top edge aligned
to the changing panel height and fade the backdrop only on OSD entry and exit.
On bright video, press Down twice from Controls, then Up or Back. Check
that the bottom stays dim throughout the 220 ms transition and focus returns
to the same recent channel. Repeat with no recent channels and in DVR playback
using one Down press. Keep listings available until the outgoing banner
finishes fading. Verify Tools dismissal and the statistics shortcut never
flash the controls. Check the compact panel, controls, tools and track picker
on a letterboxed clip in Silora Purple and Silo. The bars should stay black
while the buttons, focus, timeline and picker surface keep their theme.
On a seekable program, press OK, Up, Up, then Down. Check that the fade
moves with the header and the seek timestamp clears the thumb and controls.
Allow a long expanded description to take space from the top of the fade.
Keep the shared program header mounted during the animated switch from Info
to the controls. `LiveRecoveryPlayerTest` checks the header position partway
through the transition after one OK press. Confirm Play/Pause receives focus
without toggling playback on the TV.
In `NowPlayingBanner`, compare both styles against the original layouts.
For Classic use 28 dp side margins, the original channel casing and the
smaller title. For Refined keep 34 dp side margins. In the shared header, fit
`LiveChannelLogo` into 97 × 72 dp with a 16 dp gap to the text. Verify the
channel name, title and Up Next start 147 dp from the left in both Info
and Controls in Refined, 141 dp in Classic. With no logo, omit the box and
gap so text starts at the panel margin. In Refined, use the brighter of
Highlight and Progress for the uppercase
channel name above the 34 sp title. Preserve the provider's spelling for
accessibility. Keep the original resolution, frame rate and audio badges
aligned on the right beside Up Next. Check long listings with and without logos,
catch-up with and without a following listing and each missing badge.
During replay, base Up Next on the recording's start in both Controls and
ReplayInfo. Verify `LiveRecoveryPlayerTest.replayShowsUpNextAndCanReturnToAnUnconfirmedShowAfterPrevious`.
Hide the row only when it has neither a listing nor any badges. Preserve Play/Pause focus and Recents.
Keep the font override inside `NowPlayingBanner.kt` in `BannerColumn`.
Use the current display density and `TvUiFontScale` from `Theme.kt` for the
compact panel and full live and catch-up controls. Compare both panels at
100% and 115% system text size. Check Record, Restart and LIVE at 960×540 dp
with the selected style's shape and focus outline. Keep the transport centered
when Record disappears. For Classic in `PlaybackBanner`, use equal weights
for elapsed and total time, separate buttons in `TransportControls` and a
LIVE background at one third of the usual opacity. In Refined, emphasize
elapsed time on the left and use one `bannerSurface` for the five keys.
Check focus on the keys and separate actions in both Blueprint and Midnight
Cinema. Keep `LiveIndicator` in the same 78 dp slot as Go live. In Refined,
fade the button background over 150 ms, keeping the red signal and LIVE text
at full strength without a background at rest. In both, skip LIVE in D-pad navigation,
including with an adaptive buffer alone. Verify pause, Timeshift
and catch-up show a focusable Go live button in the same space. Check Go
live after Restart, OK on a catch-up seek to the live edge and a Forward
skip to live. Keep the expanded controls
visible without a fade or a flash of the compact description. Route
`ReplaySession.seek`'s live callback and `NowPlayingBanner` actions through
`LiveChannelPlayer.returnToLive`. Preserve the same `LiveBannerState` in
`TvLiveScreen` so the visibility animation survives the retune. Leave
`ReplayEvent.Live` for automatic completion and the default phone behavior.
Channel changes still open their normal banners. Verify LIVE, Play/Pause
focus and a five-second timeout starting when playback resumes. Run
`ReplaySessionTest`, `LivePlaybackControlsTest` and `LiveRecoveryPlayerTest`,
including `goLiveAfterRestartKeepsTheExpandedBannerThroughoutTheRetune` and
`confirmingCatchUpSeekToLiveKeepsControlsThroughTuningAndUntilTimeout`.
The guide, player tools and regular Silora player still use the system scale.
Keep **Select surround sound track by default** off per TV in Live TV Playback.
Pass `preferSurroundSound` from `LiveTvExperiment` through `TvLiveScreen` to
`LiveChannelPlayer`, `LiveTile` and the `ReplayPreloader` selector factory.
`LiveAudioTrackSelector` prefers supported stereo or, when enabled, surround
before decoding. Preserve explicit audio overrides, muted tiles, language and
audio role tags. Keep Media3's fallback when the preferred layout is missing.
Check both track orders, a single track, unavailable formats and overrides
in `LiveAudioTrackSelectorTest`, and persistence in `LiveTvExperimentTest`.
Verify the selected track on TV with adaptive buffering off and on. Keep
passthrough, the badge preference and ordinary Silo playback independent.

Verify **Show codec in audio badge** defaults off in Live TV → Interface & EPG and
persists through `LiveTvExperiment`. Pass `showAudioCodec` through
`TvLiveScreen` and `LiveChannelPlayer` to `liveAudioLabel`. Switch tracks
and check DD 5.1, DD+ 5.1 and AAC Stereo on both live and catch-up. With
the setting off, keep the speaker icon and layout, hiding the audio badge
when channel count is unknown. Check `LiveTvExperimentTest` on upgrades.
Verify Hold Left reopens Info, then press Up, Up, Down before the
five-second timeout. In `LiveChannelPlayer`, both Hidden and Info allow
stepping through the tuned lineup like Channel +/− during live playback. Check
short presses with and without assigned shortcuts. A custom hold must only
run its assigned action. Press OK to show controls, then Up for details or
Down for recent channels (tools if empty). See `LiveRecoveryPlayerTest`.
In the full-screen `LiveChannelPlayer` remote handler, consume Play/Pause,
Play and Pause after Multiview handling. Act on the first down event only.
Keep explicit Play and Pause idempotent and guard tuning and unavailable
streams. A leaked event can start the library session and interrupt Live TV.
Run `LiveRecoveryPlayerTest.liveRemoteSwitchesChannelsAndRunsShortcutsOnlyWithControlsHidden`.
On TV check key 85 twice, 126 and 127 with controls hidden and visible.
Check audio and video resume on the same channel, then try catch-up.
With controls hidden, check OK, Left and Right on live TV and all directions
and OK on replay. Each should focus Play/Pause without activating it.
In `LiveChannelPlayer`, keep `ProvideTvPlayerChrome` around full-screen
overlays. In `NowPlayingBanner` and `LivePlayerTools`, verify the active
palette on icons, buttons, focus outlines, recent tiles and playback tools.
Keep the trailing controls inset by `DockPadding` inside the clipped
`PlayerDock`. Pause live playback, move Right to Live and check that the
focused pill and its border remain rounded on the right. Keep the central
transport controls centered.
Keep `LiveChannelPlayer` and `NowPlayingBanner` on the same guide rows.
Up from the controls focuses the seekbar when available. A second Up
opens details. In `NowPlayingBanner`, keep one `ProgramProgress` between
the schedule and remaining time. Show the marker and target without
resizing the row. Keep the seek hint inside the fixed-height `PlayerDock`.
Check OK, Up, Up, Down, Down in `LiveRecoveryPlayerTest` and on a TV.
The track and labels should stay put as the description opens and closes.
In `LiveBannerState` preserve the selected show and marker
until OK, Down or Back. In `ProgramSeekRange`, map the full scheduled show
to the track and stop at Live. Prefer `TimeshiftBuffer.seekablePositions`
over eligible same-channel archives and enforce the one-minute guard. Recheck
retention on OK. Moving or canceling a marker must never open a stream.
Check Previous and Next at a gap, at Live, across two retained shows and
in catch-up. Keep Play/Pause centered. Run `GuideProgramTest`, `ProgramSeekRangeTest`,
`GuidePositionTest` and `LiveTimeshiftTest` and verify sequential media opens on the SHIELD.
With both schedules empty after loading, `TimeshiftHour.kt` gives the TV
player a local clock hour only when Timeshift has playable history. Use
the delayed playhead for both the controls and Up. Keep the selected hour
through details and rollover. Check Previous into a partially retained
hour, Next to the following recorded boundary and Back to cancel.
Recheck local coverage on OK. Never use a clock span for archive checks,
Start from beginning, guide listings or navigation across real schedule gaps.
Verify Timeshift off and a scheduled channel in `GuidePositionTest` and
`LiveRecoveryPlayerTest`, then exercise the controls on a TV.
Check the progress fill and seek marker on live and catch-up over light and
dark video, including the stock style and themes with a custom progress fill.
In both OSD styles, check `NowPlayingBanner.kt` → `ProgramProgress` before
pressing Up and after canceling a seek. Only the thumb and readout require
seek focus. With a three-hour show and 20 minutes of manual delay, check
the themed history, lighter seekable footage ahead and dim future. Keep
the red tick at the buffered live edge. Verify that adaptive delay alone
leaves it hidden. Use `ProgramSeekRange.seekableRanges` to keep expired
history, the archive guard and gaps after the last indexed packet dim.
For playing catch-up use `GuideProgram.seekLimit` for the fill and the
broadcast clock for the tick. Check a short snapshot of a growing show,
a paused replay and a completed program without a tick. Run
`ProgramSeekRangeTest`, `GuidePositionTest`, `LivePlaybackControlsTest`
and `LiveRecoveryPlayerTest`.
In `NowPlayingBanner`, read Play/Pause availability before the first focus
request. Reserve automatic focus on Go live for unavailable playback. Let the
controls time out during replay, then open them and press OK to pause.
Hide with Back, reopen, and press OK to resume. Check that the same replay
continues and that selecting Go live still returns to the broadcast.
From live or catch-up with the controls hidden, hold Right to tune exactly
one previous channel live. Test no history, two successive switches, and
normal Right presses in the controls, seek bar and recent row. Keep Channel
+/− in the tuned lineup.
Record a channel in `TvLiveScreen` only after a full-screen frame or promotion
of a playing preview. Check the 20-channel limit, profile and provider
boundaries, restart and sign-out in `LiveTvStoreTest`. Store IDs and names only.
Both the row and recall must tune live, preserve the guide and skip the
current channel. End the row with Clear recents only when there are channels.
Preserve that cell's focus across a trip to tools. In `TvLiveScreen`, queue
`LiveTvStore.clearRecentChannels` with watched updates. Remove only displayed
playlist and channel keys from this profile. Check that OK restores controls
without tuning, Down now opens tools directly and a new tune starts rebuilding
history. Cover persistence, legacy rows, disabled playlists and Favorites in
`LiveTvStoreTest` and remote navigation in `LiveRecoveryPlayerTest`. In `NowPlayingBanner`, keep `PlayerDock` at a fixed height.
Record Down, Up and Back on a TV. Check that the elapsed time and controls
slide up and fade as the tiles enter from below. The header and progress
bar must stay fixed. Check the reverse animation restores the focused control.
Verify focus survives the round trip from a recent tile to
`LivePlayerTools` and back. Check single and multiple caption tracks, Off,
audio choice, unavailable tools and picker cancellation on the same player.
Show Video only for two or more supported video tracks. In `LivePlayerTools`,
preserve Media3 group and index across filtered tracks. Check the explicit
override to distinguish a fixed track from adaptive selection. Auto clears
the video override and keeps video enabled. Run `LivePlayerToolsTest` and
check a multi-track stream on TV for focus, audio, captions and playback
continuity with Nerd statistics enabled and disabled. With one audio track,
one video track and no captions, Down from Recents must focus Settings with
CC and Audio dimmed. Check Up and Back restore the same tile.
With no history, go directly between controls and tools.
In `LivePlayerTools`, keep Settings and Search in the row beside CC and Audio.
Open the existing Live TV Settings category, then verify Back restores the
full-screen tune through `LiveGuideVisit`, including a paused catch-up position
and preview disabled. Search owns remote focus. Keep `LiveChannelPlayer` in
the full-screen session while showing the preview, or behind Search with
preview off. Check tuning and replay captions, then press Back during live
and paused playback. Verify the same position and play state, with no extra
media request or history entry. Selecting a result uses
the normal live or catch-up tune path. Run `LiveTvCacheReturnTest` and check
both shortcuts with a physical remote on a TV.
Up shows details for the tuned program. In `NowPlayingBanner`, keep the
gap above the description inside its `AnimatedVisibility` content. On live
video press OK, Up, wait, then Down. Check that the format badges settle
without a final jump and that Play/Pause regains focus.
For seekable replay, Up first
focuses the marker. Check `ProgramSeekRangeTest` for the seek bounds and
`GuidePositionTest` for marker movement. Verify
hold acceleration, cancellation, a single seek on OK and pause preservation.
After a channel key press, check the new channel's archive days and listing.
Test Restart and Go live. `GuideProgram.rewindLive` targets 75
seconds behind the broadcast on the first press, then rewinds move 15 seconds.
Check an eligible previous program at a boundary and the one-minute minimum
age for restart. In `NowPlayingBanner`, `ReplaySkips` should combine four
rapid taps into one two-minute rewind after 350 ms. Check immediate local
seeks and cancellation on Pause, Record, Go live or leaving the controls. Skip disabled
controls during D-pad navigation. Verify an archive and a live-only channel.
Preserve the animated focus outline and aligned time ruler. In `LiveGuide`,
draw one 50% opacity Now line over the grid using the same position as the
elapsed shading in `GuideTrack`. Check that the line crosses row gaps while
scrolling, ends at the last populated row and disappears when Now is
outside the visible time range. Read
`stream_icon` from the Xtream lineup and reuse it for favorites by stream ID.
`LiveTvStoreTest` covers account-scoped logo caching. Phone support is deferred.

## TV recordings (`tv-dvr`)

Keep the opt-in in `DvrRuntime` local to this TV, off by default even on
upgrade, independent of the profile library, Live TV, Timeshift and backups.
Use `DvrSettingsRows.kt` and `dvr_enable.xml` for the switch and a
confirmation across profiles without revealing their titles. Check that
disabling releases the wake alarm, guide work, warnings and active writers.
Reject late service, receiver and worker deliveries. Preserve playable
footage, destinations, padding and rules. On re-enable, recheck owners,
PIN consent and source access before rearming. Keep account removal and
playlist revocation effective while off. Run `DvrDispatchTest`,
`DvrSessionsTest`, `DvrSettingsPaneTest` and `DvrNavigationTest`.

Keep the recording code in `androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/dvr/`.
`DvrModels.kt` separates timers, rules, destinations, immutable playback ranges,
gaps and outcomes. Keep the Kotlin serialization plugin and its existing Kotlin
version lock. `DvrCapture.kt`, `DvrTs.kt` and `DvrHls.kt` retain complete transport
units and handle bounded cancellation, playlist rollover and missing media.
`DvrStorage.kt` and `DvrStorageUsb.kt` probe the selected destination, reserve
headroom and retain private receipts for files this app wrote. Preserve
non-recursive cleanup. Require matching ownership receipts for every surviving
file, allow a confirmed removal to resume after process loss, and never fall
back to another volume. Count available blocks without reclaiming caches.
In `DvrStorageSettings.kt`, keep Change location available without a
system picker. Use `LiveStoragePicker.kt` and shared `LiveStorage.kt` as
described in `tv-iptv`. Retain the serialized `tree` key and the same
receipt identity for existing recordings. Separate direct paths from
Android URI grants and offer reauthorization only for a real tree. Probe
a folder again when selected after an All files access change. Verify
Cancel and grant refresh in `DvrNavigationTest`. Test
a .ts file in a fresh recording directory on direct paths. Verify the
mounted drive at each checkpoint, keep receipts on loss and never
recreate a missing shared folder. In `DvrPolicy.kt`, count reservations
on the same physical drive across both kinds of folder. Exercise
`DvrStorageUsbTest`, `DvrDispatchTest` and `DvrNavigationTest` plus a cold
restart, recovery, playback seek and deletion on an actual USB drive.
Exercise a delayed but continuous HLS retry as well as an actual missing
sequence. Only the latter should add a gap. `DvrMedia.kt`
exposes only committed ranges to Media3 without credentials or a network URL.

Run `DvrMediaTest`, `DvrMediaSourceTest` and `DvrStorageUsbTest` in the TV
unit tests. Check unaligned stop, interrupted recovery, a seek across a part
boundary, files over 4 GiB, growing playback through finalization, missing
HLS segments, HTTP/1.0 master and rendition refresh, rejected transports, low space, revoked grants and unrelated
files on the destination. Keep the working fixtures and captured media local.

The production recording path is independent of the debug trial. Preserve
`SiloTvApplication` initialization after Koin, the two non-exported components
in `androidTvApp/src/androidMain/AndroidManifest.xml`, `SCHEDULE_EXACT_ALARM`
and the `dataSync` foreground service type and permission. Keep the DVR1A
shell receiver and trial service out of release. Never start an activity or
player from a recording alarm. The wake listener remains opt-in.

- `DvrRepository`, `DvrSessions`, `DvrRuntime`, `DvrControls` and
  `DvrController` bind a private no-backup database to the authorized
  server/account/profile and login generation. Verify PIN and sign-out,
  pairing identity backfill, returning users, storage retry, earlier media
  and safe handling of access changes.
- `DvrSchedule`, `DvrRules`, `DvrGuide` and `DvrGuideWork` keep independent
  timers, rule matches, exceptions and files distinct. TV shares in-flight
  `PlaylistRefreshes` work with the foreground. A closed-app guide update
  must honor the source interval and never consume a foreground startup
  check. Test DST, guide corrections, shortened coverage and new episodes.
- `DvrAlarms`, `DvrQueue`, `RecordingService` and `DvrJob` validate the
  ticket, reserve capacity, release locks and protect the updater across
  bounded retries and finalization. Preserve `DvrPolicy` estimates,
  `DvrConnections` admission and local reconnect holds. Recheck both
  source and storage before releasing a viewer. Do not evict another
  device or automatically retry an unauthorized recording. Preserve the
  release signal across reconnects and use it to shorten the backoff of
  a waiting timer on the same subscription. Verify that `DvrJob` rechecks
  manifests before switching a viewer and `DvrQueue` schedules a single
  passive guide restore per eligible owner.
- Keep the 20-second DVR account timeout in `DvrSource.usage` and
  `XtreamProvider.connections` for both the coroutine and socket read.
  Other callers keep five seconds. Verify that a slow account check can
  succeed, a failed check shows a single provider message, and an actual
  media failure still follows stream recovery. Run `DvrConnectionsTest`
  and `XtreamProviderTest`. Record now can pass the confirmation count to
  its first reservation for up to two seconds with the same owner, ticket,
  login, aliases and viewers and no competing writer. Recheck at reservation
  and fetch fresh usage after a release, a delay, a restart or a retry.
  In `DvrController.save`, only the confirmed owner's single matching
  MPEG-TS guide preview can close before that check. Review and Cancel
  must leave it playing. Test `DvrConnections.releaseMatchingPreview`
  with changed profiles, other channels, aliases, HLS, catch-up, timers,
  Multiview and a competing writer. Never subtract a closing reader from
  the provider total. Capture first-write timing with the preview active
  and then absent on the same channel.

Run the TV `DvrRepositoryTest`, `DvrSessionsTest`, `DvrDispatchTest`,
`DvrScheduleTest`, `DvrGuideTest`, `DvrConnectionsTest` and shared
`PlaylistRefreshesTest`. Check one durable alarm after reboot and package
replacement, zero readers for a cancelled timer, idle dispatch without
a screen wake, delayed counts and playback protection through retries.
While capture is running, check that adjacent timers dispatch even if
Android defers a second idle alarm. Keep the alarm as a backup for a
process exit and never wait for a future timer in an idle service.

Keep TV controls in `ui/screens/livetv`. `DvrHost` gates overlays and player
access by device opt-in and profile. While off, check that only Settings
exposes Recordings, with no sidebar shortcut, markers, warnings, player or
guide actions. D-pad navigation must skip every hidden control. Test Back
after disabling from the library. In `LiveGuide.kt` and `TvDialog.kt`, keep
all four future program actions on one row. Run `GuideProgramActionsTest`
with both Default and Midnight Cinema at 130% text size before scrolling.
`DvrScreen`, `DvrLibrary`, `DvrDetails`, `DvrRows` and
`DvrPlayback` own the library, focus and local playback. Preserve the normal
tap/hold distinction in `GuideChannelMenu`, `LiveGuide`, `LiveSearchScreen`
and `LivePlayerTools`, and keep `LiveNavigationSidebar` and `TvLiveScreen`
accessible with no enabled source. In `LiveNavigationSidebarTest`, keep the
full Profile row visible with Recordings, Movies and Series. Verify all
eleven shortcuts fit at 960 × 540dp, including the focused avatar and
outline. On shorter screens the destinations can scroll above the pinned
Settings and Profile rows. Check `DvrRecordNow`, `DvrTimerEditor`,
`DvrScheduleSearch`, `DvrTimePicker`, `DvrReviewPanel` and `DvrStorageSettings`
with one-off, repeated and series times, overlap, missing USB, disabled
automatic guide updates and denied alarm access. Verify focus and selection
in both plain and glowing styles, localized times, and Back after deletion.

Use `DvrEditor.kt` for the Record now and Add schedule flows through
review and Watch from start. Check the opaque full screen, left controls,
focused details, pinned Save and Cancel, and D-pad access to every field
in long forms. Preserve the separate review and consent checks. Verify
`LiveEventRow` in `TvSportsGuide.kt` and `DvrLibrary.kt` with a valid,
missing and failed full-color channel logo. Resolve artwork inside the
active owner's enabled playlists. Keep URLs out of recording metadata.

Keep the library inline in `TvLiveScreen` beside the same `LiveChannelPlayer`.
Check EPG → Recordings → Back with a moving preview and with previews off.
Preserve the tuned channel even when a different row has focus. Keep the
release for local playback and recording handoffs. Check the shared
`liveGuideHeader`, `SportsButton` and `dvr_library.xml` at 960 × 540dp.
The drive summary in `DvrStorageSettings` reads free space without a write
test. Verify `LiveTvRoute` → `TvMainShell` → `TvSettingsScreen` opens the
real Live TV → Recordings pane once. Return to the same profile's section,
filters and Settings button. Run `DvrSettingsPaneTest` and `DvrNavigationTest`.

Check that `DvrHost` exposes the current profile's destination availability
to `LiveChannelPlayer`. With no destination, skip Record entirely in the
full-screen controls. Keep Record and Recording out of `LivePlayerTools`
even with a destination. Check Down through Recents to Tools and movement
between the remaining shortcuts. With storage configured, press Record
on the main OSD during Timeshift across a guide boundary. Pass the
tuned channel and current wall-clock listing to `DvrVisit.open`, never the
delayed program. In `DvrRecordNow` and `DvrReviewPanel`, verify the displayed
start advances until confirmation while existing recordings retain their
start. Run `DvrNavigationTest`. Keep the live-only buttons out of saved playback.

`DvrPlayback.kt` uses `LivePlayerRemote.kt`, `NowPlayingBanner.kt`,
`LivePlayerTools.kt` and `LiveNerdStatistics.kt` with local playback.
Run `DvrPlaybackTest`, `LivePlayerToolsTest` and `LiveRecoveryPlayerTest`.
Check Info, Controls, seek, tracks, statistics, completion and Back on
saved, partial and growing media. Unavailable actions must be hidden or
dimmed and inert. Verify Live TV and catch-up shortcuts after any merge.
In `DvrPlaybackBanner`, pass the committed seek limit to `PlaybackTimeline`
even with focus on Play/Pause. Check the lighter fill ahead as parts
arrive and after completion. Use playable duration for partial recordings.
Never show a broadcast tick or include scheduled but unsaved time.

Keep the `DvrChangeGuard` warnings on settings, playlist changes, restore,
sign-out and account or server removal. Keep `LiveChannelPlayer` and
`MultiviewControls` admission and release tied to actual player lifetimes.
`LiveMultiview` shares its fresh admission only during open. Count
`ReplayPreload` separately. Phone retains its normal behavior. Preserve
`PlaylistRefresh` activity visits alongside DVR guide downloads. Run
`DvrLibraryTest`, `DvrNavigationTest`, `PlaylistRefreshTest` and affected
TV and shared playback tests. Recheck single-reader local playback, return
to Live TV after failure, updater waiting, and private DVR2–4 qualification.

Check DvrReviewTest and DvrNavigationTest for changes while a review is
open, old and updated guide times, concurrent estimates, unknown space,
grant recovery and focus. Keep the wide, horizontally scrollable action
row opt-in for Guide and recording conflicts. Verify the last button
and the return path on the TV with both plain and glowing focus styles.
A storage warning about a past interruption must not say that a drive
which has since reconnected is still missing.

Exercise DvrConnectionsTest for the deferred HLS handoff. A pending
warning or a writer waiting for a slot must not poll the media playlist.
After the warning, check the master and variant before giving up a viewer.
Refresh provider counts and recheck the destination before releasing.
Verify a running HLS writer can extend without another master request.

Check DvrConnections.warnUpcoming with simultaneous unrelated timers,
a failed storage probe and a last-slot warning on a mirror. LiveChannelPlayer
must claim a promoted Multiview tile before checking admission for a new
reader. Verify a transfer on a full account opens no new stream. In
DvrStorageSettings cancel a blocked picker call as the profile changes,
then check cold cleanup preserves all grants referenced by other owners,
old recordings or Timeshift. See DvrConnectionsTest and DvrNavigationTest.

DvrScheduleTest covers a TS to HLS change, a missing guide, independent
requests on the same airing, edited exceptions, old refresh callbacks and
both activation orders of a paused clock and series. Keep the reviewed
transport on the writer. Check DvrTimerEditor and DvrReviewPanel show that
format before saving. See DvrNavigationTest.

Run adjacent timers in standby on a one-slot fixture that counts a
socket briefly after close. DvrConnections.justReleased is only a hint
to shorten the first delay in DvrJob, never permission to admit a writer.
The account must still report actual capacity before any new reader starts.
Test the same short backoff for viewer handoffs. Check DvrHost warns
which Multiview channel will close and only shows its name to the matching
owner. In LiveChannelPlayer keep the surviving tile and its audio without
a second tune. DvrConnectionsTest includes cross-subscription warnings.

Keep DvrRepository's version 2 summaries and lazy migration. A list or
alarm scan should leave completed extent payloads on disk. Keep unfinished
checkpoints whole across DvrQueue recovery, including two concurrent
restores. Recheck a mounted USB folder with one missing segment file.
Expose intact preceding files without overwriting the full bookmark or
index and refresh after a failed delete. Restore the file and verify full
playback and resume. See DvrRepositoryTest, DvrDispatchTest, DvrMediaTest,
DvrStorageUsbTest and DvrNavigationTest.

Verify DvrHost uses navigation styles for blocked playback, failed
handoffs and library errors. Return to channel must clear any nested
DvrPlayback first. Check DvrReviewPanel and DvrRows with an overnight
window in 12-hour and 24-hour locales. DvrNavigationTest covers the date
break. Retain the storage setup hint about closely spaced starts. Even a
successful exact alarm request can be deferred while the device sleeps.

On a verified return to Home or selection in TvAppNavigation and
MainTvActivity, call DvrRuntime.profileSelected for the same generation.
Never mint this permission on a headless alarm. A retained profile id
without a token cannot unlock a PIN owner. Test a cancelled prompt, a
timed away interval and Every Time while the previously selected profile
is still cached. Keep that profile from consuming the next idle wake
unless recording is authorized. DvrProfileImpactTest checks that only a
generic warning and the viewer’s own storage estimate reach reviews.
DvrPolicy uses eligible timers from the other profiles in admission.

Verify DvrSessions.forDispatch, canRecord and openForRecording across
Every Time, a cold process, an open picker and a switch from A to B. Only
the same signed-in account and a known profile can record in the background.
Require an unlocked profile and its verified profile token to opt in for a
PIN owner. Check DvrStorageSettings, DvrReviewPanel and DvrController.
Revoking this local permission alone must work with a disconnected drive.
Keep the PIN and tokens out of DVR storage. Test removal and sign-out.
Check DvrSessionsTest, DvrRepositoryTest and shared LiveTvStoreTest.
Use accountPlaylists for background work without changing viewer preferences.
DvrQueue, RecordingReceiver, RecordingService, DvrJob and DvrGuideWork must
recheck eligibility. A generation change requires a fresh preflight.
Test a generic last-slot warning in DvrHost with no title, link or skip
action for another profile. DvrConnectionsTest covers distinct readers,
session changes, retries, aliases, pending tiles and warning priority.
Never hand another profile the recording as its live player.

On API 31+
with alarm access denied, a manual capture already claimed may resume
only on a promoted START_STICKY null-intent delivery with an intact
checkpoint, verified source and a free connection. Keep DvrJob admission
and DvrQueue expiry checks together. DvrDispatchTest covers the bounded
restart interval, permission changes, stale delivery, timeout, stop and
missing checkpoint. An ordinary scheduled start still needs alarm access.

DvrJob retries after 2, 4 and 8 seconds. With playable footage, allow
a further 15 seconds and three 30-second waits. Share this limit across
preflight and transfer. Stop on cancellation or the original deadline.
Renew the budget only after the same reader has both run and saved at
least 30 seconds. A stall or burst of old segments cannot reset it.
Exercise repeated disconnects across one show in DvrDispatchTest.
DvrTs and DvrCapture must preserve the good direct prefix when
synchronization is lost and keep rejecting unsupported formats.
For previously playable HLS, skip lost, truncated or dependent segments
to the next independent one. Only committed data resets the idle check.
Six consecutive unusable segments return to the bounded network retries.
Run DvrMediaTest and check decoded frame counts across reconnects.

## TV standby recording trial (`tv-dvr-standby`)

Keep the DVR1A fixture components in `androidTvApp/src/debug`. The TV main
manifest declares the exact alarm and dataSync permissions for `tv-dvr`.
Check the merged release manifest for accidental exposure. The explicit
`DvrTestReceiver` requires `android.permission.DUMP`. Keep `DvrAlarmReceiver`
and `DvrRecordingService` private. A persisted one-shot wake alarm prepares
the writer 15 seconds before the scheduled start. Boot and grant changes
can rearm a pending alarm without opening an activity. Keep startup and
playback independent. See `tv-startup` and `tv-iptv`.

Use a disposable TV debug application ID and
`python3 scripts/dvr-standby-feed.py --bind LAN_IP` on a trusted network.
Send an explicit shell broadcast to
`$PACKAGE/org.siloserver.silo.tv.dvr.DvrTestReceiver` with
`--es command schedule --es host LAN_IP`. Defaults are 300 seconds until
start and 300 seconds of video. Use `status`, `restore` or `cancel` for
pending timers. Verify denial of exact alarm access, stale delivery, cold
process start, both wake settings and offline playback of `files/<id>.ts`.
Compare timestamps, request count, HDMI events, power history and cleanup.
The separate Live TV plan owns qualification and overnight requirements.
Retire the shell-only fixture path when a supported recorder covers them.

## TV startup routing (`tv-startup`)

Keep `MainTvActivity`, `TvStartup`, `TvAppNavigation` and `TvMainShell`
on the ordinary sign-in and profile path, including PIN and background
expiry. Consume the request once, after entry to authenticated Main. Check
that a manual warm launch, task restoration and a Settings return do not
redirect. Give explicit links, pairing, Watch Next, restore, Cast, temporary
handoffs, user navigation and existing playback priority. Cancel old work
on account changes, sign-out and dismissal. See `tv-iptv` for the live path.
In `LiveChannelPlayer`, release on pause as before. If a viewer had already
paused, wait for Play before opening another transport. Keep startup buffer
waits distinct from a viewer pause and do not carry it into a new tune.
Run both paused-return cases in `LiveRecoveryPlayerTest`.

`AndroidTvModule` provides one `TvAutoLaunch` per process. Use a one-use ticket
for background entry. Deliver a genuine wake directly to the resumed
`TvStartup` before the retained player restarts. Keep both opt-ins local,
off by default, below Startup screen in `TvSettingsScreen`. Preserve the TV
manifest’s boot permission and private, disabled-by-default `TvBootReceiver`.
Either choice needs the boot receiver. Wake alone only rearms the listener.
Keep the existing Watch Next receiver and clock events independent.
Compare the boot counter recorded on enable or activity creation. Claim
one unlocked boot within two minutes, ignoring duplicates and Android 15+
force-stop redelivery. Never wait for connectivity, fetch a playlist or
start a playback service in the receiver. Check real cold boots with the
switch on and off, including off with Android access still granted.
`TvAutoLaunchRow` explains optional access. Draw no overlay.
Check real access after returning from Android settings,
on receipt and before routing. Never assume activity launch access implies
permission to start a foreground service. Run `TvStartupTest` and
`TvAutoLaunchRowTest` for stale, denied, cancelled, unavailable and revoked
cases. Verify both manifests and retain the TV activity’s singleTask mode.

Preserve the private TV-only `TvWakeService`, specialUse permission, subtype
and low-impact notification. Check distribution requirements before any
Play submission. Keep runtime system broadcasts and access monitoring
independent of playback, updater, network, profile activity and wake locks.
Require current standby followed by an interactive, unlocked device. Ignore
service starts, screen savers without standby, stale broadcasts and duplicates.
Cancel the brief background launch delay for a returning activity or fresh
viewer input. In `TvMainShell`, `LiveTvRoute`, `TvLiveScreen` and
`LiveChannelPlayer`, wait for routing and profile clearance before resuming.
Reuse a matching tune. Drop stale live entries including those under Settings
before navigating to Home or a different live destination. Test with
`TvWakeTest` and `LiveRecoveryPlayerTest`. Count connections on real sleep
and wake, including wake-only after reboot. Verify immediate opt-out, grant
loss, force-stop and manual rearming without a spurious launch or retry loop.

Retain the twelve combinations of destination and opt-ins in
`TvWakeTest.eachStartupScreenSurvivesEveryBootAndWakeCombination` and the
second sleep during the resume delay in
`anotherSleepDuringResumeGraceSuppressesTheFirstWake`. Check Android access
on both sides of each physical reboot. Verify the selected destination after
profile clearance. Record the wake reason separately for ADB and HDMI-CEC.
A panel power change alone cannot establish that the player entered standby.
In `TvStartupTest`, a link during profile selection must supersede either
automatic request. Keep the single protected profile retry case in
`TvProfileSelectionGridScopeTest` so a failed load cannot bypass the PIN.

## TV display and subtitle sizing (`tv-display`, `tv-subtitle-size`)

- In Playback → Advanced, keep independent resolution and frame-rate settings and
  runtime handling in `DisplayModeSelector.kt`, `HdrDisplayController.kt`,
  `RefreshRateSelector.kt`, settings storage, and TV settings UI. Preserve
  upstream selection/tie-tolerance fixes. Keep the resolution setting local to
  the profile and off by default. Check `DisplayModeSelectorTest` and
  `HdrDisplayControllerTest` for the two independent matching modes.
- Keep TV's **Extra small** (`SubtitleFontSizePreset.XSmall`) option in the player’s
  Subtitles menu and settings picker, persistence, previews, and renderer. Follow
  `SubtitleAppearance.kt`, `AndroidSubtitleTextSizePolicy.kt`, and
  `TvSubtitleAppearanceOptions.kt`. For bitmap subtitles, check `SubtitleManager.kt`.
  `ServerSettingsFlusher.kt` sends Small for the TV-only Extra small preset.
  `AndroidPlayerSettingsStore.kt` restores Extra small from the resolved Small
  value for both profile and device-only saves. The TV's local profile choice
  survives a temporary device override, and a different resolved profile size
  clears that choice. Run the Extra small cases in
  `AndroidPlayerSettingsStoreTest.kt` to check refresh and device override
  removal. Keep the phone's minimum size unchanged.
- Preserve the TV playback-options panel's focus handling and the skip over
  disabled Night Mode controls. Review `TvPlayerHud.kt` and related settings
  controls when upstream changes focus or layout.

## TV Calendar day selection (`tv-calendar-focus`)

In `TvCalendarScreen.kt`, keep the week strip visible when the viewer selects
a date with no titles. Show the selected weekday under the strip and keep
the date focused. Verify Left and Right reach the adjacent dates and Up
reaches the active filter. Select a populated day, open its first poster,
and verify Back restores that poster. Check both paths on Android TV when
upstream changes the week strip or the shelf focus handoff.

## TV episode row focus (`tv-episode-rail-focus`)

In `TvDetailEpisodeRail.kt`, keep the visible card and scroll offset when
`TvEpisodeWindow.kt` prepends a season. A daily show can add more cards than
Compose can find by key near the old index. In `keepEpisodePosition`, match
the offset to its visible item and account for the leading loading card.
Update the scroll position before the lazy row reads the new entries so a
focused card stays attached. Explicit season selections must still work.

Upstream removed the episode window unit test. Verify on Android TV with a series that has
over 200 episodes per season. Open a late episode from Continue Watching,
select an older season, go Back to Home, reopen the episode and press Down
twice. Check that the highlighted episode matches the resume target and
keeps focus after neighboring seasons load. On a fresh visit, move Left
from the first episode into the previous season, wait for the next season
to load, then check Right and an Up/Down round trip. Retire this
workaround when upstream handles large inserts and passes those checks.

## TV Settings focus (`tv-playback-settings-focus`)

Upstream now supplies `TvSettingsPaneFocus.kt`. Use its `TvSettingsPaneList`
for Live TV, Updates and Remote controls alongside the upstream panes.
In `TvSettingsScreen.kt`, keep the detail list state and saved child focus
scoped to the selected category. Returning from the rail with Right or Select
restores the control and scroll position. On fresh entry or if restoration
fails, scroll to the top before focusing the first control.

In Support & About → Diagnostics (`TvDiagnosticsSettingsPane.kt`), keep the row's bring-into-view handling so
the focused control and its status or footer text are visible. The timed
capture action stays mounted as its label changes from **Start Diagnostic
Capture** to **Stop & Review**. Cancel returns focus to **Start Diagnostic
Capture**. Verify these transitions with a TV remote when changing the pane
or the rail-to-pane focus handoff.

In `TvUpdatesSettingsPane.kt`, keep focus on **Authorize Shizuku** while the
permission prompt is open. After a grant, return focus to **Updates** in the
rail when Silora regains window focus and the shortcut disappears.

## TV input settings (`tv-remote`, `tv-keyboard`, `input-scope`)

Keep customizable long-press shortcuts and ordinary short-press behavior,
including contextual limits on actions such as Next Episode. Follow
`TvRemoteShortcutsStore.kt`, `TvRemoteShortcutPressHandler.kt`,
`TvRemoteShortcutsSettingsPane.kt`, `TvPlayerScreen.kt` and `TvPlayerBack.kt`.
Back should close the shortcut sleep timer picker in the video player.
An error screen should skip controls hidden under it. The subtitle toggle
uses `buildTvSubtitleHudOptions` in `TvSubtitleHudState.kt`. Restore a playable
selection by identity, falling back to the first playable option in the
preferred language order.

Keep the Remote Shortcuts category in the TV settings rail. When Live TV is
enabled, keep a separate Live TV playback section and reset.
`TvRemoteShortcutsStore` keeps these mappings beside the regular video mappings
under distinct keys. In `LiveChannelPlayer`, apply assignments in full-screen
live and catch-up playback with the controls hidden or the automatic tuning
banner visible. Hold Left defaults to Show program details. On any assigned
button, `program_details` opens the compact panel via `LiveBanner.Info` on live
and `LiveBanner.ReplayInfo` on catch-up. Preserve the automatic catch-up
timeline. After a live seek into catch-up, a short Up should show controls,
and holding Right on a focused seekbar should scrub. With controls hidden,
Hold Right defaults to tuning the previous channel live.
Check that the settings labels follow `LiveTvShortcutAction.resolve`.
Assign `nerd_statistics` and check direct open and Back with both statistics
and debug switches off in `LiveRecoveryPlayerTest`. In `LiveChannelPlayer`,
keep `ShortcutStatistics` out of the Player tools animation. Check the row
stays absent during dismissal on live and catch-up. Opening statistics from
Player tools must still restore focus to its button on Back (see `tv-iptv`).
Keep counters available on live channels, recordings and preloaded next programs.
Verify one action per hold, ordinary taps, visible OSD navigation, and
profile and reset isolation in `TvProfileInputPreferencesTest`.

Keep App/System search keyboard selection, System as the default, and optional
automatic keyboard opening (default off). In `TvMainShell.kt` and
`TvSearchScreen.kt`, consume each explicit Search entry request once so Back
from a result or a dismissed keyboard cannot reopen it. The Clear button
focuses the field before clearing the query and opens the selected keyboard.
With the keyboard closed, Down from the field reaches the filters. Preserve
physical typing and cursor edits in `TvSearchKeyboard.kt` and
`TvSearchTextEditing.kt`, and check the keyboard state and settings through
`TvSearchKeyboardStore.kt`. Keep upstream voice search integrated with those
keyboard controls, as described below.

`input-scope` is the storage detail for keyboard mode, automatic opening and
remote mappings, not a separate product feature. These values are local per
server/account/profile. `TvProfilePreferences.kt` migrates old TV-wide/profile
values only to the adopting account and responds to identity switches. Follow its account-token
integration in `AndroidTvModule.kt` and `AccountLocalData.kt`; retain the account
isolation/adoption cases in `TvProfileInputPreferencesTest.kt`.

## Requests-first search (`request-search-order`)

Phone Appearance and TV General default **Show available to request first** to off. The shared
preference store clears all saved `.requests_first` choices the first time
it opens after this update, including choices for inactive servers, accounts
and profiles. Write `requests_first_reset_off_v1` in the same edit so choices
made after the reset survive later launches and updates. Use this marker
independently of the retired November 17 migration. Missing identities use the
off default and cannot save unscoped values.

Keep device/server/account/profile isolation, reactive preference/profile
updates and the `AccountLocalData` cleanup registration. Follow phone
`SearchScreen.kt`/`SearchResults.kt`/`SettingsPages.kt`, TV
`TvSearchScreen.kt`/`TvSearchKeyboardSettings.kt`/`TvCatalogGrid.kt`, and
`RequestSearchPreferencesTest`. Preserve server request gating, media filters,
library-duplicate suppression, each section's relevance order and TV focus
navigation for both on/off choices. Only Movies and Series narrow the
request query. Check that Audiobooks and Reading still filter library results
without sending an unsupported request type.

With library-first ordering, keep **Jump to requests** in the phone result
count row and beside the TV filters when a settled search has request results
to show. On phone, fetch request matches from `SearchScreen.kt` before the
`RequestSearchSection.kt` footer comes into view. Verify in `SearchResults.kt`
that the shortcut scrolls with the count, wraps on narrow layouts, and reaches
the footer even when more titles can load. On TV, Select scrolls to the request
section and focuses its first card. Preserve the shortcut and both focus
directions in `TvSearchScreen.kt`, `TvSearchPeopleRow.kt`, and `TvCatalogGrid.kt`.
When People is adjacent, Down from any filter or the shortcut and Up from any
card in the first library row focus the leading visible People card at the
existing scroll position.
If the preferred Down target is unavailable, let directional focus search
find a reachable result.

In `TvSearchScreen.kt`, Up from a library-first request row also focuses the
leading visible People card when People is directly above it. A library grid
or a **Try Again** action between those rows takes precedence. Up from
**Try Again** uses that same People target whenever the People row is present.
Check these paths with the first People card offscreen and verify that the
row keeps its scroll position. For the library grid, check Up from both ends
of the first row.

## Recent searches (`recent-searches`)

`RecentSearchesStore` (android-shared, prefs `silo_recent_searches`) keeps a
JSON list per server/account/profile under `<identity>.recent_searches`. Keep
its `AccountLocalData.PREFS_WITH_ACCOUNT_KEYS` registration and the Koin
singletons in `AndroidModule.kt` and `AndroidTvModule.kt`. Missing identities
read empty and save nothing. Keep the 10-entry limit, the 100-character limit,
whitespace normalization, and case-insensitive deduplication.

Save only on an opened result or an explicit submit. On TV that is
`recordReturn` (every catalog, person and request open) and
`submitCurrentSearch` (Search/Done and voice) in `TvSearchScreen.kt`. On phone
it is the wrapped result, box set, person and request callbacks, `onVoiceQuery`,
and `SearchBar`'s `onSubmit` in `SearchScreen.kt`. Never save from
`onQueryChanged`.

Show the row only while the query is empty. On TV it renders in `SearchStage`'s
`peopleRow` slot, which is inside the grid header item, so it never takes height
from results. `firstContentFocusRequester` points at the first recent chip
while the row shows, and the chips' Up goes to the first filter chip. Selecting
an entry or **Clear all** first claims focus on the filter chips, because the
row leaves composition. On phone the row sits above the initial empty state
only.

## TV voice search (`tv-voice-dialog`, superseded `tv-voice`)

Matt requested retiring the fork implementation on November 11, 2026 after
confirming upstream voice search on his Android 11 Shield. Keep
`TvSearchVoiceController.kt`, `TvSearchVoiceOverlay.kt` and their session tests
retired.

Follow upstream's recognition and provider behavior, including PR #945
(`712ddb547f945222aa45fef473bc873db516f492`, fixes #887).
The active `tv-voice-dialog` entry keeps the direct recognizer's presentation
in the shared Compose `TvDialog`. In `LegacyTvVoiceSearch.kt`, preserve the
listening prompt, partial transcript, error display and app explanation after
microphone permission is denied. Keep the Android permission request in the
platform flow. Check that Cancel and Back release the recognizer and that a
successful result closes the dialog and submits the spoken query.

Keep both manifest queries (`android.speech.action.RECOGNIZE_SPEECH` and
`android.speech.RecognitionService`), optional microphone hardware and upstream's
`RECORD_AUDIO` declaration without an SDK ceiling.

Preserve the `tv-keyboard` integration: close the selected keyboard before voice
launch, update its editable field/cursor on a nonempty spoken result, enforce
the normal query limit and submit library/request searches. Keep upstream's
availability-based mic visibility, unavailable message and in-flight
request-search deduplication.

## Google TV speech-service compatibility (superseded `tv-google-voice`)

Matt requested retiring this extension on November 15, 2026 because upstream
PR #945 supplies the same behavior: Google's selected activity provider
(`com.google.android.katniss`) uses `LegacyTvVoiceSearch.kt` on API 30 and later
when a recognition service is available. Other providers, older Android and
service-unavailable cases retain upstream's activity fallback. Microphone
permission is available on newer Android. The fork's permission-copy override
is removed along with its helper differences.

Compare both helper files and the manifest's speech declarations with the
pinned upstream tree. Preserve upstream's lifecycle, cancellation, permission
and error handling, and query delivery. Use the active `tv-voice-dialog` entry
for the direct recognizer's UI. Keep the former compatibility patch retired.
The earlier Android 14 Streamer success and investigation limits remain in
`docs/maintenance/2026-11-11-streamer-voice-investigation.md`; they are historical
evidence, not validation of a later APK.

## Admin console (`admin-console`)

Follow [Admin console maintenance](../../../../docs/admin-console.md) and the
current contract in `android-shared/src/androidMain/assets/admin/openapi-admin.json`.
Keep the asset source stamp and use `scripts/admin-spec.py` to regenerate the
contract. [Edrock import history](../../../../docs/maintenance/edrock-tracking.md)
records the separately approved imports and their source pins.
Verify the Administrator section in phone and tablet Settings and the switch
in TV General. Preserve the default-off profile menu setting, full server/account/profile
credential scope, primary-profile access checks, stale-response guards and
pagination. The dedicated phone and TV dashboards use `AdminPlaybackSession`.
Keep the `series_name` alias and `episode_name` fallback for older servers,
with `series_title` and `media_title` checked against the current bundled
contract. Keep issue tracker connection creation and editing in web Admin
while Android’s generic form cannot mask plugin-specific secret fields. Prefill
the group mapping form’s enabled switch from the read state and preserve the
loaded source namespace, rule order and ETag guard. Run the Admin contract,
asset, access and pagination checks and the shared playback-session decoding
tests.

The generic Reported issues records display server-supplied diagnostics,
including the latest description, media files, paths and provider IDs. The
poster path is a text field in the same record view.

## Trailers (`trailers`)

Keep embedded YouTube playback, external fallback, and the detail-page Trailer
action. On TV, keep the Trailer button in the detail hero’s last-action focus
restoration. If Trailer disappears, check the fallback in `TvHeroActionFocus`
with a playable season (Play) and an unavailable season (Watchlist). Follow
`YoutubeTrailerActivity.kt`, `YoutubeTrailerLauncher.kt`, both
manifests, `TrailerRail.kt`/`primaryTrailer()`, phone `TrailersRail.kt` and detail
components, and `TvItemDetailScreen.kt`.

Keep **General → Experimental → Show Trailer button** on by default per TV.
`TvTrailerButtonPreference.kt` uses the device's experimental preferences in
`AndroidTvModule.kt`. Check persistence and isolation with
`LiveTvExperimentTest` and `TvSettingsScreen.kt`. Off skips `primaryTrailer()`
and the hero focus stop. Keep the separate rail and phone actions unchanged.
Check Play on movie return, Trailer → Down → Up while available, removal and
reappearance of trailer metadata, and navigation past the absent action.

For the intermittent return stall, preserve `TvPlaybackReturnTrace.kt` in
`TvPlayerScreen.kt`, `TvAppNavigation.kt`, `MainTvActivity.kt`,
`TvItemDetailScreen.kt` and `TvItemDetailViewModel.kt`. Check both settings
in a local **Send Diagnostics Now** review. Look for `TvPlaybackReturn` in
`logs.jsonl` within 12 seconds of exit. Compare actual focus with the request,
trailer availability with the refresh, and input queue delay with player
consumption and late main-thread callbacks. Limit sampling to six navigation
presses and 40 events, ending on navigation or backgrounding. Exclude titles,
IDs and raw key values. Confirm the multi-second symptom before attributing it
to Trailer or retiring the comparison.

Preserve the HTTPS origin/referrer needed by embeds, upstream's external
handoff behavior, local-trailer playback, TV remote controls, close-on-end,
and the phone's More-menu placement when the action row is full. Keep Edrock's
attribution. Use an upstream equivalent if it preserves these behaviors.

## Home progress pages (`home-explore-removal`)

Matt requested edrock `d3d39cec329486198cf914e88bb0b608fa971926` on November 15,
2026. Follow `HomeDismissal.kt`, `SectionBrowseViewModel.kt`, `HomeViewModel.kt`,
phone/TV section-browse routes and screens, and both catalog grids. Carry the
originating Home row's `sectionType` through navigation; library rows and
unrelated sections do not gain a removal action.

Keep the existing dismissal anchors (`progress_updated_at` for Continue
Watching; series ID for Next Up), whole-show removal for episodes and
single-item removal for movies/books. The page removes cards immediately and
restores them on refusal only if the same load still owns the list. Retain the
pending-request guard, captured auth scope and profile-scoped Home notification
and refresh. Verify that pulling to refresh during a dismissal waits for the
reply before reading the row again. Reuse upstream's equivalent if it supplies this behavior.

`SectionBrowseHomeRemovalTest` covers menu eligibility and anchor selection.
`SectionBrowseHomeRemovalIntegrationTest` covers the real catalog/dismissal
transports, rollback after refusal/reload, duplicate requests, profile changes,
Home refresh and audiobook isolation. Existing `HomeDismissal*` tests cover the
Home-row contract. TV focus and menu interaction still need device validation.

## Mobile Watch history shortcut (`phone-watch-history`)

Upstream #1286 removed the personal list menu group. Keep only its Watch history
shortcut. In `AppNavigation.kt`, provide `LocalOpenWatchHistory` from
`LocalProfileSwitch.kt` to open `Route.History`. Keep it independent of the
account sheet opened through `LocalProfileSwitcher.kt`. From the profile menu in
`TopBarActions.kt` and `ProfileMenu.kt`, check that selecting Watch history
dismisses the menu, opens `HistoryScreen` for the current profile and lets
Back return to the previous screen. Check with Live TV and Admin both hidden
and visible. The entry is independent of both. Before retiring the shortcut,
verify the alternate navigation on phone and tablet. A registered route or
a Continue Watching row alone does not provide access to full history.

## Android TV Watch History (`watch-history-paging`)

Fork commit `b2964e389` changes shared `viewmodel/HistoryViewModel.kt` and
TV `ui/screens/personal/TvPersonalScreens.kt`. The empty-page regression
in `HistoryViewModelV2Test` checks that a populated page followed by
duplicate-only and empty pages with advancing cursors still reaches the
next title. It also checks that an invalid cursor surfaces an error.
Use this regression to verify that an incorporated upstream fix is equivalent
before retiring the fork patch.

## TV AI audio source selection (`tv-ai-audio-source`)

In `TvPlayerViewModel.aiAudioSources`, use the playing file's catalog audio
ordinals for **From audio** in `TvAiTranslateDialog`. A remux or transcode
can deliver the selected dub as Media3 group 0 even when it has a different
catalog ordinal. Prefer an in-range desired audio ordinal and reuse
`selectedServerAudioTrackIndex` for the plan and mounted-track fallbacks.
Use the mounted list when the catalog is unavailable. Keep the change
local to the TV AI source picker and preserve the ordinary audio selector.

## Retired AI subtitle entries (`edrock-ai-subs-fixes`, `tv-live-ai-subtitles`)

Matt requested retiring both entries on November 17, 2026 to remove
fork-specific subtitle behavior as a troubleshooting variable. Follow official
upstream for AI creation/recovery, transcription planning, finished-track
inventory handling and phone/TV realtime/player integration. Do not restore
the retired patches during a merge or edrock review without an explicit
reactivation request. This retirement does not depend on upstream providing
equivalents for every former fix or live-cue feature.

`AiTranscribePlan.kt`, `LiveSubtitleOverlay.kt`, `PlaybackLiveSubtitles.kt`
and their fork-only tests were removed. Do not restore the cooldown/job-adoption
API/DI changes, live event handlers/overlays,
completed-event track injection, TV inventory-replan fallback or live/cancel
strings. Use the current upstream subtitle code and tests. Preserve the
active `tv-subtitle-size` entry, the separately restored catalog audio
selection in `tv-ai-audio-source`, and other active player differences.

The [retirement and restoration record](../../../../docs/maintenance/2026-11-17-ai-subtitles-retirement.md)
records the former behavior, original/v42 source commits and validation.
Pre-retirement Silora `a4742bb151958836a8f8e9b741a59c000792b461` contains the
complete former implementation and checklist; local recovery ref:
`refs/codex/retired-ai-subtitles/2026-11-17`.

## Skip Credits (`credits-auto-skip`)

Keep **Use profile setting**, **Never**, **Ask to skip**, and **Skip
automatically** in that order in phone `PlaybackSettings.kt` and
`TvSettingsScreen.kt`. Keep the warning when automatic skipping is active.
In `AndroidPlayerSettingsStore.kt`, retain the device-local `off`, `ask`, and
`auto` values, scoped to the server, account, and profile. **Use profile
setting** clears the local mode and any device override of the profile
boolean. The inherited boolean maps true to automatic skipping and false to
the manual action.

Follow `CreditsSkipMode.kt`, `CreditsAutoSkipController.kt`, `MarkerSkipTarget.kt`,
and the phone and TV player observers. Keep `observeSegmentPill` responsible
for the manual credits action and automatic recaps. Check that only one
controller seeks over credits and that closing credits do not start a second
countdown ahead of the chosen Up Next trigger. Automatic mode seeks to each marked
segment's end once per playback and defers during pauses, loading, scrubbing,
and handoffs. In Watch Party, keep the room-gated manual action for automatic
mode. Use `CreditsAutoSkipControllerTest`, `MarkerSkipTargetTest`, and the credits
inheritance and reset cases in `AndroidPlayerSettingsStoreTest`.

## Up Next (`up-next-setting`, `up-next-fixes`)

Follow `NextUpPromptMode.kt`, `MarkerTimeline.kt`, `NextUpDismissal.kt`, both
player ViewModels, phone `PlayerNextUpScreen.kt`, TV `TvPlayerScreen.kt`, settings
stores, and phone/TV playback settings. Next episode → Off hides the trigger
and timing controls without changing their values. Verify both controls with
Ask and Auto Play and with servers that do not offer Off. The
[Up Next guide](../../../../docs/playback/up-next.md) records the
two trigger modes, eligible-credit filtering, fallback timing, saved wire
values, and dismissal/end-countdown behavior. New settings scopes use Time
remaining, while existing scopes retain their inherited Credits markers mode
or saved selection. Preserve Time remaining → At end for end-only prompts.
Keep the duplicate After playback ends choice retired. Its unreleased `off`
value uses Credits markers without migration, per Matt’s November 8
clarification. Keep the next-item artwork after playback ends. On phone,
canceling the end countdown leaves Play Now available. A viewer seeking
back into the episode, including via remote control, must clear the card.

Retain profile/server/device trigger scope, existing timing overrides, startup
settings readiness, skip controls, manual TV action, and Watch Party transition
ownership. Reset dismissal/manual-card state for each item alongside upstream's
completion state.

Existing coverage includes `MarkerTimelineTest`, `NextUpPromptModeTest`,
`NextUpDismissalTest`, `AndroidPlayerSettingsStoreTest`, and the phone
`PlayerViewModelLoadOwnershipIntegrationTest`. Check TV host-task availability;
the repository disables its release host tests. Device playback requires a real
server/device run and cannot be inferred from source or unit tests.

## In-app updates (`in-app-updates`)

Check phone `PhoneUpdates.kt`, TV `TvUpdatesSettingsPane.kt`, both app build
files, and the `silora-updates` module. Phone bundle builds and the phone release
channel use the stub and exclude the updater library and its install permissions.
Sideloaded phone and TV builds use the same installer and update rules.
Check the Kotlin source directories in `androidApp/build.gradle.kts` when
migrating the Android Gradle plugin. Compile the phone with and without
`-PsiloReleaseChannel=release` and keep installer dependencies out of Play.

- `UpdateState.kt` and `UpdateSchedule.kt` own defaults, the launch-only
  cooldown, custom local-hour scheduling, and disabling automatic installs in
  both unscheduled modes. Keep Off and On launch distinct.
- Keep `UpdateState.releaseForPrompt` in `SiloraUpdates.foregroundPrompt`,
  `PhoneUpdates.Dialogs` and `TvUpdateDialogs`. Off suppresses offers for
  cached and manually discovered builds. Settings uses `state.release` for
  status and manual installation. In `UpdatePolicyTest`, check a relaunch
  with a saved release, a manual check returning the same or a newer build,
  and switching back to On launch or scheduled checks. Off and On launch
  both have zero hours, so compare the interval itself.
- `SiloraReleaseSource.kt`, `UpdateHttp.kt`, and `UpdateInstaller.kt` match
  GitHub Latest, build metadata, APK checksum, expected package and code, and
  the installed signer. Keep per-host backoff and reuse only verified downloads.
- `SiloraUpdates.kt`, `UpdateInstaller.kt`, `ShellPackageInstaller.kt`, and
  `UpdateStorage.kt` handle queued manual actions, snoozes, permission and
  storage failures, and recovery of Standard and Shizuku submissions. Preserve
  the distinction between a cancelled or abandoned session and one whose
  result is still unknown.
- The TV update offer in `TvUpdateOfferDialog` uses `ProvideTvPlayerChrome`
  so the dialog card, text and focused action follow the active UI style.
  Verify a custom palette and initial focus on **Later**.
- Check the one-time standalone updater notice, the opt-in system notification
  after an automatic install, and per-build `What Changed` delivery in
  `SiloraUpdates.kt`. Preserve the shared release highlights asset and the
  phone's picture-in-picture dialog suppression. Check both the Live TV flag
  in `MainActivity.kt` and the solo window in `PlayerActivity.kt`. Read every bullet and omit
  the extended file marker and origin labels on both clients. Keep
  `ReleaseHighlights.kt` and `ReleaseHighlightsTest.kt` in `android-shared`.
  Both clients render section headings in bold above their first bullet. In
  `TvUpdatesSettingsPane.kt`, `TvWhatChangedDialog` opts into reserving action
  space in `TvDialog.kt` and shares `tvDialogScrollIndicators` with
  `TvExpandableSynopsis.kt`. Check short and overflowing notes on TV. Verify
  Up/Down reach both ends with the title, version and focused **Got it** fixed,
  the scroll thumb follows the text, and Select and Back each dismiss once.
  Keep touch scrolling in `PhoneUpdates.kt`.

`UpdatePolicyTest`, `UpdateHttpTest`, `UpdateStorageTest`, and
`ShellPackageInstallerTest` cover these paths. When installer device testing
is in scope, use a signed sideload build.

### Automatic installs during playback

- In `UpdateState.kt`, verify fresh and upgraded devices use 6 hours and 3
  deferrals. Hide both controls when automatic installs or **Wait until
  playback stops** is off. Check saved values, Disabled and Unlimited.
  Keep the deferral count per installed build through restarts and newer
  offers. An idle early retry may install. A retry of a skipped check cannot
  spend a second deferral or force a warning after the final skip.
- In `UpdatePlayback.kt`, check the real service player from both Application
  classes and the independent Live TV owners. Trace TV retunes and Multiview
  in `LiveChannelPlayer.kt`, phone changes in `PhonePlayerLifecycle.kt` and
  background audio. A real exit starts a fresh clock. `RecordingService.kt`
  registers separately so recording always blocks automatic installation,
  even with playback protection off or the budget exhausted.
- In `SiloraUpdates.kt` and `PlaybackInstallGuard.kt`, check both installers
  before downloading, after verification and immediately before submission.
  At either limit, show the verified update through `PlaybackWarning.kt`,
  `TvUpdateDialogs` or the foreground phone window (including `PlayerActivity`).
  Check 60 seconds, focus on **Keep watching**, one deferral until the next
  scheduled check, **Install now**, expiry and a final warning with no deferral.
  Check cancellation, no host, PiP, stale clicks, a new session during the
  write, unknown playback and recording during the warning. Run
  `PlaybackInstallGuardTest`, `UpdatePlaybackTest` and `LiveRecoveryPlayerTest`.

### Updater during episode changes

When upstream changes Up Next timing, shuffle selection, or how the player
switches episodes, review the updater even if Git merges cleanly and upstream
never touches `silora-updates/`. On phone/tablet and TV, trace
`continuesAfterEpisode` from the end-of-episode countdown through the shuffle
request and the start of the next episode. If upstream moves any of those
steps, follow the new playback code and adapt the updater's check.

Keep independent, main-thread `UpdatePlayback` registrations for ordinary
video and Live TV. Check `VideoPlaybackActivity.kt`, `PlayerScreen`,
`TvPlayerScreen`, `LiveChannelPlayer`, `PhonePlayerLifecycle` and both
`PhoneUpdates` variants. The Play variant must compile without the updater.
Sample owners before and after the media controller connects. Preserve
`PlaybackInstallGuard.block` and the final Standard and Shizuku
commit callbacks. Keep the manual installer, opt-out and permissions intact.

Run `UpdatePolicyTest`, `UpdatePlaybackTest`, `AutomaticInstallPlaybackTest`,
`VideoPlaybackActivityTest`, `LiveRecoveryPlayerTest` and
`PlayerViewModelLoadOwnershipIntegrationTest`. With both automatic installation
and **Wait until playback stops** enabled, check a signed test update through
movie pause, episode countdown, delayed shuffle resolution and handoff.
Also check guide and sports previews, retunes, retries, replay, Timeshift,
Multiview and phone PiP. Keep ordinary offers hidden and apply playback limits
during a resumable pause. Verify the next eligible retry after exit, terminal
failure or EOF with no automatic successor. A stale paused service queue
without a video owner must not block that retry.

## Interface styles (`ui-style`)

Select checks by the incoming change. A palette-only change can be checked
in a representative colored preset. When upstream changes layout, focus, or
navigation, exercise each distinct layout that renders the affected surface.

| Incoming change | What to trace in the merged result |
| --- | --- |
| Phone glass and menus | Check `SiloGlass.kt` and `SiloMenu.kt` with the Silo defaults and an active palette. Verify the selected item, border and control colors on both shader and fallback paths. |
| Style selection or Settings | Keep legacy `ui_style` as the fallback and save overrides under the server, account, and profile. Switch profiles, servers, and accounts, then relaunch. Check the phone excludes Spotlight. |
| Home, library, details or shell | Follow the actual route into the stock layout and each affected custom layout. Try an upstream action in Spotlight, Hi-Fi or Video Club where applicable. For grid entry, capture the first focus transition as well as the settled position. |
| Player controls or a new player route | Follow Play/Pause and any new control from the route through its palette provider to the rendered button. Check focused fill, label, outline and progress in Sigma or Pokémon, plus the monochrome Silo fallback. |
| Profile avatars | Check a saved avatar in the ordinary header and profile menu. On a themed avatar button, open the menu and verify that it still shows the saved avatar. |

**Spotlight** is a TV-only choice. Preserve the `spotlight` preference ID and
the phone selector's platform filter. On Home, `TvSkylineSectionFeed.kt` and
`TvMediaRow.kt` render Continue Watching as a vertical queue beside the featured
poster and actions. Reveal the whole panel when focus enters the queue. Keep
server section order, progress and episode spoiler settings, Select/Resume
behavior, and focus restoration. Verify Up from a queue card targets the
previous card, including after scrolling the queue. Right from Resume
returns to the card that opened it. Keep the visible queue window inside
Home's single vertical scroll container and check the empty-queue fallback.
`TvLibraryDetailScreen.kt` shows a non-focusable preview next to the existing
video Browse grid. Verify the preview follows the focused card through
filtering and Back, and that the A–Z rail remains reachable.
In Movies and Series, `TvLibraryDetailScreen.kt` reports Browse and Collections
scroll to `TvMainShell.kt`. Check that the menu stays visible across row one,
scrolls away on row two, and returns on Up to row one or Back to the menu.
On Browse entry and return to row one, anchor the grid at its controls before
requesting poster focus. Record entry to check for a transient menu dismissal.
Use the displayed column count, including Hi-Fi’s single Browse column.
Collection group headers do not count as poster rows. Silo keeps its existing
scroll-driven Browse menu and fixed Collections menu.
TV Search also uses `ReportGridMenuScroll` in `TvTopMenuBar.kt`. Verify the
search field and top menu move together on
the first result row, Up traverses deeper rows, and Back returns to the query.
Open a result and check that Back restores the same poster and viewport.
`TvItemDetailScreen.kt` and `TvDetailHero.kt` use a portrait poster, editorial
column and technical readout while retaining existing actions and episode
navigation. `TvSpotlightPreview.kt` shares artwork and editorial styling.

**Silora Hi-Fi** (`hi_fi`) is a phone and TV preset. Keep `HiFi.kt`'s
passive receiver display, shelf-position needle and title rows. In
`TvSkylineSectionFeed.kt`, Left and Right should tune the marquee to the
focused cover. In `TvLibraryDetailScreen.kt`, Hi-Fi uses the existing video
Browse grid with a single column. Up and Down update the cover on the left.
Verify Sort, Filter, the alphabet rail, long press and focus restoration
after opening a movie. Keep episode spoiler preferences on all preview art
and text. The phone Home readout follows the leading cover and `CatalogGrid.kt`
keeps position-based paging, letter jumps and single-tap entry in its title
list. Wide layouts show a separate cover. Movie details use the smoked
receiver panel while retaining the existing actions and full metadata.
Check the `HiFiWatchStatus` slot in both lists with a three-digit remaining
episode count at 115% text size. It should expand past its 26dp minimum.
Use TV metrics on TV and keep the status on the row so the separate cover
preview has room for metadata without a second indicator.

**Silora Video Club** (`video_club`) is selectable on both Android clients.
`VideoClub.kt` supplies the shelf lips, section tabs, paper labels and case
jacket. On TV, move between posters in Favorites and Library Browse. The
focused cover lifts while its title and year stay on the shelf. Keep the lift
in the draw pass in `VideoClubCoverLift.kt` so Down still targets the next
row and Up returns to the shelf above. With reduced
motion enabled only the label and focus ring should change. Open a movie,
move between Play and the other actions, then check Back restores its poster.
`TvDetailHero.kt` and phone `AdaptiveDetailHero` group movie art and credits
with the existing synopsis and playback controls. Check the compact phone
layout, single-tap opening and equal heights for loaded and placeholder grid
cards when changing `TvMediaCard.kt` or phone `MediaCard.kt`.

**Silora Amber** (`silora_amber`) uses the original layouts and control shapes
on phone and TV. `AmberGlass.kt` draws the flat amber glass with two angular
corner bevels and one tapered reflection. Keep the center clear behind text
and soften the edges over Home artwork. Only the controls use the crystal
texture, `ui_style_amber_control`, loaded at the theme root for this preset.
Check the smaller crystal pattern inside nav pills, Settings rows, Browse
filters and playback actions. On TV, check the focus ring on a movie poster
and the Play button, then verify Back returns to the same poster. On phone,
check light and dark button labels, circular detail actions and the library dock.

Preserve **UI Style** under Settings → Appearance on phone, tablet and TV.
Check `TheatreGlassTokens.kt`, the tablet category rail and `TvSettingsScreen.kt`
with a preset and stock Silo. Follow Libraries into `LibraryToolbar.kt` and
the card menu in `MediaCard.kt`, including Amber controls and Hi-Fi actions.
`UiStyleStore.kt` keeps stable preset IDs in `silora_appearance`. The unscoped
`ui_style` key is the read-only fallback for upgrades. Profile choices use
`AccountScopedKeys.identity` with the complete active entry from
`ServerRegistry`. Both activities observe the effective style at the theme
root. Keep the preferences registered with `AccountLocalData` so account
removal purges that account's choices while preserving the fallback.
`UiStyleStoreTest` covers inheritance, switching, relaunch, incomplete identity
and account cleanup.

Default uses Silora branding. Only Silo uses the original upstream wordmark
in the signed-in header and style settings with the stock palette. Keep each
mark's native aspect ratio. For the Silo preset, use upstream as the reference
when changing appearance, layout, or navigation. Keep a shared fix when a
stock-only path would add substantial maintenance, as with Calendar focus.
The TV Browse menu scrolling away with the posters is an accepted exception.
Silora Blue retains the `silo_blue` preference ID, layered navy, steel-blue
fills and cool focus outline. Verify an existing selection shows Silora Blue
and the 3:1 blue Silora wordmark in phone and TV headers and style settings.
Keep `usesSiloArtwork` limited to Silo in `UiStyle.kt`.
Sigma uses graphite and forest-green fills, a sage
`#A6C9AE` focus outline, and glossy SigmaStreams branding. Silora
Purple uses plum surfaces and lavender highlights. Batman · Comic uses ink-blue
surfaces and gold highlights. Batman · Dark Knight uses charcoal and frosted
steel. Joker uses plum surfaces, crimson accents, and a muted green focus outline.
`BatmanBackdrop.kt` adds the Comic halftone, Dark Knight searchlight, and Joker
lighting to Home and Settings. Silora Red pairs warm charcoal with red focus
fills and outlines. Pokémon uses warm gold gradients, yellow focus fills with
dark labels and thumbnail progress, and red focus outlines. Seahawks uses the
original phone and TV layouts, College Navy surfaces, Action Green accents,
and Wolf Grey focus outlines. Use muted green (`#88B66A`) for thumbnail
progress and show the saved avatar on the profile button. Midnight Cinema uses
warm charcoal control fills and an ivory focus outline. Preserve its upper-right
oval projector glow
and fade into near-black on phone and TV Home and Settings in
`MidnightCinemaBackdrop.kt`. Keep the dark shadow under its TV poster outline
so focus stays visible beside bright artwork. `SettingsPanelGrain.kt` layers
fine, static grain over Midnight Cinema's phone Settings groups and TV Settings
rows, below text and within the panel edges. Aurora uses diffuse teal and blue
light above the poster rows, mint focus outlines, and deep blue-green controls.
Blueprint uses a faint grid near the screen edges, flat slate controls, and a
pale-blue focus outline. `UiStyleButtonShape.kt` supplies its 4dp corner radius for
phone and TV navigation and playback buttons and TV Settings action rows. Match
the TV focus ring to the button shape and preserve control sizes, semantics, and
focus routing. Keep Blueprint's TV focus halo off. These presets use
the saved profile avatar. Keep the Aurora and Blueprint backdrops in
`UiStyleBackdrop.kt`.

In `TvChip.kt`, keep the active filter filled when D-pad focus moves. Use the
palette's focus outline for the remote target. On TV Search, move from All to
Movies, press OK, then move back to All. The fill should move only on OK.
Check Sigma's green fill and sage ring, and the dark edge between the pale
selected fill and white ring in Default and Silo. Library genre and Favorites
filters share this component. Live TV Search follows the sidebar rule below.

Compare the Home screen’s `TvTopMenuTab`, both Live TV sidebars,
Live TV Search (`tv-iptv`) and Sports Guide (`sports-guide`) in Midnight
Cinema. On each screen, `TvNavigationSurface`
gives the focused item a warm charcoal fill, a 1dp
ivory outline and the same glow when the palette enables it. Unfocused
selections use `ChromeSelectedFill` and `ChromeSelectedBorder`. Idle items
show muted labels without a fill or border. Repeat with Silora Amber and
verify its glass texture appears only on focused or selected items.
Check Blueprint’s 4dp corners without glow and the light focus fill
with dark text in Default and Silo. Verify both search fields have one
D-pad target each and neither changes the setup or login fields.

Keep the 1dp stroke in `TvNavigationSurface` inset by half its width for
both focus and selection. Give the glow space inside the scrolling area
with `contentPadding` in `LiveSearchScreen`, `SportsChoices` and
`CategoryList`. Check the first and last playlist in Search and Sports
Guide, both channel group layouts and the Search and profile shortcuts in
`LiveNavigationSidebar`. At 320dpi the straight top and bottom edges of
the Midnight Cinema outline should each span two pixels. Move focus away
and check the retained selection as well.

The signed-in phone and TV headers use themed Silora prism and lettering colors
for Silora Purple, both Batman presets, Joker, Silora Red, Silora Amber, Pokémon, Seahawks
(green prism with silver lettering), Midnight Cinema (ivory), Aurora (mint),
and Blueprint (pale blue).
`scripts/generate-silora-branding.py` generates the themed vectors from
`branding/silora-mark.svg` and `branding/silora-wordmark.svg`. Comic uses the
bat emblem for the top-right profile button, and Pokémon uses a Poké Ball.
Preserve the button's click and focus behavior and the saved avatar inside the
menu and profile picker. See `TopBarActions.kt` and `TvTopMenuBar.kt`.
`UiStyle.kt` supplies the palettes, and `UiStyleSettingsBackdrop.kt` draws the
curved wash for the other tinted styles. Keep the Settings row colors and menu
outlines readable. In `TvRootHeroBackdrop.kt`, check the tinted artwork wash
and navigation fade over bright hero art. The fade ends 32 dp below the bar,
with opacity 0.72 at the top and 0.67 at the 54% stop. Preserve the crisp
outline and soft halo in `FocusModifier.kt`. Keep the default
card scale and reduced-motion behavior. The phone uses the tinted backdrop
and selected-control treatment in Home and Settings. `WatchProgressBar.kt`
uses the focus outline color for watched progress on thumbnails in the tinted
styles by default. Pokémon overrides the progress fill with Pikachu yellow.
Sigma uses a separate muted green `#86AD73` fill and a matching soft halo
around the watched portion. Keep the dark track and the fill's hairline edge
for contrast on bright artwork. Default and Silo use the stock neutral fill.

Movie and series details blend their artwork into the chosen palette in
`DetailPageSurface.kt` and `TvItemDetailScreen.kt`. Preserve the artwork
fade, including the expanded phone hero, and apply the same palette to
playback actions and season and episode selection. Check the pinned Play
button in `DetailTopChrome.kt` and the TV rating action in `TvRatingActionButton.kt`
alongside the other detail controls. See `DetailSharedComponents.kt`,
`EpisodeParts.kt`, `TvSquaredButtons.kt`, `TvSeasonPicker.kt` and `TvEpisodeGapCard.kt`.
Expand and fold a run of missing seasons. Check the missing and upcoming marks
beside the selected fill and TV focus outline. In Spotlight, a gap should
never show playback progress from the previously selected episode.

Switch through the style picker and restart on Pokémon to verify persistence.
Saved selections for the previous Pokémon Red (`pokemon`) and Pokémon Yellow
(`pokemon_yellow`) styles should open as Silora Red and Pokémon, respectively.
Check the wordmarks, themed profile buttons and profile menu access, the Home artwork fade, the Settings wash and
selected controls, and TV D-pad focus on bright and dark cards. Open a movie
from Continue Watching and a series from Next Up. Check the detail backdrop,
Play or Resume, and season and episode selection. Switch back to Default and
Silo to check the stock appearance.


On phone, `PlayerActivity.kt` reads the active profile's style for solo video.
`PlayerDestination.kt` supplies `ProvidePlayerChrome` to that window and to
Watch Party playback inside `AppNavigation.kt`. Check both routes. On TV,
follow the palette from `TvAppNavigation.kt` and the Play/Pause call in
`TvPlayerTransportCluster.kt` to its focus styling. Keep the shared
roles in `PlayerOsdColors.kt` and the client-specific surfaces in
`PlayerChrome.kt` and `TvPlayerChrome.kt`. Check Play/Pause over a bright
frame, scrub the timeline, and open the playback settings. On mobile, open
Audio and Subtitles separately from `PlayerControls.kt`. Check the active
subtitle outline, fine scrubbing in `PlayerProgressBar.kt`, Night Mode in
Playback and the unlock button in `PlayerTouchLock.kt`. On TV, move focus
from Play/Pause into each available Audio, Subtitles and Playback menu beside
the timeline. In `TvPlayerMenu.kt` and `TvPlayerHud.kt` verify that Back restores
the opening control. Exercise the Remote Shortcuts actions and Player Stats.
Verify Sigma's muted green progress fill and sage focus ring, Pokémon's
yellow progress and red focus ring, and the monochrome controls in stock Silo.
Subtitle previews and chapter marker bands retain their own colors.

Keep the TV seek bar glow in `TvSeekbarGlow.kt` tied to `FocusOutline` in
`TvPlayerChrome.kt`. Preserve each bar's original fill and the 60% glow strength
with an 8dp spread. The layers combine to about 32% opacity at the track edge.
In Midnight Cinema and Seahawks, check the played segments in
`TvPlayerScrubber.kt`, skip and hold
feedback in `TvSkipSeekIndicator.kt` and `TvHoldSeekIndicator.kt`, and the
Live TV, catch-up and recording timeline in `NowPlayingBanner.kt`. Check zero
and full progress, chapter gaps and both limits of a live seek window. Only
the played, available spans should glow. Verify Default and Silo stay flat.

Use black `VideoScrim` for the picture behind controls and menus in
`PlayerControls.kt`, `PlayerMenu.kt`, `TvPlayerScreen.kt`, and `TvPlayerHud.kt`.
Check a letterboxed video with Sigma and Silo, including the TV picker.
Bars should stay black at stock opacity settings. Keep `Scrim` themed for
individual badges and notices.

Open the player's Up Next overlay from its transport controls, then check it
again near an episode's end. Verify the backdrop, Play Next Up, Exit Playback,
D-pad focus, autoplay countdown ring and On Deck card progress. Check that
the TV buttons wrap into separate rows when both labels cannot fit. The live
preview should remain visible when the overlay opens before the video ends.
See `PlayerNextUpScreen.kt`, `PlayerScreen.kt`, and `TvPlayerScreen.kt`.


## Android shared test heap (`android-shared-test-heap`)

Keep `maxHeapSize = "1536m"` on `Test` tasks in `android-shared/build.gradle.kts`.
Leave the Gradle daemon and other modules unchanged. Run
`./gradlew :android-shared:testDebugUnitTest :android-shared:testReleaseUnitTest --info`
without a local override. Check for `-Xmx1536m` on the test workers and
verify `PgsSupExtractorTest` and `ParallelRangeTest` in the full run. Retire the
override only after an upstream fix or equivalent heap setting passes both
suites repeatedly.

## Identity and builds (`identity`, `release-tooling`)

Keep Silora's purple/charcoal artwork, launcher icons, TV banner, wordmarks,
startup assets, visible labels, diagnostics/client identity, and
`org.silora.app` in both app modules. Keep existing `org.siloserver.silo`
Kotlin packages and module namespaces; do not perform another namespace cut.
Keep `README-SILORA.md` and the link to it from the upstream-aligned README.
Follow `scripts/generate-silora-branding.py`, `scripts/sync-silora-strings.py`,
and `TvLauncherIconAssetsTest`. `ClientBuildIdentity.kt` avoids repeating the
upstream build number in Settings when the fork version label already has it.

For `identity`, keep the shared `StartupSplashAsset.kt` selection in
`StartupSplashVideo` on TV and mobile. Read the device's current local date
once per splash. Run `StartupSplashAssetTest` for both year boundaries,
time zones and tiers. Preserve the AVC capability check, original playback
timing, sizing, black background and fades. Check both optimized APKs for
`startup_splash.mp4` and `startup_splash_hd.mp4` plus
`startup_splash_christmas.mp4` and `startup_splash_christmas_hd.mp4` in
shared raw resources. The first file in each pair is 720p30 and the second
is 1080p60. Regenerating branding must leave the two supplied Christmas
videos byte-for-byte intact.

Preserve existing fork workflows, signing/version metadata, APK verification,
and Linux/macOS build helpers when resolving overlaps. Local signed builds
retain matching R8 mappings beside their APKs. Relevant files include
`scripts/build-local-release.py`, `scripts/fork-release.py`, `build.sh`,
`build-mac.sh`, `run-manual-release-workflow.sh`, and `.github/workflows/fork-*.yml`.
The fork's `gradle.properties` sets `-Xmx8g` and `-XX:MaxMetaspaceSize=1g`.
The YAML records workflow triggers, and GitHub Actions reports whether they
are enabled. As of December 6, 2026, GitHub reported Silora Daily and the
inherited workflows listed in the manifest as manually disabled.
Follow the [release skill](../../silora-merge-and-release/SKILL.md) for
`--no-publish`, the local reservation and release lock, and the exact-SHA
GitHub and local archive handoffs. Check that new merge-and-release runs
without a route flag follow `--local`, including dry runs and unpublished main
commits. Only explicit `--github` selects cloud compilation for new runs.
Keep saved routes and legacy receipt handling intact.
Preserve the verified GitHub Latest baseline
for the shared What Changed summary, the exact highlights through APK staging
and Discord publication, and the separately generated GitHub commit list.
Keep `--extended-highlights` opt-in and the pre-build wording review in
`references/release-announcement.md` under the release skill. Preserve
`scripts/silora_release_highlights.py`'s marked file format, default limits,
full-embed length check and shared renderer used by
`scripts/announce-silora-release.py`. Check `test-build-local-release.py` and
`test-announce-silora-release.py` for byte-identical local and cloud notes,
hidden marker, origin labels and rejection of oversized announcements.
Keep optional plain `###` headings in extended notes only. Check
`test-fork-release.py` for sections from the verified APKs above the separate
GitHub commit list. Include headings and spacing in the Discord size check.
Use the release scripts' tests for source and archive identity, release order,
dependency retries, and verified announcements.
Preserving these files does not authorize running a release or changing its
schedule, destinations, secrets, or publishing behavior.

Retain dependency verification and test compatibility for the active features.
For a difference outside these IDs or the current user request, establish its
intent before choosing whether to preserve it; do not approve it here.

## Merge maintenance (`fork-maintenance`)

`FORK_DIFFERENCES.md` holds active behavior and its intent references; this file
holds technical pointers. `AGENTS.md` links normal fork development to the
manifest, and `SKILL.md` explains upstream integration decisions. Update the
manifest with explicitly requested new fork work rather than inferring approval
from a source diff, test, or old instruction paragraph. Keep existing automation
schedules, publication permissions, and push boundaries unchanged.
