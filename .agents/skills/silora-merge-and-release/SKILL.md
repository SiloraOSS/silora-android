---
name: silora-merge-and-release
description: Merge upstream and release Silora, or release unpublished main commits when upstream is current. Use --extended-highlights for detailed What Changed notes in the apps and Discord. Use --no-publish for signed local test APKs, --local (default) to publish locally built APKs, --github to compile on GitHub, or --release-only for the current branch. Use --edrock-sync for adopted Edrock changes, --unattended for one approved live release, or --dry-run to preview. Use silora-upstream-merge for merge-only requests.
---

# Silora merge and release

Run Matt's manual Silora release process with the existing build and release
tooling.

## Select the mode first

- `--extended-highlights` opts this run into [detailed What Changed notes](references/release-announcement.md#extended-highlights)
  for Discord and both APKs. For example, `$silora-merge-and-release --extended-highlights`.
  It works with every route, including dry runs and test builds. Show the
  proposed wording **before the signed build** and wait for edits or acceptance
  on interactive runs. This wording check grants no push or publication
  approval. A live `--unattended` invocation shows the notes without pausing.
  Omit the option for the usual short summary and review flow.
- `--no-publish` selects the [local build for testing](references/no-publish.md).
  Merge upstream as needed, run the signed phone and TV builds, and finish with
  the local APKs. With `--release-only`, build the current committed branch.
  This mode builds locally, accepts `--local`, and conflicts with `--github`
  and `--dry-run`.
  `--unattended` and `--approved` confer no release authorization in this mode.
  Follow the build-only reference through completion.
- `--release-only` or an explicit request to release the current branch
  without merging selects the [current-branch release](references/release-only.md).
  It builds both signed APKs locally and reports progress to the existing
  Discord staff log. Follow that reference for source selection and execution
  and use the shared approval rules below.
- For new merge-and-release runs, **default to `--local`**. Omitting the
  route flag is equivalent to selecting `--local`, including for dry runs
  and unpublished main commits. Record `release_route: local`. GitHub verifies
  and publishes the exact signed phone and TV APKs built locally. This keeps
  the Sports Guide origin from the signing directory when configured. Read
  [local APK releases](references/local-release.md) before preparing the merge.
- Only an explicit `--github` selects the **cloud** route for a new run.
  **Silora Automation Release** builds and publishes the validated commit
  on GitHub without access to the local Sports Guide file.
- Both routes check for [unpublished main commits](references/unpublished-main.md)
  when upstream is already included. Live mode defaults to one publication
  confirmation.
- `--edrock-sync` adds [Edrock maintenance](references/edrock-sync.md) after
  upstream integration and before the signed release build. It works with
  cloud, local, dry-run, and build-only merge routes. `--release-only` and
  `--edrock-sync` conflict because release-only builds an existing commit.
- `--unattended` in Matt's explicit request to run a live release authorizes
  the push to `SiloraOSS/silora-android` `main` if needed and publication for
  that run. Run the same validation and skip the confirmation pause. It works
  with both release routes and with `--release-only`. For example,
  `$silora-merge-and-release --unattended` validates and publishes
  both signed APKs for an eligible release. `--approved` remains an alias.
- `dry-run`, `--dry-run`, or "run this as a dry run" selects **dry-run** mode.
  Prepare the selected source and signed builds with tests and lint, then show
  the review and stop. Do not push, dispatch any
  workflow, create remote tags/drafts/releases, upload assets, or send Discord
  messages. Read
  [dry-run decisions and continuation](references/dry-run.md) before starting;
  it keeps preview changes separate from Matt's normal checkout. If the
  invocation also includes `--unattended`, follow the dry-run flow.
- After a successful dry-run review, offer three clear choices:
  **Release this result**, **Keep for later**, and **Discard**. Release this
  result approves pushing that exact prepared commit to Silora main and
  releasing it through the reviewed route. That choice is the single approval.
  Recheck the result and proceed under that approval when the reviewed inputs
  match. Keep for later preserves the prepared work without publishing;
  Discard removes it safely.
- "Discard the dry run" selects cleanup of the identified preview, not a new
  run. Use the same reference. Handle the temporary checkout internally; Matt
  needs only the result, preview ID when useful, and the three choices.

Resolve unrecognized mode flags and conflicting route choices before starting
live work. In particular, `--github` and `--local` select different routes.

Record the operation, mode, release route, Edrock and extended highlights
choices and any invocation approval before any notification or merge.
On resumption, preserve the recorded operation and route. For legacy receipts
only, interpret an absent operation as `merge` and an absent route as `cloud`.

Dry-run restrictions apply through errors and resumptions until Matt
explicitly selects Release this result for the concrete review. An unambiguous "Continue with release"
reply to that review has the same meaning. Record the selection and its approved
inputs before switching to live mode. A request to continue local dry-run
checks, an unrelated yes, silence, or an older approval does not authorize
publication. No choice leaves the preview pending without external actions.
Keep for later explicitly saves it for resumption; do not schedule publication
or clean it up automatically.

Before sending a start milestone or modifying the checkout or shared Git refs,
claim the [shared local release reservation](references/execution.md#coordinate-with-other-local-runs).
Use it for preparation, push, and handoff. Release it when pausing for a user
decision, finishing local work, or handing off to GitHub. Reclaim it before
resuming local work and recheck the recorded inputs.

## Scope and authorization

- Repository: `/home/albinoman887/Workspace/SigmaStreams/Silo/source/silo-android`.
  Read its current instructions. For an upstream merge, read
  `.agents/skills/silora-upstream-merge/SKILL.md` with its required references.
  Follow it for merge decisions,
  validation, changelog, recovery, and commit handling. The local release
  reference defines the commit and build order for exact-SHA APKs.
- An invocation to run this combined workflow authorizes routine upstream
  integration, signed local validation, the local merge commit, and the applicable
  staff Discord milestones in live mode. Dry-run mode authorizes only the
  isolated local preparation described above. Build-only mode authorizes its
  local preparation and signed APK build. A request to create, edit,
  explain, or review the skill does not start a run. Honor narrower user
  instructions. `--edrock-sync` also authorizes local imports within the
  adopted scope described in its reference.
- Bind approval to the validated commit, destination, workflow and, for
  local releases, the exact signed archive before publication. Use Matt's
  `--unattended` invocation for that live execution or get the usual confirmation
  after validation. This covers one release, including the push if needed.
  Keep the same validation and pre-push checks for both paths.
- Leave the saved automation, its paused state/schedule/model, the merge skill,
  GitHub workflows, signing configuration, and notification handlers unchanged.
  Import Edrock changes in this workflow only when explicitly opted in.
  Do not create a PR or create tags/releases outside the reviewed release tooling.

## Prepare the run

The preparation steps below are for an upstream merge. For `--release-only`,
start with [current-branch release](references/release-only.md).

Read [execution and notification handling](references/execution.md) and the
repository docs for the selected route: `docs/automation-releases.md` for cloud
or the PC build section of `docs/fork-releases.md` for local. Reconcile
unfinished private executions, uncertain pushes, notification intents, and
release handoffs read-only before starting competing work. A resumed execution
keeps its original execution ID, pinned inputs, and receipts. A dry run only
inspects live executions; it must not resume their mutations.

For a new execution, persist a fresh UUID and run receipt under
`/home/albinoman887/Workspace/SigmaStreams/Staging/silora-upstream-automation/manual-runs/`.
Use private directory/file permissions (700/600). In live mode, send the existing
`started` milestone once before workspace/fetch/merge work. Every live milestone
uses that UUID explicitly; the chat ID alone cannot distinguish repeated runs
in one chat.

Verify the official upstream URL is `https://github.com/Silo-Server/silo-android.git`
or its equivalent SSH URL, and `silora` pushes to `SiloraOSS/silora-android`.
Use explicit repository arguments for GitHub commands. Never publish to
`origin` merely because it is the default remote.

Fetch upstream using the merge skill's scoped command, and fetch Silora `main`:

```sh
git fetch --no-tags upstream refs/heads/main:refs/remotes/upstream/main
git fetch --no-tags silora refs/heads/main:refs/remotes/silora/main
```

In live mode, use a suitable clean checkout of `main`, inspecting
`git worktree list` first.
If the current checkout is on another development branch, preserve it and reuse
or create an isolated main worktree, normally
`.worktrees/silora-upstream-automation`. Verify existing worktree ownership and
state before use. Fast-forward a clean main that is merely behind Silora main;
create a missing local main from the fetched branch if needed. Inspect
local-only commits before publication. A clean `main` ahead of Silora main can
supply the candidate when upstream is already included. Unexpected commits,
divergence, tracked edits, or an existing Git operation require inspection
before proceeding. Do not switch someone else's branch, stash/reset their
edits, abort their operation, rebase, or force-push. Preserve unrelated
untracked files. Dry-run mode uses its separate preview checkout and keeps
local main and existing live executions intact.

Pin the full `fork_before` and `upstream_tip` SHAs. Establish the upstream
status from a successful fetch. Reconcile unfinished executions before taking
the no-upstream path, including a prepared merge awaiting approval.

If upstream is already included, follow
[release unpublished main commits](references/unpublished-main.md). When
`--edrock-sync` is selected, complete the import there before comparing the
candidate with GitHub Latest. If the final source matches Latest, stop
and report the reason. Send `unchanged` for a live no-change result when no
build ran. Dry runs make the same decision without notifications.

## Merge, validate, and commit locally

Follow `$silora-upstream-merge` through its fork audit and conflict resolution,
including the recovery ref and root `CHANGELOG.md`. For live cloud runs, send
`validating` after the merge is prepared and before the mandatory local checks.
Ask Matt about genuine product decisions or unresolved regressions; routine
resolutions need no additional approval.

With `--edrock-sync`, use the [Edrock preparation order](references/edrock-sync.md#prepare-the-candidate)
on either route. It validates and commits the upstream merge first, then
validates and commits each scoped import. Build from the resulting clean
commit on both routes.

For the local route, follow the
[exact-commit build order](references/local-release.md#prepare-the-exact-archive)
before running the build below. Add `--output-file` to the build command
and bind the resulting archive to the review.

Before the signed release build, prepare and, when extended, review the
[shared What Changed summary](references/release-announcement.md#write-the-shared-highlights-before-building)
from the full range between verified GitHub Latest and the candidate. Use the private
execution directory for the file and pass it to the signed local validation
build for both routes. Omit `--highlights-file` when there is no summary file.
For live runs on the local route, send the first
[local APK milestone](references/local-release.md#staff-milestones) after the
final release commit is pinned and the highlights are ready, before building.

For every new upstream merge, including documentation-only merges, require
both signed local release builds with tests and full release lint:

```sh
./build.sh --release=both --tests --lint \
  --highlights-file "$highlights_file" \
  --signing-dir /home/albinoman887/Workspace/SigmaStreams/Silo/source/silora-signing
```

Confirm the current options and tooling before running. Use JDK 21, the existing
SDK, persistent release signing, dependency verification, R8 optimization, and
matching mappings. Apply any additional affected checks from the merge skill.
Inspect actual test reports; disabled/empty tasks are not passing coverage.
Never substitute debug APKs, skip checks, or weaken dependency verification.
Fix merge-introduced problems and rerun affected validation; unresolved failures
stop before push or release. Keep signing material, logs, receipts, and build
output out of commits. Do not claim device testing without actual validation.

For the cloud route without `--edrock-sync`, finalize and commit the merge
and changelog together after validation, as the merge skill requires. Retain the tested tree/diff evidence:
during an uncommitted merge the local build can record the old HEAD. A
changelog-only final edit does not require another local compilation. GitHub
builds the public artifacts from the final commit.

Verify both pinned inputs are ancestors of the result. Fetch/recheck Silora
main before preparing the review. If it moved, inspect the new history and
safely integrate it only within the authorized merge scope. Repeat validation
for any added code and prepare an exact-commit archive if the local release
source changed. With `--edrock-sync`, check the combined result against the
recorded Edrock scope and pin, and rebuild from the updated final commit
before review. Stop for unexpected/unreviewed work. Record the current remote
SHA as the reviewed push baseline. Persist the local result and evidence,
then record approval below before pushing.

### Recheck the upstream pin

Recheck official upstream before binding approval. Use the scoped upstream
fetch and verify the pinned commit is still on official upstream main. If
upstream advanced normally, keep the pinned commit and report the newer tip
when relevant. If the pin was removed by a rewrite, hold the prepared result
for review. Apply the same check to a resumed run before a pending push or
handoff. If Matt requests the newer tip, prepare and validate a new candidate.

In dry-run mode, show the same factual review below with **Dry run — nothing
pushed or released** at the top. Include actual checks, the local preview
commit and diff, and the proposed push and release steps. For cloud, label
local APK versions as validation evidence because GitHub assigns its own build
metadata. For local, show the exact signed APK versions and archive as the proposed
release artifacts. Label its computed tag as planned. Show planned notifications
as unsent and report only verified remote state. Record
`dry_run_complete` and present the three choices above. The review must identify
the exact source/upstream SHAs, push destination, release route, workflow, and enabled
publication so Release this result can approve both actions. Wait for Matt's
selection before any push, workflow dispatch, or notification. If preparation
failed or produced no release candidate, show that result and omit the release
choice. Keep the preview
pending until an explicit choice. Keep, discard and release use their sections
in the dry-run reference; only release enters the approved publication phase.

## Record the review and approval

For a live merge or release of unpublished main commits, show Matt a concise
review with the details below. If upstream was already included, show the
commits since GitHub Latest and the pinned existing source. Report the merge
changelog and recovery ref only when applicable. For a direct `--release-only`
invocation, use the [current-branch review](references/release-only.md#review-and-publish)
with the same approval rules.

- The meaningful upstream changes, conflict decisions, and retained fork fixes.
  With `--edrock-sync`, include the pinned Edrock source, imports and their
  commit SHAs, and any deferred or already-covered changes.
- The verified GitHub Latest baseline, highlights mode, shared What Changed bullets and
  SHA-256, or the choice to omit the summary.
- Local checks and their actual results, with device-testing limits.
- The full local source and pinned upstream SHAs, recovery ref, reviewed remote
  baseline, and local changelog/diff so Matt can inspect the unpublished commit.
  Add GitHub links after the source is pushed.
- Destination `SiloraOSS/silora-android` `main` and a regular Latest release
  through the selected route. For cloud, identify **Silora Automation Release**
  (`fork-automation-release.yml`), its GitHub compilation, and its configured
  notifications. For local, show the archive, APK versions, hashes and
  publish-only workflow as described in [local APK releases](references/local-release.md).
- The current push and publication status, including any verified work from
  this execution on resumption.

### Apply live approval

Save the review in the private receipt with its source, upstream, push
destination, workflow, mode, route, and the release highlights hash when
present. For local publication, include the exact archive identity.

- With `--unattended` from this live invocation, post the validated review as a
  progress update. Bind the recorded invocation to these exact inputs and
  actions, record stage `approved`, then continue through push and publication
  in the same run.
- Otherwise, record stage `awaiting_approval`. On the local route, send
  `release_ready` through the repository notifier. Ask Matt to approve the
  exact push and release, or publication alone when the source is already on
  GitHub main. Wait for an explicit reply and record its scope.
  If Matt approves only the push, stop after verifying it.

Wait for a recorded approval before pushing, dispatching workflows, creating
tags or drafts, or uploading assets. While waiting, preserve the local commit
and resume record. Deferral or decline leaves publication pending or closed
without a `failed` or `handoff` milestone.

## Push, dispatch, and verify the approved release

For a direct `--release-only` invocation or a local unpublished-main release,
follow [review and publish](references/release-only.md#review-and-publish).
The steps here also cover a GitHub release of unpublished main commits.

This section is live-only, including a prepared dry run explicitly approved
through Release this result. Success alone or an older approval cannot
promote a dry run. Use its recorded release choice instead of asking for a
second routine confirmation.

Recheck HEAD, tracked source cleanliness, remote main, and the handoff
helper/workflow identity. For local, also reconcile and recheck the approved
archive before pushing. Remote main must still equal the reviewed baseline,
or the approved result when reconciling a previously attempted push. Do not
force-push, substitute a moved branch or fresh upstream tip, or silently merge
new code after approval. If the source, push destination, route, workflow, or
approved archive must change after approval has been bound, validate the new
result, show an updated review, and obtain fresh approval. This applies to
invocation approval as well. New upstream commits alone do not replace the
pinned upstream SHA.

If the approved commit still needs to reach GitHub, push the exact recorded
SHA with `git push silora FULL_APPROVED_RESULT_SHA:refs/heads/main`. Use the
same no-force refspec for both live and promoted dry-run results. Then
independently read GitHub main and require it to equal the approved result.
Reconcile an uncertain push by
exact SHA instead of guessing or dispatching without verified acceptance.
Persist the verified push. Recheck remote main before handoff; a moved remote
must not result in a release of different code. If either action stops, retain
the approval and known state for reconciliation; never claim the push or
release failed to happen merely because its response was uncertain.

With both actions approved and the push verified, follow
[publish and verify the local archive](references/local-release.md#publish-and-verify)
for the local route. The remaining steps in this section are for cloud.

For cloud, use the validated checkout
and substitute its full lowercase SHAs. No second release confirmation is needed:

```sh
python3 scripts/dispatch-automation-release.py \
  --source-sha FULL_VALIDATED_RESULT_SHA \
  --upstream-sha FULL_PINNED_UPSTREAM_SHA \
  --highlights-file "$highlights_file" \
  --receipt-dir /home/albinoman887/Workspace/SigmaStreams/Staging/silora-upstream-automation/handoffs \
  --publish
```

Omit `--highlights-file` when the review has no summary. Otherwise verify the
private file against the reviewed checksum before dispatch. Verify the
accepted run's highlights digest matches the reviewed file.

Verify the helper still targets `SiloraOSS/silora-android`,
`fork-automation-release.yml`, and `main`. Keep its durable receipts and run
matching; reconcile an accepted active/successful run rather than dispatching
another. Verify the accepted run ID, `headSha`, upstream identity, workflow,
branch, and publication mode. Send `handoff` for a completed merge with
its actual changelog and recovery ref. For unpublished main commits, report
the handoff in chat and let GitHub send its configured workflow notifications.
An uncertain response is unresolved state. Reconcile it and any old Manual
Release handoffs before another dispatch.

Follow the accepted run through completion, with bounded waits and concise
updates for meaningful changes. Preserve GitHub's tests, full release lint,
signed builds, artifact verification, publication lock, and configured Discord
notifications. Once cloud preparation accepts the pinned source, a later normal
advance of main does not substitute new code or cancel the job by itself.
Let GitHub send its build and result notifications. Claim release
success only after the run and result receipt confirm publication (or a
verified already-published source), and read back the public release's source
tag, non-draft status, and required assets. A successful validation-only or
skipped run alone is not publication evidence. After this execution publishes
and verifies a new release, apply the
[standing Discord changelog announcement](references/release-announcement.md).

Review failures before retrying. Do not automatically rerun jobs or dispatch a
replacement. Present the failure and proposed retry to Matt for fresh release
confirmation; prefer GitHub's failed-job rerun when appropriate. A new dispatch
after a reviewed failure requires `--retry-reviewed RUN_ID` for that matching
source/upstream/mode, with the helper's existing uncertain-outcome protections.

Finish with the source/upstream SHAs, validation and limits, push result,
changelog/recovery reference, Actions run, verified release link and changelog
announcement link or exact failure/waiting state. Keep it concise.
