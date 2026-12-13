# Silora Live TV on Android TV

Project brief for Matt and Kyle. The product decisions below are agreed. The first-release scope remains proposed.

## Agreed product decisions

- **Access requires a Silo account.** Members reach Live TV through Silora’s existing Silo sign-in. They connect their IPTV subscription with a separate Xtream Codes provider address, username, and password.
- **The TV connects directly to the IPTV provider.** The provider authenticates the subscription and supplies the channel lineup, program guide, and streams. The design requires no Silo Server changes.
- **Live TV is opt-in on each TV.** Settings → Experimental → Live TV defaults off. Turning it on adds Live TV to the signed-in profile menu. Turning it off keeps the provider login and each profile’s favorites for the next visit.
- **Android TV comes first.** Revisit phone support after the TV experience is dependable.
- **Save one IPTV login per Silo account on each TV.** Silora encrypts the provider credentials on the TV. All profiles under the same Silo account reuse that login. Signing out of the Silo account or removing its Silo server clears the saved Live TV data for the affected accounts on that TV.
- **Each Silo profile has its own Live TV favorites.** Switching profiles switches the Favorites list. Changing the provider password keeps favorites for the same lineup.
- **The first nonempty guide in a Live TV visit tunes its first focused channel.** A preview plays in the upper right while the member browses. The tuned channel stays the same across groups and Favorites until the member tunes another channel. With the banner hidden, Back from full-screen playback returns the same stream to the preview. Leaving Live TV releases the connection. The preview defaults on. Milestone 7 adds the option to disable it.
- **Channel logos come from the provider lineup.** Show the Xtream `stream_icon` beside the channel name in both groups and Favorites. Keep the name readable when artwork is unavailable.

## Starting point

Matt tested OwnTV and confirmed that it works with the target provider. The Silora pilot uses a small Xtream client and Silora’s existing Media3 player. OwnTV Core’s database and sync stack are broader than the pilot needs, and it requires Android API 26. Silora TV supports API 24. Upstream Silo lists IPTV as out of scope, so ongoing maintenance of this feature belongs to Silora. [OwnTV](https://github.com/ahXN00/OwnTV) · [OwnTV Core](https://github.com/ahXN00/OwnTV_Core)

## Proposed first release

A signed-in member can connect a provider, browse the guide with a remote, save favorites, preview and tune live channels, and watch available catch-up programs. The pilot will establish which channels support reliable restart and seeking. Defer decisions on provider VOD, recording, and multiview until after the TV pilot.

## Milestones

1. **Tune and switch channels inside Silora.** Verified in a debug build on a SHIELD. A signed-in Silo test profile connected to the provider, loaded a channel group, played three MPEG-TS channels, and switched channels five times on a one-connection subscription. A second client could stream after the SHIELD user pressed Back and again after pressing Home.
2. **Make setup and browsing usable on a shared TV.** Complete in the Android TV debug build. Implemented encrypted account-level setup and profile-level favorites. Two profiles on the SHIELD reused the same provider login and saved different channels. After a cold restart, the first profile could still tune its saved favorite. Keep credentials and credential-bearing stream URLs out of diagnostics. Returning members can open Favorites and the saved group list while Silora refreshes the lineup. Each group caches its channels when opened. Profiles share the lineup cache for their Silo account and IPTV subscription. If the provider is temporarily unreachable, members can still browse saved listings and retry the refresh.
3. **Build the guide around the remote.** Verified in the Android TV debug pilot on December 12. Groups and Favorites open a two-hour grid that scrolls through the provider’s full upcoming schedule. The focus outline and time grid move smoothly. Elapsed airtime is shaded up to the Now line. Up and Down retain the time being browsed. The category sidebar switches between Favorites, All Channels, and provider groups. The original guide opened live channels in full screen and showed details for upcoming programs. Milestones 4 and 5 refine those controls. [Milestone 3 implementation and SHIELD checks](Silora-IPTV-Milestone-3.md)

### 4. Guide interaction and playback continuity

- Press OK on a different live channel to tune it in the corner and keep the guide open. Press OK on the channel already playing to expand that stream to full screen. This also works on channels without listings. A future listing opens its details and offers **Watch channel live**.
- Keep the preview playing across category changes, including when the new group has no channels, takes time to load, or excludes the tuned channel. A guide refresh must never start a new stream. Keep the one-connection limit throughout.
- Hold OK on a guide row to open its channel menu. Offer **Add to Favorites** or **Remove from Favorites** for the active Silo profile and **Jump to Now**. Remove the favorite button from the guide header. Dismissing the menu restores guide focus.
- Use dedicated remote controls throughout Live TV. Silora’s custom playback shortcuts apply outside IPTV.

**SHIELD checks.** With ABC East playing, switch from Favorites to US Entertainment, All Channels, and back. Verify that frames keep arriving on the same video surface and the player stays open. Repeat with ABC West playing while the newly selected group highlights ABC East. On a future listing, choose **Watch channel live**, use a channel key in full screen, dismiss the banner and press Back. The original listing should regain focus while the newly tuned channel plays in the corner. Hold OK on both current and future listings to check channel actions without tuning.

**December 12 result.** Passed these checks on the bedroom SHIELD with the dedicated test profile and an optimized, locally signed test release. ABC East kept playing through all three category changes. The longest gap across 1,789 measured frames was about 17 ms. Expanding ABC West and returning to the guide reused its player. Adding and removing CBS East left the original favorites intact. One Back press dismissed either dialog and restored the highlighted listing. Leaving Live TV released the player.

### 5. Catch-up, timeshift, and guide history

Import each channel’s archive availability and retention period. Keep historical programs within the available window and mark which ones can play. Test an ended program, restarting a program still on air, seeking near the live edge, and returning to live on the same channel. Verify actual playback against the provider before enabling each action. Keep a single connection and handle missing or expired archives.

The trial lineup advertised catch-up on 1,005 of 25,034 channels. Of these, 1,004 advertised three days and one advertised seven. ABC East supplied past listings marked for replay, but the current listing lacked that flag. On December 12, the provider returned decodable audio and video both for a completed program and for the start of an in-progress one. The provider honored an HTTP byte-range request for the completed program.

**First implementation.** Hold Left at Now to enter history. A ↶ marks an ended listing with a positive archive flag, a provider start time and a start inside the channel’s retention window. Press OK to play it full screen. Unavailable past listings keep the preview playing. For a channel with catch-up, hold OK on the current listing and choose **Start from beginning**. The player uses the provider’s local program time for requests and the TV’s time zone for display. The banner shows the replay title and elapsed playback. Choose **Live** to return to that channel’s broadcast. Milestone 6 brings these controls into the full-screen banner.

**SHIELD results, December 12.** On the dedicated test profile, browsing history kept ABC East playing and preserved the selected time across ABC East and West. Back repinned the guide. The 9 PM ABC East replay played, seeking worked, and returning to the guide kept the replay in the preview. Restarting the current ABC East program and choosing Live both worked. The player released the old stream before opening its replacement and released the last stream on exit.

**Still to verify.** ABC West accepted a restart and roughly seven minutes of forward seeks. Its guide said *Eyewitness News* while the replay showed *Wheel of Fortune*. The panel start time matched the guide's UTC timestamp. Check program alignment on more channels before assuming a time offset. The replay continued past the expected end of the initial recording window. Verify the automatic transition at the actual end of the stream and exercise provider-side failures for expired archives.

#### Pinned and free-scroll navigation

| Remote action | Guide behavior |
| --- | --- |
| Open the guide | Start pinned at the current program. Right browses upcoming programs. Left from future listings moves back toward Now. |
| Tap Left at the current program while pinned | Open the category sidebar. Right or Back dismisses it and restores the previous guide position. OK selects the highlighted category. |
| Hold Left at the current program while pinned | Unpin once and scroll into earlier listings. Wait for the short or long press before opening the sidebar. |
| Press Left or Right in free scroll | Move freely through past and future listings, even across Now. Stay unpinned until Back or full-screen playback. |
| Press Up or Down in free scroll | Change channels while preserving the time being browsed, including gaps in listings. |
| Hold Back with a preview playing | Expand the live stream or replay in the corner without retuning. Keep its original channel list for full-screen channel changes, even when browsing another group. |
| Tap Back in the free-scrolling grid | Jump to the current program on the highlighted channel and repin in one press. |
| Enter full screen from free scroll | End free scroll. Returning to the guide opens it pinned at the current program. Ordinary pinned browsing keeps the existing return-to-cell behavior. |

Show a subtle indication when free scroll is active. Browsing history leaves the current preview playing until the viewer chooses a program.

**December 12 SHIELD check.** With FOX West playing from Favorites, holding Back on a future ABC East listing in US Entertainment expanded FOX West. A tap restored the same ABC East listing. With an ABC East replay playing, holding Back in ABC West history expanded the replay at its current position. A tap repinned ABC West at Now. Both round trips kept the same player and video surface.

### 6. Full-screen playback controls

**Full-screen remote behavior, December 13.** The same controls apply to live TV and catch-up.

| Remote action | Result |
| --- | --- |
| Press any direction or OK with the banner hidden or showing tune information | Show the controls and focus Play/Pause. The opening press leaves playback and the channel unchanged. |
| Press Left or Right with controls focused | Move between available actions. Up and Down keep focus on the single row. |
| Press OK with controls focused | Activate the focused action. |
| Press Back | Hide a visible banner, including the one shown automatically on tune. If the banner is already hidden, return directly to the guide. |
| Press Channel + or Channel − | Switch channels in the tuned lineup. On remotes without channel keys, choose a channel in the guide. |

The banner always shows 15-second rewind and forward around Play/Pause, with **Start from beginning** and **Live** on the right. A skip never changes channels. Dim unavailable controls and leave them out of the focus order. Check availability again for each new channel, including channels reached with the remote while the guide is closed.

On a supported live broadcast, rewind opens the current program’s archive 15 seconds before its available end. **Start from beginning** opens the same program at the start. During replay the progress bar follows the playback position. Forward at the archive boundary and **Live** both return to the same channel’s live feed.

**December 12 SHIELD check.** Remote events sent through ADB distinguished an OK tap from a hold. Up and Down switched between ABC East and West, and the banner followed the tuned channel. With ABC East replay paused, forward moved the counter from 00:08 to 00:23 and rewind returned it to 00:08. **Live** resumed ABC East from replay. Pausing the live broadcast also enabled **Live**, which dropped the paused buffer and resumed the same channel at the live edge. On Anchorage KYUR, both skips and restart were dim and Left and Right kept focus on Pause.

**December 13 checkpoint.** Matt confirmed that the physical remote worked as expected and the delay when rewinding from live was normal. On ABC East, moving video took more than 15 seconds to resume during the SHIELD test. The player later returned to live. Milestones 5 and 6 are implemented. The remaining archive checks in Milestone 5 carry forward to the TV pilot.

**December 13 remote revision.** On the bedroom SHIELD, all four directions and OK sent through ADB opened the controls with Pause focused during both live ABC East and catch-up. The player and video surface stayed the same throughout each sequence. Holding Right opened the controls without moving focus past Pause. Back dismissed the tuning banner and the interactive controls, including while paused. With the banner hidden, Back restored the guide. Channel +/− switched between ABC East and West. Leaving Live TV released the player.

### 7. Guide polish and customization

Add the preview preference, refine the category sidebar and catch-up indicators, and review genre colors and guide appearance settings. When multiple providers are supported, put each playlist name above its groups. OK on the name expands or collapses that list.

### 8. Qualify a TV pilot

On representative member hardware, check an unavailable channel, expired provider credentials, a network interruption, repeated tuning, and recovery from failed catch-up. Exercise both guide modes, archive boundaries, and the single-connection limit. Verify that members can move between Live TV and their Silo library and that regular Silo playback still works. Use a small pilot to decide what needs fixing before wider release.

## First-release review

Matt and Kyle still need to review the proposed first-release scope. The tuning and shared-TV results can inform the estimate for the remaining work.
