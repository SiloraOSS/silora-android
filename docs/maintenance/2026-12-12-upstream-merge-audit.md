# Silora upstream merge audit, December 12, 2026

Silora can continue taking upstream changes through normal merges. The main
recurring cost is checking behavior in shared screens that both projects edit.
A clean Git merge can preserve a themed component while routing an action
around it.

## Where maintenance time will go

The initial style commit (`6190d8ad3`) and the work after the last upstream
merge (`211591cba..b488fc6c8`) give a useful sample. Of the last 100
non-merge upstream commits through `ea88fac2f`, 55 touched at least one
production Kotlin file changed in that sample. The TV player screen appeared
in 18, the TV detail screen in 10, and the shared detail components in eight.
These are same-file counts. Git can combine edits to different lines.

A palette change usually has a small review surface. New Home layouts,
navigation routes and player controls deserve more attention. Exercise the
specific upstream action on the affected custom layouts, including focus
entry and return on TV. Changes to diagnostics, playback or stored preferences
can require contract and migration tests even when the visible UI hardly changes.

## Rehearsal against official upstream

| Input | Commit |
| --- | --- |
| Local Silora main | `b488fc6c83c69cf71a3830d5fcc4b54589a525ce` |
| Official upstream main at review | `ea88fac2f675a47e8930a67e4291e1b021e03bcf` |
| Common ancestor | `83e28c8e471a885b34dc59a9a0d73b8863326dfe` |

A detached, disposable clone merged the pinned tips with rerere disabled.
Upstream brought three commits covering child Diagnostics reports, farm
avatars, and the split between development and submission instructions.
Fourteen of the 90 incoming paths also had fork edits. Git reported conflicts
in three files.

- **AGENTS.md.** Adopt upstream’s development/submission split, carry the
  fork-maintenance instructions and administrator exception forward, and review
  the cleanly inserted paragraph naming upstream’s application ID. Silora’s
  application ID is `org.silora.app`.
- **DiagnosticsSettingsStore.kt.** Preserve upstream’s account-specific choice
  and legacy preference fallback together with Silora’s server default and
  one-time migration. A device default cannot stand in for explicit
  authorization to send a child report.
- **DiagnosticsCoordinator.kt.** Retain upstream’s verified adult identity,
  profile and ownership checks for offline context. Keep Silora’s check that
  the cached context belongs to the selected report destination.
- **Farm avatars.** Git merged the changes automatically. When qualifying the
  real merge, verify a saved farm avatar in the ordinary header and profile
  menu, and verify the themed header buttons still open the correct menu.

The two Diagnostics conflicts were resolved in the trial clone for host
testing. Of 73 settings-store and coordinator tests, one failed. The fork’s
migration test called the new account-specific setter without an active
account, so it never saved the later hosted choice. The corrected trial
fixture writes the actual legacy device preference before migration and uses
the same signed-in account before and after reopening the store. With that
fixture, all 289 tests in the Android shared Diagnostics package passed
on the release host-test variant.

## Hypothetical upstream changes

Each case started at the common ancestor in its own clone and was merged into
the same pinned fork. Outcomes below describe Git and source inspection.

| Upstream edit | Observed merge | Maintenance decision |
| --- | --- | --- |
| Rename the TV transport source file | Clean. The renamed file contained Silora’s focused fill. | Follow the rename and refresh affected documentation pointers. |
| Extract Play/Pause into a dedicated copy of upstream’s button | Clean. The new Play/Pause call used the upstream fill and border rules. The adjacent controls still used Silora’s themed helper. | Keep the new upstream path and apply the theme roles there. Test the actual Play/Pause button. |
| Give the primary transport button a distinct fill at rest | Conflict on the fill expression. | Retain upstream’s distinction between primary and secondary controls and use Silora’s theme roles for focus. Check the stock fallback too. |
| Skip the Calendar scroll when selecting an empty day | Conflict in the date selection handler. | The upstream edit covers part of the behavior. Keep the named-day feedback and verify focus on both empty and populated dates before retiring the fork fix. |

## Documentation coverage

The technical checklist has entries for all 26 active IDs, two retired IDs
and two superseded IDs. The active manifest’s explicit source filenames resolve
in the checkout. Within `ui-style`, Library Wall is a design plan. The active
TV layouts include Spotlight, Hi-Fi and Video Club.

The merge skill now covers isolated rehearsals, reviewing clean merges through
their callers, partial upstream replacements, and the correct debug host-test
tasks for both Android apps. The checklist maps UI changes to representative
style checks and records the Diagnostics migration and authorization boundary.
See the [fork inventory](../../FORK_DIFFERENCES.md) and
[technical checklist](../../.agents/skills/silora-upstream-merge/references/fork-fixes.md).

The audit did not integrate upstream into Silora’s working branch, build an
APK, or qualify the pending merge on a device.
