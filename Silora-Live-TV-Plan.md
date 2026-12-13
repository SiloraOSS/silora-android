# Silora Live TV on Android TV

Project brief for Matt and Kyle. The product decisions below are agreed. The first-release scope remains proposed.

## Agreed product decisions

- **Access requires a Silo account.** Members reach Live TV through Silora’s existing Silo sign-in. They connect their IPTV subscription with a separate Xtream Codes provider address, username, and password.
- **The TV connects directly to the IPTV provider.** The provider authenticates the subscription and supplies the channel lineup, program guide, and streams. The design requires no Silo Server changes.
- **Live TV is opt-in on each TV.** Settings → Experimental → Live TV defaults off. Turning it on adds Live TV to the signed-in profile menu. Turning it off keeps the provider login and each profile’s favorites for the next visit.
- **Android TV comes first.** Revisit phone support after the TV experience is dependable.
- **Save one IPTV login per Silo account on each TV.** Silora encrypts the provider credentials on the TV. All profiles under the same Silo account reuse that login. Signing out of the Silo account or removing its Silo server clears the saved Live TV data for the affected accounts on that TV.
- **Each Silo profile has its own Live TV favorites.** Switching profiles switches the Favorites list. Changing the provider password keeps favorites for the same lineup.
- **Opening a guide tunes its first focused channel.** A preview plays in the upper right while the member browses. The tuned channel stays the same across groups and Favorites until the member tunes another channel. Back from full-screen playback returns the same stream to the preview. Leaving Live TV releases the connection. The preview defaults on. The production preference to disable it is deferred.
- **Channel logos come from the provider lineup.** Show the Xtream `stream_icon` beside the channel name in both groups and Favorites. Keep the name readable when artwork is unavailable.

## Starting point

Matt tested OwnTV and confirmed that it works with the target provider. The Silora pilot uses a small Xtream client and Silora’s existing Media3 player. OwnTV Core’s database and sync stack are broader than the pilot needs, and it requires Android API 26. Silora TV supports API 24. Upstream Silo lists IPTV as out of scope, so ongoing maintenance of this feature belongs to Silora. [OwnTV](https://github.com/ahXN00/OwnTV) · [OwnTV Core](https://github.com/ahXN00/OwnTV_Core)

## Proposed first release

A signed-in member can connect a provider, browse channel groups, save favorites, see what is on now and next, browse the guide with a remote, and tune a channel. Defer decisions on provider VOD, catch-up, recording, and multiview until after the TV pilot.

## Milestones

1. **Tune and switch channels inside Silora.** Verified in a debug build on a SHIELD. A signed-in Silo test profile connected to the provider, loaded a channel group, played three MPEG-TS channels, and switched channels five times on a one-connection subscription. A second client could stream after the SHIELD user pressed Back and again after pressing Home.
2. **Make setup and browsing usable on a shared TV.** Complete in the Android TV debug build. Implemented encrypted account-level setup and profile-level favorites. Two profiles on the SHIELD reused the same provider login and saved different channels. After a cold restart, the first profile could still tune its saved favorite. Keep credentials and credential-bearing stream URLs out of diagnostics. Returning members can open Favorites and the saved group list while Silora refreshes the lineup. Each group caches its channels when opened. Profiles share the lineup cache for their Silo account and IPTV subscription. If the provider is temporarily unreachable, members can still browse saved listings and retry the refresh.
3. **Build the guide around the remote.** Verified in the Android TV debug pilot on December 12. Groups and Favorites open a two-hour grid that scrolls through the provider’s full upcoming schedule. The focus outline and time grid move smoothly. Elapsed airtime is shaded up to the Now line. Up and Down retain the time being browsed. OK tunes a current program or opens details for an upcoming program. Back from playback restores the original guide position even after changing channels. Hold OK to reach Now and the selected channel’s favorite control. [Milestone 3 implementation and SHIELD checks](Silora-IPTV-Milestone-3.md)
4. **Qualify a TV pilot.** On representative member hardware, check an unavailable channel, expired provider credentials, a network interruption, and repeated tuning. Verify that members can move between Live TV and their Silo library and that regular Silo playback still works. Use a small pilot to decide what needs fixing before wider release.

## First-release review

Matt and Kyle still need to review the proposed first-release scope. The tuning and shared-TV results can inform the estimate for the remaining work.
