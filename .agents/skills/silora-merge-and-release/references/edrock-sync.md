# Include maintenance from Edrock

Use this step only with `--edrock-sync`. Read
[Silora Edrock Sync](../../silora-edrock-sync/SKILL.md) in **import mode**.
The flag authorizes maintenance of active Edrock-derived behavior already
recorded in `FORK_DIFFERENCES.md`. Follow the Edrock skill for version
selection, patch comparison, adaptation, safety checks, validation, and
tracking.

## Prepare the candidate

1. If the pinned upstream tip needs merging, complete the upstream fork
   audit, affected checks and changelog, and commit the merge first on
   either release route.
   The Edrock import requires a clean base. If upstream is already included,
   use the clean selected main commit. In dry-run mode, perform both steps
   only in the owned preview checkout.
2. Pin Edrock’s latest published release and compare it with the post-merge
   source, official upstream, and per-feature coverage. Adapt only updates to
   adopted behavior. A mixed patch can contribute just the relevant part.
   Exclude new features, retired or superseded behavior, and unrelated
   changes. Use the current manifest for partial adoptions, such as raw
   HEVC diagnostics and TV AI audio-source selection. Report other findings
   without adding them to the candidate.
3. Use the same release reservation and receipt. Follow the import skill for
   recovery refs, targeted checks, scoped commits and their tracking records.
   Ordinary in-scope fixes require no separate approval. Surface decisions
   that would change established behavior. A verified no-op proceeds with
   the current candidate. Resolve or report source verification failures and
   incomplete imports before proceeding. Ask for explicit direction before
   releasing without a requested sync that could not be completed.
4. Pin the clean final commit. In build-only mode, continue to the
   [signed build for testing](no-publish.md#build-and-verify-the-apks).
   For a release, if upstream was already included, compare this
   result with GitHub Latest using [unpublished-main eligibility](unpublished-main.md#select-the-candidate).
   Generate release highlights and run the full signed phone and TV validation
   build from the final commit on either route. Targeted merge and import
   checks still apply. The one release approval covers the reviewed final
   commit and, on the local route, its exact signed archive.
