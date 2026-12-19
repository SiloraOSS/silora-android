# Release the current branch

`$silora-merge-and-release --release-only` publishes the current committed
Silora source with the existing local APK publisher. It skips the upstream
merge and the upstream no-change decision. A single approval covers the
exact commit, the archived APKs and the fast-forward of remote `main` when
needed. Use `$silora-merge-and-release --release-only --unattended` to authorize
the push if needed and publication without a confirmation pause. For the
[unpublished-main fallback on the local route](unpublished-main.md#prepare-and-publish),
build the eligible pinned `main` commit using that invocation's recorded
operation, mode, approval rules and progress notifications.

## Pin and build

1. Read the repository instructions, [execution receipts](execution.md), and
   [local APK release checks](local-release.md). Reconcile competing release
   attempts read-only. For a direct invocation, record
   `operation: release_only`, `release_route: local`, and the live or dry-run mode
   before preparing the source.
2. Record the current branch, full HEAD SHA, checkout and status. Require a
   named branch, a clean tracked tree and index, no in-progress Git operation
   and no untracked build inputs. Treat every committed change reachable from
   this HEAD and absent from remote main as a candidate for the review.
   Preserve the user's branch, files and history. Any desired source edits or
   commits must be handled before building the candidate.
3. Verify the `silora` fetch and push destination is
   `SiloraOSS/silora-android`. Read current GitHub `main` and fetch its commit
   if needed for the ancestry check. The candidate must equal or descend from
   remote main. If it is behind or diverged, explain which commits need to be
   integrated and stop. The publisher needs the approved source on main.
   Record the remote SHA as the review baseline.
4. In live mode build from the pinned clean checkout. In dry-run mode use the
   [preview checkout](dry-run.md#prepare-the-preview) starting at the pinned
   branch commit, and leave the original checkout alone.
   Prepare the [shared release highlights](release-announcement.md#write-the-shared-highlights-before-building)
   against the pinned commit, including the extended wording review when selected.
   For live runs, send `release_building` per the [local APK milestones](local-release.md#staff-milestones).
   Run the full release build once, omitting
   `--highlights-file` only if there is no summary:

   ```sh
   ./build.sh --release=both --tests --lint --output-file "$build_receipt" \
     --highlights-file "$highlights_file" \
     --signing-dir /home/albinoman887/Workspace/SigmaStreams/Silo/source/silora-signing
   ```

   Use a fresh receipt path in the private execution directory. The builder
   reads official upstream refs for version metadata. It builds the pinned
   commit without integrating those refs. Inspect the test and lint results
   and apply the archive, signature, mapping, checksum, version-order and
   planned-tag checks from [prepare the exact archive](local-release.md#prepare-the-exact-archive).
   The archive must identify the pinned source. Record its
   `upstream_checked_sha` and verify it is included in that source.

If Matt explicitly selects an existing archive, reuse it after the same
source and archive checks and review its actual validation evidence. If the
archive metadata records a highlights SHA-256, recover its exact
`assets/silora-release-highlights.md` from the verified TV APK into the
private execution directory and confirm the hash before review. With
`--extended-highlights`, require a verified extended file in the archive.
If absent, explain that a fresh build is needed and preserve the selected
archive. Skip `release_building` when no build runs.

## Review and publish

1. Recheck the remote baseline and reconcile the exact planned tag and any
   active release attempts. Show the branch and full SHA, the commits and
   diff awaiting a push, the actual checks, and the planned tag, APK versions
   and hashes. Include the shared highlights and checksum when present.
   Name **Silora Publish Local Build**, which verifies and
   publishes these APKs. Include the push to main only when needed.
2. For live releases, use [the shared approval rules](../SKILL.md#apply-live-approval).
   For a dry run, present **Release this result**, **Keep for later** and **Discard**
   under the [shared preview rules](dry-run.md#release-this-result). An
   approved preview starts with the first applicable publishing milestone.
3. Recheck the candidate and archive hashes, tracked tree, release eligibility,
   remote baseline and workflow. Before any push, record the approval. If needed,
   push the exact reviewed SHA using `git push silora FULL_APPROVED_RESULT_SHA:refs/heads/main`
   with no force flag. Verify GitHub main equals that SHA even if a push was
   unnecessary. A moved baseline or different candidate needs a new review.
   A push-only approval stops at the verified push.
4. Follow [publish and verify](local-release.md#publish-and-verify) through
   the upload, publish-only job, full asset read-back and Discord delivery.
   Use the [local APK milestones](local-release.md#staff-milestones) for
   `release_stopped` if the release conclusively stops.
5. Use the shared retry and reconciliation rules. On a reviewed retry, keep the
   execution ID. Report the commit, push status, validation, verified release
   and announcement links or exact stopping point in chat.
