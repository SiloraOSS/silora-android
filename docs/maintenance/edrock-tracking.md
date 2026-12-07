# Edrock review and import history

This record tracks reviewed edrock snapshots, imported patches, adaptations and
skipped or deferred work. [FORK_DIFFERENCES.md](../../FORK_DIFFERENCES.md) remains
the authority for intended Silora behavior. This record does not approve a new
feature or make edrock updates a prerequisite for an upstream merge or release.

Use the [silora-edrock-sync skill](../../.agents/skills/silora-edrock-sync/SKILL.md)
for a requested review or import. Its review mode leaves this file untouched;
report the review record in the response unless saving it is also requested.

## Reviewed snapshot: v42, November 15, 2026

Seeded on November 16 from the completed source review, existing changelog and
verified local Git objects. Creating this record did not check edrock's remote
for a newer release or repeat device validation.

- Repository: `https://github.com/edrock200/silo-android.git`.
- Branch: `feat/hevc-level-override-v42`.
- Full source SHA: `c934aaf7ac0aef17881070c0a54ab4cdc56add36`.
- Official upstream comparison: `40d34e6d9d0c7f3aae82787ece12eb3093ccf6e7`.
- Full-branch review compared all 101 non-merge fork commits outside that
  upstream snapshot. All of that upstream snapshot was included in v42.
- The review used Silora `2e491b04e14cd02fcfbd317fadfcd387f15168ba`; the
  subsequently requested Home removal import is recorded below.

### Adopted features

These historical rows describe coverage at the pinned v42 snapshot, including
adaptations.
The two subtitle entries were retired on November 17, 2026; see the retirement
record below and the current manifest before considering another import.
They do not claim that whole feature files match edrock or cover later releases.
Detailed source-commit lists and validation are in [CHANGELOG.md](../../CHANGELOG.md).

| Feature ID | Coverage and Silora destination | Adaptations or preserved behavior |
| --- | --- | --- |
| `admin-console` | Missing v42 Admin updates after edrock `8b75007d7`, through `38cbed941`, in Silora `6b4355aa8ed933451fd83f6be9fb12d7c743c646`. | Retained the default-off menu preference and server/primary-profile gates. Access caching uses the complete captured auth scope rather than profile ID alone; retained Silora pagination and stale-reply guards. |
| `trailers` | V42 follow-ups `12a80264b`, `863f52f2f`, `f653570cd`, `b1aedaaab` in Silora `6b4355aa8ed933451fd83f6be9fb12d7c743c646`. | Kept Silora identity, resource conventions and existing local-trailer behavior. |
| `edrock-ai-subs-fixes` | Requested v42 subtitle updates, including `37874ceaf`, `5dc3f0e10`, `e5d9b430e` and `641a8993b`, in Silora `d99301d725a84ae1603e1335bc6e5766a970e98a`. | Preserved auth/session ownership, audio ordinals, uncertain-job adoption and finished-track handling. The former `ai-subtitles` ID was renamed in `2e491b04e14cd02fcfbd317fadfcd387f15168ba`. |
| `tv-live-ai-subtitles` | V42 phone/TV updates in the same Silora subtitle commit `d99301d725a84ae1603e1335bc6e5766a970e98a`. | Retained the stable ID despite expanded phone support. Waiting/cancel resources use Silora names; cue cleanup, subtitle selection and lifecycle guards remain active. |
| `home-explore-removal` | Edrock `d3d39cec329486198cf914e88bb0b608fa971926` in Silora `13ce47d05c98de777b20e27c14ac598df7c828ed`. | Added seven integration tests for the imported behavior. Restricted removal to Home progress pages and preserved profile ownership, rollback and Home refresh. |

### Other changes reviewed

These are review dispositions, not permanent prohibitions. Reassess them if
edrock changes the implementation, upstream supplies an equivalent, or Matt
requests a different choice. Preserve current manifest requirements meanwhile.

| Source commit or group | Disposition and reason |
| --- | --- |
| `c8cfcfc538e1684e2c947bc35a9d2e3c1e599e4b` | Main playback fix does not apply: Silora clears HEVC level bounds rather than appending numeric levels. The raw-hardware diagnostic subset was recommended as an optional adaptation and remains deferred, not imported. |
| `9d5b4632ff5db388fe61117ee13d58e52d9a2078` | Skipped the numeric HEVC picker update. Silora's **Ignore HEVC Level Limits** switch takes priority. |
| `1f4bf22b1d0b08f6a14b66c1d9354a9d925c5e9a` and `4da6dc05fed4d134f078ac5c404468b729e8903b` | Deferred the proactive Search-entry microphone permission prompt. It targets system-keyboard voice typing; no corresponding device failure was reproduced in this audit. Silora already requests permission for its dedicated mic action. |
| `abac67b21728f46e0d94eaa608576a333942e1a3` | Manifest deduplication is already covered. The dedicated voice recognizer helpers matched Silora and official upstream at this snapshot; this was not another missing Google TV recognizer fix. |
| Fork release skill, versioning, publishing, README and build-environment notes | Skipped edrock-specific policy and environment instructions. Silora retains its own signing, release workflows, identity and publication scope. |

## Imported: raw HEVC decoder diagnostics, November 16, 2026

Matt approved the preceding review's recommended diagnostic adaptation. This
entry covers only the raw-diagnostics subset of `hevc-levels`; the whole-branch
review checkpoint and other feature coverage above remain unchanged.

- Source repository: `https://github.com/edrock200/silo-android.git`.
- Source branch: `feat/hevc-level-override-v42`.
- Source snapshot: `c934aaf7ac0aef17881070c0a54ab4cdc56add36`.
- Source commit: `c8cfcfc538e1684e2c947bc35a9d2e3c1e599e4b`, only the cached
  raw-probe extraction and diagnostic snapshot call; its numeric override,
  hardware-level picker helper and capability-evidence comment were excluded.
- Source upstream base and Silora's incorporated upstream:
  `40d34e6d9d0c7f3aae82787ece12eb3093ccf6e7`.
- Silora input: `6c82bcc71a216a9227e3b5901e9bab0862c7497a` on `main`.
- Official upstream comparison: `0867eacb14b5ee7a8c46cc2b22e52d1799e599a7`.
  Its ten newer commits were outside this import.
- Publication was verified live on November 16 in the preceding read-only
  review: `apk-builds` at `452b0183d493e8885158182c70ad8ad21847beca` identifies
  v42/build 41 and the source snapshot above. This import uses those pinned
  inputs and local full Git objects, rather than claiming another release check.
- Recovery: `refs/codex/edrock-hevc-diagnostics/20261117T073123Z`, pointing to
  the Silora input above.

**Adapted:** `MediaCodecCapabilitiesProbe.diagnosticsSnapshot()` reads the
cached hardware probe before the HEVC setting is applied. Diagnostic reports
retain the decoder's real levels with the switch either on or off. Playback
and download capability reports retain Silora's default-on Ignore HEVC Level
Limits behavior, other decoder bounds, saved values, profile scope and
settings-read recovery. Updated the binder comment and preservation documents
to distinguish hardware diagnostics from effective playback capabilities.

The decoder-level settings label and proactive system-keyboard microphone
prompt remain deferred. The numeric picker remains skipped. No other edrock
feature, release tooling or official upstream code was imported.

**Validation:** 168 affected android-shared release tests passed with zero
failures, errors or skips. Phone/TV release Kotlin compilation and full release
lint passed under JDK 21 with existing lint baselines unchanged. The combined
run completed in 1m 58s. The new Robolectric regression failed against the old implementation:
diagnostics reported an empty HEVC levels list instead of the hardware's
`[153]` while the switch was on. It exercises the actual codec probe and Android
diagnostic adapter while toggling on/off/on, with guards for other decoder
bounds and unchanged playback evidence after diagnostic reads.

Command (JDK 21):

```sh
./gradlew :android-shared:testReleaseUnitTest \
  --tests 'org.siloserver.silo.common.player.MediaCodecCapabilitiesProbe*' \
  --tests 'org.siloserver.silo.common.player.PlaybackCapabilityDetector*' \
  --tests 'org.siloserver.silo.common.player.ForceHdrPassthroughTest' \
  --tests 'org.siloserver.silo.common.diagnostics.DeviceSnapshotCollectorTest' \
  --tests 'org.siloserver.silo.common.settings.AndroidPlayerSettingsStoreTest' \
  :androidApp:compileReleaseKotlinAndroid :androidTvApp:compileReleaseKotlinAndroid \
  :androidApp:lintRelease :androidTvApp:lintRelease --parallel --console=plain
```

Supply-chain, derived Silora resource, pinned-input/runtime-scope and diff checks
passed. The destination is the local import commit containing this entry,
identified by `hevc-levels` and the source pin above.

Other clients: Apple, Roku and Web are N/A; this corrects Android MediaCodec
diagnostics for Silora's local HEVC switch. No APK packaging, installation,
device/server validation, push, PR or release is part of this import.

## Retired: AI subtitle fork changes, November 17, 2026

Matt requested retiring `edrock-ai-subs-fixes` and `tv-live-ai-subtitles` to
align the AI subtitle paths with incorporated official upstream
`0867eacb14b5ee7a8c46cc2b22e52d1799e599a7` and remove a troubleshooting variable.
Subtitle-related buffering reports had no confirmed cause. This retires the
original patches and all subsequent subtitle adaptations recorded above,
including phone live cues, job recovery/planning and TV inventory fallback.
The historical v42 coverage remains recorded; it is no longer active scope.

Pre-retirement Silora: `a4742bb151958836a8f8e9b741a59c000792b461`; local
recovery: `refs/codex/retired-ai-subtitles/2026-11-17`. The
[retirement and restoration record](2026-11-17-ai-subtitles-retirement.md)
preserves behavior, source references, validation and restoration guidance.
Do not reimport either entry without an explicit reactivation request.
`admin-console`, `trailers`, `home-explore-removal` and `hevc-levels` keep their
existing status and coverage.

## Imported: v49 Admin console, November 20, 2026

Matt requested the Admin update from the November 20 audit. This entry
advances import coverage for `admin-console`. The v42 whole-branch checkpoint
above remains the recorded review baseline.

- Source: `https://github.com/edrock200/silo-android.git`, branch
  `feat/hevc-level-override-v49`, pin `f640a73de80299c08ca3b1ff53d5f6e013dbcb30`.
- On November 20 the live branch heads matched the pinned inputs.
  The APK branch at `13cf2b064a6070a11f64d6b6cf5caf51f5188070` identifies
  the source branch and commit as build 48.
  [APK publication](https://github.com/edrock200/silo-android/blob/13cf2b064a6070a11f64d6b6cf5caf51f5188070/README.md)
- Edrock upstream base: `1b4732d90beb0f63832072a29c663205b9046a28`.
  Official upstream comparison: `63c8980846923db8bc96481bcf6bf000760286f7`.
- Silora input: `cc38f956a2c001bef54010b2e7822b8cbb7603f2` on `main`,
  with incorporated upstream `61a4bf1ea2d0f5c1cd9fcd41fd12c40e28fe9d07`.
  Recovery ref: `refs/codex/edrock-admin-v49/20261120T191654Z`.

**Adapted** Edrock `5ddea7d5d056ee40713c38eed229d01dc300ec00` for Now
Playing. The shared phone and TV model reads `series_title` and uses
`media_title` for the episode when the older `episode_name` is absent. It
also accepts the legacy `series_name`. The hand-built contract check still
requires current response fields and allows the legacy episode field.

**Imported** the cumulative asset changes from these Admin commits, including
the asset hunk in the Now Playing fix above:

- `ecbf63f3c08bf3650c2575bd8d5bca6140716d72` adds API key and section preview fields.
- `d1396718667ac725768e079607dc9a551d197771` updates settings check and rating schemas.
- `7ad67f9390dcac7889fd8043fb503f46244424e2` adds permission-gated catalog file paths.
- `6861da56b2b0ea70f81c254d819a96eef3ab07b5` adds environment flags and plugin schedule details.
- `f6c24a62558a6504f0400b0fcb94bc78a2d11373` adds plugin capabilities, provisioning status and sign-in binding fields.

The 474-operation asset was regenerated from official silo-server
`975bbf41b33ccdce5bdc1d14daa9742748042be9` OpenAPI blob
`bcedcb134aa795d22b5b25d5f18f82afd204db16` and matches Edrock byte for
byte. The asset records the contract's last-change stamp,
`2c2dc7c 2026-11-19`. The two new plugin operations are reads. Generic
forms use the existing Admin access and server permission checks.

### Validation

JDK 21 ran 40 release Admin tests, with 18 in `shared` and 22 in
`android-shared`. All passed with zero failures, errors or skips. The three
new tests exercised the console's JSON decode path for current and older
episode fields and standalone media. Phone and TV release Kotlin compilation
and lint passed with the existing baselines. Supply-chain, generated-resource
and diff checks passed. APK packaging, installation and live server checks
were outside this import.

```sh
./gradlew :shared:testReleaseUnitTest --tests 'org.siloserver.silo.admin.*' \
  :android-shared:testReleaseUnitTest --tests 'org.siloserver.silo.common.admin.*' \
  :androidApp:compileReleaseKotlinAndroid :androidTvApp:compileReleaseKotlinAndroid \
  :androidApp:lintRelease :androidTvApp:lintRelease --parallel --max-workers=4 --console=plain
```

The final shared-only rerun passed after aligning the regression test decoder
with `AdminService`.

Scope excludes Edrock's release tooling and the official upstream refreshes
carried on his branch. Trailers and Home removal were already covered in the
audit. The HEVC picker and retired subtitle patches were skipped, and the
keyboard microphone prompt remains deferred. The destination is the local
`admin-console` import commit containing this entry and source pin.

## Imported: v51 Admin API spec, November 21, 2026

Matt requested the bundled Admin spec refresh from the November 21 review.
This advances only the spec coverage for `admin-console`. The v42 whole-branch
checkpoint remains the recorded review baseline.

- The live `apk-builds` head confirmed build 50 uses
  `feat/hevc-level-override-v51` at `904a1d13b4f9cf448ec372289d8a3961f8c17142`.
  [APK publication](https://github.com/edrock200/silo-android/blob/7f4e25db3ce069179e477849dea6bdf50ba2af41/README.md)
- Silora input: `2853428de2432728e3c41d7b7ecfc39733d469b1` on `main`.
  Both Silora and edrock use Android upstream base
  `c6dfd52a631ccc158c1f4580756b6d4148e9e985`. The live official comparison was
  `9f5de310783ad1b542c9984b82449c46158942a4`.
  Recovery ref: `refs/codex/edrock-admin-v51/20261121T231006Z`.
- The asset includes the cumulative spec changes from
  `8ac235aaa99ef0068decdaa6a051646c8e6fcb0c` and
  `ee8a6fac8db3998c457f8e4063557c15e21be706`. It matches the output of
  Silora's generator from official silo-server
  `ae610da189a658b79b78b33e21574e9c355baab3`, OpenAPI blob
  `3ae87cc7c1116b7814495c08a8b72b630a9b945a`. The asset stamp records
  `1a933718 2026-11-21`, the last contract change at that revision.

The spec adds deployment management fields for transcode nodes and AI providers,
the global Requests status, and detail for task backlog and backup restore
previews. The only added operation serves request artwork. The generic console
filters that raw image response, so Admin Requests continues to use TMDB
thumbnails. The 459 callable operations and their request schemas match the
prior bundle. The destination is the commit containing this entry and spec.

### Validation

The regenerated asset matches the pinned edrock blob byte for byte. JDK 21 ran
40 Admin release unit tests, with 18 in `shared` and 22 in `android-shared`.
All passed with zero failures, errors, or skips. Phone and TV release compilation
and lint passed with the existing baselines. Supply-chain and generated-resource
checks passed. Device and live-server checks remain unverified.

```sh
./gradlew :shared:testReleaseUnitTest --tests 'org.siloserver.silo.admin.*' \
  :android-shared:testReleaseUnitTest --tests 'org.siloserver.silo.common.admin.*' \
  :androidApp:compileReleaseKotlinAndroid :androidTvApp:compileReleaseKotlinAndroid \
  :androidApp:lintRelease :androidTvApp:lintRelease --parallel --max-workers=4 --console=plain
```

## Imported: v57 Admin API spec, November 24, 2026

Matt requested the missing `admin-console` updates through edrock commit
[`07f394248d89dfaae4d2b73ed8481fccb4ac8e4b`](https://github.com/edrock200/silo-android/commit/07f394248d89dfaae4d2b73ed8481fccb4ac8e4b)
on `feat/hevc-level-override-v57` in
`https://github.com/edrock200/silo-android.git`. The live branch tip was
`46b3dc44d6a43b8d09c65aa55ad9945f1f743252` on November 24.

- Silora input `06343ff3ef24c6002c05172a21e9adf73983c173` on `main` includes
  Android upstream `bbbfdeeb57f982def14b65a1d69eb6f7b168f569`. The live official
  Android comparison and edrock's upstream base were both
  `b7c0412af6b4c60e2a8cb0a4888f8b013cba75e0`.
- The previous Silora asset matched the v51 source exactly. The v57 asset
  includes the changes from source commits `e652ec667ec37dd7f0d4d773f5f71b86fafe9fd3`,
  `ef0bbaf07fc25157ae8637812d9e9c44d206cfab` and the requested `07f3942`.
  It regenerated byte for byte from silo-server
  `bfc21bb47b3403db9b266c8f73df6bd156e87517`, OpenAPI blob
  `a5881bd2a53735a176510cee3a871fd557a51a53`. The last contract change was
  `8dcc8ddba17aa88004b621c3f15dca31f697da27`. The generated asset is Git blob
  `83fbc4ec01e14d885c84224cade5a46dfa33de7e`.
- The recovery ref is `refs/codex/edrock-admin-spec/07f3942`.

The asset lists 477 operations. Two read-only direct-connection checks
appear under Server setup through the existing generic console. The revised
schemas cover settings managed by the server environment in backup restore
reports, acknowledged playback commands, Jellyfin version switches in playback
history, plugin connection checks and pending recommendation cleanup work.

The asset was the only Admin implementation change between the v51 and v57
source pins. Silora keeps its existing menu preferences, authorization checks,
pagination and older-server handling. The destination is the Silora commit
containing this entry and the asset. This import records Admin coverage only.

### Validation

The regenerated asset matches the pinned Edrock blob byte for byte. The
operation comparison found two new read-only JSON operations and identical
definitions for the existing 475 operations. JDK 21 ran 40 Admin release unit
tests across `shared` and `android-shared`, all passing. Phone and TV release
Kotlin compilation was up to date after a successful compile earlier in the
import. Both release lint tasks ran and passed with the existing baselines.
Supply-chain and generated-resource checks passed. Device and live-server
checks remain unverified.

## Imported Edrock v66 TV Trailer focus (December 1, 2026)

- Edrock branch `feat/hevc-level-override-v66` at `6787d3af0f55e6eb1c627a49ab6b5fe8b62ef739`, verified
  on December 1, 2026. The changelog matches the [build 65 APK
  publication](https://github.com/edrock200/silo-android/commit/2aee818f5b4a494dfac7aa1307fffc125e614bcb).
- Silora input `5c6b723a1c9d38ae56a048ce54438b8605c09655` on `main`. Official upstream
  `9a443da16dc3b84f49dfa0e7c0067c24a6c55bc7`. Edrock upstream base `cf81afafd4d97e6f09a8313562b82256aeadfa87`.
- Recovery ref `refs/codex/edrock-trailer-focus/20261201T232510Z` points to the Silora input.
- Adapted `593c77bbec235ca8fdf65b6b460709ab9bd47028` for `trailers`.
- Use the upstream hero focus owner to remember Trailer. Fall back to Play if
  Trailer disappears. Existing local trailer playback and embedded YouTube
  behavior stay in their original paths.
- Other clients: Apple, Roku and Web are N/A (Android TV D-pad focus).

**Validation** — TV release Kotlin compilation and lint passed. All 1,459 TV debug host tests passed with zero failures, errors or skips. The patch matches Edrock’s runtime diff. D-pad behavior was not exercised on hardware.

The destination is the local Silora commit carrying this feature entry.

## Imported Edrock v66 Admin console contract (December 1, 2026)

- Edrock branch `feat/hevc-level-override-v66` at `6787d3af0f55e6eb1c627a49ab6b5fe8b62ef739`, verified
  on December 1, 2026. The changelog matches the [build 65 APK
  publication](https://github.com/edrock200/silo-android/commit/2aee818f5b4a494dfac7aa1307fffc125e614bcb).
- Silora input `9c2a31664497162b0e62766e76a9b031e98c5028` on `main`. Official upstream
  `9a443da16dc3b84f49dfa0e7c0067c24a6c55bc7`. Edrock upstream base `cf81afafd4d97e6f09a8313562b82256aeadfa87`.
- Recovery ref `refs/codex/edrock-admin-v66/20261201T232707Z` points to the Silora input.
- Adapted Admin commits `9524a9b5ba3d642e90f06fcf8154990efbe3c092`,
  `a90f03bfe0da9ebb43049a4795bfd8d32b5b7a91`,
  `358becd44a3f00f8d7e2727efc743305b00c2d75`,
  `2ec577c3321e4534a934c8f8fa93278fb01d71d7`,
  `e885dd9ff28b9af8b14c6ad2ba40cbe8ec1c44dd` and
  `36cd47ca02f982633d47379d3aeb73889786c239`. The bundled file stayed
  identical from v63 through v66.
- The 510-operation contract regenerates from Silo Server `bc17dc056d587d20a1387c4c00b782c1e77a8e36`.
  Contract stamp `90a0f5b5 2026-11-29` (`90a0f5b55376e236c330c0d46729fa282b1b920c`),
  raw OpenAPI blob `3d849259ae551232bf709da839c7527a80309e55`,
  generated asset blob `9a91e3e8c6b9cd7d78250a3c985b2c3b927c1868`.
- Of 33 new operations, the generic console exposes 30. The season-poster
  upload is multipart. The two issue tracker connection writes accept
  plugin-defined secrets inside the free-form JSON config. Keep all three in
  web Admin and retain tracker reads and connection testing. Preserve account,
  primary-profile, menu visibility and mutation confirmation rules.
- Web already provides the server Admin surfaces. This console is specific to
  Silora on Android.

**Validation** — All 41 Admin release host tests passed with zero failures, errors or skips. Both apps passed release Kotlin compilation and lint. The generated contract matched Edrock byte for byte. Supply-chain, generated resource and staged diff checks passed. Validation used the bundled contract and host tests.

The destination is the local Silora commit carrying this feature entry.

## Imported Edrock v67 Admin metadata curation (December 2, 2026)

- Source `feat/hevc-level-override-v67` at `320af5903ab2a295cd8f9085e082869cd3341314`,
  verified December 2 against the [build 66 APK publication](https://github.com/edrock200/silo-android/commit/6240eda8eb26553915040eb958a4245afa3a559a).
  Edrock’s upstream base is `9a443da16dc3b84f49dfa0e7c0067c24a6c55bc7`.
  The official upstream comparison was `801955b20d5568f7c0848d16f1fdc085b871e8b3`.
- Silora input is `2e66855a01be75afd161969484f01abd17e1c366` on `main`,
  saved at `refs/codex/edrock-v67/20261202`. This import covers the Admin
  metadata update in the source commit.
- The bundled contract adds one read, `listAdminMetadataItems`, under
  **Media → Metadata curation** on phone and TV. It lists metadata locks and
  missing artwork for movies and series. The Android form accepts one status
  filter at a time. Uploads and issue tracker credential edits stay in Web
  Admin, where the server’s Admin tools already provide metadata and artwork
  controls. Apple and Roku are outside the scope of Silora’s Admin console.
- The 511-operation contract regenerated from Silo Server
  `c73924187847bdff2ff6f7067fcc014fc8a20584`. The last contract change is
  `4db29099bfe674c33e64e8efe3cec2b4954e4f42`. The upstream contract blob is
  `ea59c93685cc6acd3f828f9a78ea88d97e7deab0`. The bundled asset blob
  `b1874366d43cb073f9307cf1b8e2a7506219b12b` matches Edrock byte for byte.

**Validation** — All 41 Admin release host tests passed. Both apps passed
release Kotlin compilation and lint. The supply-chain and diff checks
passed. No device or live server was used.

The destination is the local Silora commit carrying this feature entry.

## Imported Edrock TV AI audio-track selection (December 2, 2026)

- Restored the TV audio-source portion of Edrock
  `0428d8538e4d1de7f727fd93b5cedc1228551c23` from the verified build 66
  snapshot above. Silora input is `2f6ed294360c90e8fa6f777b30bfa7b40c7bc3fc`.
  The shared recovery ref, upstream inputs and publication pin are listed
  in the Admin metadata curation entry.
- The TV **From audio** dialog uses the selected file’s catalog order for
  `source_index`. It prefers the in-range desired audio ordinal, then uses
  the existing playback-plan and mounted-track resolver. If the catalog is
  unavailable, it keeps the previous mounted-track list.
- This restores only the track-selection part of `edrock-ai-subs-fixes`,
  now maintained as `tv-ai-audio-source`. The rest of the November 17
  retirement still applies.
- Apple, Roku and Web use their own player track handling. This corrects
  the Android TV mapping from Media3 groups to server audio ordinals.

**Validation** — TV release Kotlin compilation and lint passed. All 1,459
TV debug host tests passed, including the existing track-ordinal tests.
No direct-play or transcoded job was exercised on a device.

The destination is the local Silora commit carrying this feature entry.

## Imported Edrock build 71 Admin contract (December 5, 2026)

- Verified Edrock branch `feat/hevc-level-override-v72` at
  `2b487f3f68dcdf535f235cfebdedec52fb35c50f` against the [build 71 APK
  publication](https://github.com/edrock200/silo-android/commit/52e3251eb77b8c8a0eaff47462f1354ff80ebb41)
  and the build 71 changelog. The Edrock upstream base and official Silo
  Android comparison are both `ecd342310d9a00334b6c642649294fdcb2b24cb3`.
- Silora input `812f71891e4ec5af8c23bf58dd62d88d387bd2b2` on `main` is
  saved at `refs/codex/edrock-import/20261205T225415Z`. The prior Admin
  coverage is Edrock build 66 at `320af5903ab2a295cd8f9085e082869cd3341314`.
- Imported the cumulative contract changes from Edrock
  `ea571f69428d5f793599f26024c142a227014821`,
  `144592386c1d8216c0fa43237e8fbcc3144c6ae8`,
  `28c395bca628aad70d6392c32905de1ec7910014`, and
  `2b487f3f68dcdf535f235cfebdedec52fb35c50f`. The 518-operation contract
  regenerates from Silo Server `cdf344f9d238ee5e11e04a581538ab14f85b96c8`
  (raw blob `19277ead92847a26389063ed528b8bb55c827277`, generated
  blob `76a4b50114f05eb8b8ffd6fd093cf92295d5c825`).
- The seven new operations cover AI usage, sign-in provider group mapping
  and its linked accounts, and per-user access groups. The contract also
  refreshes tracker relay fields, direct-connection observations, Home row
  overrides, history-import parameters, and version fields in Admin detail
  responses. The catalog exposes 499 operations on phone and TV.
- Silora prefills the group-mapping edit's enabled switch from the loaded
  state. The existing form keeps the loaded source and rules, sends the
  version tag, and confirms mutations. Admin keeps its default-off menu and
  server-enforced primary-profile access. Tracker connection creation and
  edits stay in Web Admin, including the new relay switches. Web already
  provides the server Admin surfaces. Apple and Roku are outside the scope
  of Silora's Admin console.
- The adopted-feature comparison found no newer Trailer or TV audio-source
  changes. Edrock's Home removal patch `9067ed33c` is a rebase of the
  adopted patch `d3d39cec3`. Silora already has the raw HEVC diagnostic
  behavior and uses its own level-limits switch. The retired live AI subtitle
  and broader AI subtitle patches remain historical. This entry advances
  Admin import coverage.

**Validation** — All 42 Admin release unit tests passed with zero failures,
errors, or skips. This includes the group-mapping form, bundled and
dedicated-screen contracts, account/profile access, pagination and playback
session decoding. Both apps passed release Kotlin compilation and lint with
warnings. The regenerated asset matches Edrock byte for byte. Supply-chain
and diff checks passed. Validation used the pinned contract and unit tests.

The destination is the local Silora commit carrying this feature entry.

## Imported Edrock build 72 Admin contract (December 5, 2026)

- Verified `feat/hevc-level-override-v73` at
  `297895113877e4fae51e07b6516cbaa66edc1c2c` against the
  [build 72 APK publication](https://github.com/edrock200/silo-android/commit/4d9ee70b790c538c9aedb26402c17a33f5970bd9)
  and its changelog. The Edrock upstream base and Silora's official
  upstream comparison are both `ad1e17c333c281fbde93304bb948249f82dc59a6`.
- The Silora input is `38317406aea67e5c1d7b7d963c7404d840cd3e60`.
  Recovery ref `refs/codex/edrock-import/20261206T042615Z` points to that commit.
- The build 71 comparison found one additional fork patch, the Admin
  contract refresh. The 573-operation asset regenerates from Silo Server
  `580cc9005f6b45633f0bba42c7fe967ebc8bb59e` and carries the contract file’s
  last change stamp, `ff0effd0 2026-12-05`. The regenerated asset matches the
  Edrock blob `68a93851c5c1ed09a68932ce0cf8502980d0f33c`.
- The Users area in the existing console gains profile collections, title
  and collection allowances, catalog and library reads, Home dismissals,
  navigation shortcuts and effective setting reads. Phone and TV keep the
  default-off menu, the server's administrator and primary-profile checks,
  and confirmation on writes. Uploads stay outside the JSON forms.
- Silora exposes the server-redacted account plugin settings read and keeps
  the write out of the generic form. The write accepts plugin-defined
  secret keys in a plain map. The form has no per-key masking for that map.
- The build 71 comparison found no newer changes for Trailer, Home progress
  removal, raw HEVC diagnostics or TV AI audio-source selection. The
  numeric HEVC picker and retired AI subtitle features remain excluded.

**Validation** — 43 Admin release unit tests passed. Both apps passed
release Kotlin compilation and full release lint. The regenerated asset and
staged diff checks passed. No live Admin requests or device tests were run.

The destination is the local commit carrying this entry.

## Imported Edrock build 73 Admin contract (December 6, 2026)

- Verified `feat/hevc-level-override-v74` at
  `87fbe665685804b549f64b7c49f374b3f43143a5` on December 6 against the
  [build 73 APK publication](https://github.com/edrock200/silo-android/commit/dd36a4c5597f8f301e191dfc00134499b00cd2c4)
  and matching changelogs. The APK README still names the older `v58` source
  branch, so the version table and publication commit establish the
  published build.
- Silora input `de69e05b5c5797cce544117e4535197a7ee5218f` on `main` is
  saved at `refs/codex/edrock-import/20261207T053330Z`. Edrock's upstream
  base and the official Silo Android comparison are both
  `c568e0df7620e4367a73ccfbdd8fe2e8158ad077`, already incorporated in Silora.
- Comparing the fork patches with build 72 at
  `297895113877e4fae51e07b6516cbaa66edc1c2c` found one added patch, the
  build 73 changelog and Admin contract refresh. There are no newer fork
  patches for Trailer, Home progress removal, raw HEVC diagnostics or TV AI
  audio source selection. The numeric HEVC picker and the retired subtitle
  suite stay outside this import. This entry advances only Admin coverage.
- The asset regenerates from Silo Server
  `835131fe13053363273196eaa29ac503e15aa350` using the contract file's
  last-change stamp `b21744ba 2026-12-05`. The raw OpenAPI blob is
  `633933bf86cea1669d2417fdb10dd55e27c3aba3`. The generated blob matches
  Edrock at `3431bdf9182bbbb6d50b42541e131c737233e934`.
- The 573 operation definitions are identical to build 72. The contract
  adds optional issue response fields for the latest report description,
  signed poster path, media files, folders and provider IDs, plus a schema
  for media file details. Existing phone and TV record views render these
  server-supplied JSON values, including the poster path as text.
- Web Admin already has the issue details from [Silo Server #5910](https://github.com/Silo-Server/silo-server/pull/5910).
  Apple and Roku are outside the scope of Silora's Android Admin console.

**Validation** — JDK 21 ran 18 shared and 25 Android shared Admin release
unit tests with zero failures, errors or skips. Phone and TV release Kotlin
compilation and lint passed with warnings and the existing lint baselines.
Asset regeneration, supply-chain and diff checks passed. Validation covered
the pinned contract and host checks. Device behavior and live Admin
responses remain unverified.

The destination is the local Silora commit carrying this feature entry.

## Recording the next review or import

Record the date, verified source repository, branch and full SHA, Silora input
SHA, official upstream comparison SHA, and whether the review covered a whole
branch or named features only. Distinguish cached refs from a live remote check.

For each changed feature or candidate, record source commits or exact patch
scope, disposition (`imported`, `adapted`, `already covered`, `skipped`,
`deferred`, or `unresolved`), the reason, and evidence. Link the destination
Silora commit after it exists; label uncommitted or unvalidated work as pending.
When recording an import in its own commit, identify it by feature ID/source
pin and Git history instead of embedding its own SHA. Report the resulting
commit SHA after creation.
Record tests actually run and separate device observations from source checks.

Keep full-review checkpoints and per-feature import coverage separate. Updating
Admin alone does not mark trailers or a whole new branch reviewed. Rebased
source SHAs and patch IDs are comparison aids; confirm actual code and behavior.
Preserve earlier entries so deferred candidates and local adaptations remain
traceable. An unchanged review needs no duplicate entry.
