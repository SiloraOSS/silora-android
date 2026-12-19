# Silo Android

Phone code lives in `androidApp/`, TV in `androidTvApp/`, shared Kotlin in
`shared/` and Android playback and UI in `android-shared/`. Keep unrelated
fixes separate. See `docs/playback/` for playback decisions.

## Current Product Exposure

- Reading and ebooks are phone only. Phone navigation includes Home,
  Libraries, For You, Calendar and Downloads when the profile has downloads.
  Video, Audio and Reading are library modes.
- Enabling Settings → Experimental → Live TV on a phone adds an entry to
  the signed-in profile menu. Keep its provider access separate from Silo.
- TV keeps search on the left, then Home, optional Live TV, the available media tabs, For You
  with Watchlist and Favorites, Calendar and the profile avatar on the right.
  Enable Live TV under Settings → General → Experimental on TV.
- When `requests_enabled` is set, expose Requests in search and the profile
  menu on both devices. Allow requesting, canceling one's own pending requests
  and checking status. Keep moderation out of user Requests screens.
- Silora exposes an administrator-only Admin console from the profile menu on phone and TV. Matt explicitly requested importing edrock200’s admin commit range on November 8, 2026. Dashboard/now playing, request moderation, tasks/scans, logs, and the bundled admin API forms live in this separate console. The administrator's primary profile can enable the menu entry with **Show Admin in profile menu** in Settings (TV: General); this defaults off and is device-local per server/account/profile. The server enforces administrator and primary-profile permissions. Preserve this fork exception to upstream’s unexposed admin surfaces; see `FORK_DIFFERENCES.md` (`admin-console`). Personal session management remains unexposed outside admin operations.
- Expose Watch Party under Settings → General → Features → Watch Party on both
  apps, including detail actions and phone invitations. Enabled by default across
  debug and release builds. Require server room and playback capabilities. See
  [qualification](docs/watch-party-implementation-plan.md).

## Fork maintenance

Keep the Live TV plan, observations and milestone reports in the separate
local repository `../silora-livetv-plan/`. Its main document is
`Silora-Live-TV-Plan.md`. Commit planning updates in that repository.

Before finishing a source change, check whether it affects an intentional
Silora fork difference. When explicitly requested work adds, changes, or
retires a difference, update both files in the same change using the same ID.

- [FORK_DIFFERENCES.md](FORK_DIFFERENCES.md) records the intended behavior,
  rationale, and status.
- [fork-fixes.md](.agents/skills/silora-upstream-merge/references/fork-fixes.md)
  records implementation and test pointers and what to verify during an upstream
  merge or before retiring a patch.

If source or tests move, refresh the affected pointers in both files where
they are referenced. Inherited upstream instructions and old merge resolutions
do not establish a custom product decision. When integrating upstream, update
its instructions with its code and preserve the active fork differences.

## Build and test

For bug fixes, proceed without asking to open an issue. Link an existing
report when relevant. Apply submission rules to the pull request author.
Check [coordination requirements](CONTRIBUTING.md#before-you-start) for
shared contracts and large refactors.

Use Compose and the existing Silo namespace. Both apps share
`org.silora.app` as the application ID. Preserve distinct module
namespaces, touchscreen and leanback targeting, and distinct version
codes. Use [the release guide](docs/releasing.md) and `scripts/release-version.py`.

Run `./gradlew :androidApp:assembleDebug` for phone or
`./gradlew :androidTvApp:assembleDebug` for TV. Use a running Silo server
for realistic playback, sign-in and browsing checks. Run the
[PR gate](CONTRIBUTING.md#validate-your-change) before submission.

Reserve new tests for critical shared logic unless requested. Kotlin and
JUnit tests live under `android-shared/src/androidUnitTest`.

Keep local SDK overrides, signing material, logs, generated builds,
tool state and media fixtures out of git.

## Cross-client parity

For behavior users notice, check Apple, Android, Roku and Web. Record gaps
[in the PR](CONTRIBUTING.md#cross-client-parity).
Before changing a visible surface, check [device coverage](CONTRIBUTING.md#show-visible-changes)
so you can capture the original behavior.

When a new visual Silora feature is finished, save a representative full-resolution
device screenshot under `~/Pictures/Silora Showcase/` by platform and feature.
Use clear filenames with the date and feature. Review the image for personal
information, credentials and debug overlays before adding it. Keep prototype
captures in a separate `Prototypes/` folder and all gallery media outside Git.

## Pull requests

Never create a pull request unless the developer explicitly asks for one.
For an authorized PR, follow [submission](CONTRIBUTING.md#open-the-pull-request)
and the [template](.github/PULL_REQUEST_TEMPLATE.md), including AI disclosure.
Keep private data and PR media out of git.
