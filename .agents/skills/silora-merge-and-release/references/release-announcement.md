# Announce a verified Silora release

Matt authorized one automatic embed in `1568502343631114260`
(#📜・silo-daily-changelog) per newly published release from this skill. The
design preview is a one-time review. Future posts under this standing
exception need no user-facing preview or separate approval.

## Write the shared highlights before building

Use the current public GitHub Latest release in `SiloraOSS/silora-android`
as the baseline for **What Changed** on every release route. Read it with
`gh api repos/SiloraOSS/silora-android/releases/latest`. Verify that it is a
regular published release and that its tag resolves to the full
`source_sha` in that release's `build-info.json`. Record the tag and SHA.

Review the full commit range from that source through the exact candidate,
including official upstream commits brought in by merges and Silora changes.
Use `git log LATEST_SOURCE..CANDIDATE` and `git diff LATEST_SOURCE CANDIDATE`.
Summarize the main user-facing changes across the entire range. Group related
changes by topic and origin to fit the dialog. The generated GitHub Recent
changes list is a separate commit log. For a staged cloud merge, compare
the staged tree against the same baseline, then recheck the summary against
the final commit before binding approval.

Write up to four plain-language bullets in the private execution directory
as `release-highlights.md`. Keep each bullet to 120 characters before its
origin label. Use one `- ` bullet per line and end each with
`*(Silo upstream)*` for an official upstream change or `*(Silora)*` for a
fork change, including an imported patch. Use plain text within each bullet
so it reads well in the Android TV dialog. If the candidate has no highlights
worth showing, omit the input and record that choice.

Use `--highlights-file "$execution_dir/release-highlights.md"` on the local
build and, for the GitHub route, on the cloud dispatch. Keep the file outside
the checkout and preserve the exact bytes through validation, review,
publication and announcement. Record its SHA-256, the baseline tag and SHA,
and the final source SHA in the private execution receipt. Recheck GitHub
Latest before approval and before publication. If it advanced, verify the new
baseline and review the full range again. Changed bullets require a fresh
build and review. On resumption or retry, check the file against the recorded
hash.

## Post after publication

After this live execution verifies public publication and asset read-back,
record the verified tag and full source SHA. Compare the published
`build-info.json` highlights SHA-256 with the private release file. Use that
exact file for Discord. For a previously prepared build without a bundled
summary, write the Discord bullets from the verified pre-publication GitHub
Latest baseline and the full range through this release's source. Run the
helper from the repository checkout.

```sh
python3 -B scripts/announce-silora-release.py \
  FULL_PUBLIC_RELEASE_TAG FULL_VERIFIED_SOURCE_SHA \
  --highlights-file "$execution_dir/release-highlights.md" --publish
```

This applies to GitHub builds and local APK releases, including current-branch
releases and dry runs promoted to live. A tag already public before this
execution, a skipped build, an unapproved preview, or an unverified release
does not qualify. On resumption, finish a pending announcement only for a
verified release published by that execution.

The helper verifies the exact published GitHub tag and both APKs before
sending. It uses the SigmaUtils `discord-tools announce` command for a
single teal embed with the release title and Pacific publication date, short
highlights, build-specific APK links and the full GitHub release notes.
After SigmaUtils's persistent view is deployed and verified, the post pings
only **Silora Updates** (`1573885206174371840`) and includes **Get Silora
Updates** and **Stop Silora Updates** on the same embed. The buttons add or
remove only that role for the member who clicks. Before deployment the helper
can still post the release embed with no pings or buttons. Shorten the
highlights if they exceed the embed limit.

The local readiness marker is
`Staging/silora-upstream-automation/config/silora-updates.ready`. Record the
verified SigmaUtils deployment in it once the running bot includes the
tested controls. Remove it on rollback to a version without the view. The read-only embed preview
always shows the proposed role and buttons. An authorized automated release
uses the marker to choose the live payload and sends no extra audit post.

Per-release state stays private under
`Staging/silora-upstream-automation/release-announcements/`. A delivered
receipt returns the verified message link. For an uncertain send, use the
frozen announcement and recorded message ID or Discord channel history to
reconcile read-only. Record delivery only after the bot author, destination
and exact embed match. Preserve uncertain intents and avoid duplicate sends.

Save the message link in the execution receipt and report it with the GitHub
release. Report Discord failures separately from the confirmed release and
preserve both receipts. On the local route, attempt the staff milestone and
the changelog announcement independently.
