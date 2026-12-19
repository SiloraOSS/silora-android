# Build signed APKs for testing

`$silora-merge-and-release --no-publish` merges official upstream as needed
and builds signed phone and TV APKs. Stop after verifying the local archive.
Keep the prepared commit on a separate local branch so testing can continue
without putting the result on Silora main. Fetches may update local refs.
Skip Git pushes, GitHub workflow dispatch, release staging and uploads, and
Discord milestones. Return the APKs without asking for release approval.

## Prepare the source

1. Follow the [execution receipt and reservation rules](execution.md#execution-receipt)
   for local work. Set `origin_mode: build_only`, `mode: build_only`, and
   `release_route: local`. Inspect other executions read-only and keep their
   approvals and handoffs separate.
2. For a merge, use the remote verification and scoped fetches in
   [Prepare the run](../SKILL.md#prepare-the-run). Pin local `main` if it
   equals or descends from fetched `silora/main`. Use fetched `silora/main`
   if local `main` is missing or merely behind. Inspect local-only commits
   and divergence as in the merge workflow. Pin official upstream. With
   `--release-only`, pin the named branch's current commit and skip the
   merge and remote-main release eligibility checks.
3. Create a worktree at `manual-runs/EXECUTION_ID/checkout` from the selected
   commit with a unique branch such as `codex/silora-build-EXECUTION_ID`.
   Record ownership and the source pins. Leave edits and in-progress operations
   in the original checkout and identify the committed source being built.
4. If upstream is missing, follow the upstream merge skill for the fork audit,
   recovery ref, conflict resolution, affected validation and changelog.
   Commit locally before the full build as in the
   [exact-commit build order](local-release.md#prepare-the-exact-archive).
   Apply [Edrock maintenance](edrock-sync.md) before the build if requested.
   When upstream is already included, build the selected commit after any
   requested imports. The same source may already be published and still
   qualify for a local test build.

## Build and verify the APKs

Build from the final commit with a clean index and tracked tree and no
untracked build inputs. Use a fresh output receipt in the private execution
directory, the usual SDK, JDK 21 and persistent signing key.

With `--extended-highlights`, [prepare and review the extended summary](release-announcement.md#write-the-shared-highlights-before-building)
from verified Latest through the selected commit first. Pass the accepted
`--highlights-file` to the build, verify the hash in both APKs, and keep the
file with the receipt. This is still a test build with no Discord delivery.
Without this opt-in, keep the usual test build below.

```sh
./build.sh --release=both --tests --lint --output-file "$build_receipt" \
  --signing-dir /home/albinoman887/Workspace/SigmaStreams/Silo/source/silora-signing
```

Use the reported `dist/local-*` archive in the build checkout. Inspect the
actual test and lint results and verify both APK identities, version codes,
signatures, mappings and checksums. Match `build-info.json` to the pinned
source and included upstream. Keep the verified archive, checkout, recovery ref
when present, and validation evidence. Record `build_only_complete` and release
the reservation. On failure, report the failed check and retain the recoverable
local work.

Report the prepared commit, validation, APK versions and absolute links to
`silora-phone.apk` and `silora-tv.apk`. If Matt later requests publication of
these APKs, start a separate live [current-branch release](release-only.md)
from the recorded checkout and review the saved archive under the usual
source, version, and approval rules.
