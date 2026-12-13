# Silora fork differences

This is the maintained inventory of Silora differences from Silo Android. Matt
authorized creating the inventory and updating the merge skill on November 6,
2026. Entries remain subject to his review and corrections; implementation
references identify the code, not proof that he personally authored or requested
every historical change.

## Default and maintenance

Follow upstream behavior outside the active differences below, subject to the
current user request and applicable repository instructions. Requests navigation
has **no fork override**. Do not freeze its current upstream location; follow
upstream's navigation and server gating as they evolve.

Read `AGENTS.md` as development instructions. An old upstream description, old
merge resolution, test expectation, commit author, or changelog entry does not
establish a new intentional fork difference. Integrate upstream instruction
updates with the corresponding code instead of preserving stale descriptions.

- Update this file in the same change as explicitly requested new fork work.
  Record the behavior, reason, request/review establishing intent, implementation
  references, and relevant checks. Keep IDs stable across rebases.
- Routine API adaptations and new files supporting an active feature do not
  require a new product decision. Unexplained behavior differences need review;
  do not silently preserve, discard, or mark them approved.
- When upstream demonstrably replaces a workaround, record the replacement and
  validation, then mark that entry superseded. Keep retired/superseded entries
  with their reasons so later merges do not restore them.
- Formatting changes, test API adaptations, and inherited upstream features are
  not separate product customizations. Tests verify implementation, not intent.

Entries in the active section are the current preservation scope. Source/test pointers and migration
contracts live in the [technical checklist](.agents/skills/silora-upstream-merge/references/fork-fixes.md),
keyed by these IDs. Keep approval and required behavior here rather than adding
competing product requirements to that checklist.

On November 15, 2026, Matt renamed `ai-subtitles` to
`edrock-ai-subs-fixes` to identify the imported fixes and their source. Older
commits may use the former ID. Both this entry and `tv-live-ai-subtitles` were
retired on November 17, 2026; their stable IDs remain in the history below.

## Active differences

| ID | Behavior and purpose | Implementation references |
| --- | --- | --- |
| `ui-style` | Device-local styles for phone and TV. Preserve the [preset and navigation behavior](#interface-style-behavior) on the surfaces each style customizes. | `UiStyleStore.kt`, `UiStyle.kt`; [merge checks by surface](.agents/skills/silora-upstream-merge/references/fork-fixes.md#interface-styles-ui-style) |
| `diagnostics-server-default` | On December 10, 2026, Matt requested **My Silo Server** as the Diagnostics report destination on new Silora phone and TV installs. Existing installs switch to this destination on upgrade, including installations with a saved **Silo Diagnostics** selection. The switch runs once. Users can select **Silo Diagnostics** again, and reports already captured retain their original destination. | `DiagnosticsSettingsStore.kt`, `DiagnosticsModule.kt`, `DiagnosticsPresentationModels.kt`, `DiagnosticsCoordinator.kt`; `DiagnosticsSettingsStoreTest`, `DiagnosticsCoordinatorTest` |
| `in-app-updates` | Silora TV and sideloaded Android phone builds offer Settings → Updates with GitHub release checks, Standard and Shizuku installs, a configurable check interval, and opt-in automatic installation. Matt requested Custom daily checks at a chosen local hour and a 12-hour default for users with no saved interval. Preserve saved interval choices and the last custom hour. Custom scheduling targets the chosen local hour again after a late run or clock change. Matt requested separate unscheduled modes. **Off** checks only when the user selects **Check for updates**. **On launch / manual only** also checks when Silora opens, with a one-hour cooldown after the last release-check attempt on the device, including a failed attempt. Both cancel scheduled checks and turn off automatic installation. **Check for updates** remains available on demand, subject to GitHub backoff. Selecting a schedule again resumes scheduled checks, and users can turn automatic installation back on separately. A previously saved Off stays selected. Matt requested a permission prompt when enabling automatic installs with the Standard installer. If Silora still needs permission, the prompt explains Install unknown apps and opens Android Settings. Dismissing it keeps the preference enabled and Standard installs wait for permission. Matt requested matching install controls on TV and sideloaded phones and tablets. On Android 8 or later, **Install permission settings** appears directly below **Installation method** when Standard is selected and opens Android’s installer permission screen even when automatic installs are off. When Shizuku is selected, its status and authorization controls appear in that spot. The automatic installation, playback protection, and notification switches follow the installer controls. The updater accepts the public stable GitHub Latest release and checks its build metadata, APK checksum, package, form-factor version code, and signer. Release metadata requests time out after 30 seconds each, and APK transfers time out after five minutes. Silora saves GitHub’s retry deadline for the affected host and schedules background retries at or after that time. A verified APK already in the cache can still be installed. Matt requested matching the standalone updater’s **Wait until playback stops** switch. It defaults on, applies to automatic Standard and Shizuku installs, and retains its saved value when automatic installs are off. Turning automatic installation off clears the playback-wait status immediately. Turning it off allows automatic updates during playback and can interrupt it. Both installers check automatic-install eligibility and honor the playback preference before downloading, after verifying the APK, and before submitting a background install. Manual installs proceed on demand. Silora gives deferred installs and transient failures up to three early retries, preserves the configured daily check hour, and reconciles self-replacement. A Shizuku bind timeout releases the attempt immediately. A Shizuku APK write timeout can trigger an early automatic retry after Android confirms the session was abandoned. If the commit command times out or Shizuku disconnects after submission is approved, Silora waits for Android to finish or for the install attempt to expire. An unattended attempt expires after 15 minutes even while Updates stays open. Lost-confirmation recovery and the timeout wait while Android reports an active Standard install session and recheck it after 30 seconds. For download or installer storage failures, Silora releases its update cache, shows **Storage settings**, and skips automatic attempts for that build while free space stays at or below the level recorded at failure. **Install update** can retry immediately. The updater queues one manual action behind ongoing work. Standard installs record their Android session and confirmation phase. After a process restart, a lost confirmation or missing session releases the attempt so the user can retry. On Android 8 or later, Silora also abandons a saved Standard session that never reached submission and makes the update available again. Matt requested **Notify after automatic installs** on November 24, 2026. The device-local switch defaults off. When automatic installation is off, the notification switch is dimmed and disabled. Silora retains the saved notification choice for when automatic installation is turned back on. When enabled and Android allows notifications, Silora posts a system notification after a completed automatic install, including after self-replacement. A foreground dialog offers **Install now** and **Later** while playback is idle. Phone, tablet and TV treat an automatic Up Next countdown after an episode ends and the handoff to its successor as continued playback, including a shuffle waiting for its next pick. This defers both the offer and playback-protected automatic installs. If playback resumes with the offer open, Silora hides it without recording a dismissal or snooze. On phone and TV, **Install now** dismisses the offer when Silora queues the install or opens the permission flow. A manual install clears the snooze for that build after Android accepts the Standard install session or Shizuku reports success. **Later** postpones automatic installation for the offered build. Both installers recheck the snooze before submitting an automatic install. Back and other dismissals close the offer. Matt requested a one-time notice when the standalone Silora Updater is installed. The notice recommends uninstalling it after setting up in-app updates and mentions keeping it to restore older builds. Silora remembers dismissal on the device and shows an available-update dialog first. When a signed build includes release highlights, **What Changed** shows the installed build version and the shared Discord summary on the first eligible launch after an update. **Got it** dismisses it for that build. The device-local **Show What Changed after updates** switch in Settings → Updates defaults on. Fresh installs and builds without highlights skip it. Phone suppresses updater dialogs in picture-in-picture. Phone bundle builds and the phone release channel exclude the updater and its install permissions. | `silora-updates/`, `TvUpdatesSettingsPane.kt`, `PhoneUpdates.kt` |
| `identity` | Silora's purple/charcoal identity, launcher/startup artwork, visible labels and `org.silora.app` distinguish this fork from official Silo. Retain upstream Kotlin namespaces and separate phone/TV module namespaces. Settings displays the build number once when the fork version name already contains it. | `b3bad886b`, `76ebfb623`, `687d5d236`; `AndroidDeviceMetadataProvider.kt`, `ClientBuildIdentity.kt`, `scripts/sync-silora-strings.py`, distinct `silora_` resources and `docs/i18n.md` preserve app identity alongside the upstream translation catalog |
| `hevc-levels` | **Ignore HEVC Level Limits** defaults on to allow a decode attempt despite level tags. Omit only HEVC level bounds in playback/download capability reports; retain other capability checks, saved integer-key compatibility, Off behavior and read-failure recovery. Diagnostics always retain the device's reported HEVC levels, independent of this switch. Matt requested this diagnostic subset from edrock v42 on November 16, 2026. | `90f3e44cd`, `6167211f7`, `45d115e18`; edrock `c8cfcfc538` (raw diagnostics only); `MediaCodecCapabilitiesProbe.kt`, `MediaCodecCapabilitiesProbeDiagnosticsTest` |
| `night-mode` | Phone/TV Night Mode defaults off and reduces loud peaks through the compressor/limiter. Preserve its local per-server/profile preferences and tuning controls, PCM processing, resource cleanup and disabled-control focus behavior. | `3d60dd3e6`, `80f753afa`, `123d4e313`, `7d14e9ad7`, `d4849a436` |
| `tv-iptv` | Android TV debug builds offer **Live TV** in the signed-in profile menu. The TV connects directly to a member’s Xtream Codes provider. Matt chose one encrypted provider login per Silo account on each TV, with separate favorites per profile. Changing profiles reuses the login. Explicit account sign-out or server removal erases the corresponding Live TV data. A provider password change keeps favorites for the same lineup. Live TV headings and status text use the active TV style’s foreground color. Returning viewers can open profile favorites and the locally cached group list during refresh. Visited groups cache their channels per Silo account and provider lineup. The December 12 IPTV plan starts with browsing groups, tuning and switching MPEG-TS channels on a single connection. On December 12 a SHIELD played three channels and switched five times. Another client streamed on the same trial after Back and after Home. Keep the small Xtream client and Media3 for the pilot. OwnTV Core uses GPL-3.0, includes a database and sync stack, and requires API 26. Silora TV supports API 24. | [TV implementation](androidTvApp/src/androidMain/kotlin/org/siloserver/silo/tv/ui/screens/livetv), `XtreamProviderTest`, `LiveTvStoreTest`, `LiveTvCacheReturnTest`, [OwnTV Core build](https://github.com/ahXN00/OwnTV_Core/blob/main/core/build.gradle.kts), [license](https://github.com/ahXN00/OwnTV_Core/blob/main/LICENSE) |
| `tv-display` | Independent resolution and frame-rate matching let viewers choose either adjustment. Resolution matching defaults off and is saved locally per profile. Preserve the untouched display dimension when only one switch is enabled, alongside upstream selection fixes. | `abdf81d6a`; `DisplayModeSelector.kt`, `HdrDisplayController.kt` |
| `tv-subtitle-size` | TV has an Extra small subtitle choice. Send Small to the server and restore Extra small locally after a refresh while this device's override applies. Preserve existing phone sizes. | `6dff395cf`; `AndroidPlayerSettingsStore.kt`, `ServerSettingsFlusher.kt`, `TvSubtitleAppearanceOptions.kt` |
| `tv-ai-audio-source` | TV’s AI subtitle **From audio** picker lists the playing file’s catalog audio tracks and submits their server ordinals. This keeps a remuxed or transcoded dub from being mistaken for track 0. Matt requested restoring this part of the retired AI subtitle fixes on December 2, 2026. | `0a6fce600`; `TvPlayerViewModel.aiAudioSources`, `TvAiTranslateDialog`, [Edrock source](https://github.com/edrock200/silo-android/commit/0428d8538e4d1de7f727fd93b5cedc1228551c23) |
| `tv-remote` | Customizable long presses provide playback shortcuts while ordinary short presses and contextual action limits remain intact. Preserve playback-options focus handling; a Stats shortcut opens playback information, not an admin dashboard. | `1cf23642c`, `782bd3bf0` |
| `tv-calendar-focus` | On Android TV, selecting an empty Calendar day keeps the date and its focus indicator on screen and shows which day has no releases. Selecting a populated day moves focus to its first poster. This applies to every TV style. | `TvCalendarScreen.kt`, `strings_silora.xml` |
| `tv-playback-settings-focus` | Returning from the Android TV Settings rail with Right or Select restores the same control and scroll position while the category stays selected. On fresh entry or if focus restoration fails, scroll to the top before requesting focus on the first control. In Diagnostics, scroll only as far as needed to show the focused row and the status or footer text it reveals. Keep focus on the timed capture control as **Start Diagnostic Capture** switches to **Stop & Review**, and return focus to **Start Diagnostic Capture** when the viewer cancels. In Updates, leave focus on **Authorize Shizuku** while the permission prompt is open. After a grant, return focus to **Updates** in the rail when Silora regains window focus and the shortcut disappears. | `f0099352a`, `f5f907d4e`, `e4fd9d8f5`; `TvSettingsScreen.kt`, `TvDiagnosticsSettingsPane.kt`, `TvUpdatesSettingsPane.kt` |
| `tv-keyboard` | Search offers App/System keyboards with System as default and automatic opening off by default. Preserve physical typing and cursor state. When automatic opening is enabled, selecting Search opens the keyboard. Back from a result or a dismissed keyboard does not reopen it. Clearing the query restores focus to the field and opens the selected keyboard. With the keyboard closed, Down from the field reaches the filters. | `789438d59`, `ae5b8f53f`, `aecc59d5d`, `951c0d1e9`; `TvSearchScreen.kt`, `TvMainShell.kt` |
| `tv-voice-dialog` | Matt requested the Silora TV dialog for direct voice search on December 4, 2026. On the direct recognition path for Google's TV recognizer on Android 11 and later, replace the native `AlertDialog` with the shared Compose `TvDialog` for the listening prompt, partial transcript, recognition errors and the app's microphone permission explanation. Android presents the microphone permission request. Upstream supplies speech recognition, provider selection and the activity fallback. | `3cdbd346d`; `LegacyTvVoiceSearch.kt`, `TvDialog.kt` |
| `request-search-order` | Phone Interface and TV General settings offer **Show available to request first**, default off. On the first opening of the updated preference store, clear all saved choices on this device so every profile starts from Off. Include inactive servers, accounts and profiles and choices set by the November 17 migration. Record completion in the same write. Preserve subsequent choices per device/server/account/profile and remove them with account-local data. When on, search shows Available to request before library titles and people. TV search submission and filter navigation follow that order. Down from a TV search filter or shortcut and Up from the first row of library search results enter People at its leading visible card when People is the adjacent section. Up also returns to the leading visible People card from the request row when People is directly above it, and from **Try Again** when People is present. If the preferred result is unavailable, Down uses directional focus to reach a visible result. With library-first ordering, **Jump to requests** appears when the active search has request matches farther down. On phone the button scrolls with the result count and takes the viewer to the request row. On TV the shortcut sits beside the filters, scrolls to the request row and focuses its first card. Preserve server request gating, media filters, library-duplicate suppression and each section's relevance order. | `RequestSearchPreferences.kt` and `RequestSearchPreferencesTest`; phone `SearchScreen.kt`/`SearchResults.kt`/`RequestSearchSection.kt`/`SettingsPages.kt`, TV `TvSearchScreen.kt`/`TvSearchKeyboardSettings.kt`/`TvSearchPeopleRow.kt`/`TvCatalogGrid.kt`. Apple, Roku and Web parity issues remain deferred until a PR opens, as required by `AGENTS.md`. |
| `recent-searches` | kyle95wm requested a recent searches row on December 5, 2026; the collaborator asked that it never shrink the search results viewport. With an empty query, phone and TV search show up to 10 recent queries, newest first, plus **Clear all**. Selecting one runs it immediately. A query is saved only when a result (title, box set, person or request card) opens from it, or on keyboard Search/Done or voice; as-you-type fragments are never saved. Queries are trimmed, whitespace-collapsed, capped at 100 characters, and a case-insensitive repeat moves to the front. Store history per device/server/account/profile, remove it with account-local data, and keep the history on the device. The TV row sits in the search header below the filters (Down from the filters enters it, Up returns), and both apps show it only while the query is empty, so results keep their full viewport. On TV, selecting an entry or **Clear all** hands focus to the filter row before the Recent Searches row disappears. Reading/ebooks are unaffected. | `7418618bb`; `RecentSearchesStore.kt` (android-shared), `AccountLocalData.kt` registration, phone `SearchScreen.kt`/`SearchBar.kt`/`RecentSearchesRow.kt`, TV `TvSearchScreen.kt`, and both DI modules. Checked on the TV (Shield) by kyle95wm; phone compile-checked only. |
| `input-scope` | Supporting storage for `tv-keyboard` and `tv-remote`: save only App/System keyboard choice, automatic keyboard opening, and long-press mappings separately per server/login/profile. This adds no menu or standalone setting. Preserve migration, switching and account-removal cleanup. | `44d78fd77`, `049905358`; `TvProfilePreferences.kt`, `TvProfileInputPreferencesTest` |
| `home-explore-removal` | Phone and TV offer Remove from Continue Watching / Next Up on the full **Explore all** pages opened from Home progress rows, including In Progress. Matt requested edrock's patch on November 15, 2026 to make removal available beyond the Home row. Preserve immediate removal, whole-show dismissal for episodes, restoration on server refusal, captured profile ownership and Home refresh after success. Library rows and unrelated Home sections keep their existing menus. | `13ce47d05`; Edrock [`d3d39cec329486198cf914e88bb0b608fa971926`](https://github.com/edrock200/silo-android/commit/d3d39cec329486198cf914e88bb0b608fa971926); `HomeDismissal.kt`, `SectionBrowseViewModel.kt`, `HomeViewModel.kt`, phone/TV section routes and catalog grids; `SectionBrowseHomeRemovalTest`, `SectionBrowseHomeRemovalIntegrationTest` |
| `watch-history-paging` | Temporary fix for Android TV Watch History stopping at **Couldn't load more** when a successful page adds no posters and has a next cursor. Keep the current history load running through these pages. Matt confirmed the fix on his SHIELD and filed the bug report and proposed fix in [Silo Android #1023](https://github.com/Silo-Server/silo-android/issues/1023). Once an upstream fix is incorporated and verified against the empty-page regression, drop the fork patch and use upstream's implementation. Move this entry to Superseded differences and record the upstream commit and validation. | `b2964e389`, `HistoryViewModel.kt`, `TvPersonalScreens.kt`, `HistoryViewModelV2Test`. All 2,561 shared release-variant tests passed. |
| `trailers` | Embedded YouTube previews, external fallback and TV controls keep trailers accessible from movie/series details. Prefer local trailers and retain attribution. Matt requested edrock v42 updates on November 15, 2026: preserve startup/buffering fallback, foreground-only handoff, playback-state screen-on handling, guarded remote controls/JavaScript bridge, configuration-change continuity and translated phone/TV labels. Matt requested the v66 Trailer focus fix on December 1, 2026. TV restores focus to Trailer when moving up to the hero row if Trailer was the last focused action. Use Play if the button is absent. | `a30176ed0`, `6b4355aa8`, `9c2a31664`; edrock `12a80264b`, `863f52f2f`, `f653570cd`, `b1aedaaab`; `YoutubeTrailerActivity.kt`, both manifests and detail action views |
| `up-next-setting` | **Up Next Trigger** offers Credits markers and Time remaining. Fresh settings scopes default to Time remaining. The upgrade preserves the inherited Credits markers selection for existing scopes and honors saved choices. **Time remaining → At end** waits until playback finishes; Matt requested removing the duplicate After playback ends choice on November 8, 2026. He confirmed that choice had not shipped, so no migration is needed; its old `off` value still resolves to Credits markers. Preserve local trigger scope, timing fallback, normal end screen, autoplay and manual TV action. Phone/TV preview panes show live video during playback, then the next item's thumbnail after the video ends, with spoiler-safe series/season artwork or a standard placeholder as fallback. Matt approved the artwork behavior on November 7 and explicitly retained it during the November 8 simplification. | `2456ceaa2`, `a10490adc`, `389a1b7e6`; `NextUpPromptMode.kt`, `NextUpArtwork.kt`, phone/TV Up Next views and player models |
| `up-next-fixes` | Credits markers mode uses eligible credits starting in the final quarter and falls back to timing. TV series return follows the closing credits or playback end independently of the prompt. A manual TV card stays countdown-free while playback crosses the selected trigger. Keep Watching allows one guarded end countdown, and cancellation preserves the end screen. Matt explicitly requested merging PR #2 after reviewing this behavior. | PR #2 changes on current main: `96590d2d9`, `ddc2a6660`, `c6277ba0c`; upstream #994 (`e580e1811`) |
| `credits-auto-skip` | **Skip Credits** in phone/TV Playback settings offers Use profile setting, Never (no credits skip button), Ask to skip (show a manual button), and Skip automatically (seek to each credits segment's end once per playback), in that order, without option descriptions. The explicit choice stays local to the profile/account/server/device. Use profile setting clears the local mode and any device override of the server boolean; the profile boolean maps true to Skip automatically and false to Ask to skip. Preserve existing saved modes and wire values. Warn when automatic skipping is active that incorrectly marked episodes may skip content or cause playback issues (use at your own risk). Preserve scenes between segments and allow rewinds. Automatic skips stay inactive during pauses, loading, scrubbing, content handoffs and Watch Party playback; automatic mode offers a room-gated manual button in Watch Party. Matt requested the feature, warning and local control on November 7, 2026, then profile inheritance, labels/order matching Skip Intros and removal of descriptions on November 8. | `CreditsAutoSkipController.kt` and focused tests; `CreditsSkipMode.kt`, phone/TV player observers and Playback settings; `AndroidPlayerSettingsStore.kt` and credits persistence/reset tests |
| `admin-console` | Phone and TV offer an optional **Admin** entry in the profile menu for administrator accounts, with dashboard/now playing, request moderation, tasks/scans, logs and generic forms from the bundled server admin API. The administrator's primary profile has a **Show Admin in profile menu** setting (default off), saved locally per server/account/profile; hiding the menu entry keeps the setting available. The server enforces administrator and primary-profile access; ordinary user Requests screens retain their existing scope. Matt explicitly requested cherry-picking edrock200’s complete admin range on November 8, 2026, overriding upstream’s unexposed admin surfaces. Matt requested the missing edrock v42 Admin updates on November 15, 2026 and the v49 Admin updates on November 20. Now Playing accepts the current and older server episode-title fields. The bundled Admin contract includes plugin capabilities and provisioning status. Matt requested the v51 spec refresh on November 21 to document deployment management, Requests status, task backlog details and restore previews. Matt requested the v57 spec refresh on November 24, adding read-only direct-connection capabilities and readiness checks to Server setup on phone and TV. Matt requested the v66 refresh on December 1, 2026. It adds Playback Insights, reported issues, episode ordering and other controls from the bundled contract. Matt requested the v67 refresh on December 2, 2026 to add Media → Metadata curation for finding locked metadata and missing artwork. The December 5 build 71 refresh adds AI usage in Playback Insights, sign-in provider group mapping, per-user access group management, and issue tracker relay status. The December 5 build 72 refresh updates Users with profile collections, title access, Home dismissals and related account settings. The December 6 build 73 contract documents the latest description, media file details, folder paths, provider IDs and signed poster path in Reported issues. Account plugin settings only expose the server-redacted read because plugins define which input keys hold secrets. Prefill a provider's enabled switch from the loaded mapping state and guard updates with its version tag. File uploads remain in Web Admin. Web Admin handles issue tracker connection creation and editing with plugin-specific credential fields. Preserve supported-JSON operation filtering, generic mutation confirmations, explicit form clearing and credential masking, version-tag/command retry handling, list ownership and pagination, TV focus and API contract checks. Menu-access retries cache only within the complete server/account/profile identity and discard stale replies; preserve the default-off visibility preference and server-enforced permissions. | [Source range](https://github.com/edrock200/silo-android/compare/3cb8886ed5b5cb96f3140b8d7786d323143f2814%5E...3792ac473b58d283dc5bdd67dc05ceccb638f084); [implementation and maintenance](docs/admin-console.md); Silora v42 `6b4355aa8`, v49 `451bc2edc`, builds 71 and 72 `236142b1d` and `297ac4a8d`; [Edrock source pins](docs/maintenance/edrock-tracking.md); `AdminPlaybackSessionTest`; `AdminEngineTest`, `AdminBundledSpecTest`, `AdminHandBuiltContractTest`, `AdminAccessTest`, `AdminPaginationTest` |
| `release-tooling` | Matt requested disabling the inherited Android Builds push/PR workflow on November 10, 2026. On December 6, 2026, GitHub reported `disabled_manually` for Android Builds, the inherited Discord Commit Feed and Play release workflows (Release, Promote, Store release published), and Silora Daily. Silora Daily still defines its cron in YAML. The fork's `gradle.properties` increases the Gradle heap and caps metaspace for builds. Keep the separate Silora release workflows and their required checks. Preserve persistent signed phone/TV builds, version metadata, APK verification, matching R8 mappings, release workflows and configured notification behavior. Matt requested a per-release choice of GitHub compilation or publishing the exact verified PC APKs on November 8, 2026; retain both routes, the shared release lock and rejection of stale builds across all publication routes. Matt also requested `./helper.sh` to run full local lint/tests and publish that invocation’s exact build without entering its dated path. The local publisher waits briefly for a newly created draft to appear in GitHub’s release list, retrying only missing reads without repeating creation. Matt requested recovery from dependency rate limits on November 17, 2026 and broader transient Maven failures on November 19. Automation Release's Gradle test and lint/build steps wait two minutes before retrying transient HTTP failures and allow three attempts total. A missing module with a Maven Central search result and an exact version in the verification metadata retries with a dependency refresh. Other failures stop immediately. The repository skill's `--no-publish` mode builds and verifies signed phone and TV test APKs from a separate local branch. Its `--release-only` mode builds the current committed branch without merging upstream and sends staff progress through the existing webhook. Matt requested `--unattended` to run one live release without a push or publication confirmation. The prior `--approved` spelling remains an alias. The skill records that approval against the exact validated result and continues through publication. Other live invocations pause once for approval. Manual and scheduled releases share a local preparation reservation and command lock through the GitHub handoff. Reviewed releases push the recorded SHA. The local publisher checks the reviewed archive manifest, records dispatch intent before sending, and requires the job to dispatch from the reviewed commit. Combined local releases also check Latest for the same source under the publication lock. Local APK routes report build, interactive approval waits, upload and verified publication in #mod-log. Matt authorized an automatic release-notes embed in #silo-daily-changelog for each newly verified release from the skill. Once the SigmaUtils handler is deployed and verified, the embed pings the opt-in Silora Updates role and exposes the subscribe and unsubscribe buttons. When upstream is current, both `--github` (default) and `--local` compare the committed Silora main candidate with the source of GitHub Latest and build when new commits change the tracked source, including commits still local and those pushed since the previous release. Matt requested correcting the HEVC wording and adding upstream history to release notes on November 20, 2026. The shared packager describes the default-on Ignore HEVC Level Limits setting. On November 21, 2026, Matt requested a Recent changes section with the latest 12 commits from the packaged source in newest-first Git date order, each linked and labeled (Silora) or (Silo Upstream). The shared packager implements this in `scripts/fork-release.py`, with mixed-history coverage in `scripts/test-fork-release.py`. For a live release, the skill derives one shared What Changed summary from the full range since verified GitHub Latest and carries the exact approved summary through APK packaging and the Discord announcement. The changelog announcement is scoped to newly verified releases from a live skill run. | `6c5cb8810`, `3ff60ba58`, `79a2a2e33`, `eba759234`, `e14ba2e27`, `d53615c0f`, `9c88ebd97`, `e9f1de293`, `61fb08209`; `release.sh`, `scripts/local-release.py`, `fork-local-release.yml`, `test-local-release.py`, `scripts/release-order.py`, `helper.sh`, `scripts/test-build-and-publish.py`, `scripts/gradle-with-retry.py`, `scripts/test-gradle-with-retry.py`, `.github/workflows/fork-automation-release.yml` |
| `fork-maintenance` | Maintain this reviewed inventory and the upstream-merge skill. Matt requested the optional `silora-edrock-sync` helper on November 16, 2026 for maintenance of adopted edrock features and review of occasional new candidates. Review is read-only; requested imports use Silora's documented behavior, validate changes and create local commits unless instructed otherwise. Use the latest published release branch unless Matt names another source. Edrock sync is independent of upstream merges and releases. Keep intended behavior here and snapshot/import history in `docs/maintenance/edrock-tracking.md`. Trace affected behavior through moved and newly added code, including clean merges. Explain meaningful conflict decisions by feature ID; follow upstream outside intentional differences and do not treat inherited instructions as proof of a user customization. | November 6 and November 16, 2026 authorization in this chat; `AGENTS.md`, `.agents/skills/silora-upstream-merge/SKILL.md`, `.agents/skills/silora-edrock-sync/SKILL.md`, `docs/maintenance/edrock-tracking.md` |

### Interface style behavior

Matt requested device-local UI styles for Silora on Android and Android TV.

**Default** uses the Silora wordmark and original dark palette.

**Silo** tracks the upstream Silo UI, including its dark palette, layouts, and navigation.
Preserve upstream behavior when practical. Shared fixes such as Calendar focus and the Browse
menu can apply when maintaining a separate stock path would be cumbersome.

**Silo Blue** uses layered navy and muted steel-blue surfaces. Both Silo presets show the
original upstream wordmark in the signed-in header and style settings.

**Sigma** pairs graphite and forest-green surfaces with the original sage #A6C9AE focus
outline, a separate muted green #86AD73 progress fill, and glossy SigmaStreams artwork.

**Silora Purple** uses plum surfaces and lavender highlights.

**Batman · Comic** uses ink-blue surfaces, halftone and angular shadows, gold highlights, and a
bat emblem on the profile button.

**Batman · Dark Knight** uses charcoal surfaces, a soft searchlight, and steel highlights.

**Joker** uses plum surfaces, green and crimson lighting, a muted green focus outline, and the
saved profile avatar.

**Silora Red** pairs warm charcoal with red controls and outlines and shows the saved profile
avatar.

**Pokémon** uses a gold backdrop wash, Pikachu-yellow controls with dark labels, yellow
thumbnail progress bars, Poké Ball-red outlines, and a Poké Ball on the profile button.

**Silora Hi-Fi** uses a charcoal receiver with smoked glass, ivory text and a small amber
tuning light. Home pairs its cover strip with a tuned title display. Video library Browse uses
a vertical title list, with a large cover alongside on TV and wide touchscreens or thumbnails
in the list on compact phones.

**Silora Video Club** presents Home and library posters on midnight-blue rental shelves. The
focused TV cover lifts above its cream title tag. Phone cards have printed labels, and movie
details group the poster, synopsis, cast and playback information in a case jacket.

**Silora Amber** uses a flat, comic-book amber glass backdrop with two angular corner bevels
and a small honey glint. Its original phone and TV control shapes keep their crystal texture.
The honey focus ring and cream labels stay visible over the glass.

**Seahawks** uses the original phone and TV layouts with College Navy surfaces, Action Green
accents, Wolf Grey focus rings, a softer green watch-progress bar, and the saved profile
avatar. These presets recolor the Silora prism and lettering in the signed-in header to match
their palettes.

**Midnight Cinema** uses an ivory Silora wordmark, a near-black background with an upper-right
projector glow, warm charcoal controls, a fine grain on Settings panels, and an ivory focus
outline with a dark shadow on TV posters.

**Aurora** uses a mint Silora wordmark, diffuse teal and blue light above the poster rows, a
mint focus outline, and deep blue-green controls.

**Blueprint** uses a pale-blue Silora wordmark, a faint edge grid over slate, flat controls,
squarer corners on navigation and playback buttons, and a pale-blue focus outline without a
halo. Its TV Settings action rows use the same corner treatment. These three presets use the
saved profile avatar.

The themed profile buttons open the active profile menu and the menu shows the saved avatar.
The tinted styles use subtle backdrop treatments in Settings, blend Home artwork into the
palette, outline focused TV cards and controls, and use the theme highlight or its dedicated
fill for watch progress on thumbnails. On TV the navigation fade over hero art ends 32 dp below
the bar and uses 10 percentage points less opacity than the original fade. Sigma adds a soft
green halo around the watched portion of the progress bar.

Movie and series details use the selected palette for the artwork fade, playback controls, and
season or episode selection. On phone and TV, video player controls, seek bars, and playback
menus use the active palette. TV transport buttons show the theme’s focus outline. Default and
Silo use the original monochrome player. The player’s Up Next overlay uses the themed backdrop,
action colors, and countdown ring.

**Spotlight** is TV-only. It reveals a full panel when Continue Watching receives focus, with a
vertical queue beside the selected poster and Resume/Play actions. Up moves to the previous
queue card, and Right from Resume returns to the selected card. Spotlight adds a preview beside
the Browse grid and uses a portrait hero with a technical readout on video details.

In Movies and Series, the TV top bar stays visible from entry through the first row of Browse
and Collections and scrolls away as focus moves deeper. The Silo preset keeps its existing
Browse scroll behavior and fixed Collections menu.

Across TV styles, the active filter keeps its filled chip as the D-pad moves a separate outline
between filters. Default and Silo add a dark inner edge when the active filter has focus.

On TV Search, all styles slide and fade the top menu with the results grid, starting on the
first row. Back from results returns to the query, while Back from details restores the
selected result in place. Styles apply immediately and persist across launches and profiles.

Implementation references include `UiStyleStore.kt`, `UiStyle.kt`, `UiStyleSettingsBackdrop.kt`, `UiStyleButtonShape.kt`,
`AmberGlass.kt`, `SettingsPanelGrain.kt`, `BatmanBackdrop.kt`, `MidnightCinemaBackdrop.kt`,
`UiStyleBackdrop.kt`, `TvRootHeroBackdrop.kt`, `FocusModifier.kt`, `MainAppTopBar.kt`,
`TopBarActions.kt`, `TvTopMenuBar.kt`, `WatchProgressBar.kt`, `DetailPageSurface.kt`,
`DetailSharedComponents.kt`, `TvItemDetailScreen.kt`, `TvSquaredButtons.kt`,
`PlayerOsdColors.kt`, `PlayerChrome.kt`, `TvPlayerChrome.kt`, `PlayerNextUpScreen.kt`,
`TvPlayerScreen.kt`, `TvSkylineSectionFeed.kt`, `TvMediaRow.kt`, `TvReferenceShelfCard.kt`,
`TvSpotlightPreview.kt`, `TvLibraryDetailScreen.kt`, `TvDetailHero.kt`, `TvChip.kt`,
`TvSearchScreen.kt`, `TvMainShell.kt`.

## Retired differences

Matt requested retiring both subtitle entries on November 17, 2026 to remove
fork-specific subtitle behavior as a troubleshooting variable. Subtitle-related
buffering had been reported; the cause was unconfirmed. This is an explicit
retirement in favor of upstream, not a claim that upstream supplies every
retired behavior or that the retirement fixes buffering.

AI subtitle creation, transcription planning, finished-track handling and
realtime events now follow the official upstream version incorporated into
Silora. Do not preserve or reimport these patches during upstream merges or
edrock maintenance unless Matt explicitly requests reactivation. The separate
`tv-subtitle-size` entry remains active. Matt restored TV audio source selection
on December 2 under `tv-ai-audio-source`.

| ID | Former behavior | History and recovery |
| --- | --- | --- |
| `edrock-ai-subs-fixes` | Server audio ordinals for TV transcription, uncertain-create cooldown/job adoption, language-aware phone/TV transcription planning, and finished-track event/fallback handling. Formerly `ai-subtitles`. | Original `5536474b3`; v42 update `d99301d725a84ae1603e1335bc6e5766a970e98a`; [retirement and restoration record](docs/maintenance/2026-11-17-ai-subtitles-retirement.md). |
| `tv-live-ai-subtitles` | Streamed AI translation/transcription cues on phone and TV while generation ran, with appearance, subtitle visibility and lifecycle/selection guards. | Original `b812d6274` from edrock `20e85217c`; v42 update `d99301d725a84ae1603e1335bc6e5766a970e98a`; [retirement and restoration record](docs/maintenance/2026-11-17-ai-subtitles-retirement.md). |

## Superseded differences

| ID | Replacement and reason | Implementation references |
| --- | --- | --- |
| `tv-voice` | Superseded on November 11, 2026 at Matt's request after he confirmed upstream voice search on his Android 11 Shield. Upstream's recognizer helpers replaced the fork controller, overlay and session tests. See `tv-voice-dialog` for the current presentation and `tv-keyboard` for spoken-query submission. | Upstream PR #830 (`4fb8f1b59`), PR #860 (`484b55da5`) and translated helpers from PR #869 (`59f15e534`); `TvVoiceSearch.kt`, `LegacyTvVoiceSearch.kt`, `TvSearchScreen.kt` and the TV manifest |
| `tv-google-voice` | Superseded on November 15, 2026 at Matt's request by upstream PR #945 (`712ddb547f945222aa45fef473bc873db516f492`, fixes #887). Upstream uses its direct recognition-service helper for Google's TV recognizer on Android 11 and later when the service is available, with `RECORD_AUDIO` available on newer Android. This replaced Silora's identical compatibility extension and permission-copy override. | Source equivalence, TV host tests and release lint/compilation validated the November 15 integration. |

The November 6 fallback and November 9/10 merge decisions are historical.
Matt confirmed upstream voice search on his Android 11 Shield on November 11.
A later check that day reproduced the unchanged upstream activity's failure on
his Android 14 Google TV Streamer. Silora extended upstream's direct-service
path to Google on Android 11 and later, and Matt confirmed spoken-query entry
and results on the Streamer. Upstream PR #945 now supplies that same behavior;
neither voice entry above remains an active fork difference.

Upstream supplies the recognition session, cancellation, permission and error
handling, provider fallback and query delivery. `tv-voice-dialog` supplies the
direct recognizer's presentation. The manifest keeps recognition-activity and
service queries, optional microphone hardware and `RECORD_AUDIO` without an SDK
ceiling. App/System keyboard ownership and spoken-query submission are tracked
under `tv-keyboard`.
Do not restore the retired fork controller/overlay or compatibility patch.
Earlier evidence remains in `CHANGELOG.md`, the
[November 6 audit](docs/maintenance/2026-11-06-voice-and-merge-audit.md) and the
[November 11 device investigation](docs/maintenance/2026-11-11-streamer-voice-investigation.md).

Requests navigation has no fork override and must not be reintroduced from old
merge logs or instruction text.
