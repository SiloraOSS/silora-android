# Skip Credits

On phone and TV, open **Skip Credits** in Playback settings.

| Mode | Behavior |
| --- | --- |
| Use profile setting | Clear this device's credits choice and follow the profile. |
| Never | Play credits without offering a credits skip button. |
| Ask to skip | Show a Skip Credits button during a credits segment. |
| Skip automatically | Seek to the end of each credits segment once per playback. |

With **Use profile setting**, the profile's `playback.auto_skip_credits` value
maps `true` to **Skip automatically** and `false` to **Ask to skip**. An unset
profile value also uses **Ask to skip**. An explicit choice overrides that value
for the current account, profile, server, and device. Selecting **Use profile
setting** clears the local mode and any device override of the profile value.
Server refreshes preserve an explicit local choice.

**Skip automatically** requires a known runtime and an active credits marker.
It seeks to that segment's end, bounded by the runtime, so scenes between
segments remain playable. Rewinding into an already skipped segment does not
skip it again.
Phone downloads use the same behavior when their metadata includes markers.

Automatic skips wait during pauses, loading, scrubbing and content handoffs.
In Watch Party, **Skip automatically** offers the permission-gated manual
action. **Never** hides it. Recap skipping is independent of this setting.
Up Next keeps its own trigger and autoplay settings.

When automatic skipping is active, both settings screens warn that incorrect
credits markers can skip content or cause playback issues.

`CreditsSkipMode` defines the three explicit modes. `AndroidPlayerSettingsStore`
handles profile inheritance and device overrides. `CreditsAutoSkipController`
tracks skipped segments, and `markerSkipTarget` controls manual credits actions.
The phone and TV player view models feed playback snapshots to the controller
and seek to its targets.
