# Silora Live TV on Android TV

Project brief for Matt and Kyle. The product decisions below are agreed. The first-release scope remains proposed.

## Agreed product decisions

- **Access requires a Silo account.** Members reach Live TV through Silora’s existing Silo sign-in. They connect their IPTV subscription with a separate Xtream Codes provider address, username, and password.
- **The TV connects directly to the IPTV provider.** The provider authenticates the subscription and supplies the channel lineup, program guide, and streams. The design requires no Silo Server changes.
- **Live TV is opt-in on each TV.** Settings → Experimental → Live TV defaults off. Turning it on adds Live TV after Home in the top bar and in the signed-in profile menu. Turning it off keeps the provider login and each profile’s favorites for the next visit.
- **Android TV comes first.** Keep TV qualification under 9D. Start the third pass by sharing the existing Android TV implementation while the pilot can continue on a separate candidate. Build a touch interface for Android phones once the shared code passes TV regression checks.
- **Share IPTV playlists across profiles on each TV.** Each Silo account can save multiple named Xtream Codes subscriptions. Silora encrypts the credentials on the TV. All profiles under that account share playlist names, order and enabled state. Signing out of the Silo account or removing its Silo server clears the saved Live TV data for the affected accounts on that TV.
- **Each Silo profile has its own Live TV favorites and channel history.** Switching profiles switches both lists. Changing the provider password keeps both lists for the same lineup.
- **Live TV opens directly in the guide at Now.** Remember each profile’s selected group on this TV, including the distinction between global and playlist Favorites or All Channels. Highlighting a sidebar item leaves the selection alone. If the saved group is unavailable, open global Favorites for a favorite or the last watched channel’s own All Channels view. With neither a group nor watch history, prefer Favorites, then global All Channels.
- **Preview starts live on the last channel watched full screen.** Use the most recent channel from an enabled playlist, even after catch-up. If the saved group contains that channel, focus it in the third visible row whenever possible (7K). Show each channel at most once. If the group excludes the last channel, highlight the first row while keeping the last channel in the preview. Without history, tune the first row. The upper-right preview keeps playing across groups and Favorites until the member tunes another channel. With the banner hidden, Back from full-screen playback returns the same stream to the preview. Leaving Live TV releases the connection. Preview defaults on. With it off, focus the same row and wait for OK to play full screen. Returning to the guide releases playback.
- **Channel logos come from the provider lineup.** Show the Xtream `stream_icon` beside the channel name in both groups and Favorites. Keep the name readable when artwork is unavailable.

## Starting point

Matt tested OwnTV and confirmed that it works with the target provider. The Silora pilot uses a small Xtream client and Silora’s existing Media3 player. OwnTV Core’s database and sync stack are broader than the pilot needs, and it requires Android API 26. Silora TV supports API 24. Upstream Silo lists IPTV as out of scope, so ongoing maintenance of this feature belongs to Silora. [OwnTV](https://github.com/ahXN00/OwnTV) · [OwnTV Core](https://github.com/ahXN00/OwnTV_Core)

## Proposed first release

A signed-in member can connect a provider, browse the guide with a remote, save favorites, preview and tune live channels, and watch available catch-up programs. The pilot will establish which channels support reliable restart and seeking. Plan multiview for the second pass. Defer decisions on provider VOD and recording until after the TV pilot.

Milestone 8 covers Live TV Search and Milestone 9 covers pilot testing. See the [second-pass TV enhancements](#second-pass-plan) and [third-pass Android phone plan](#third-pass-plan) for work beyond the first release.

## Milestones

1. **Tune and switch channels inside Silora.** Verified in a debug build on a SHIELD. A signed-in Silo test profile connected to the provider, loaded a channel group, played three MPEG-TS channels, and switched channels five times on a one-connection subscription. A second client could stream after the SHIELD user pressed Back and again after pressing Home.
2. **Make setup and browsing usable on a shared TV.** Complete in the Android TV debug build. Implemented encrypted account-level setup and profile-level favorites. Two profiles on the SHIELD reused the same provider login and saved different channels. After a cold restart, the first profile could still tune its saved favorite. Keep credentials and credential-bearing stream URLs out of diagnostics. Returning members can open Favorites and the saved group list while Silora refreshes the lineup. Each group caches its channels when opened. Profiles share the lineup cache for their Silo account and IPTV subscription. If the provider is temporarily unreachable, members can still browse saved listings and retry the refresh.
3. **Build the guide around the remote.** Verified in the Android TV debug pilot on December 12. Groups and Favorites open a two-hour grid that scrolls through the provider’s full upcoming schedule. The focus outline and time grid move smoothly. Elapsed airtime is shaded up to a single Now line at 50% opacity that runs through all visible program rows and the gaps between them. Up and Down retain the time being browsed. The category sidebar switches between Favorites, All Channels, and provider groups. The original guide opened live channels in full screen and showed details for upcoming programs. Milestones 4 and 5 refine those controls. [Milestone 3 implementation and SHIELD checks](Silora-IPTV-Milestone-3.md)

**Guide loading after restart.** Keep up to 256 recent Xtream channel schedules per Silo account and playlist on the TV. Each row has a 128 KiB limit. For larger archives, save a shorter preview and request the full schedule when the row is needed. Reuse complete listings for 15 minutes. Show older listings for up to 24 hours while refreshing them. Channel and EPG updates leave these saved schedules and their freshness checks independent.

Load the visible channels first and prepare one screen above and below the grid. Limit background schedule requests to two at a time. Share each channel’s request with the preview and player. Reopen the saved full XMLTV guide while checking whether fresh listings are due. A failed download leaves the last complete guide available.

After a successful XMLTV download, save up to 4 MiB of titles, airtimes, genre IDs and channel mappings per account and playlist. Use them for up to 24 hours while the full guide opens or the first download finishes. For large feeds, shorten the time range to cover more channels. Keep the recently browsed rows ready as the new guide takes over. Manual guide refresh replaces the saved titles. Removing the playlist or account clears them.

Skip speculative schedule requests for channels with local listings at the browsed time. Allow 350 ms for those rows to settle before fetching details. Show new results before waiting for disk writes. Preserve manual guide assignments and use only the tuned channel’s own provider data for catch-up eligibility.

**Bedroom SHIELD, December 18, 2026.** Played ABC East from the first playlist’s Favorites, browsed SS-TV+ Favorites without tuning, expanded the preview and restarted. Both builds restored SS-TV+ Favorites with ABC East in the preview. After holding Back and then pressing Back with the controls hidden, the previous build opened All Channels. The updated build opened the first playlist’s Favorites with ABC East focused. A separate restart restored US Entertainment with ABC East focused. That group also won over Favorites after browsing the other playlist within the same session. Automated checks cover the same stream ID on both playlists and the non-favorite fallback.

**Bedroom SHIELD check.** After a cold restart, the test profile’s one favorite, ABC East, restored its listing from disk. Opening Favorites and scrolling 24 rows through All Channels took 30 per-channel requests on the first visit and five on the second, with 26 disk restores. In a separate offline test with 30 saved favorites, scrolling to row 25 displayed the expected program with zero per-channel requests.

### 4. Guide interaction and playback continuity

- Press OK on a different live channel to tune it in the corner and keep the guide open. Press OK on the channel already playing to expand that stream to full screen. This also works on channels without listings. A future listing opens its details and offers **Watch channel live**.
- Keep the preview playing across category changes, including when the new group has no channels, takes time to load, or excludes the tuned channel. A guide refresh must never start a new stream. Keep the one-connection limit throughout.
- Hold OK on a guide row to open its channel menu. Offer **Add to Favorites** or **Remove from Favorites** for the active Silo profile and **Jump to Now**. Remove the favorite button from the guide header. Dismissing the menu restores guide focus.
- Use dedicated remote controls throughout Live TV. Silora’s custom playback shortcuts apply outside IPTV.

**SHIELD checks.** With ABC East playing, switch from Favorites to US Entertainment, All Channels, and back. Verify that frames keep arriving on the same video surface and the player stays open. Repeat with ABC West playing while the newly selected group highlights ABC East. On a future listing, choose **Watch channel live**, use a channel key in full screen, dismiss the banner and press Back. Focus should land on Now for the newly tuned channel while it plays in the corner. Hold OK on both current and future listings to check channel actions without tuning.

**December 12 result.** The original checks passed on the bedroom SHIELD with the dedicated test profile and an optimized, locally signed test release. The guide return behavior has since changed. ABC East kept playing through all three category changes. The longest gap across 1,789 measured frames was about 17 ms. Expanding ABC West and returning to the guide reused its player. Adding and removing CBS East left the original favorites intact. One Back press dismissed either dialog and restored the highlighted listing. Leaving Live TV released the player.

### 5. Catch-up, timeshift, and guide history

Import each channel’s archive availability and retention period. Keep historical programs within the available window and mark which ones can play. Test an ended program, restarting a program still on air, seeking near the live edge, and returning to live on the same channel. Verify actual playback against the provider before enabling each action. Keep a single connection and handle missing or expired archives.

The trial lineup advertised catch-up on 1,005 of 25,034 channels. Of these, 1,004 advertised three days and one advertised seven. ABC East supplied past listings marked for replay, but the current listing lacked that flag. On December 12, the provider returned decodable audio and video both for a completed program and for the start of an in-progress one. The provider honored an HTTP byte-range request for the completed program.

**First implementation.** Hold Left at Now to enter history. A ↶ marks an ended listing with a positive archive flag, a provider start time and a start inside the channel’s retention window. Press OK to play it full screen. Unavailable past listings keep the preview playing. For a channel with catch-up, hold OK on the current listing and choose **Start from beginning**. The player uses the provider’s local program time for requests and the TV’s time zone for display. The banner shows the replay title and elapsed playback. Choose **Live** to return to that channel’s broadcast. Milestone 6 brings these controls into the full-screen banner.

**SHIELD results, December 12.** On the dedicated test profile, browsing history kept ABC East playing and preserved the selected time across ABC East and West. Back repinned the guide. The 9 PM ABC East replay played, seeking worked, and returning to the guide kept the replay in the preview. Restarting the current ABC East program and choosing Live both worked. The player released the old stream before opening its replacement and released the last stream on exit.

**Catch-up start times.** On ABC West, the guide said *Eyewitness News* while the replay showed *Wheel of Fortune*. On NBC East, selecting *Saturday Night Live* started the 8 PM local news. The app now sends the provider’s local time in the Xtream timeshift format `YYYY-MM-DD:HH-MM`. Both guide replay and **Start from beginning** use the scheduled minute. Automated checks cover starts at :00, :30 and :35.

**December 13 bedroom SHIELD check.** Saturday’s 8 PM NBC East replay showed the News 4 New York opening. The 8:29 PM listing played commercials followed by the *Saturday Night Live* opening sketch about 80 seconds in. Sunday’s 8:30 PM FOX East replay matched the Louisiana episode of *Raw Travel*. **Start from beginning** on CBS East’s 11:35 PM listing played *Face the Nation*.

**Still to verify.** Check schedule alignment separately when the live broadcast also differs from the guide. On Sunday evening NBC East listed *Meet the Press* while the live feed showed *In Touch*. The earlier ABC West test accepted a restart and roughly seven minutes of forward seeks, then played past the expected end of the recording window. Check provider-side failures for expired archives.

#### Pinned and free-scroll navigation

| Remote action | Guide behavior |
| --- | --- |
| Open the guide | Start pinned at the current program. Right browses upcoming programs. Left from future listings moves back toward Now. |
| Tap Left at the current program while pinned | Open the category sidebar. Right or Back dismisses it and restores the previous guide position. OK selects the highlighted category. |
| Tap Left again from a channel category | Open the Silora navigation sidebar (Milestone 7D). Right or Back returns to the highlighted category. |
| Hold Left at the current program while pinned | Unpin and move to the previous program once. Ignore repeats until Left is released. A short Left press still opens the sidebar. |
| Press Left or Right in free scroll | Move freely through past and future listings, even across Now. A tap of Back repins the grid. |
| Press Up or Down in free scroll | Change channels while preserving the time being browsed, including gaps in listings. |
| Hold Back with a preview playing | Expand the live stream or replay in the corner without retuning. Keep its original channel list for full-screen channel changes, even when browsing another group. |
| Tap Back while browsing future listings or in free scroll | Jump to Now on the highlighted channel and follow the clock again. Keep the preview playing. |
| Press Back in the grid while following Now | Ask **Leave Live TV?** with **Stay** focused. **Leave** releases playback and exits. When confirmation is off, exit immediately. |
| Return from full-screen live playback | Focus Now on the tuned channel, even after browsing ahead or changing channels. Use the row placement in 7K. |
| Return from catch-up opened in guide history | Restore the guide time and window from entry on the tuned channel. Keep free scroll active. Tap Back again to jump to Now without interrupting the replay in the preview. |
| Select a different group in the sidebar | Save the group and start at Now. Focus the tuned channel if present, otherwise the first channel. Use the row placement in 7K and keep the preview playing. |

Seeking or continuing into the next recorded show leaves the saved guide time unchanged. Choosing **Live** or changing channels clears it. Rewinding live playback or restarting a current show from Now returns to Now.

Keep the open group if it contains the tuned channel. Otherwise return to the group the channel came from. If the original group is unknown or no longer applies, open Favorites for the tuned playlist if the channel is a favorite. Otherwise open All Channels for that playlist. This fallback only applies on return to the guide. App startup still restores the last browsed group independently of the preview. Reserve a row for the tuned channel if it falls outside the 10,000-channel limit. Match both the playlist and stream ID. Dismissing a dialog or sidebar keeps the highlighted guide cell.

**Bedroom SHIELD check.** After a cold restart, the guide restored the selected playlist’s Favorites with ABC East focused and playing. After switching to US CA UK NEWS and restarting again, the guide focused ABC News Live in that group and played ABC East in the preview. Back from a future listing returned to Now. One more press left Live TV and released the stream.

Show a subtle indication when free scroll is active. Browsing history leaves the current preview playing until the viewer chooses a program.

**December 12 SHIELD check of the earlier return behavior.** With FOX West playing from Favorites, holding Back on a future ABC East listing in US Entertainment expanded FOX West. A tap restored the same ABC East listing. With an ABC East replay playing, holding Back in ABC West history expanded the replay at its current position. A tap repinned ABC West at Now. Both round trips kept the same player and video surface.

### 6. Full-screen playback controls

**Original full-screen controls, December 13.** Milestone 7B extends these controls with new panels and a hold gesture for Right.

| Remote action | Result |
| --- | --- |
| Press any direction or OK with the banner hidden or showing tune information | Show the controls and focus Play/Pause. The opening press leaves playback and the channel unchanged. |
| Press Left or Right with controls focused | Move between available actions. Up and Down keep focus on the single row. |
| Press OK with controls focused | Activate the focused action. |
| Press Back | Hide a visible banner, including the one shown automatically on tune. If the banner is already hidden, return directly to the guide. |
| Press Channel + or Channel − | Switch channels in the tuned lineup. On remotes without channel keys, choose a channel in the guide. |

The banner shows rewind and forward around Play/Pause, with **Start from beginning** and **Live** on the right. A skip never changes channels. Dim unavailable controls and leave them out of the focus order. Check availability again for each new channel, including channels reached with the remote while the guide is closed.

With local timeshift off, the first rewind on a supported live broadcast targets 75 seconds behind live. Subsequent rewinds move 15 seconds. See 7J for the live threshold and rapid taps. **Start from beginning** opens the program at the start. During replay the progress bar follows the playback position. **Live** returns to the channel’s current broadcast. Changing channels tunes live.

**Continuous catch-up.** When a replay ends, play the next recorded program on the same channel and playlist. Update the title, times and progress for each program. Keep the banner hidden if it was hidden. This works in full screen and in the guide preview, even while browsing a different group. If a forward skip crosses the boundary, carry the remaining seconds into the next program and preserve pause.

**Manual catch-up reconnect.** If recovery stops partway through a recording, replace **Start from beginning** with **Reconnect**. When watching full screen, automatically show the controls with **Reconnect** highlighted. Press **OK** once to reopen the same recording at the saved program position even if the player has lost the duration. Keep **Live** available and restore **Start from beginning** when normal playback resumes.

**TV and phone recovery.** Save the last reliable program position during playback independently of diagnostics. A deliberate seek sets a new position. An unexpected clock jump just before a failure must not move the viewer several minutes away. After the viewer selects **Reconnect**, retry the saved point first. If the same parser or decoder failure recurs before five seconds of progress, show **Skipping 30 seconds to recover playback…** and open a fresh request 30 seconds ahead. A decoder retry also qualifies if it renders a frame and Media3 then reports buffering stuck without loading, with no transport failure. Allow one more step to 60 seconds from the original point, then offer **Reconnect** again. Preserve pause and close each request before the next. Keep ordinary network retries separate. Never skip across a program boundary or into the last minute before Live.

**Bedroom SHIELD check.** Tested the December 17 NBC East *Late Night With Seth Meyers* archive with one stream at a time. At 4:31, both 5:01 and 5:31 failed within the same provider minute. A second **Reconnect** reached 6:01 automatically. Near 10:05 the player clock jumped back to 6:17, but **Reconnect** resumed at 10:04.95. At 10:34 the exact retry rendered a frame and stalled. Silora displayed the skip message and resumed at 11:04 without a manual skip.

Use the tuned channel’s Xtream schedule and archive permissions. If playback of a growing recording ends early or a read fails, reopen the same archive at the saved position, subject to the 7J live threshold. Give the provider time to publish more video. Stop retrying if playback cannot progress. Cancel a pending retry when the viewer chooses Live, changes channels or leaves Live TV. If the next program is missing, expired or unavailable, stay in catch-up and offer **Live** or a return to the guide.

**December 12 SHIELD check.** Remote events sent through ADB distinguished an OK tap from a hold. Up and Down switched between ABC East and West, and the banner followed the tuned channel. With ABC East replay paused, forward moved the counter from 00:08 to 00:23 and rewind returned it to 00:08. **Live** resumed ABC East from replay. Pausing the live broadcast also enabled **Live**, which dropped the paused buffer and resumed the same channel at the live edge. On Anchorage KYUR, both skips and restart were dim and Left and Right kept focus on Pause.

**December 13 checkpoint.** Matt confirmed that the physical remote worked as expected and the delay when rewinding from live was normal. On ABC East, moving video took more than 15 seconds to resume during the SHIELD test. The player later returned to live. Milestones 5 and 6 are implemented. The remaining archive checks in Milestone 5 carry forward to the TV pilot.

**Continuous catch-up on the bedroom SHIELD.** After a seek near the end of Sunday’s 8 PM FOX East recording, *In Depth With Graham Bensinger* finished and *Raw Travel* started in catch-up at 8:30 PM. A paused 15-second skip with about ten seconds left in the recording landed in *TMZ* at 00:04 and stayed paused. Playback resumed after buffering. Choosing **Live** returned to the current FOX East broadcast. Leaving Live TV released the player.

The first preview test stopped at 30:00 of 30:00 with a playback error. The player now treats an error as completion only when video has played to the end of an aired program. On retest, the guide stayed focused on FOX West while FOX East continued into *Raw Travel* in the preview. Holding Back expanded the replay at 00:13 with video playing.

**Growing recording on the bedroom SHIELD.** During *The Briefing with Jen Psaki: Weekend* on MS NOW, the 14:02 marker sat about 23% across the one-hour bar. Playback reconnected at 43:14 with the marker still at 41:59. OK sought to 41:59 and playback resumed. A second reconnect at 45:14 also stayed in catch-up. During *Way Too Early With Ali Vitali*, a seek to 00:58 triggered a reconnect that paused video for about 40 seconds. Playback resumed near the target and continued in catch-up until the viewer chose **Live**.

**December 13 remote revision.** On the bedroom SHIELD, all four directions and OK sent through ADB opened the controls with Pause focused during both live ABC East and catch-up. The player and video surface stayed the same throughout each sequence. Holding Right opened the controls without moving focus past Pause. Back dismissed the tuning banner and the interactive controls, including while paused. With the banner hidden, Back restored the guide. Channel +/− switched between ABC East and West. Leaving Live TV released the player.

### 7. Guide and player experience

**Roadmap.** The TV pilot includes 7A through 7K. Milestone 8 adds Search at the top of the navigation sidebar.

#### 7A. Guide enhancements

- **Program details.** Hold OK on a past, current or future listing and choose **Show program details**. Reuse the upcoming program dialog. Show the highlighted program’s title, description, channel name and logo, date, airtime and duration. Offer **Watch channel live**, **Start from beginning** or **Play catch-up** when available. Opening details keeps the preview playing. Back restores the highlighted listing.
- **Catch-up indicators.** Place a small clock beside each channel that supports catch-up. Keep the ↶ on individual past programs that can still play. A channel can show the clock even when a particular program has expired.
- **Sliding category sidebar.** Slide the channel column, time ruler and program grid to the right as the sidebar opens. Keep the grid at its original width so later listings move off the right edge and the current program stays visible. Right or Back slides the guide into place and restores focus. OK applies the selected group. Keep the preview playing throughout.

When multiple providers are supported, place each playlist name above its groups. OK on the name expands or collapses that list.

**December 13 SHIELD check.** In the optimized test release, FOX West kept playing while the viewer opened past, current and future ABC East listings. Back restored the highlighted listing. The details dialog played an earlier show, restarted the current show and tuned the live channel. ABC East showed a channel clock and replay arrows on eligible programs. Anchorage KYUR had no clock and its past listing explained that catch-up was unavailable.

The sidebar recording showed the grid sliding out and back with the preview fixed in place. Right and Back restored the same cell. Switching to US Locals kept ABC East playing. Leaving Live TV released the player.

#### 7B. Now Playing, catch-up seeking and channel history

Open the on-screen display (OSD) with the standard playback controls below the progress bar. Program details expand above the bar. Recent channels share the space used by the controls. Live TV and catch-up use the same [program seekbar](#seeking-through-timeshift-history). In full-screen live TV, holding Right recalls the previous channel by default.

**Playback status.** Show tuning and availability messages in the upper left of full-screen video. During restart or seeking, buffering leaves the progress bar and controls in place. If the banner is hidden, buffering keeps it hidden. The guide preview keeps its own caption.

**Full-screen remote layout**

| Starting point | Remote action | Result |
| --- | --- | --- |
| Live TV with the OSD hidden or tuning information visible | Press Up or Down | Switch one channel in the tuned lineup and refresh the information banner. |
| Live TV with the OSD hidden or tuning information visible | Press OK, Left or Right | Show the controls and focus Play/Pause without activating it. |
| Catch-up with the OSD hidden or automatic tuning banner visible | Press any direction or OK | Focus Pause while playing or Play while paused without activating it. |
| Live TV with the OSD hidden or tuning information visible | Hold Left | Show the compact tuning information by default. Repeat the hold to refresh its timeout. |
| Live TV with the OSD hidden or tuning information visible | Hold Right | Tune the previous channel live by default. Ignore repeats and the release of that press. |
| Standard controls | Left, Right or OK | Move between enabled actions or activate the focused one. |
| Standard controls | Up | Focus the progress bar for a seekable program. Otherwise open program details directly. |
| Live or catch-up progress bar | Up | Show program details. Down from details returns to the bar. |
| Live or catch-up progress bar | Left or Right | Move the marker within the scheduled program. Hold to accelerate. OK confirms, Down or Back cancels. |
| Standard controls | Previous program or Next program | Jump to the start of the adjacent available show on the same channel. |
| Standard controls | Down | Open recent channels and focus the most recently watched alternative. If the list is empty, go directly to player tools. |
| Recent channels | Left, Right or OK | Left and Right browse the row. OK tunes the selected channel live. |
| Recent channels | Down | Fade out the main Now Playing banner as a row of player tools slides up from the bottom. Keep the current stream playing. |
| Recent channels | Up or Back | Close the row and restore the previous control without tuning. |
| Player tools | Left, Right or OK | Move between available tools and press OK to use the focused one. |
| Player tools | Up or Back | Restore the banner and the previously focused recent channel. Return to the standard controls if the recent row was skipped. |
| Track picker | Back | Cancel without changing tracks and return focus to the originating tool. |
| Standard controls or automatic tuning banner | Back | Hide the OSD. Back with the OSD hidden returns to the guide. |

**Program details.** Expand the banner upward to show the full description and other available metadata for the program playing in the video, even if the guide highlights another listing. Allow more reading time before automatic dismissal. Down or Back collapses the details and restores focus where the viewer entered.

**Catch-up seeking.** The rewind button moves 15 seconds during catch-up. The forward button uses the interval in Live TV playback settings. On the focused progress bar, Left and Right move a marker with the target time in 10-second steps. Holding either direction increases the step to 30 seconds and then one minute. OK seeks once. Down or Back cancels and returns to the controls. The same progress bar spans the full scheduled program in controls, seek and details. Keep its height, width and time labels fixed. Show the target time below the marker and the remote hint below the controls while seeking. At 13:59 of a one-hour program the marker sits about 23% across, even if the provider has recorded only 15 minutes. Dim the portion beyond the available recording and stop the marker at the last recorded instant. Skip this focus stop when the replay cannot seek.

**Recent channels.** Down slides the elapsed time and playback controls up and fades them out. Square channel tiles slide up into the same space. Keep the logo, program information and progress bar fixed throughout. Up or Back reverses the transition and restores the previous control. Show logos and readable channel names, newest on the left. Browsing the row keeps the current stream playing. Down again always opens player tools.

**Previous channel.** Treat this like the Prev button on a cable remote. After watching ABC East and switching to FOX West, hold Right to return to ABC East. Hold it again to return to FOX West. Reserve this shortcut for live playback with the OSD hidden so holding Right can still browse tiles or seek through catch-up. A single hold switches at most once.

**Agreed channel history rules**

- Keep the **20 most recently watched unique channels** for each Silo profile. Starting with 7H, combine playlists into one history across Live TV visits and app launches. Hide entries from disabled playlists.
- Count successful full-screen playback, including a preview the viewer expands. Ignore guide highlights, automatic previews and failed tunes.
- Move a revisited channel to the front. When a new channel takes the list over 20, drop the oldest entry. Hide the current channel from the row.
- Use the same history for the row and the previous-channel shortcut. Both **always tune the live broadcast**, even if the viewer last watched that channel in catch-up. If there is no previous channel, leave playback unchanged.

**Player tools.** Use the same row for live TV and catch-up.

- **Closed captions (CC).** Show whether captions are on. With one available caption track, OK toggles it on or off. With multiple tracks, offer **Off** and a choice of tracks.
- **Audio.** When the stream offers multiple audio tracks, let viewers choose one. Mark the active track and show language or track names when available.
- **Video.** Show this tool beside Audio when the player reports at least two supported video tracks. Offer **Auto** and numbered choices with resolution, frame rate, codec, bitrate and track name when available. Auto restores the player’s normal video selection. A manual choice applies to the current player only.
- **Settings.** Open the Live TV category in Settings. Back returns to the same channel in full screen and resumes catch-up from its previous position.
- **Search.** Open Live TV Search with playback continuing underneath. Back reveals the same player. Selecting a result opens that channel or catch-up program.

**Track selection.** Refresh available tracks when the stream changes. Dim unavailable caption and audio actions and skip them during navigation. If no track actions are available, focus Settings. Up or Back returns to the same recent channel, or to the controls when history is empty. Keep the picker open while the viewer chooses. After a selection, return focus to the same tool and preserve the channel, playback position and play/pause state.

**December 13 SHIELD check.** A preview of ABC West stayed out of history. After full-screen viewing, two separate holds of Right switched from West to East and back. Choosing East from West’s replay tuned East live. On a paused replay, Back canceled a 10-second move. Two Right taps and OK moved from 00:00 to 00:20 without resuming playback. Up opened the description and Back restored the marker.

ABC East offered two audio tracks. Switching tracks kept the player and video surface. On FOX East, Back from tools restored the second recent tile. At the time of this check, CBS East had no available tools and kept focus in Recents. The revised behavior above opens the row on these channels too. None of the sampled streams exposed a caption track. Simulated Media3 tracks verified caption toggling, multiple choices, Off and focus restoration. A captioned broadcast still needs a TV check.

After a release update and relaunch, the recent row showed NBC East, FOX East, CBS East and ABC West in viewing order, newest first. The current channel, ABC East, stayed out of the row. Local tests covered the 20-channel limit, profile and provider isolation, password changes and sign-out.

**December 13 dock check.** On the bedroom SHIELD the progress bar stayed fixed throughout the recorded swap. Up and Back restored the selected playback control. The paused picture and program information above the dock matched before and after opening Recents. Choosing NBC East from a paused ABC East replay tuned NBC East live.

**December 13 catch-up focus check.** On the bedroom SHIELD, all four directions and OK reopened the controls on Pause during playback and on Play while paused. The paused replay stayed at 00:13 across all five checks. Hiding the controls with Live focused and reopening them restored Play. Returning from Recents restored the previous control. Selecting Live still returned to the broadcast.

See the [second-pass player tools](#full-screen-player-tools) for additional shortcuts and playback options.

#### 7C. Guide appearance settings

Enable Live TV in Experimental to open **Settings → Live TV**. Select a section with OK. Back returns to that section in the menu.

- **General** includes Playlists, Startup screen, exit confirmation, Nerd statistics and Debug logging.
- **Playback** includes Playback buffer, Maximum buffer size, Adaptive buffering, catch-up preloading, surround sound, the skip interval and Timeshift.
- **Interface & EPG** includes the channel preview, guide inactivity timeout, channel layout and navigation, genre color strength and darkness, catch-up indicators and the audio badge.

The guide choices under **Interface & EPG** apply to all profiles on this TV and persist when Live TV is turned off. Enable **Genre colors** separately under **Playlists → [playlist] → EPG sources**. New playlists start with colors off. The sliders below appear when an enabled playlist on the current account uses genre colors.

| Setting | Default | Behavior |
| --- | --- | --- |
| Show channel preview | On | When off, open live channels directly in full screen. Browsing the guide uses no player connection. |
| Show combined channel groups | On | Show All Favorites and All Channels across playlists at the top of Channel groups. Turning this off keeps Playlists and each playlist’s own Favorites, All Channels and provider groups. |
| Show channel logos | On | Show provider logos in the channel column and program details. Turning logos off gives the name more room. Full-screen artwork stays visible. |
| Show channel numbers | Off | Show each channel’s position before its logo or name. Start at 1 in each group, including Favorites and All Channels. Numbers follow custom ordering and ignore provider numbers. |
| Genre color strength | 50% | With Genre colors on, preview the tint from 0% to 100% in 5% steps. Each TV remembers the last saved strength. |
| Genre color darkness | 20% | On dark themes, darken the base colors from 0% to 50% in 5% steps. Set it to 0% for the previous palette. |
| Show catch-up indicators | On | Show the channel clocks and program replay arrows. Hiding the icons keeps replay available. |
| Two-line channel names | Off | Widen the channel column slightly and increase row height so names can wrap to two lines and program cells stay aligned. |
| Scroll long channel names | Off | After a short delay, scroll only the focused channel’s name if it still does not fit. Stop when focus leaves the row. |
| Loop channels in the guide | On | Up from the first channel goes to the last in the current group. Down from the last goes to the first. When off, focus stops at either end. |
| Reverse guide paging | Off | By default, Rewind pages up and Fast Forward pages down. Turn on to swap the directions. Navigation Help follows the setting. Include the choice in Guide backups. |

The name settings work independently. With both on, the first line stays still and only an overflowing second line scrolls. Opening a dialog or the category sidebar stops the motion.

The [second-pass plan](#second-pass-plan) covers genre colors and the guide clock.

**December 13 SHIELD check.** The bedroom SHIELD kept the settings after a restart and a signed release update. With preview off, browsing opened no stream. ABC East played live and on catch-up with indicators hidden, and returning to the guide released playback each time. With preview on, ABC East kept playing across group changes. All five Anchorage stations showed their full names in two-line mode. Screen recordings confirmed that scrolling followed focus at both row heights.

#### 7D. Live TV navigation sidebar

Give viewers a way to open Settings or return to the rest of Silora from the guide. Keep the long-press OK menu focused on the highlighted channel and program.

| Starting point | Remote action | Result |
| --- | --- | --- |
| Pinned guide at Now | Tap Left | Open channel categories. Show a narrow strip of icons along the left edge. |
| Channel categories | Tap Left again | Move focus to the icon strip and expand it to show labels. Remember the highlighted category and scroll position. |
| Silora navigation | Up or Down, then OK | Browse shortcuts and open the selected destination. |
| Silora navigation | Right or Back | Collapse the labels and restore focus to the highlighted category without applying it. |
| Channel categories | Right or Back | Close both sidebars and restore the same guide cell. |

Slide the guide to the right as the sidebars open. Keep the preview fixed in its corner and the same live stream or replay playing. With preview off, browsing opens no stream. Holding Left at Now still enters free scroll. Require two separate taps to reach Silora navigation.

Use Silora’s Material icons and the active profile’s theme.

| Shortcut (top to bottom) | Action |
| --- | --- |
| Search (Milestone 8) | Search channel names and program titles across enabled playlists. |
| Live TV | Close both sidebars and return to the highlighted guide cell. |
| Home, Movies, Series, For You, Calendar | Open the corresponding Silora destination and release the IPTV stream. Show Movies and Series only when the active profile has matching libraries. |
| Settings | Open Silora Settings with **Live TV** preselected. On return, apply changes and reopen the guide at Now on the tuned channel. Keep the highlighted row if nothing is tuned. |
| Profile | Show the active profile’s avatar and open the existing profile menu. |

Anchor Settings and Profile near the bottom. If the viewer disables Live TV in Settings or switches profiles, respect the new access and profile state before restoring the guide.

**December 13 bedroom SHIELD check.** With ABC East playing and ABC West highlighted, both Right and Back returned to US Locals in the category list, then to the same ABC West listing in US Entertainment. Opening and dismissing the profile menu restored focus to the avatar. The live preview kept its player and video surface. An ABC West replay also kept its player and surface through both sidebars.

Settings opened on Live TV. Before the guide return behavior changed, switching to two-line names and returning restored the ABC West listing and resumed ABC East in the corner. With preview off, the sidebar restored UK Entertainment ten groups down without starting playback. Home released the stream. Movies, Series, For You and Calendar opened from an empty Favorites guide. Disabling Live TV in Settings returned the viewer to Calendar, where that visit began.

#### 7E. Channel management

Hold OK on a listing to open a compact vertical menu headed by the channel and category. Show **Add to Favorites** or **Remove from Favorites**, **Manage Favorites**, **Reorder Channels**, **Assign EPG**, **Show program details**, **Jump to Now** and **Start from beginning** in that order. Dim unavailable actions and skip them when moving focus.

Both editors use the existing guide. Start on the highlighted channel, keep the browsing time and preview, and show remote instructions along the bottom. Editing takes priority over tuning, opening the sidebars, browsing history and expanding the preview.

- **Manage Favorites** shows a checkbox on every row. Up and Down move focus. OK toggles one channel, Right checks the whole current category and Left clears it. Keep unchecked rows visible until exit, even in Favorites. Back offers Save or Discard if anything changed. Saving updates only the channels in this category for the current profile.
- **Assign EPG** corrects listings for a single stream across all profiles using the same playlist on this TV. Prefill the search with the channel name, dropping common region and quality tags. Search the entire playlist by channel name or EPG ID, including channels beyond the All Channels limit. Show the group and guide ID when available. For example, assign ESPN from US Sports to ESPN 4K in the UHD group. **Use default** restores the provider’s mapping.
- Show the assigned schedule in the grid, details and full-screen banner. Keep the original channel’s video, logo, favorites and history. Only its own archive data can enable replay for a matching start time. Back cancels the dialog and returns to the highlighted listing.
- **Reorder Channels** outlines the focused row. OK picks it up and switches to a solid highlight with a move icon. Up and Down swap it with adjacent rows. Hold to repeat. With **Loop channels in the guide** on, Up from the first row goes to the last and Down from the last goes to the first. A picked-up channel moves with the highlight and stays picked up. With looping off, both browsing and moving stop at the ends. Left moves it to the top and Right to the bottom. OK or Back places it. Back while browsing saves the order and closes the editor.
- Keep independent orders for Favorites, All Channels and each provider group per profile and provider lineup. Match channels by stream ID across refreshes, skip missing channels and append new ones in provider order. Keep the shared lineup cache in provider order.

**December 13 SHIELD check.** The optimized test release passed on the bedroom SHIELD. Focus skipped restart on a future listing. Select all, clear all, Save and Discard worked. Moving ABC East down twice placed it after ABC West and CBS East in Favorites. That order survived a cold launch while All Channels and US Entertainment kept their original order. Jumping to both ends of US Entertainment kept the selected 8 PM listing and the same NBC East preview. Restored the test profile’s original favorites. All 24 Live TV tests passed, including profile isolation and lineup refresh checks.

**Assign EPG on the bedroom SHIELD.** The search for US ESPN (UHD/4K) opened with “ESPN” and listed US ESPN in US Sports first. Assigning `ESPN.us` replaced “SIGN OFF” with *Get Up* in the grid and full-screen banner. The player stayed at 3840 × 2160. The correction survived a cold launch. Searching for the exact ID returned one result. Right twice from the search field reached **Use default**, which restored `ESPN4K.us` without restarting the preview.

#### 7F. Guide layout and navigation help

Enlarge the 16:9 preview in the upper right. On the SHIELD, target 304 × 171 dp with six standard rows, or 288 × 162 dp with five taller rows for two-line channel names. Use the extra header height for the highlighted program description. With preview off, give that space back to the grid. Keep the preview fixed while the sidebars slide and the same player running when help opens.

Replace the permanent guide instructions with a translucent **Navigation Help** panel over the bottom of the guide. Show it on each profile’s first visit to a populated guide on this TV. OK or Back dismisses it and returns to the highlighted listing. Remember dismissal across launches. Hold OK and choose **Navigation Help** at the bottom of the channel menu to see it again.

Explain browsing, tuning, channel options, categories, history and returning to Now. With preview on, explain the second OK press and holding Back to expand the preview. With preview off, explain direct full-screen tuning. Keep the contextual instructions in Manage Favorites and Reorder Channels.

**December 13 SHIELD check.** The bedroom SHIELD showed six standard rows with a 304 × 171 dp preview and five tall rows with a 288 × 162 dp preview. With preview off, the guide fit eight standard or six tall rows and opened no video surface. OK dismissed first-visit help. A cold launch kept it dismissed. Opening Navigation Help on ABC West and pressing Back restored the same listing while NBC East kept playing. Manage Favorites kept its controls and five tall rows. All 65 selected Live TV, Settings and focus tests passed.

The larger preview passed the couch test. Remove the **Now** button beside it so Up and Down stay in the grid. Keep **Jump to Now** in the long-press menu. Looping preserves the time being browsed and leaves the preview playing.

#### 7G. Playlist management

Open **Settings → Live TV → General → Playlists** to add, edit, name, enable, disable, reorder or remove a playlist. Confirm removal and explain its effect on all profiles. Keep disabled playlists and their profile data so members can enable them again. Allow a manual lineup and EPG refresh for each enabled playlist. A provider outage must leave other playlists usable.

Migrate the existing login into the first enabled playlist automatically. Keep the existing lineup cache, favorites, recent channels and category order for every profile. A rename or password change preserves these associations. Different providers can reuse stream IDs. Validate new credentials before replacing working ones and keep them out of logs.

7G initially opened the first enabled playlist in the guide. Milestone 7H combines enabled playlists. When all are disabled, offer playlist management. Check the migration, cold restart, switching providers, duplicate logins, rejected credentials, refresh failures, account isolation and sign-out.

**First implementation.** Open Playlists from the guide’s category sidebar or Settings → Live TV → General. Use the provider hostname as the initial name when a member leaves it blank. Move a playlist up or down to change its priority. Disabled playlists retain their settings. Confirming removal clears that subscription’s login, cached lineup, favorites, history and saved channel order for all profiles on the current account and TV. The original manual refresh combined channels and XMLTV. [PM3](#pm3-independent-playlist-and-epg-updates) separates them. Back cancels a refresh. The current playlist’s All Channels view already applies the 10,000-channel cap.

**December 13 bedroom SHIELD check.** The signed release upgraded the existing installation and played ABC East without a new login. Recents retained NBC East and ABC West. The test profile’s custom Favorites order (ABC East, CBS East, ABC West) survived migration and a cold restart. The remote opened Playlists from Settings, saved an edit with the password blank, and refreshed the lineup and guide. Disabling the only playlist persisted after a cold launch and opened no video surface. Canceling Add playlist returned to the list. Re-enabling the subscription restored playback, including after another cold launch. Restored the test profile’s original Favorites and exited Live TV. All 70 selected automated tests passed. The SHIELD used one subscription. Test two real providers together in 7H.

#### 7H. Multiple playlists in the guide

- By default, put **All Favorites** and **All Channels** across all enabled playlists at the top of the category sidebar. Turning off **Show combined channel groups** hides both rows. If a combined group was selected, open its playlist equivalent without changing the profile’s saved favorites or channel order. Keep **Playlists** above playlist names in saved order. OK on a name expands or collapses its own **Favorites**, **All Channels** and provider categories. Hold OK on the name to [update its playlist or EPG](#tv-playlist-and-epg-updates-take-too-many-steps) directly from the sidebar.
- Each profile has one set of favorites. Adding or removing a channel updates both its playlist and global views. Keep independent channel ordering per profile and category. Combine recent channels across enabled playlists into one 20-channel history per profile. Selecting a recent channel always tunes live.
- Limit each **All Channels** view to **10,000 channels**. The global view gets 10,000 total in playlist order and each playlist gets its own 10,000. Apply the limit when assembling the view. Keep the full catalog available for categories, Favorites, history and search. Check the boundary with a large lineup.
- Identify channels by playlist and provider stream ID. Browsing another playlist keeps the current preview playing. Switch streams only when the viewer tunes. Verify identical stream IDs, distinct schedules and catch-up windows, and one provider going offline.

**First implementation.** The category sidebar expands the first enabled playlist and the playlist that owns the restored group. OK on a playlist toggles its own list and keeps the guide selection. In a combined view the highlighted channel shows its playlist, and the preview and player identify the tuned playlist. Each playlist has its own schedule and catch-up data. If a refresh fails, the other playlists stay available.

On upgrade, the profile’s previous Favorites and All Channels order seeds the two global views. Subsequent changes to either global order are independent of the playlist views. Older histories have no timestamps across providers, so import entries in playlist order, starting with enabled playlists. Keep the original order within each list and stop at 20. New full-screen tunes determine the order after that.

**December 13 automated checks.** Two simulated playlists both used stream 7 for News and category 1 for their stations. Moving between them changed the highlighted schedule while the preview stayed on its original playlist. OK switched the preview. Only the eligible channel showed a catch-up clock. An unavailable provider left the other lineup usable. Tests also covered independent ordering, combined history, disabled playlists and the 10,000-channel limits.

**December 13 bedroom SHIELD checks.** Both subscriptions tuned live. Browsing the second playlist kept the first preview running. Favorites showed the expected channels in each scope, and the global order persisted after reopening the guide. Recents and the previous-channel shortcut tuned across playlists. Catch-up played on the first subscription. The second subscription's catch-up service was down during its server migration, so replay there still needs a check once service returns. Empty Favorites messages now identify the selected playlist or the enabled playlists in the global view.

#### 7I. Faster catch-up playback and recovery

Make repeated rewinds responsive and keep an in-progress replay playing a few minutes behind live. In the first bedroom SHIELD tests a single seek took about 40 seconds to recover. Measure where that time goes before changing the forward buffer.

- **Short rewinds.** Keep up to two minutes of recently played catch-up video in memory. Respect the TV's memory budget and let the player release older video first. Reuse buffered video for the quick-skip buttons and the seek bar. Fetch missing material from the archive. Keep the existing 50-second forward target and normal live playback settings.
- **Growing recordings.** Shorten the waits between retries. Keep retries bounded when an archive stalls. Resume at the saved program time, honor pause, and keep the seek marker on the full program timeline. See 7J for the exception near live.
- **Refresh while playing.** Investigate requesting the next range of a growing recording while the current buffered video plays. Close the previous request first. Verify continuity before joining ranges and fall back to reopening at the saved position if the provider cannot continue safely.
- **Temporary diagnostics.** Measure connection time, recording length, buffered time, seek latency, retries and time to resume. Keep this off by default. Exclude addresses, credentials, account details, channel names and program titles.
- **Local live timeshifting.** Investigate a bounded rolling buffer for the last few minutes of the live feed, including channels without an archive. Keep one provider connection. Define the transition to provider catch-up for older material and clear local history on channel change or exit. Keep this separate from the first catch-up changes.

**First pass.** Use the TV's playback memory budget to scale the catch-up history. A 192 MiB budget allows the full two minutes, a 96 MiB budget targets 46 seconds and a 24 MiB budget prioritizes playback ahead. Actual history depends on bitrate and time played. After an interrupted recording, wait 250 ms, 500 ms, 1 s, 2 s and 4 s between attempts. These delays total 7.75 seconds. Network and decoder time are additional.

**Range refresh.** At the end of a growing response, close it and check for new bytes while the viewer watches buffered video. Check up to three times, spacing opens at least five seconds apart. Accept only a matching range with the exact previous 4 KiB at the start. Discard that overlap and continue reading. If continuity cannot be established, let playback reach the end of the buffered video and retry from the saved time.

**Bedroom SHIELD findings on MS NOW.** Two buffered 15-second rewinds displayed a frame in 236 ms and 345 ms. A paused rewind took 280 ms and stayed paused. After two minutes of playback, moving the seek marker back 1 minute 50 seconds displayed a frame in 183 ms. None opened another request. The Live button returned to the broadcast and leaving Live TV released the player.

**First network tests.** The initial rewind from live required a new archive and nine range requests during an 18.6-second seek. A growing recording resumed at 52:08 after about 19 seconds. Local tests joined matching ranges and rejected changed ranges. The provider checks used the fallback, so seamless continuation is still unverified.

**Network seek baseline.** On the completed episode of *The Briefing with Jen Psaki: Weekend*, the player settled at 59:11 after a seek to 58:43. It reported a duration of 59:11 and continued past that time. At 60:11 the player reported an error and the existing end-of-program handling started *Way Too Early With Ali Vitali* in catch-up.

**Seeking outside the buffer.** Ask Xtream to start at the target minute on the provider's clock and keep the original stop time. For a growing recording, start no later than the previous complete minute. Keep the viewer's position relative to the full program. Rewinding before the requested section opens an earlier one. Start from beginning still opens the original recording. Fall back to that recording if the provider rejects a shorter request.

**Bedroom SHIELD comparison.** Shortening the request alone still left Media3 searching back and forth through MPEG-TS timestamps. Reading forward from the requested minute reduced the 58:43 seek from 23.1 seconds to 11.4 seconds, including the archive open. Both repeat tests landed at 58:43. A backward seek to 56:05 took 5.2 seconds while paused. Start from beginning returned to 00:00 and stayed paused.

**Rewinding from live.** On *Morning Joe*, the seek after opening the archive took 7.7–8.7 seconds with one additional request, down from 16.5 seconds with seven. Opening the archive took another 3–4.7 seconds. In the last run, the recording reported an end about 43 seconds behind the broadcast. Rewinding 15 seconds from that point landed at 20:45 into the program. A subsequent rewind into buffered video took 392 ms with no new request.

**Program boundary.** After the 58:43 seek, Media3 reported an end at 59:00 but played through 60:00. When it returned error 1003 on the final read, the player opened *Way Too Early With Ali Vitali* in catch-up. Its first frame appeared 3.3 seconds later.

**Live stream interruptions.** Allow 20 seconds for a live MPEG-TS read. Keep the live playback buffer, connection timeout and archive settings unchanged. On MS NOW the upstairs SHIELD lost a connection about 10 seconds after the last burst of video. Playback paused for 1.5 seconds once the buffer drained. In the same interval the bedroom SHIELD with the longer timeout kept playing through two reads lasting 10.9 seconds each on one connection. A local test with a 12-second gap reproduced the old timeout and confirmed that cancelling a blocked read still works.

**Still to check.** Measure the tradeoff between downloading up to two minutes of video and making repeated requests on slower connections. Check the fallback on other providers, clock changes and automatic recovery close to live. See 9B for the short-duration skip fix.

**Local rewind investigation.** A live MPEG-TS feed has no seekable timeline in the current player. Retaining decoded positions alone cannot make the first rewind local. Prototype a rolling store of the incoming stream with timestamps and keyframes. Start the rewind within retained video, use the provider archive for earlier material only when available and stop at the local limit otherwise. Test paused playback, a full store, memory pressure and deleting the buffer on exit before enabling this for viewers.

**Verification.** Compare a completed recording with one playing 15 seconds to three minutes behind live on the bedroom SHIELD. Check repeated short rewinds, a seek outside the buffer, pause, a growing recording boundary, the next program, the Live button and exit. Count network requests during short rewinds. Check memory use on a smaller TV device and repeat on another provider when available.

#### 7J. Seamless catch-up and local timeshift

On December 14, two growing MS NOW recordings ran out about 56 and 93 seconds behind live. After the first short request reported an implausible duration, the player kept opening the whole show for recovery. Resuming took 37 seconds with 29 requests and 21 seconds with 12 requests.

**7J.1. Recover near live.** When a growing recording actually runs out during playback within 60 seconds of live, switch to the same channel live. Farther back, reopen at the saved provider-local minute and seek the remaining seconds. Allow one whole-program fallback for a bad short request. Try the shorter route again on the next recovery or distant seek. Keep bounded retries, pause, and chronological continuation into adjacent shows. A network error alone should never force live playback.

**7J.2. Rewind from live.** Without local history, show **75s** for the first rewind from live and **15s** for subsequent rewinds. Measure from broadcast time, accounting for pauses and the scheduled start. Four rapid taps should target two minutes behind live with one archive load. Show the target immediately and wait 350 ms after the last tap before a network skip. Keep buffered skips immediate. A forward skip or confirmed forward seek into the last 60 seconds returns to live. For growing archives keep the requested start at least one minute behind live and ask for the elapsed recording plus five minutes, capped at the program boundary. Preserve the full scheduled timeline in the banner.

**7J.3. Refresh during buffered playback.** The first MS NOW test found a response with a valid byte range and a different overlap. If the range has grown but the overlap differs, close it before requesting a new snapshot from a nearby minute. Look for the exact previous 4 KiB before continuing in the same player. Limit the search to 64 MiB and check the 15-second time budget between reads. Never join by time alone. If the match fails, resume from the saved time after the remaining buffered video plays. Keep diagnostics opt-in and free of stream addresses, identifiers and media.

**December 14 bedroom SHIELD, first pass.** On MS NOW the first press targeted 75 seconds behind live. The first frame arrived after 9.5 seconds. Four rapid presses targeted two minutes behind live with one archive load. A paused, buffered rewind took 166 ms without opening another request. Forward skips reached live and the Live button also worked. Before the 7J.3 change, a failed range check led to a 14-second reconnect about 85 seconds behind live. Four HTTP requests restored the saved position within 4 ms.

**Growing timeline.** After two successful joins, Media3 reported error 1003 at 1:53.557. The first snapshot had reported 0:53.553 and 51 seconds of video were still buffered just before the error. Keep the seek map on a growing MPEG-TS response, leave its final duration open until end of input and use the initial estimate and buffered video for the banner. Use the same short forward scan for targets in the first minute as for later minutes.

**December 14 bedroom SHIELD, retest.** On MS NOW a single rewind targeted 6:35 at 7:50 into *State of Play with Peter Alexander*. Playback started in 9.7 seconds and ran through five verified extensions over four minutes without an automatic reconnect. A paused rewind from 9:29 to 9:14 and a seek to 9:24 each took about 0.33 seconds with no new request. Forward skips returned to the broadcast. Four rapid rewinds then targeted 10:19 at 12:19 into the show. The single archive load used four HTTP requests and displayed a frame in 7.2 seconds. Recheck on a higher-bitrate channel and a slower connection because the overlap search costs extra bandwidth.

**Program boundary.** A paused seek to 1:58:46 of the previous two-hour show took 11.8 seconds. On resuming, the completed recording reported error 1003 within 0.1 seconds of its scheduled end. The existing end-of-program check continued into *State of Play with Peter Alexander* at 0:00 in catch-up. The first frame appeared 3.5 seconds later. Live TV released the video surface on exit.

**7J.4. Timeshift.** Offer **Settings → Live TV → Playback → Timeshift**, off by default on each TV. Preserve existing enabled TVs in **Memory** mode. **Storage** is a separate opt-in for longer MPEG-TS history. See 7J.5 for the independent forward buffer.

- **Memory.** Share the existing player memory budget. Give local history up to half, capped at 96 MiB, leaving at least 24 MiB for playback. If there is no room, use standard live playback. Offer up to 90 seconds of indexed video, with room for the decoder to find a keyframe. High bitrates, a small heap and the forward buffer can shorten the window.
- **Storage.** Offer **Internal storage** in Silora’s private directory without a picker or **Choose folder** for a local folder on the TV or a mounted USB drive through Android. Recommend USB because continuous writes wear internal flash. Remember the location across launches and allow replacing or forgetting it. Retain Android grants only for picked folders. Validate writes, reads, seeks and cleanup before enabling. Cancelling or failing validation leaves the previous choice intact.
- Offer **30 minutes** by default and **60** or **120 minutes** as the only other maximums. Drain completed blocks from the same RAM buffer into temporary 32 MiB segments. Keep at least 512 MiB free for the device and cap open segments at 512. Bitrate, available space and decoder preroll can shorten history. Encrypt each block using a per-tune key held only in memory. For private storage, unlink each file before writing so closing the last handle releases the data even after process death. In a picked folder, unlink completed segments and retain open handles for playback because the SHIELD rejects further writes after unlinking. On exit close all handles and remove the unfinished document. After an interruption, retry cleanup of that exact document when the folder is next used.
- If a drive is unavailable, slow or full, notify the viewer and use Memory when possible. Never silently change storage destinations. Return to live if the position being read disappeared. Keep HLS on the provider’s own window and leave catch-up unchanged.
- When enough video is available, rewind 15 seconds or skip forward by the configured interval on the current stream, even without EPG data or provider catch-up. Preserve pause and show how far playback is behind live. Live returns to the broadcast.
- Outside the local window, use eligible provider recordings and respect the 60-second archive guard. Disable rewind when neither source can supply it. Keep one provider stream. Preserve the buffer between preview and full screen, then release it on channel change, archive handoff or exit. With timeshift off, keep the existing 75-second first rewind on eligible channels.

**December 16 bedroom SHIELD, internal storage.** The signed IPTV test build `5f538714fadc` retained the Android folder grant and 30-minute choice across a cold restart. Verified the 30, 60 and 120 minute choices. The SHIELD picker requires a subfolder. If it reopens without **Use this folder**, moving up to the parent and reopening the subfolder restored the button. The normal profile prompt can appear after leaving the picker.

With MS NOW on MPEG-TS, a 3-second startup delay and a 50-second maximum buffer, preview and full screen shared one request. A playing rewind took 1.18 seconds to display a frame. Twelve paused 15-second rewinds reached 0:09 from 3:09 and stayed paused. The first disk read was at byte 19,005,440 after 126,681,088 bytes had been written, beyond the 96 MiB RAM window. Resume played video. There were 1,034 disk block reads, zero stalls and zero retries. Live closed the original tune and started another in 3.00 seconds. The folder was empty after exit.

On the final signed build `9c59efd03670`, a forced process stop interrupted one encrypted segment. The next tune removed exactly that file, and exiting removed the fresh segment. One provider stream at a time throughout. Switching to Off and choosing **Forget Timeshift folder** released the grant. Restored the original signed test APK and logging setting. Unit tests exercise the three history caps, rotation, a slow folder and failed reads and writes. A full two-hour soak and physical USB removal still need device checks.

**December 14 bedroom SHIELD check.** On ABC East the first local rewind showed a frame in 644 ms. A paused rewind took 90 ms and stayed paused. When the viewer rewound past local history, the player closed the live connection and opened provider catch-up in about eight seconds. On Anchorage KYUR, which had no provider replay, six 15-second rewinds reached 90 seconds behind live on one connection. Moving between the guide and full screen kept the delay. Live used a local seek when possible and retuned when the live edge was outside the indexed video. The banner shows the remaining jump to the safe archive position when another 15-second rewind is unavailable. On retest, a paused local rewind took 175 ms and Live cleared the delay indicator. Switching timeshift off restored the 75-second control. During that check, ABC East paused for 3.4 seconds when a live read took 14.8 seconds. Playback resumed on the same connection.

**Design references.** [House Tuner recovery](https://github.com/kyle95wm/house-tuner/blob/f0f81b921dc73ff06acfc49461ceccb4901095d6/android/app/src/main/java/io/github/kyle95wm/housetuner/ui/AppViewModel.kt#L906-L926), [OwnTV archive jumps](https://github.com/ahXN00/OwnTV_Core/blob/core-1.0.72/core/src/main/java/tv/own/owntv/core/live/LiveTimeshift.kt#L159-L210) and [OwnTV archive lengths](https://github.com/ahXN00/OwnTV_Core/blob/core-1.0.72/core/src/main/java/tv/own/owntv/core/live/LiveArchiveUrls.kt#L60-L97). Keep the existing Silora Xtream and Media3 implementation.

**Verification.** Use one stream on the bedroom SHIELD. Check one and four taps from live, paused and buffered skips, forward to live, a growing MS NOW recording, completed shows, Live and exit. Count archive loads separately from HTTP range requests and compare reconnect times with the December 14 baseline.

**7J.5. Choose how long to wait before live playback.** Keep channel changes responsive and let viewers trade a longer tune for a bigger reserve. A delay of 10 to 110 seconds behind the broadcast is acceptable. Start at normal speed. [Adaptive buffering](#live-playback-settings) can slow live playback after measuring the buffer.

- In **Settings → Live TV → Playback**, replace Adaptive live delay with **Playback buffer**. Offer **No buffer**, **Smart (default)** and **1, 2, 3, 4, 5, 10, 15 or 20 seconds**. Keep each TV’s saved choice, including a fixed 3 seconds. The setting measures elapsed time from the start of a new live tune. **Smart** ends the wait early if 15 seconds of playable video are queued and caps the wait at 3 seconds.
- Connect immediately and load video during the wait. Hold picture and sound until the clock reaches the selected delay and the stream is playable. For example, at 5 seconds a feed ready at 2 seconds waits 3 more seconds, while a feed ready at 7 seconds starts at 7 seconds. **No buffer** adds no wait. Keep the memory limit even when the buffer fills early.
- Apply the setting to preview and full screen. Keep the same player and timer when moving between them. Cancel the wait on a new tune, archive playback, failure or exit. Keep the first frame covered while tuning. Preserve the usual behavior for pause, local seeks, recovery after a stall and catch-up.
- On TV, **Maximum buffer size** offers Small (30 seconds), Default (50 seconds), Large (70 seconds) and Extra Large (90 seconds) for live and catch-up. Phone keeps its 50-second limit. Available video, bitrate and device memory determine how much actually loads. Timeshift history is separate.
- Show **Tuning…** on channel open, **Buffering…** on a live stall and **Seeking…** during a local seek. Keep catch-up recovery separate.
- Check the Smart default and compare fixed delays of 3, 5 and 10 seconds on the bedroom SHIELD with the same channel and Timeshift settings. Measure startup, playable video ahead, stalls and connections. Verify rapid tuning, preview to full screen, settings persistence and exit. Keep diagnostics opt-in and limited to timings, counts and player state.

**December 14 baseline before the revision.** The three ABC East runs lasted 94–96 seconds each and used the 50-second target with local timeshift off. The player opened one connection per run and recorded no stalls. The first frame can appear before playback starts.

| Build and adaptive delay | First frame | Playback started | Buffered at start | Average buffered during playback |
| --- | ---: | ---: | ---: | ---: |
| 7J.4 baseline | 2.00 s | 2.11 s | 1.0 s | 12.3 s |
| 7J.5 on | 1.90 s | 3.94 s | 9.8 s | 7.7 s |
| 7J.5 off | 1.82 s | 1.93 s | 1.4 s | 16.1 s |

With Extra Large, timeshift and adaptive delay on, ABC West and CBS East started playing in 2.52 and 3.50 seconds. Switching again before the previous channel started closed its connection. A paused 15-second local rewind showed a frame in 275 ms and stayed paused. ABC East catch-up reached 90 seconds ahead with adaptive delay inactive. Returning to Live took 2.39 seconds and playback continued through a 12.9-second read. The settings survived an app restart. After restart, ABC East averaged 16.7 seconds ahead over one minute with the 90-second target.

**Limits.** The provider delivered different amounts of video on each tune. A larger target alone cannot guarantee a larger reserve on a live feed. In a controlled test with a 14.8-second read gap after a fixed burst, the extra startup wait reduced the shortfall from 3.3 to 1.3 seconds. That calculation excludes recovery time. The clock setting replaces this experiment.

**December 14 comparison before switching to elapsed time.** A version that waited for 5 or 10 seconds of playable video started in a median 1.96 or 2.12 seconds across five tunes per setting. ABC East received 6.46 seconds of video in 2.04 seconds on one tune. At the five-second mark, 2.95 seconds had already played and 14.50 seconds remained. Fast bursts made the wait unpredictable. The selected value now sets the minimum time on the clock.

**December 14 bedroom SHIELD, elapsed-time check.** The 3-second setting started at 3.002 and 3.001 seconds on ABC East. For each longer setting, tune ABC East, then alternate West and East twice, with a 50-second maximum and local timeshift off. Measure from the start of the tune to the player reporting active playback. The decoder could prepare a frame earlier.

| Selected wait | Playback start across five tunes | Median video queued at start | Average ahead during the longer ABC East run |
| --- | ---: | ---: | ---: |
| 5 seconds | 5.001–5.004 s | 21.3 s | 30.6 s |
| 10 seconds | 10.001–10.015 s | 25.0 s | 25.9 s |

All ten tunes used one connection each. Neither longer run stalled in roughly 95 seconds on the channel. During the 5-second run the buffer covered an 11.9-second read. Opening full screen during the wait preserved the timer. Switching channels before a 10-second wait ended cancelled the old tune and the new one started after 10.001 seconds. These checks establish the timing. Delivery varied between tunes, so the longer wait cannot guarantee a larger reserve throughout playback.

**7J.6. Automatic live stream recovery.** When a live stream drops, play the video already buffered before reopening the channel at the live edge. Leave ordinary buffering and catch-up recovery independent.

- Show **Reconnecting…** in the preview or full screen. Retry the same channel after 0.5, 1, 2, 4 and 8 seconds. Restore the retry budget after 30 seconds of continuous playback so short clips cannot trigger an endless loop.
- Show **Channel unavailable** when retries run out or the provider permanently rejects a request. Keep credentials and provider URLs out of diagnostics.
- Close the old request before opening another and start a fresh RAM timeshift buffer when enabled. Keep the original startup deadline if the connection fails during tuning. A reconnect during playback skips the startup delay.
- Cancel pending retries when changing channels, starting catch-up, leaving Live TV or releasing the player. Moving between preview and full screen keeps the current tune.

**December 14 bedroom SHIELD, controlled video feed.** A server that advertised Content-Length triggered a second request near the end of the stream. Report an unknown length for live playback so Media3 skips that duration check. Preserve lengths for archive seeking.

On retest, the initial HTTP 503, a truncated MPEG-TS stream, an unexpected clean end, a second 503 and successful playback produced five sequential requests with no overlap. After the dropped read, buffered video played for another 5.4 seconds before reconnecting. Playback resumed in full screen. A sustained outage stopped after the initial request and five retries. HTTP 403 stopped after one request. Leaving the guide during the four-second wait cancelled the next request.

**Normal signed test build.** ABC East started playing after 3.001 seconds with 14.9 seconds buffered. Moving from the guide to full screen and back used one request. Across 32 seconds of playback, there were no stalls and the longest completed read took 5.9 seconds. This was a short playback check. The disconnects above came from the controlled feed.

#### 7K. Guide navigation and visual polish

**Fit seven standard rows with the preview on.** Keep the 304 × 171 dp preview, 43 dp row height and current text sizes. Align the program details and preview 19 dp from the top. Leave 9 dp between the preview and the 26 dp time ruler. Keep 12 dp of bottom padding. Keep the last row and its focus outline fully visible. Both editors reserve space for instructions.

**Vertical navigation.** Keep the focused channel in the **third visible row** whenever possible so viewers can follow the guide without looking down at the bottom of the screen.

- **Down** moves focus from row one to row two, then row three. On the third press, slide the channel names and program cells up together by one row. The next channel moves into the stationary highlight in row three. Repeat until the last channel is visible, then move focus down through the remaining rows.
- **Up** reverses the same sequence. From below row three, move focus up to row three. Then slide the grid down one row per press until the first channel is visible. Further presses move focus to row two and row one.
- **Opening Live TV, returning from full screen and switching groups** use the same placement immediately. Show two channels above the focused channel when possible. Near the end, keep the last page full. If the entire group fits, keep the list in order without scrolling or duplicating channels. Preserve the saved guide time when returning from a replay opened in history.
- **Loop channels in the guide** controls what happens only when moving past the first or last channel. With looping on, wrap to the opposite end. With it off, stop at the boundary. Preserve the browsing time and keep the preview playing.
- **Manage Favorites and Reorder Channels** use the same smooth scrolling, including while carrying a channel. Preserve checkboxes, selection and existing editor controls.

**Verification.** On the SHIELD, compare the guide before and after at the same resolution. Check for seven complete standard rows, unchanged preview and cell sizes, readable time labels and no clipping at the bottom. Check two-line names, preview off and both editors separately so taller rows and editor instructions still fit.

With nine channels ordered ABC, CBS, NBC, FOX, ESPN, CNN, HBO, MTV and PBS, reopen on ESPN. The guide should show NBC through PBS with ESPN in row three. Reopen on CBS and expect row two, or ABC and expect row one. From ABC, three Down presses should put FOX in row three. Continue to PBS in row seven, then reverse back to ABC. Repeat with a short group, both looping settings and both editors.

**December 14 bedroom SHIELD check.** At 1920 × 1080, US Entertainment showed seven complete rows with the same preview and cell sizes. Five Down presses from ABC East placed FOX West in row three. It returned there after full-screen playback, a cold restart and a switch to Favorites and back. Favorites showed its only channel once while FOX West kept playing. The final page filled to row seven and looping wrapped in both directions. With looping off, Up stopped at the first channel.

Manage Favorites and Reorder Channels each kept six standard rows and their instructions. A checked channel stayed checked during scrolling and a picked-up channel stayed in row three during a swap. Two-line names fit five rows. Turning the preview off showed eight standard rows. The test changes were reversed and all 158 selected tests passed.

### 8. Live TV search

From Now, tap Left twice, then move Up from Live TV to **Search**. Press OK to open **Live TV Search**. Keep the preview playing while searching. With preview disabled, searching should open no stream. Back from search returns to the highlighted guide cell.

On TVs with voice recognition, press Right from the search field to highlight the microphone, then OK to speak a channel name or program title. The recognized text replaces the query and searches the selected playlists without tuning a result. Cancelling or returning no words preserves the previous query. On other TVs, Right goes directly to Clear.

Use one query for channel names and program titles. Search all enabled playlists or filter to one. Match all words regardless of case and show exact channel names first. Search the complete catalogs, including channels beyond the 10,000-row All Channels limit. Keep streams from different playlists distinct even when the provider IDs match.

Group results into **Channels**, **On now**, **Upcoming programs** and **Available on catch-up**. Show playlist names on every row and local airtimes and channel names for programs. OK on a channel opens live playback full screen. OK on a program opens its details with the same viewing actions as the guide. Back from details returns to the results.

A search for “NBA” could find NBA TV, a game in progress, upcoming games and recent games still available for replay.

Keep a searchable title and airtime index in each playlist’s saved XMLTV guide. Include unvisited channels and recent history when the provider supplies it. Follow manual EPG assignments for listings. Only the actual stream’s archive flags, provider time and retention window can authorize a replay. Check a small batch of likely matches automatically. Offer **Check more catch-up channels** to verify further candidates or fetch history missing from XMLTV without requesting every channel’s schedule as the viewer types.

**December 14 bedroom SHIELD check.** The signed release test build searched 39,971 channels across two playlists. The “NBA” search showed 518 channel matches while listings loaded. Filtering to one playlist yielded 268 matches and the other yielded 250. With both guides loaded, the same query found 53 current programs, over 100 upcoming airings and 43 verified replays. The local channel scan took 125 ms and the combined scan took 1.12 seconds. These timings exclude the 250 ms typing delay and provider archive checks.

The preview kept playing through searches and playlist changes. Program details offered restart on an eligible current listing and only live viewing for a future listing. Playing *Inside the NBA* opened catch-up, then Back restored the Saturday 8 PM guide cell. Selecting ABC East from Channels returned to live playback, then Back restored Favorites at Now. All 161 selected tests passed. Include preview-off search and incomplete provider guides in pilot testing.

### 9. Qualify a TV pilot

On representative member hardware, check an unavailable channel, expired provider credentials, a network interruption, repeated tuning, and recovery from failed catch-up. Exercise both guide modes, archive boundaries, and the single-connection limit. Verify that members can move between Live TV and their Silo library and that regular Silo playback still works. Use a small pilot to decide what needs fixing before wider release.

Include the remaining Milestone 5 checks for program alignment and expired archives. Repeat the growing recording check on other providers. Try the guide with preview on and off, check long names at both row heights, and verify that search results and program details agree with the guide.

#### 9A. Live playback reliability and stress testing

**Passed, December 14.** The bedroom SHIELD passed the hour of uninterrupted playback, controlled recovery and single-stream checks. After the guide fix, all 100 rapid direction and OK pairs selected the intended channel. The signed release retest also passed with preview off, future program details and catch-up. [Results and reproduction steps](Silora-IPTV-Milestone-9A.md)

**Test procedure.** Allow about two hours on the bedroom SHIELD, including one uninterrupted hour of viewing. Use the signed TV release test build, a dedicated profile and one available provider stream. Use a controlled feed for deliberate failures and rapid bursts. Keep the SHIELD reachable over ADB throughout.

Record the build, device, original playback settings and starting group and channel. Start with preview on, a fixed 3-second tuning delay, the 50-second maximum buffer and local timeshift off. Enable timing diagnostics temporarily. Record tune times, stalls, reconnects, memory and active media requests without logging credentials or provider URLs. Count concurrent video requests separately from guide, logo and search traffic. Use the controlled server’s open and close times to prove whether requests overlap.

| Check | Procedure | Pass criteria |
| --- | --- | --- |
| Baseline | Run the existing live recovery, player, buffer and timeshift tests. Cold start Live TV and alternate two working channels for ten completed tunes. | Each tune plays the selected channel. Record median and slowest time to moving video, buffer depth and failures for comparison. |
| Channel changes | Complete 30 more tunes across the guide, Recents and previous-channel shortcut. Include live channels from both playlists and switch between providers. On the controlled feed, run five bursts of four changes faster than the tuning delay. | Each burst ends on the last selection. No stale audio, late retune, overlapping media requests or unresponsive controls. Compare the last ten completed tunes with the baseline. |
| Playback lifecycle | Make ten preview → full screen → guide round trips. Browse groups and Search during playback. Exit and re-enter Live TV five times with preview on and five times with it off. Include an exit during tuning. | Preview transitions and browsing preserve the stream. Exit releases it and cancels pending work. With preview off, browsing and searching open no stream and Back from full screen releases playback. |
| Fault recovery | Simulate a dropped read, a stalled connection long enough to drain the buffer, an unexpected end, a temporary 503 and a sustained outage. Restore service during a retry. Repeat a drop with RAM timeshift on. Change channels and exit during pending retries in separate runs. | Buffered video plays out. Recovery resumes the same channel without reapplying the startup delay. A sustained outage stops after five retries at 0.5, 1, 2, 4 and 8 seconds. Confirm the budget resets after 30 seconds of continuous playback. Cancelled retries never reopen the old stream. |
| Permanent failures | Use a missing channel and a simulated expired subscription. Check a rejected login separately from HTTP 401, 403 and 404 during tuning. | Give clear feedback, avoid retry loops and allow recovery by selecting a working channel or correcting the login. |
| Extended viewing | Play MS NOW or another working live channel for 60 minutes, crossing a program boundary. Sample memory, playback progress, stalls and reconnects every five minutes. Exit, reopen and repeat the baseline tunes. | Playback continues through the boundary. Any interruption recovers or has a documented cause. No crash, persistent freeze, surviving stream after exit or repeatable growth in retained players or memory across equivalent cycles. |

**Decision.** Record each result as passed, failed or blocked, with reproduction steps for failures. Stop on overlapping streams, a crash, a persistent hang or retries continuing after exit. Fix and repeat affected checks before clearing 9A. Reproduce ambiguous provider failures against the controlled feed before attributing them to Silora. Restore the original settings, diagnostics and guide selection, exit Live TV and verify the connection closed.

Carry replay accuracy and growing recordings into 9B, account isolation and regular Silora playback into 9C, and pilot packaging and tester selection into [9D](#9d-android-tv-pilot).

#### 9B. Replay accuracy and growing recordings

**Early skip fixed and retested, December 14.** Forward skips use the scheduled program boundary. Short MPEG-TS estimates allow the seek range to grow with buffered video. On the bedroom SHIELD the signed release passed paused skips and natural continuation on a controlled recording and ABC East. From 59:58.831 of a one-hour show, a 15-second skip opened the next replay paused at 00:13.831. [Results and reproduction steps](Silora-IPTV-Milestone-9B.md)

The first provider passed the sampled restart, growing recording and return-to-live checks. The controlled feed passed archive eligibility, preview-off search and recovery from advertised recordings returning HTTP 404 or 410. The earlier NBC East schedule discrepancy did not recur in the Monday sample.

**Blocked on provider two.** Matt reports that live TV works and the provider confirms catch-up is still offline. Repeat content alignment, completed replay, seeking, recording growth and return to live when service returns. This outage does not block 9A.

#### 9C. Account isolation and regular Silora playback

**Passed for the agreed scope, December 14.** Two profiles on the bedroom SHIELD shared playlists while retaining their own Favorites, Recents, channel order and guide selection. A movie and an episode both resumed, paused, sought and played after leaving Live TV. Returning to Live TV opened one stream. All 129 targeted automated tests passed, including two accounts on the same server, sign-out and server removal. The SHIELD stayed signed in to one test account. [Results and coverage limits](Silora-IPTV-Milestone-9C.md)

#### 9D. Android TV pilot

**Beta underway, December 18, 2026.** Matt has distributed the universal TV test APK to a small group for normal viewing. Collect reports against the build each person actually installed. The [Google TV Streamer run](Silora-IPTV-Milestone-9D.1.md) covers the 32-bit device and compares it with the bedroom SHIELD. Both providers supplied live video. Field coverage and the [first-release review](#first-release-review) remain open. Keep provider two’s replay checks open in [9B](#9b-replay-accuracy-and-growing-recordings) until catch-up is available and verified.

**December 18 reference build.** The universal `Silora-TV-IPTVtest.apk` with the Previous Program fix came from `c27aeab1f` (1.2.0, code 3). The public download and upstairs SHIELD matched SHA-256 `d113f66cc8303b8cb1df02b581810c947e18c062c15d0a427864524ff7332a43`. The download link stays the same across updates, so record the hash or build label for each report where possible. Mark an unknown build as such.

**Prepare one candidate**

1. Record the source commit and rerun the TV and shared checks from [9C](Silora-IPTV-Milestone-9C.md#automated-account-and-playback-checks). Build the signed, minified **universal Android TV test APK**. Verify both 32-bit ARM (`armeabi-v7a`) and 64-bit ARM (`arm64-v8a`) are present. An ARM64-only APK failed to install on an Onn box.
2. Verify the test package `org.silora.app.iptvtest`, signing certificate, version and APK SHA-256. Give each candidate a distinct build label for reports. Check that it installs alongside regular Silora, updates the previous test build without losing settings and leaves the regular app untouched. Check the startup update prompt so testers can stay on the assigned build.
3. For each replacement candidate, run the checklist below on the bedroom SHIELD before wider distribution. Use a controlled feed to verify one active media request at most during rapid tuning, recovery and exit. Confirm zero requests remain after exit. Repeat the affected 9A–9C checks if the candidate includes playback or account changes.

**Tester and device coverage.** Matt and Kyle track which devices and workflows the current group covers. Include someone new to setup, the SHIELD, a 32-bit Android TV device if available, and a lower-powered box such as an Onn. One device can cover multiple cases. Include Wi-Fi, physical remotes, both providers across the group and at least one working catch-up service. Record any coverage gaps.

**Pilot handoff.** Give selected testers the universal APK, build label, instructions for identifying the test app, known provider limitations and a private way to report issues. Ask for a first-run report and a follow-up after normal viewing. Keep fixes tied to a specific build so testers know what to repeat.

**Tester checklist.** Use one IPTV connection at a time. Stop other players using that subscription before opening the guide, including on other devices. Preview counts as playback. Use the test app for these checks.

| Check | What to try and what to look for |
| --- | --- |
| First visit | Sign in to Silo. Enable **Settings → General → Experimental → Live TV**, open Live TV from the top bar and add a playlist. Restart the app. The saved playlist and selected group should return without another login. |
| Guide and remote | Try both row heights and long names. Press Up repeatedly, then Down, watching the third row for flicker. Quickly press Down then OK. The highlighted channel should open. Check Favorites, Recents and holding Right with the controls hidden to recall the previous channel. |
| Search and preview | With preview on, tap Left twice from Now, then Up and OK to open **Search**. Compare titles, channel names and times with the guide. Try a channel with missing listings if available. Back should restore the guide cell. Repeat with preview off and confirm browsing starts no playback. |
| Live playback | Watch through a program change. Switch channels, move between preview and full screen, then exit. Report stalls, slow tunes, audio from the previous channel or playback continuing after exit. |
| Catch-up where available | Restart an in-progress show, pause, seek both ways and return to live. Play a completed recording near its end. Note whether the picture matches the listing and whether the next show starts early. Mark unavailable service as blocked. |
| Regular Silora playback | Leave Live TV, resume a movie or episode, pause and seek. Return to Live TV. If two profiles are available, verify that playlists are shared and Favorites and Recents stay separate. |

**Collect results.** Record pass, fail, blocked or untested for each check by build and device. For failures include device model, Android version, remote, connection type, provider alias, preview setting, local time and time zone, steps, expected and actual behavior, and whether it repeats. Omit credentials, provider URLs, account identifiers and raw logs. Redact screenshots before sharing. To leave the pilot, exit playback and return to regular Silora. Removing the test app clears its local data.

**Decide whether to expand.** Pause rollout for exposed credentials, cross-account data, overlapping streams, playback that survives exit, crashes, persistent freezes, or broken setup or regular playback. Reproduce on the affected hardware, fix and repeat the failed check plus adjacent workflows on the replacement build. Keep provider outages distinct from app failures.

##### 9D.1. Google TV Streamer qualification

**Device run completed with coverage limits, December 18.** See the [qualification report](Silora-IPTV-Milestone-9D.1.md) and [build identities](Silora-IPTV-Milestone-3H.md#builds). The final local candidate `e6c0e1688` updated both TVs in place after the Streamer's initial fresh install. Both passed ten controlled tunes and the repeat guide sweeps. The Streamer completed the agreed 45 + 20 minutes of viewing across a host interruption. The SHIELD provided storage Timeshift coverage because the Streamer's folder picker returned no folder. The 115% Live label, physical remote checks, listening, provider counters and remaining hardware coverage carry into review. No change to the distributed beta or upstairs SHIELD.

**Setup and connection limits**

- Confirm the ADB target, Android version, supported ABIs, app process architecture, available storage, memory, display and audio capabilities. Record the installed package, version, signer and hash before upgrading. Note the original power state, profile, playlist, guide selection and settings. Distinguish ADB key events from a physical remote and selected audio tracks from audible output.
- Use the dedicated Silo test account. Keep the existing bedroom playlists. Use the separate provider trials on the Streamer or emulator if needed. Never copy personal logins between devices. Keep credentials, provider URLs and raw logs out of Git, reports and screenshots.
- Start with controlled feeds. Coordinate **one IPTV test stream at a time** across devices, including guide preview. Disable catch-up preloading and confirm closure before switching devices. Respect each line’s available slots, including other viewers. If uncertain, use a local feed. Only the isolated local Multiview checks below may use simultaneous streams. Separate client request counts from provider session counts and mark the latter unknown when unavailable.

**Device checklist**

| Check | Procedure and evidence |
| --- | --- |
| Install and upgrade | Verify both ARM variants, the test ID and matching signer. Install in place and compare the installed hash. Check first launch, cold restart, retained playlists, Favorites and preferences, and coexistence with regular Silora. If the Streamer has no prior test install, record the fresh install separately. Never clear an existing profile to simulate one. |
| Guide and remote | Run the 9D checklist. Compare the first and repeat scroll through the same large group on both TVs. Count visible loading placeholders, time to complete listings, missed selections and flicker. Exercise both row heights, genre colors, numbers, sidebar, Search, edited names, history limits and long presses. Check preview on and off. |
| Live playback | Compare ten completed tunes and a rapid switching burst on identical feeds. Record median and slowest time to moving video, stalls, dropped frames and peak media requests. Check Smart startup at 15 seconds queued or 3 seconds elapsed, adaptive buffering on and off, and the Live and skip-forward buttons after automatic delay. Verify stereo, surround, captions, track changes and return to Auto where supported. Check Nerd statistics and logging independently without a retune. |
| Catch-up and recovery | Restart an airing show and play a completed one. Exercise pause, seek, Previous, Next, two program boundaries and return to Live. Use a controlled late archive flag to check Previous after a mid-show tune. Inject a timeout and verify reconnect, bounded skip recovery and cancellation on exit. Repeat available cases on a working provider. |
| Timeshift | Compare Off, Memory and Storage using a disposable folder where the picker works. Test local rewind before archive fallback, partial versus complete history, a channel without replay, return to live and cleanup after retune or exit. Record unavailable storage paths separately. |
| Backup and restore | Use only synthetic playlists and an isolated test account for [BR4](#br4-restore-from-downloads-without-a-working-file-picker). Check the system picker, Downloads lookup after restart, cancellation, wrong password and a transfer between TVs where possible. Preserve existing backups. Verify Favorites and channel order after restore. Report simulated picker failure separately from a device with no working picker. |
| Multiview | Use [local feeds](scripts/multiview/README.md) only. Try two pictures, swap audio and layout, then add a third and fourth only as supported. Verify one audible selection, safe refusal or recovery at decoder limits, and release on Back, Home and sleep. Record actual limits and any decoder reclamation seen. Leave the four [MV5B endurance runs](#mv5b-endurance-runs-saved-for-last) separate. |
| Extended viewing and recovery | Play one controlled channel for 60 minutes across a program change. Sample memory, progression, buffer, dropped frames, stalls and request counts every five minutes. Repeat the initial tunes. Exercise Home, sleep and wake, a stalled feed and exit during retry. Check for lingering audio, requests or memory growth across repeated cycles. |
| Regular Silora | Leave Live TV, resume a library movie and an episode, pause and seek. Check audio and return to Live TV. Verify a single player starts and all test playback stops on exit. |

**Completion and evidence.** Record **Passed**, **Failed** or **Pending** per build, device and check, with expected and actual behavior, measurements and reproduction steps. Distinguish the signed candidate from any isolated test app. Report differences against the SHIELD and distinguish app defects from missing hardware, unavailable provider features and manual checks. Apply the 9D rollout criteria above. Retest fixes on affected devices and repeat related shared checks on the replacement build. Restore temporary settings and original power states, remove test fixtures and verify zero remaining test streams. Carry unresolved items to Matt and Kyle for review. Completing 9D.1 does not close the beta.

## First-release review

Matt and Kyle review the 9D results together. Record the candidate, devices tested, unresolved issues, provider limitations and the decision to expand, run another pilot build or hold. Recommend expansion when setup, guide navigation, live playback and return to regular Silora pass on the SHIELD and a lower-powered device, catch-up passes on a working provider and no blocking defects remain. Keep provider two’s catch-up explicitly unverified until 9B is complete. Record any accepted coverage gaps and the next check for each.

## Observations

Record unexpected behavior from everyday viewing here, even if it happened only once. Keep uncertain details explicit and update each entry when someone checks it.

### Subscription status rechecks when returning to playlist details

**Reported on mobile.** Open **Live TV settings → Playlists → SS-TV** and wait for the subscription details to load. Open **Channel name editor** or **EPG sources**, then go back. Provider status returns to **Checking…** and sometimes shows **Unavailable**. The most reliable way to reproduce it is to open and close **Channel name editor** twice in quick succession. The second return almost always fails for the reporter.

**Possible TV overlap.** A similar status failure may have occurred once on TV. Separately, one **Update playlist** attempt failed after several rapid manual updates. Both actions used the same account endpoint, but a playlist update also fetches channels and groups. Provider rate limiting is unconfirmed.

**Fix on phone and TV.** Playlist setup, a changed provider login and manual or scheduled playlist updates already request the Xtream account. Save the status, expiration and maximum connections from that response in the encrypted account store. Show **Not checked yet** for a playlist with no saved result until its next playlist update. Opening details or returning from a submenu uses local data only. A network failure keeps the previous result. An explicit rejection or confirmed expiration replaces it.

There is no separate status timer. With automatic updates off, use **Update playlist now** after a subscription change. An EPG refresh does not check the subscription. If the channel lineup is missing, the guide first runs a playlist update to rebuild it. Multiview checks available connections once before opening a new or replacement tile and does not poll while watching. Repeated manual playlist updates still reach the provider.

**Verification.** With a local Xtream test server on an Android emulator, both apps showed **Not checked yet** before the first update. Each manual playlist update made one account request. Reopening details and restarting the apps preserved the saved values with no additional account requests. Shared tests cover offline updates, expiration, login changes and removal.

### Maximum buffer size may be confusing

**Restored December 19.** SS-TV+ was observed buffering more live video than the first provider. Keep **Maximum buffer size** under **Live TV → Playback**, with the original choices and saved preference. The limit controls how far ahead the player can load when video is available.

### TV guide paging feels backwards

**Resolved December 19.** **Rewind** now pages up and **Fast Forward** pages down by default. For the original SHIELD layout, enable **Settings → Live TV → Interface & EPG → Reverse guide paging**.

### Move the Genre colors switch to each playlist

**Resolved December 19.** SS-TV showed colors while SS-TV+ lacked recognized tags. A provider could also supply recognizable but inaccurate tags. Viewers can turn off colors for that playlist without losing them elsewhere.

**Genre colors** now lives in each playlist’s **EPG sources**. In **All Channels** and **All Favorites**, listings and focus shading follow each channel’s playlist. Existing playlists inherit the previous TV setting until saved. New or replacement subscriptions start with colors off. Renaming a playlist or changing its password preserves the choice.

On TV, **Genre color strength** and **Genre color darkness** stay global under **Interface & EPG**. Hide the sliders when no enabled playlist uses colors and remember their values. Darkness appears only on dark themes.

On mobile, use **Playlists → [playlist] → EPG sources → Genre colors**. The previous phone switch applies once to existing playlists on each account. New subscriptions start with colors off. Channel lists and channel search results follow the channel’s own playlist and retain the phone’s existing tint and progress bar.

**Verification.** Both debug apps built and 338 targeted tests passed. An isolated Android emulator displayed two synthetic playlists with matching stream IDs and program tags. Only the selected playlist showed tints in All Channels and All Favorites. Moving focus between the two preserved the correct shading. Turning off the last switch hid both controls. Turning colors on for the other playlist restored 65% strength and 30% darkness after a restart.

Separately, consider showing whether the current guide contains recognized XMLTV categories or Xtream program tags. Distinguish a guide that is still loading from one with no recognized genres.

### TV player labels at larger system text sizes

**Fixed and verified December 19.** At 115% system text size the Google TV Streamer showed “Li” on the Live button during live playback and catch-up. The full Live TV controls and compact info panel now keep the TV theme’s normal text size. Both panels ignore larger and smaller system text preferences. Display density, controls and focus styling are unchanged.

On the Streamer, the updated build at 115% matched the previous build at 100% for all 14 measured OSD elements and six compact panel elements. The full Live label fit beside Start from beginning when disabled and when focused. Selecting Live from catch-up returned to the live feed. The guide and player tools retained their larger text at 115%.

### Timeshift folder selection on the Google TV Streamer

**December 18 observation.** During [9D.1](Silora-IPTV-Milestone-9D.1.md#timeshift-and-audio), selecting Storage on the Streamer immediately returned to Off. The installed file manager could open an individual backup file. Only Android TV’s placeholder handled the separate folder request. The bedroom SHIELD returned a writable folder and successfully replayed video from it.

**December 19 follow-up.** Added **Internal storage** and **Choose folder** under **Timeshift → Storage**. The Streamer retained the private location and 30-minute setting through a cold restart. At 115% text size, the two choices and wear warning fit. Selecting Choose folder with only the system placeholder now explains that the picker is unavailable and suggests Internal storage. The previous selection stays active. Switching to Memory, forgetting the location, cancelling and reselecting Internal storage all passed. A successful custom folder grant and physical USB storage on the Streamer remain unverified.

On a local MPEG-TS channel without catch-up, a paused two-minute rewind moved playback from 2:18.379 to 0:18.379. The first disk read was at byte 14,745,600 after 167,903,232 bytes written, beyond the 96 MiB RAM cap. The player was ready in 738 ms and resumed video and audio on the same request. Live closed the old stream before opening another. Home released the writer and left zero streams.

On the final signed TV test build (`2f19e21129bd`), a 15-second skip followed by a longer seek read from byte zero after 129,368,064 bytes written. Playback continued 1:46 behind live on the original connection. Force-stopping the test app during recording closed the stream. Available space rose by about 130 MiB within three seconds.

### TV playlist and EPG updates take too many steps

**Observed December 17.** From the TV guide, a manual refresh requires opening **Channel groups → Playlists**, selecting a playlist and choosing **Edit** before reaching the update buttons. Going through Settings also requires opening the editor.

**Implemented December 17.** In the TV guide’s **Channel groups** sidebar, hold **OK** on an expanded or collapsed playlist name. The dialog shows the playlist name, **Update playlist now** and **Update EPG now**. Both actions use the same updates and status reports as playlist details. The EPG action is disabled when no guide sources are enabled.

A short **OK** press still expands or collapses the playlist. Releasing a hold leaves both buttons untouched. **Back** returns focus to the same playlist name while any requested update continues in the guide. The separate **Playlists** shortcut still opens management.

**Emulator check, December 17.** With two local playlists, opening the dialog sent no requests. Each button updated only the named playlist. Repeated presses during a slow update shared one download. Closing and reopening the dialog showed the completed result.

### TV guide header makes the selected program hard to read

**Observed December 17.** The channel group heading is larger than the selected program title. The title and the line with the channel, date and start and end times both look small from the couch. See `2026-12-16-guide-now-line.png` in the Android TV Live TV showcase, with *Above the Clouds* selected under **All Channels**.

**Implemented December 17.** After comparing sizes in the interactive preview, Matt chose an 18 sp semibold group heading and a 26 sp semibold program title. The channel, date, time and description stay at 18 sp regular. The standard guide keeps its existing header height and seven channel rows. This first change left the compact header unchanged.

**Compact header follow-up, December 17.** Opening Channel groups with the preview visible shrank the title to 20 sp and hid the description. Keep the title at 26 sp semibold and allow it to wrap to two lines. Show the channel name above it and the time range below it, both at 18 sp. Use the remaining height for as much of the 18 sp description as fits. Keep the preview and grid in place.

### Phone Live TV does not enter picture-in-picture when switching apps

**Reported December 17.** A phone tester expected the channel to keep playing in a small floating window over other apps after going Home. The example screenshot shows another IPTV player.

**Fixed in [3G](#3g-mobile-lifecycle) and verified on an emulator December 17.** The phone activity already supported picture-in-picture. Live TV now reports playing video to the same coordinator as the regular player and respects both the playback setting and Android's per-app permission.

### Phone guide genre colors look too dark

**Observed December 17.** The phone channel list uses a 28% genre tint and shows elapsed time with a thin progress bar. The rows look darker than a focused TV listing.

**Fixed and verified December 17.** The phone now layers the theme's `onBackground` color at 5% over the existing genre tint. Only the thin bar shows elapsed time. Compared all seven genres on Pixel 7, Pixel Tablet and Pixel Fold emulators, including both Fold screens. Untagged rows and rows with genre colors disabled retained their original backgrounds.

### Live TV overlays tint the video with the UI style

**Observed December 17 on the upstairs SHIELD.** With Silora Purple, the gradient behind both the full Live TV controls and the compact info panel looks dark purple. The regular video player keeps the fade black across UI styles to preserve picture colors and black letterbox bars.

**Fixed and verified December 17.** The compact panel, full controls and player tools use the regular player's black `VideoScrim` with the original gradient stops and opacity. On the bedroom SHIELD, the lower letterbox bar stayed black in Silora Purple and Silo over the same local clip, including with the audio picker open. The buttons, focus and progress bar kept their theme.

### Previous program unavailable just after a show ends

**Observed December 17 on the bedroom SHIELD.** ABC West moved from the 11 AM news into *GMA3* automatically in catch-up. Both skips worked. **Previous** was disabled and the guide marked the news **Replay unavailable**, while the earlier *The View* still offered catch-up. At about 12:03:36 the visible rows refreshed. The news became replayable and **Previous** opened it in 3.2 seconds.

**Also observed December 17 on the upstairs SHIELD.** ABC East listed *Jimmy Kimmel Live!* from 8:35 to 9:37 PM as unavailable shortly after it ended. Playback advanced from the preceding show into a separate recording at 9:42 PM. The phone and bedroom SHIELD both offered catch-up when checked later. The original provider response was unavailable, so the exact time the recording became available is unknown.

**TV guide fix.** When browsing history, recheck the selected channel if an unavailable program ended within the last 15 minutes and the cached schedule predates its end. If the provider still reports it unavailable, check at most once a minute while it stays selected within that window. Update open details for the same broadcast. Require the tuned channel's own archive timestamp and flag. Keep other rows on their normal schedule and keep playback, handoff and the proposed unknown-duration fallback separate.

**Observed December 18 during live playback on TV.** When the channel rolled into the next show, **Previous program** turned gray. The viewer had tuned in midway through the previous show, so Timeshift did not have its beginning. The provider's archive status at the time is unknown.

**TV player fix.** While the live controls are open, use the guide's limited recheck for the program immediately before the one at the playback position. Prefer Timeshift when it holds the start. Otherwise, enable Previous only when the tuned channel confirms catch-up. Rechecking the schedule does not open a video stream.

**Bedroom SHIELD verification.** A local test feed reproduced the stale flag after a mid-show tune. With the fix, Previous enabled at rollover and opened the recording at 00:00. When the feed delayed availability, reopening the controls within a minute caused no extra request and the next eligible check enabled Previous. On a channel without catch-up, memory Timeshift handled a complete program and left Previous disabled for the partially retained one. Peak concurrent streams stayed at one.

### Playlist management and EPG sources

**Requested December 16, 2026.** Expand the playlist editor under **Settings → Live TV → General → Playlists** beyond the manual refresh in 7G.

- **Subscription details.** Show when the IPTV line expires and the maximum number of simultaneous connections the provider allows. If the provider omits either value, show it as unknown.
- **Playlist updates.** Add a configurable **Update playlist interval** with a **24-hour default** and a separate **Update playlist on start** switch.
- **EPG updates.** Give the guide its own **Update EPG interval** with a **24-hour default** and **Update EPG on start** switch, independent of playlist updates.
- **EPG sources.** Allow multiple guide sources per playlist. Let the viewer disable and re-enable each source without removing its assignment.

**PM1–PM4 complete.** Both update-on-start switches default off. Each playlist can use its own ordered set of XMLTV feeds. See the [playlist management milestones](#playlist-management-milestones) for update behavior, SHIELD results and source priority.

### Seeking through Timeshift history

**Reported December 16, 2026.** Storage can retain enough live TV to rewind 30 minutes or more. Repeated short skips make that awkward.

**Implemented.** With the controls visible, press **Up** once to focus the seekbar whenever seeking is available and **Up** again for program details. No initial skip is required. Keep channel changes with the controls hidden.

- Keep the bar scaled to the full scheduled program being watched. Mark **Live** at the current broadcast time during an airing show. The playhead can move behind that mark. Keep future airtime and unavailable history outside the selectable range.
- Use **Timeshift first** for any target still in memory or storage. For an earlier target, use the tuned channel’s catch-up recording only if it covers that point. Without catch-up, stop at the later of the program start and the oldest locally playable point.
- For a 4–5 PM show at 4:30 PM, **Live** is halfway across the bar. If local history starts at 4:20 PM, seek locally from 4:20 to 4:30. With catch-up available from the start, earlier positions back to 4 PM use the recording. Otherwise the marker stops at 4:20.
- Hold **Left/Right** to accelerate through the program. Moving the marker leaves playback alone. **OK** rechecks availability and seeks once, keeping one provider stream. **Back** or **Down** cancels.

**Crossing programs.** Keep the seekbar within one program. Preserve short skips across boundaries where footage is available. **Previous program** and **Next program** flank the skip controls and jump directly to the neighboring program’s beginning. Prefer a retained local start, then an eligible recording on the tuned channel. Disable the corresponding button for a future or missing program, a schedule gap or an unavailable start. Keep the existing one-minute archive guard.

**December 16, 2026, bedroom SHIELD.** The local MPEG-TS fixture verified Up to seek, Up again for details, Down to return and Back to cancel. With no archive, the marker stopped at the oldest retained point. A 23-second rewind and return to Live shared one request. On 20-second programs both adjacent jumps worked locally and a paused jump stayed paused. The fixture logged a peak of one active media request and zero at exit.

**Signed IPTV test APK `147f552ed213`, ABC West.** Previous opened the 8 PM show and Next opened the 9 PM show, each at position zero. In Memory mode, a ten-second rewind produced a frame in 917 ms without reopening live. Confirming an older target closed live before opening catch-up at 5:27 into the show. The first frame took 7.93 seconds with no retries. These are client observations on one feed. The 30-minute jump was checked with a simulated storage timeline at all three history limits. The device run used shorter seeks.

### Compact info panel jumps to the full player controls

**Reported.** During full-screen live playback, change channels to show the compact info panel, or open it with Hold Left. Press **OK** while it is visible. The full player controls appear abruptly.

**Change.** The player keeps the channel logo, title and format badges in the same header. It animates the panel height and fades the compact description into the full controls. One **OK** press opens the controls under the existing focus rules.

### Catch-up stopped after repeated timeouts

**Upstairs SHIELD, December 15, 2026.** Matt saw playback stop and Nerd statistics reported a timeout. The player trace showed an empty buffer at 17:54.622, repeated timeouts and a failed whole-recording fallback with unknown duration. The manual Reconnect action lets the viewer retry from the saved position after automatic recovery stops.

### HLS channel changes can leave several sessions visible in the reseller panel

**Upstairs SHIELD, December 15, 2026.** Matt tuned one live channel and pressed D-pad Down three times in full screen. The reseller panel showed four active connections on a line limited to three. He reported looping and jumps until a connection dropped off.

**Device evidence.** The available logs show Media3 releasing the previous player before initializing the next on the captured switches. Silora cancels outstanding HLS requests during that cleanup. At 7:45:55 PM Pacific, one HLS tune received three HTTP 403 responses before playback started 6.75 seconds into the tune. The logs have gaps and give no reason for the refusals. The provider may count an old HLS session until it expires after the last playlist or segment request.

**Bedroom SHIELD experiment, December 15.** Giving each HLS tune a private OkHttp pool and closing its sockets did not clear the previous channels from the reseller panel promptly. The first build crashed closing a TLS socket on the UI thread. The corrected signed test build ran cleanup on OkHttp’s executor. Starting at 8:04:51 PM Pacific, ABC East → ABC West → CBS East played over HLS with two full-screen D-pad Up presses. On both switches the old pool went from three sockets to zero before the next tune began. The final pool reached zero on exit at 8:05:29 PM. All three tunes played without stalls or retries. Matt still saw old channels active in the panel.

**Decision.** We reverted the private connection pools because closing every socket still left old channels visible in the panel. HLS remains experimental and opt-in. MPEG-TS is the default.

**Open question.** The provider may retain sessions until an inactivity timeout or delay updating the panel. The test did not establish when entries expire or whether every displayed entry counts toward the line limit.

### Adaptive buffering requests a slowdown but playback stays at normal speed

**Upstairs SHIELD, December 15.** Matt saw the FPS badge change from 59.78 to 59.93 shortly after switching from CNN to MS NOW. The badge uses stream metadata or frame presentation timestamps. The playback trace omits channel names, so the exact channel is unconfirmed.

**Confirmed on the last long tune before the update.** Silora requested 0.97× about ten seconds into playback. The playhead advanced 69.994 seconds in 70.006 seconds. After a 913 ms stall, Silora requested 0.97× again. The playhead advanced 165.014 seconds in 165.017 seconds, with an average of 11.2 seconds buffered ahead. The adaptive delay estimate credits the requested slowdown even when playback continues at 1.00×.

**December 16 change.** The SHIELD logged AC-3 passthrough. Media3’s default software speed control requires decoded audio. For adaptive live TV only, use local decoding of compatible DD and DD+ tracks from the start of a tune. Probe six-channel PCM support before requesting 5.1. Keep normal passthrough when the route cannot handle it. If an audio renderer fails on a Dolby track, allow one retry without forcing decoding. Verify playback against elapsed time before crediting the slowdown. This avoids showing extra delay when the audio clock continues at 1×.

**Bedroom SHIELD, December 16.** Signed IPTV test release `88fb7b6eec45`, CBS East, direct MPEG-TS, 50-second maximum, Timeshift off. Android reported AC-3 passthrough with Adaptive buffering off and 48 kHz six-channel PCM over HDMI with it on. The 3-second setting started in 3.002 seconds on the previous build, 3.004 seconds with the update off and 3.003 seconds with it on. The first two checks averaged 17.2 and 16.8 seconds ahead over nine samples at normal speed.

With adaptive on, the first 30 readings averaged 9.8 seconds ahead. From 35 to 485 seconds, the playhead advanced at 0.970× and gained 13.5 seconds of reserve relative to normal playback on that feed. At 8 minutes 6 seconds, the rolling average reached 22.5 seconds and speed returned to 1.000×. The next 14 samples averaged 22.1 seconds. A 13.8-second gap in reads drained part of the reserve and the player slowed again at 19.8 seconds. One request, no stalls or reconnects. The full 9-minute run including buildup averaged 15.5 seconds. The output check verifies Android’s audio path. Listening for lip sync and checking actual speaker output still require an in-room check.

**Smart comparison on the same channel.** The first attempt hit DNS failures. Playback recovered on the fifth automatic retry after 48 seconds. On a fresh tune, Smart reached its 16-second threshold and playback started in 2.818 seconds with 17.0 seconds queued. The first 30 readings averaged 17.6 seconds. The rolling average reached 20 seconds at 2:45 and 22.7 seconds at 4:56. Measured speed was 0.970× while building the reserve. The next 80 seconds at 1.000× averaged 22.8 seconds buffered. The full 6:25 run averaged 20.5 seconds with one request, no stalls and no retries. These were different opening bursts. Smart cannot guarantee a faster buildup. Start from beginning released live playback before the first archive request and restored AC-3 passthrough.

### Format badges jump as program details close

**Fixed and verified on the bedroom SHIELD, December 15.** During full-screen live TV, press OK, then Up, wait for the description, then press Down. The 7 dp gap above the description disappeared after the text finished shrinking. Moving that gap inside the animation reduced the final badge movement from 15 pixels to 1 pixel in both 1080p screen recordings of the ABC East retest. The badges settled at the same height and focus returned to Pause.

### Return to full-screen playback after guide inactivity

**Behavior.** Under **Settings → Live TV → Interface & EPG**, **Guide inactivity timeout** defaults to **10 minutes** and can be set to **Off**. When the foreground guide grid is idle and a preview is playing, expand that preview using the existing full-screen transition. Remote and pointer input reset the timer. A menu, editor or dialog starts a fresh countdown when the guide regains focus.

**Preview off or unavailable.** The guide stays open at the current selection when there is no playing preview.

### Favorites scope is unclear in the channel groups sidebar

The top-level **Favorites** row includes favorites from all enabled playlists. Each expanded playlist has its own **Favorites** row. Both rows use the same visible label, although their accessibility descriptions identify the scope.

**Fix.** The top-level sidebar row is labeled **All Favorites**. Each playlist still uses **Favorites**. The combined list opens directly from the top row.

### The tuning banner interrupts D-pad channel surfing

**Reported December 15.** In full-screen live TV, pressing Up with the OSD hidden changes channels. The new channel immediately shows the player controls. Matt has to press Back or wait for the banner to disappear before Up changes channels again.

**Cause.** Each tune starts in `LiveBanner.Info`. This state showed the control row and treated the next direction as a request to open the interactive controls. Only `LiveBanner.Hidden` allowed Up and Down to change channels.

**Fix.** The compact live banner shows airtime and minutes remaining beside the channel name, with up to three lines of description below the title and next listing. It hides after five seconds of playback. Each new Up or Down press changes one channel and refreshes the banner. OK opens the full controls and progress bar without pausing. From there Up opens the full description and Down opens Recents or player tools.

**Upstairs SHIELD, December 15.** Matt confirmed the channel-surfing fix on the signed IPTV test build (SHA-256 prefix `a7cd6a859a`). For regression checks, press Up, Up, Down before the banner times out, then press OK and verify normal OSD navigation. Check Back, timeout, held-key repeats, custom long presses and catch-up controls.

### Holding Left at Now overshoots the previous program

**Reported December 15.** Matt holds D-pad Left at Now to select the show that just ended for catch-up. The guide enters history as expected, but by the time he releases Left, the selection can be several hours back. He then has to move forward a few programs to reach the one he wanted.

**Confirmed comparison and fix.** Matt confirmed that TiviMate moves back one program on the initial hold. Silora now takes one step into history and ignores repeats from that hold until Left is released. The next Left press or hold scrolls through listings as usual.

### Channel groups flashes during guide entry

**Fixed December 15.** Frame-by-frame recordings on the bedroom SHIELD showed the empty-group button briefly taking focus while the guide restored the saved lineup. This happened both after profile selection with Live TV set as the startup screen and when opening Live TV from the top bar.

The signed IPTV test build (SHA-256 prefix `7697b8a94dab`) showed no button flash on either path. The grid appears as soon as the lineup is ready. A spinner appears after 600 ms on slower loads. Left and OK still open groups while waiting for the lineup. Empty groups retain the button.

### Listings briefly show “Loading…” during fast scrolling

**Reported December 15.** Matt sees occasional loading messages while scrolling quickly through the guide. Scrolling itself feels smooth. Other IPTV apps on the same hardware usually have the listings visible by the time the rows appear.

**Bedroom SHIELD, December 15.** While the full XMLTV guide was downloading, rapid Down presses in US Entertainment outran individual channel requests. On the original build, 20 of the 40 rows captured at positions 11–50 entered the grid waiting for listings. The longest wait was 1.44 seconds. On the signed IPTV test build (SHA-256 prefix `2c00d9aca011`), a manual guide refresh cleared the old per-channel schedules and saved a fresh set of titles. After an app restart, all 40 of those rows had a title in the visible time window as they appeared. The first 45 Down presses, 45 Up presses and 15 Rewind page jumps showed no loading rows.

**Beyond the first pages.** Continuing down to channel 222 and reversing showed one 256 ms wait. That channel still had no listing for the window after its schedule arrived. The saved titles covered the rest of the run while the full guide took about 49 seconds to load. First use, expired data and gaps in provider listings can still leave rows waiting for a response.

**With the full guide loaded.** Two rounds of 90 Down and 90 Up presses showed no loading rows on either build. The original build started 240 individual schedule requests during those runs. The new build started six. Rewind and Fast Forward page jumps also showed no waits on the new build. The ABC East preview continued on one stream throughout scrolling.

**Check during 9D.** On the SHIELD and a lower-powered TV, hold Down through a large group, reverse with Up, then repeat over the same channels. Compare the first visit after launch with a repeat after the guide has loaded. Record how often rows show “Loading…” and how long it takes for titles to appear, including after scrolling stops. Distinguish listings that arrive late from channels with gaps in the provider schedule.

### Both skip buttons disabled on a playing catch-up recording

**Original report, unconfirmed.** Matt started *Jimmy Kimmel Live!* on ABC East in catch-up. A couple of hours later, playback had continued into a later show as expected, possibly *Tamron Hall*. The player appeared to still be in catch-up, but both **Skip Back** and **Skip Forward** looked grayed out. Selecting **Live** and then **Start from beginning** appeared to restore both controls. Matt recalls at least two program changes but is unsure of the exact sequence.

**Controlled reproduction on the bedroom SHIELD.** The signed IPTV test app played three one-minute MPEG-TS recordings in sequence. Both skips were enabled on the first two. When the local server omitted the HTTP `Content-Length` header on the third recording, the picture and elapsed time continued advancing. Both skips and **Start from beginning** were disabled. Pressing Right from Pause moved focus straight to **Live**. Selecting **Live** and then **Start from beginning** opened a seekable recording of the current show with both skips enabled. Repeating both transitions with the same third recording and its length supplied left all three controls enabled. The server recorded no overlapping media requests. The response headers from the original incident are unknown.

**Confirmed on ABC East, bedroom SHIELD.** The installed signed IPTV test APK (SHA-256 prefix `884dcf2caf23`, 15-second skips) reproduced the symptom on *Live with Kelly and Mark*, listed December 14, 10:36–11:36 PM Pacific. Seek near the end of *Jimmy Kimmel Live!*, *Nightline* and *ABC World News Tonight* in turn and let each recording finish naturally. Both skips were enabled through the first two transitions. After the third, playback advanced with about 50 seconds buffered, but both skips and **Start from beginning** stayed disabled. Right moved directly from Pause to Live. Opening the same recording directly from the guide reproduced it without any transitions. The player reported an unknown duration on both attempts despite receiving a byte length and reading the end of the file.

**Recovery and scope.** **Live** followed by **Start from beginning** restored the controls on the then-current broadcast, *The View*. Reopening the affected recording still failed. In a separate run, *Jeopardy!* advanced automatically to *Tamron Hall*, where both forward and backward skips worked. The guide listed five transitions from Kimmel to Tamron. The test used seeks and did not cover an uninterrupted overnight session or the transition from Kelly to Jeopardy.

**Parked.** Only one provider recording showed this behavior. The cause is unknown. Revisit if both skips become disabled during playback of a different catch-up recording.

#### Proposed catch-up fallback (deferred)

Wait for a second affected recording before implementing or testing this proposal. On recurrence, capture the reported duration, extractor estimate, playback and buffer positions, `isCurrentMediaItemSeekable` and availability of `COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM`. Compare direct opening with automatic continuation. Omit provider URLs and credentials. The Kelly and Mark test confirmed an unknown duration. It did not establish which seek capability was missing.

1. **Estimate the recorded time from the EPG.** Keep the existing `ReplayWindow` duration and snapshot estimate when available. If both are missing, use the scheduled start through the earlier of the scheduled end and the current time. Treat this as an estimate only. Prefer measured timing when it becomes available and preserve existing end-of-recording and near-live behavior. Check seek capability independently. Silora already calculates skip targets from the program clock.
2. **Reopen at the target time when native seeking is unavailable.** For an affected replay with a valid provider archive start, reuse `ReplayWindow.forTarget` and `openRecording`. Combine repeated presses, close the prior request, then request the provider-local minute containing the target. Verify that the player can discard the remaining seconds accurately even without a seek map. For example, a skip to 12:40 into a recording should open minute 12 and advance 40 seconds. Start from beginning can reopen at zero. Preserve pause state and the original program clock.

**Safeguards.** Limit this path to catch-up skips and restart. Leave healthy replays, live playback, Timeshift and adaptive buffering unchanged. Keep one media request active at a time. If the provider rejects or ignores the offset, or the player cannot reach the target, attempt to restore the prior position once and disable unsupported controls for that recording. Avoid retry loops and unexpected jumps to Live.

**Still-airing recordings.** Matt observed that TiviMate sometimes took minutes or needed another attempt to start an airing show from the beginning. Seeking could trigger the same delay until the show ended. Opening the previous show, seeking to its last minute and letting playback cross the boundary worked around it. The issue later cleared up. Whether the provider or TiviMate changed, and whether the delay involved unknown duration, remains unclear.

Preserve the 7J growing-recording safeguards. The provider may publish video behind the broadcast clock. Prefer a working buffered seek, start archive requests no later than the previous complete minute and bound the total wait across retries. Exercise a slow or stalled archive while the show is airing. Verify that Live and exit cancel pending work promptly.

**Verification when resumed.** Use controlled MPEG-TS recordings on the bedroom SHIELD. Test unknown duration with and without native seeking, a normal recording and a rejected offset. Check actual landing times for rewind, all forward intervals and restart, including paused playback, minute boundaries, program transitions and the live edge. Confirm no overlapping requests and repeat against the affected provider recording if still available.

For the same show, compare Start from beginning, repeated seeks and automatic continuation from the previous show's last minute while it airs. Repeat after it finishes. Record time to first frame, archive opens, HTTP request count and retries for each action. Check whether the delay occurs while opening the archive or while locating the requested position.

## Second-pass plan

These improvements can wait until after the first Live TV release. Add new “save for later” ideas here. The groups below organize the work without setting a priority or release date.

### Main navigation

- [x] **Live TV in the top bar.** Arrange the top bar from left to right as **Search → Home → Live TV → Movies → Series → For You → Calendar**. Keep Home as the default. Press OK on Live TV to open the guide. When Live TV is disabled, omit its tab.

### Guide and remote

- [x] **Show channel numbers.** The setting under **Interface & EPG** defaults off. Number channels by their position in the current group, starting at 1. Reordering updates the numbers immediately. Keep the number column aligned while scrolling and give the space back to channel names when off.
- [x] **Confirm before leaving Live TV.** Add a **Confirm before leaving Live TV** setting under **Settings → Live TV → General**, on by default. When a short Back press would exit the guide at Now, ask **Leave Live TV?** Focus **Stay** by default. **Stay** or Back dismisses the prompt and preserves the guide selection and preview. **Leave** returns to the main Silora screen. Turning the setting off restores immediate exit. A short Back press still dismisses overlays, closes channel groups or returns to Now before it can trigger the prompt. Leave long presses unchanged.
- [x] **Change channels with the D-pad.** During full-screen live TV with the controls hidden, pressing **Up** or **Down** works like the dedicated Channel Up or Channel Down button, including while tuning information is visible. Press **OK** once to show the controls without pausing or resuming playback. From the standard controls, **Up** shows program details and **Down** opens recent channels or goes straight to player tools if the list is empty.
- [x] **Custom Live TV shortcuts.** When Live TV is enabled, open **Settings → Remote Shortcuts → Live TV playback** to assign long presses of Left, Right, Up, Down and OK / Select. The choices are Previous channel, Channel up, Channel down, Show program details, Recently watched, Player tools, Show nerd statistics, Play / pause and No action. Hold Left defaults to Show program details, which opens the compact information banner on any assigned button. Hold Right defaults to Previous channel. Short presses retain their usual action. Apply shortcuts once per hold in full-screen live playback with the controls hidden, including while tuning information is visible. Save and reset these mappings independently of regular Silora playback for each profile on this TV.
- [x] **Show nerd statistics.** Assign a long press under **Settings → Remote Shortcuts → Live TV playback** to open the statistics panel directly. Back returns to full-screen video. The shortcut works with the Player tools button hidden and leaves debug logging and the default mappings unchanged.
- [x] **Current time.** Show the TV’s local time beside the date above the channel names. Update it each minute. Keep the clock on the actual time while the date follows the day being browsed.
- [x] **Page through channels.** In the guide grid, **Rewind** pages up and **Fast Forward** pages down unless **Reverse guide paging** is on. Move one page of complete rows immediately, then one page every 400 ms while held. Land on the first or last channel on a partial page. The next step wraps only when channel looping is on. Preserve guide time and preview. Leave editors and full-screen controls alone.
- [x] **Faster guide loading while scrolling.** Reuse saved XMLTV titles while the guide loads and prioritize requests for rows missing listings. See the [fast-scrolling observation](#listings-briefly-show-loading-during-fast-scrolling) for SHIELD results and remaining pilot checks.
- [x] **Genre colors.** Opt in for each TV playlist under **EPG sources**. Color individual programs by their XMLTV categories. Use explicit Xtream program tags when XMLTV has no recognized category. Leave missing genres neutral, even in a themed channel group. Multiple tags favor specific genres over Series. Preserve the focus outline, Now line, elapsed shading and catch-up arrows.
  - Sports are green, news blue, movies purple, children’s programs amber, documentaries teal, music pink and entertainment (including game shows) muted red. A manual EPG assignment supplies the displayed genres. Only the tuned channel can authorize replay.
  - **Genre color strength** defaults to **50%**. Set it to **0%** for neutral listings or **100%** for the full tint. On dark themes, **Genre color darkness** defaults to **20%** and adjusts the base colors before blending. At **0% darkness** the previous palette is unchanged. Light themes keep their original palette and only show strength.
  - Open either setting to preview both sides of the Now line and a focused program. **Up/Down** selects the slider and **Left/Right** adjusts it in 5% steps. **OK** saves both values on this TV and **Back** cancels both. Turning colors off keeps the saved choices. On dark themes, tinted listings use 7.5% elapsed shading and 5% focus fill. Neutral listings keep 16% elapsed shading and 12% focus fill. The focus border stays the same.
  - **December 16, bedroom SHIELD.** With preview off, a temporary diagnostic build counted 299,921 of 317,870 matched XMLTV listings with category tags. The eight sampled Xtream schedules had no separate genre fields. The count includes tags outside the color mapping. These results describe one feed.
  - **Signed IPTV test APK `f275d273842b`.** Verified the switch started off on upgrade. Older saved titles stayed neutral until XMLTV refreshed. With colors on, NBC West showed blue news, teal *Dateline* and blue news in sequence. A live soccer match was green, movies were purple and untagged listings stayed neutral. The guide kept its focus outline, elapsed shading and Now line. A cold restart restored the colors while the full guide reloaded. Preview was disabled for these checks.

### Startup, profiles and language

- [x] **Startup screen.** Under **Settings → Live TV → General → Startup screen**, choose **Silora Home** (default) or **Live TV guide** for this TV. Apply the choice once on a fresh launch, after sign-in and profile selection. Use the normal guide entry, including the saved group and last watched channel. Start on Home when Live TV is off or the account has no enabled playlist. Opening a content link or resuming the app takes its usual route.
- [ ] **Parental controls.** Decide what a parent can restrict by profile, how to unlock it and whether restricted listings should be hidden. Cover the guide, preview, search, Favorites, Recents, catch-up and automatic tuning at startup.
- [ ] **Translations.** Translate Silora’s Live TV menus, guide, player controls, help, settings and error messages. Check long labels and local date and time formats on a TV. Keep provider-supplied listings separate from the app’s translations.

### Backup and restore

Move Live TV from `org.silora.app.iptvtest` to `org.silora.app` or between TVs. Use a portable, versioned file protected by a separate backup password. Never export Silo credentials, session tokens, cached listings, artwork, watch history, Timeshift recordings or device storage grants. Sign in to Silo on the destination first. Keep the file format and import rules in shared Android code.

#### BR1. Playlists, Favorites and channel order

- [x] Add **Back up** and **Restore** under **Settings → Live TV → General** on Android TV. Offer **Save to Downloads** on Android 10 and later and a document picker for other destinations. Select an existing file with the system picker for restore. Require and confirm a backup password of at least eight characters. Explain that it cannot be recovered. Encrypt the complete payload before writing to the selected file. Keep passwords, provider details and file contents out of logs and saved UI state.
- [x] Include account playlists in their saved order, including disabled playlists, IPTV logins, display names, transport and channel name rules. Export only the current profile’s Favorites and custom channel order within each group, playlist and combined list. Back up each profile separately. Keep provider limits and device-specific information local.
- [x] Authenticate and validate the entire file before preview. Show the destination account and profile, playlists to add or match, and the Favorites and ordering affected. Require explicit confirmation. Match by provider endpoint and username, preserve the destination login and settings for a match, and append missing playlists. Keep unrelated playlists, their combined-list entries and other profiles intact. Load missing listings through the regular guide refresh path.
- [x] Reject invalid, oversized, damaged and unsupported files. Reject stale previews after account, profile or relevant data changes. Cancel without modifying existing data. Apply the confirmed changes together. Exercise a signed build on the bedroom SHIELD, including Android file selection, cancellation, wrong password, preview, restore and persistence. Use controlled data for destructive cases and keep real provider credentials private.

**Implementation.** Each `.silora` file carries a versioned header, random salt and nonce, and a single authenticated encrypted payload. Version 1 uses Argon2id (19 MiB, two passes, one lane) and AES-256-GCM. The length limit is 8 MiB before encryption. Verify the password and file together before decoding playlist data. Recheck the destination snapshot before committing and roll back the affected keys if the preference write fails. A restore resumes after Android’s picker only in the matching account and profile. Cancel has initial focus on the review screen.

**Bedroom SHIELD, December 18, 2026.** Signed arm64 IPTV test build, Android 11. Checked password mismatch, incorrect password, cancellation, a truncated file and return through Who’s Watching. The system picker needed a keyboard Tab to reach Save in a populated folder. Direct Downloads worked with the remote. An independently encrypted fixture added one disabled playlist, two Favorites and four custom orders. After a restart, decrypted export matched the demo credentials, channel rules, both combined orders, the group order and Favorites order. The two original playlists were unchanged. Restoring this export matched all three without creating duplicates. After removing the demo, the decrypted backup matched the original in full. Deleted the temporary files. No IPTV playback was needed.

**Automated checks.** The encryption and store tests cover an independent file vector, corruption, input limits, read-only legacy export, overlapping stream IDs, isolated profiles, rotated credentials, stale previews and failed writes. The full 8,440-test suite, both debug builds, the signed TV release build, lint with the existing baselines and the supply-chain checks passed. Real transfers between packages and TVs remain in BR3.

#### BR2. EPG and Live TV settings

**December 19 update.** Restore each playlist’s Genre colors switch with **EPG sources, assignments and genre colors**. Older BR2 files supply their single choice to the playlists included in that restore. **Guide appearance** still controls strength and darkness. A mixed selection of on and off uses an optional per-playlist field and needs a destination build that understands it.

- [x] Extend the file while keeping BR1 files readable. Include provider and external EPG sources, enabled state and priority, manual channel assignments, update schedules and guide history limits. Protect source URLs like provider credentials.
- [x] Let users choose what to restore in the preview. Offer separate choices for **Playlists**, **Favorites**, **Channel order**, **EPG sources, assignments and genre colors**, **Update schedules and history limits**, **Guide appearance**, **Playback** and **Live TV remote shortcuts**. Allow a full migration or a partial restore, such as moving Favorites and channel order while keeping the destination TV’s playback settings.
- [x] Show which changes affect the account, the current profile or this device. Update the preview as selections change. If Playlists is unchecked, apply playlist-dependent data only to matching playlists and show what will be skipped. Never add a missing login implicitly. Leave unchecked categories and unsupported settings untouched. Require a new storage location choice before enabling storage Timeshift.
- [x] Test full and selective restores, including Favorites and order alone, missing playlists and different playback preferences. Verify that unchecked settings and settings absent from BR1 files remain unchanged after restart. Compare guide assignments and source priority after refresh and verify that a failed settings import leaves earlier data usable.

**Implementation.** BR2 adds version 2 of the payload inside the existing authenticated envelope. An older file only offers Playlists, Favorites and Channel order. Playback starts unchecked so the TV keeps its audio, buffering and Timeshift choices unless explicitly selected. Include both adaptive buffering choices in Playback. BR2 files that omit a target or speed retain the original value for that field (22.5 seconds or 0.970×). Warn before importing catch-up preloading or storage Timeshift. Storage Timeshift stays off until the viewer selects a storage location. Startup screen, diagnostics, the Live TV opt-in, connection limits and folder permissions stay local.

**Bedroom SHIELD, December 18, 2026.** Installed the signed arm64 IPTV test build over BR1 on Android 11. The test account returned to sign-in during automated remote navigation, possibly from selecting Sign out on the profile picker. Its playlist list was empty after signing back in. Restored the two playlists, one Favorite and two orders from a BR1 file saved immediately before the upgrade. All fields included in BR1 matched the next export. Earlier EPG overrides and history were outside that file and could not be compared.

Checked all eight switches with the D-pad, skipping a missing playlist, disabling Restore when nothing applies and returning through profile selection. Restored a disabled test playlist with external sources, a manual assignment, custom schedules, guide appearance and a Live TV shortcut. Verified after restart that the selected data persisted while Playback stayed local. Repeated with Playback selected and confirmed the changed forward interval and a single matching playlist. Reverted the test settings and removed the fixture. The final decrypted export matched the BR2 baseline taken after sign-in. No IPTV stream was opened.

**Automated checks.** Covered BR1 compatibility, membership and ordering separately, unrelated accounts and profiles, stale previews, invalid sources, fresh XMLTV indexes with competing program titles, folder selection and failed writes across preference stores. All 8,452 unit tests passed, including 22 Live TV backup tests. Both debug builds, the signed TV build, debug and release-vital lint with the existing baselines, and supply-chain checks passed. Playback settings were tested on one physical TV with different preferences. Comparing different playback hardware remains open for the device transfers in BR3.

#### BR3. Migration and recovery checks

- [x] Exercise test-package to regular-package migration and TV-to-TV transfers with signed builds and disposable accounts. Check a blank destination, overlapping playlists, changed passwords, disabled playlists, identical stream IDs across providers and more than one profile. Compare playback settings on different hardware with Playback selected and with it unchecked. Repeat restore to check for duplicates.
- [x] Verify cancellation, incorrect password, truncation, tampering, future format versions, missing picker, revoked file access, insufficient space and account changes during import. Check that rejected restores leave the destination intact and that no readable credentials appear outside encrypted storage.
- [x] Verify the refreshed guide, Favorites and custom ordering after restart, then tune and replay on the destination with one IPTV stream at a time. Record remaining device gaps and recovery instructions before recommending migration.

**Package and device coverage.** On a disposable Android 14 TV emulator, exported from `org.silora.app.iptvtest` to Downloads and restored the same bytes into `org.silora.app`. The emulator’s built-in document picker returned no selection. Cancellation left the destination untouched. Transferred the file directly for the import and verified Android’s document picker separately on an Android 17 emulator. The tests used a temporary activity with the production backup, encrypted store and preference code. They did not require a Silo login or access to the viewer’s existing accounts.

**Bedroom SHIELD, December 18, 2026.** Used signed, isolated TV test builds with disposable accounts, two profiles and synthetic Xtream data. Left both installed Silora apps and their data intact. Transferred an encrypted file from an Android 14 TV emulator to a blank destination on the Android 11 SHIELD. Also imported an IPTV Test Downloads export over a playlist with a newer password. Canceled the SHIELD’s document picker, reopened it and selected the export in Downloads with the D-pad. The preview left the destination unchanged and the selected bytes matched the original export. The matching playlist kept its local login, display name and connection limit. The missing disabled playlist was added once. Two providers used the same stream ID. Favorites, group and combined orders, EPG settings and a remote shortcut survived process restarts. The second profile kept its own Favorites.

Leaving **Playback** unchecked preserved the destination’s 15-second skip and adaptive settings. Selecting it restored a 60-second skip, surround preference and 25-second target at 0.950×. Storage Timeshift stayed off pending a fresh folder choice. Repeating the import did not duplicate playlists or change the other profile. After restart, refreshed the three-channel catalog and XMLTV guide, checked the current listing against the provider schedule and played both live and the preceding program. Each rendered more than five seconds of video. The local feed enforced one active stream and recorded release before replay. No paid provider connection was used.

**Recovery checks.** Wrong passwords, truncated and modified files, unsupported header and payload versions and a changed account left the populated destination unchanged. Independently decrypted the synthetic exports and compared the portable fields, accounting for destination credentials, local folder selection and generated source IDs. Found no readable test credentials in the checked backup files, preferences, app data or test logs. Automated Android tests simulate a missing picker, denied or interrupted reads, a full disk and cancellation during a write. Recheck the server, account and profile when the store opens. If a direct Downloads write fails or is canceled before publication, discard only its new pending entry. Other providers control their own files.

**Automated checks.** All 8,467 unit tests passed, including 33 backup tests. Both debug apps built. Debug and release-vital lint passed with the existing baselines, and the supply-chain checks passed.

**Remaining coverage.** The second TV was virtual. A transfer between two physical TVs, native pickers on other TV brands and surround output on a different receiver remain unverified. Before retiring the source, verify that the destination can open the backup. See BR4 below for TVs without a working picker.

**Migration and recovery**

1. Keep the original app installed. Back up each source profile separately under **Settings → Live TV → General → Back up**. Also back up any existing destination setup before merging. Keep a separate copy of each file and save its password securely. A forgotten password cannot be recovered.
2. Sign in on the destination, enable Live TV and select the intended profile. Choose **Restore**, pick the file and review added and matched playlists. Matching uses the provider address and username. If a saved login is stale, edit that playlist directly. Leave **Playback** unchecked unless the destination should adopt the source TV’s settings.
3. Refresh the playlist and EPG, restart, then verify Favorites, order, live and catch-up before retiring the old installation. Select a storage location again if using storage Timeshift.
4. If the file cannot be opened, reselect it through a working system picker. Check the password, copy the original file again or update the destination app for a newer format. Free space before attempting a new export. If the wrong data was imported, restore the destination’s earlier backup and review any added playlists separately. Restore merges data and leaves unrelated playlists in place.

#### BR4. Restore from Downloads without a working file picker

On Android 10 and later, let the viewer restore a known backup using only the remote. Keep the system picker for choosing other files and locations.

- [x] **Default filename.** Suggest `Silora-Live-TV.silora` for **Save to Downloads**. Keep **Save a dated copy** for separate profiles and older versions. If the default already exists, offer a dated copy or explicitly confirm replacement. Preserve the previous backup until the new encrypted file is safely saved. Verify the actual saved name and show it to the viewer. Android may append a number if the name is taken.
- [x] **Ask before looking.** If **Restore** cannot launch the picker, ask “No file picker is available. Look for Silora-Live-TV.silora in Downloads?” Offer **Continue** and **Cancel**, with Cancel focused. Keep **Restore from Downloads** available directly for TVs whose picker opens and immediately returns nothing. Treat Back or an empty result as cancellation. Never start a restore automatically.
- [x] **Use the existing review.** After Continue, look for one published file with the exact name in the top-level Downloads folder using `MediaStore.Downloads`. Never guess among dated copies, numbered files or multiple matches. Require the backup password, validation, profile and account checks, category review and final confirmation from BR1–BR3. Leave the destination unchanged on cancel or failure.
- [x] **Handle restricted access.** [Android’s Downloads rules](https://developer.android.com/training/data-storage/shared/media) allow an app to read files it owns. A known name alone grants no access to exports from IPTV Test, an earlier installation or another device. If Silora cannot find or read the file, explain what it looked for and offer the picker or **Open with Silora** from a compatible file manager using a [temporary read grant](https://developer.android.com/training/secure-file-sharing/share-file). Route the file through the same signed-in review flow. Avoid broad storage permissions. Keep the picker on older Android versions.
- [ ] **Verify on TV.** Use the bedroom SHIELD and a TV with a missing or nonfunctional picker. Cover the same install after restart, reinstall, IPTV Test → regular Silora, a backup copied from another TV and older dated exports. Check multiple profiles, collisions, failed replacement, inaccessible files, cancellation, wrong passwords and corrupt files. Document which routes work on each device before recommending migration.

**December 18, 2026 — limited verification.** On the bedroom SHIELD (Android 11), a separate test installation with synthetic playlists saved the default, reopened it after a process restart, restored Favorites and ordering, and preserved the previous backup after replacement. The prompt focused Cancel. A wrong password and damaged bytes left the test account unchanged. All 15 focused TV backup tests passed, including simulated missing-picker, cancellation, access and write failures.

**Migration limits.** Direct lookup is for the exact, accessible default. Use the picker or a file manager that can grant read access for dated or numbered files. Keep the original until the destination has successfully restored. Reinstall, cross-package and cross-device recovery, real file-manager grants and a TV with a nonfunctional picker still need BR4 device checks.

### Live playback settings

- [x] **Skip forward interval.** Under **Settings → Live TV → Playback**, choose 15, 30 or 60 seconds for the OSD Forward button. Default to 30 seconds on each TV. Use the chosen interval for local timeshift and catch-up. Keep the existing return-to-live and recording boundary behavior.

- [x] **Live transport per playlist.** Under **Playlists → [playlist] → Transport method**, choose **MPEG-TS** (default) or **HLS (experimental)**. Keep the previous device choice for existing playlists. Share the selection across profiles on the same account and TV. Keep each playlist’s choice through reordering, renaming and password changes. Only MPEG-TS playlists can supply multiview tiles. Warn that some providers keep HLS sessions open after switching channels. For HLS, open the provider’s live playlist about 30 seconds behind its edge where possible. Let Smart or the selected startup wait apply. Keep one player through preview and full screen. With Timeshift on, seek within the HLS window. On HLS failure, cancel its requests before switching to MPEG-TS for that tune. Keep catch-up on its original MPEG-TS route and use the selected live transport when returning to Live.
  - **Per-playlist check on the bedroom SHIELD.** With two local test playlists, selecting HLS survived an app restart and left the second playlist on MPEG-TS. Switching between them in All Channels changed the actual stream requests. A failed HLS manifest fell back to MPEG-TS for that tune, then the next channel used HLS again. This check used simulated feeds and did not retest provider session expiry.
  - **Bedroom SHIELD, December 15, 2026.** On ABC East, the signed IPTV test release opened HLS with Smart in 4.003 seconds at the deadline, with 11.1 seconds queued. At five seconds the reserve was 28.6 seconds. Across the first 19 samples before rewind, the average was 23.7 seconds (14.1–30.1), with no stalls or retries. Expanding the preview kept the player. A 15-second rewind worked, Start from beginning opened MPEG-TS catch-up, and Live returned to HLS in 2.83 seconds with 25.1 seconds queued. An earlier pass also verified a 30-second forward seek in catch-up.
  - **Limits.** This channel played AAC stereo over HLS and DD 5.1 over direct MPEG-TS and catch-up. Compare other feeds before generalizing. On an earlier build, playlist movement briefly left playback outside the rewind window. The player kept playing and offered archive rewind. After retaining redirected playlist addresses, this did not recur in the short retest. Test longer sessions and more channels before changing defaults.
- [x] **Smart playback buffer.** On TV and phone, Smart waits for 15 seconds queued or 3 seconds elapsed from tune start, whichever comes first. The stream still has to be playable. Fixed delays, including 3 seconds, always wait out the timer. Default to Smart when there is no valid saved choice.
  - With the earlier 4-second deadline and 16-second threshold on the same TV using direct MPEG-TS, Smart started in 2.998 seconds with 17.7 seconds queued. The fixed 4-second choice started in 4.001 seconds with 15.3 seconds queued. These were different tunes with different provider bursts.
  - We removed the separate startup reserve setting after testing on the bedroom SHIELD on December 15, 2026. Waiting for 25 seconds of playable video on ABC East took 11.7–13.5 seconds across three tunes. The reserve averaged 26.0 seconds during the first 13 samples per tune, but the delay made channel changes too slow.

- [x] **Adaptive buffering.** Default to On in Live TV playback settings on TV and phone. Preserve each device’s saved On or Off value, target and speed. Show **Target buffer average** (25 seconds by default, or 22.5 seconds) and **Adaptive playback speed** (0.950× by default, or 0.970×) only while enabled. Remember both choices when switched off. Keep the original tuning delay. Average 30 one-second readings of playable video ahead. Slow playback with normal pitch when the average falls more than 2.5 seconds below the target (below 22.5 seconds for the 25-second target, or below 20 seconds for the 22.5-second target). Resume 1× at the target. Return to normal speed on pause, seek, stall or loading limit and leave three seconds of headroom. Verify actual playhead progress before counting extra delay. Cap the slowdown at about 90 seconds of additional delay per connection. Only manual pauses and rewinds count toward the OSD's time behind live and enable **Live** and **Skip Forward** during live playback. Limit the seekbar marker to the buffered live position. A local return to **Live** keeps the adaptive reserve. If a retune is needed, the new connection builds its own reserve. Keep total delay for program timing, Timeshift retention and Nerd statistics. On supported outputs, decode DD or DD+ to PCM from the start of the tune, keeping 5.1 when the HDMI route supports it. Keep the same output when speed returns to 1×. Normal playback with the setting off and catch-up keep their existing audio paths. Nerd statistics shows the AudioTrack output and the rolling average when available.
- [x] **Timeshift.** Keep **Off** as the default and retain **Memory** for viewers who enabled Local timeshift. Offer **Storage** with a choice of **Internal storage** or **Choose folder** and 30, 60 or 120 minutes of rolling history. Preserve 15-second local skips and keep rewind independent of adaptive buffering. See 7J.4.

**December 14 upstairs SHIELD observation.** With a 3-second startup delay and 50-second maximum, seven samples averaged 14.4 seconds ahead. After one manual 15-second rewind, the next four minutes averaged 30.5, 30.3, 29.9 and 30.3 seconds ahead respectively. The viewer reported that a second rewind was disabled. The trace measured forward buffer only. The amount of rewind history available at that moment is unknown.

**December 14 bedroom SHIELD check.** A controlled MPEG-TS feed delivered four-second bursts. With the original three-second startup and 50-second maximum, the previous build averaged 19.0 seconds ahead and the first adaptive build with the option off averaged 18.7 seconds. With it on and local timeshift off, playback ran at 0.97× for 319 seconds, reached 30.014 seconds ahead and returned to 1.00× on the same stream. The SHIELD displayed about 24.25 then 25 frames per second on a 25 fps source.

On the final signed test APK, two runs of the same channel started in 3.002 seconds with 13.818 seconds queued. The server paused delivery from second 64 to second 82. Playback stalled for 1.377 seconds with the option off and continued through the gap with it on. Catch-up ran at normal speed. A dropped live feed drained and reconnected. With local timeshift on, preview, full screen, pause, a 15-second rewind and Live shared one connection. Across the controlled checks the server counted 14 media opens, 14 closes and a peak of one active request. Check speech, sports and lip sync on real provider streams during the pilot.

**December 17 bedroom SHIELD check.** With a controlled MPEG-TS feed the previous build showed 00:01 behind live without any viewer input. In the updated debug build the OSD stayed at Live while Nerd statistics showed the adaptive delay. A six-second pause, a 15-second rewind and a ten-second seekbar jump each showed only the manual delay. With Memory Timeshift, returning via Skip Forward, Live or the seekbar kept the same connection. With Timeshift off, Live after a pause closed the original stream before retuning. Peak concurrency was one.

### Catch-up playback

- [x] **Preload next catch-up show.** Opt in on each TV under **Settings → Live TV → Playback**. Off by default. Keep the standard single-stream 7J handoff when disabled. When enabled, load the beginning of the next eligible show into RAM only after the current completed recording has finished downloading. Keep one media request at a time and one player decoding. Use the same rules in the guide preview and full screen.

**December 16, bedroom SHIELD.** Tested MS NOW with the installed signed IPTV test APK and two isolated builds from `4e3adde99`. Let the 8–9 AM and 9–11 AM recordings end naturally after seeking near the end. The 9 AM show had finished and the 11 AM show was still airing. The installed APK took 3.55 s and 4.02 s respectively to display the next show. The first frame then held for another 0.57 s and 0.83 s.

**Two players.** Preparing a paused second player with no video surface disrupted the current show both times. Audio switched from passthrough to stereo PCM and Media3 reported stalls of 277 ms and 373 ms. The prototype canceled the preload and used the ordinary 7J handoff. The first download had already finished in both runs. Avoid this approach even when the subscription has a spare connection.

**Preload data only.** With about 7.5 s of buffered video left, the prototype required end of input and zero active media requests. It checked the adjacent show’s archive permission and the 60-second live threshold. Media3’s `DefaultPreloadManager` then queued the next recording in memory with a 2.75 s target. The player took the prepared source only at the natural transition. The prototype set a 9 s deadline for unused preloads.

| Next show | Standard 7J gap | Data-only gap | Time to steady motion with preload |
| --- | ---: | ---: | ---: |
| Completed | 3,337 and 3,253 ms | 334 and 434 ms | 801 and 901 ms |
| Still airing | 3,537 and 4,004 ms | 417 and 434 ms | 1,268 and 1,285 ms |

Each pair lists two runs on the same programs. We used SurfaceFlinger presentation timestamps to measure the gap from the old show’s last displayed frame to the next show’s first, excluding the initial seek. Time to steady motion also includes the first frame’s hold. All four data-only runs preserved passthrough, reported zero stalls in the current show and reused the prepared source without another media request at the boundary. The bedroom player recorded at most one active media request at a time. Provider session accounting was not measured.

**Fallback and exit.** A locally simulated HTTP 403 on preload and a deliberately unready source both left the current show playing. The standard handoff started the next recording from zero after 3.17 s and 4.00 s respectively. Pressing Home with a ready preload released it and returned the active request count to zero.

**Implementation.** Keep the 7.5 s lead, 2.75 s target and 9 s deadline. Limit speculative reads to the smaller of 8 MiB and one eighth of the TV playback budget. Release queued data on interruption, seek, channel change or exit. Use the queued recording only for a natural transition to the same eligible archive at offset zero. If it is late, rejected or no longer matches the schedule, use the normal handoff. If the prepared source fails before its first frame, retry once through the normal playback path.

**December 16, signed release with the setting.** On the bedroom SHIELD the switch started off and persisted across a restart. On MS NOW, the completed show appeared after 317 ms and the still-airing show after 501 ms. Steady motion resumed after 768 ms and 1,368 ms respectively. Both handoffs kept passthrough, with zero stalls in the outgoing show and no new media request at the boundary. Pause, a backward seek and a channel change each discarded the preload. With the switch off after a restart, the same still-airing show took 3,120 ms to appear and 3,971 ms to reach steady motion. All three media opens occurred after the prior show ended.

**Pilot checks.** Verify provider session counts, longer viewing across multiple boundaries, other channels, lower-memory TVs and audio continuity. The experiment covered a still-airing show well behind live. Keep the first minute of a broadcast protected by the existing live threshold.

### Full-screen player tools

- [ ] **[Multiview](#multiview-milestones).** Watch live channels side by side and use the remote to choose which channel to hear or expand to full screen. Respect each subscription’s simultaneous connection limit and the TV’s decoding capacity. Keep single-connection subscriptions to one active stream. Layouts and mixed playlists are implemented through MV4. MV5 reliability and recovery qualification remains open.
- [x] **Live TV OSD colors.** Use the active profile’s theme palette for the playback buttons, icons, focus highlights and progress bar. Check live and catch-up playback across TV themes. Make sure the focused control stays easy to spot over bright and dark video.
- [x] **Select surround sound track by default.** Under Settings → Live TV → Playback, default this device setting to off. Prefer a supported stereo track when available. When enabled, prefer multichannel audio such as DD 5.1, regardless of track order. Keep Media3’s normal choice if the preferred layout is unavailable. Preserve the selected language and audio role when tagged. Manual audio selections take priority. Use the same preference for previews, full screen, multiview and catch-up including preloaded handoffs. Leave decoding, passthrough and the audio badge preference independent.
  - Bedroom SHIELD, isolated test app with silent MPEG-TS samples. With the switch off, both track orders selected AAC Stereo, and a surround-only channel played DD 5.1. With the switch on, the player selected DD 5.1 even with stereo first. Selecting stereo manually kept the same media request. A fresh tune with adaptive buffering enabled selected DD 5.1 again. These checks covered selected input tracks and playback. The samples were silent, so speaker output was untested.
- [x] **Audio format and OSD spacing.** Both the compact info banner and full controls use 28 dp side margins. When a channel has a logo, fit it into an 88 × 65 dp box and leave 16 dp between the box and the program text. Right-align resolution, frame rate and audio beside Up Next. Shorten long Up Next listings with an ellipsis and keep the current program title at full width beside the logo. Keep the badges on the right during catch-up or when the next listing is missing. Omit unavailable badges and collapse the row when empty. **Settings → Live TV → Interface & EPG → Show codec in audio badge** defaults off per TV. The speaker badge shows 5.1 or Stereo. Turn on the setting to include the codec, such as DD 5.1, DD+ 5.1 or AAC Stereo. Check live and catch-up track changes on the SHIELD during the pilot.
- [x] **Nerd statistics.** Turn it on under **Settings → Live TV → General** to add a button beside Search in Player tools. The translucent panel stays open over live TV or catch-up until Back returns focus to the button. It uses the current stream and refreshes once a second while visible.
  - Show Media3 buffered time, the configured maximum, available Timeshift history, estimated delay behind live and playback speed. Show known video and audio formats, dropped frames and direct delivery with the detected container. The estimated receive rate averages bytes delivered over the last five seconds while open, including gaps between bursts. The video bitrate comes from the stream when available.
  - Keep the latest failure, reconnect count, time to first frame, stall count and duration, and longest read in memory for the tune, including across automatic reconnects. Starting another channel or catch-up recording resets the measurements.
- [x] **Debug logging.** A separate switch under **Settings → Live TV → General** writes playback events to Android logcat under `SiloraLive` and `SiloraReplay`. Both switches default off per TV. Statistics work without ADB or logging. Keep credentials, URLs, headers, identifiers and exception text out of both.
  - **SHIELD check pending.** Test both switches independently, including disabled behavior, focus on return, pause, track changes, reconnects and live-to-catch-up transitions. Verify a single stream and no retune on opening or closing the panel.
- [x] **Settings.** Add a gear beside CC and Audio. Reuse the 7D shortcut to open Settings with Live TV selected. Back returns to full-screen playback.
- [x] **Live TV Search shortcut.** Open Milestone 8 search from the player tools. Back closes Search and returns to the same player.
- [x] **Video tracks.** Choose a supported video track or Auto from Player tools during live TV or catch-up. Preserve audio, captions and play/pause state. During the pilot, check switching on a real multi-track stream, including a return to Auto and remote focus with Nerd statistics enabled.
- [ ] **Open in external player.** First determine whether Silora can hand off a stream without exposing provider credentials or opening a second connection.

### Playlist management milestones

Build on [7G](#7g-playlist-management) and [7H](#7h-multiple-playlists-in-the-guide). Share playlist settings across profiles of one Silo account on this TV. Preserve each profile’s favorites, channel order and history. Keep credentials, source URLs and provider responses out of diagnostics and screenshots. Use simulated providers for destructive checks and the bedroom SHIELD for remote and upgrade checks. Management and updates must never tune a channel.

#### PM1. Playlist details and subscription status

- Open the same details page from **Settings → Live TV → General → Playlists** and the guide sidebar. Show the playlist name and enabled state separately from the provider’s subscription status. Keep editing, enabling or disabling, manual refresh, reordering and confirmed removal accessible with the D-pad. Back returns to the selected playlist.
- When the viewer opens an enabled playlist, read its locally saved Xtream status, expiration in the TV’s local time and maximum simultaneous connections. Show **Not checked yet** before the first result and **Unknown** for missing or invalid fields. Allow editing after rejection or timeout. Keep the Multiview confirmation and playback eligibility checks independent.
- Show the last successful channel lineup and guide updates separately. A subscription check or a request for one channel’s schedule does not count. Keep today’s combined **Refresh channels and program guide** action and cancellation behavior. Defer new controls until they work.
- **Exit checks.** Upgrade without losing playlists, check real provider details on the bedroom SHIELD, and use local accounts for missing metadata, expiration, failed requests, refresh, disabled playlists, edit and removal. Check focus and Back from both entry points. Save a showcase screenshot with synthetic account data.

**Implementation.** The left column shows **Provider status**, expiration, connection limit and **Last updated**. The right column keeps focus on the controls, starting with **Edit playlist**. **Enabled in Silora** controls local use independently of the provider’s status. Opening details makes no account request. **Update playlist now** refreshes subscription information together with the lineup. Disabled playlists hide these details. Update times come from the last saved full channel catalog and XMLTV title snapshot on this TV, including existing files after upgrade. Missing files show **Not recorded**.

**Bedroom SHIELD, December 16, 2026, local accounts.** Checked active and expired subscriptions, omitted data, rejected login, timeout, retry, edit, enable and disable, moving a playlist both ways and confirmed removal. Opening a disabled playlist made no account request. Back cancelled a slow refresh. When a guide download failed after the channels updated, the page kept the previous guide time and reported a partial update. A subsequent refresh updated both times. From the sidebar, Back returned through the selected playlist to the grid. The local server received no stream requests. Saved a full-resolution showcase screenshot using demo data.

**PM1 complete, December 16, 2026.** The signed ARM64 IPTV test release (`f32651d81d37` SHA-256 prefix) matched the installed bedroom SHIELD APK. The upgrade retained both playlists. From Settings both showed active subscriptions with local expiration dates and limits of three and two connections. Both showed a channel update. The first also showed its previous guide update, while the second had no saved guide timestamp. Back restored the selected playlist in both cases. No real playlist was edited or refreshed and no player was opened. All 1,662 TV tests passed, including 196 Live TV tests. TV debug and release vital lint passed with the existing baseline.

#### PM2. Reuse the full guide across sessions

- Replace the session-only XMLTV index with a bounded, versioned disk cache keyed by account, playlist and source. Retain channel mappings, airtimes, titles, descriptions, genres and the search index. Preserve the lightweight startup snapshot and the separate Xtream schedule cache for visible rows and catch-up.
- Build and validate a replacement off the UI thread before switching readers. Keep the last usable guide during downloads, cancellation, corrupt input, low storage or outages. Recover from missing or incompatible files. Remove obsolete files on playlist removal, sign-out and server removal. Keep the existing refresh cadence until PM3.
- **Exit checks.** Compare cold starts, first populated rows, search, genres, fast scrolling, memory and disk use on the SHIELD. Restart with the provider offline, interrupt a rebuild, and verify that two accounts and two playlists with overlapping IDs cannot read each other’s data.

**Implementation.** Share one full guide between profiles of the same Silo account on this TV. Separate files by server, account, playlist and guide source. Each versioned file stores searchable titles, row offsets, channel mappings, descriptions, airtimes, genre IDs and history flags. The limit is 192 MiB per source, including up to 12 MiB for the directory. Keep a 64 MiB free-space reserve when saving. The existing 4 MiB title snapshot fills the grid first. The full guide reads rows on demand and retains up to 32 decoded rows. Only the tuned channel’s Xtream schedule can authorize replay.

Automatic and manual refreshes build a private replacement, sync it to disk and check its version, bounds and checksum before renaming it over the previous file. Readers already using the old file can finish. An unreadable cache falls back to saved titles and the provider. A failed download, an empty feed or low storage preserves the last good file. A new lineup takes priority over older stream mappings, while manual EPG assignments still win. PM3 replaces the original entry and hourly refreshes with independent schedules.

**Bedroom SHIELD, December 16, 2026.** A local feed supplied 3,328 channels and 319,488 listings with no individual channel schedules or video. With the provider offline, the previous build showed titles and colors but no XMLTV description. PM2 restored the description and genre even after 20 quick Down presses. Search found an unvisited program 36 hours ahead in 431 ms. Two playlists using the same IDs returned their own results across 6,656 channels. A second account using the same provider credentials saw no saved lineup. A second profile on the original account could reopen its guide.

The original listing stayed visible during a stalled replacement, after a forced stop mid-download and after malformed XML. A successful refresh changed the title, description and genre together and survived another offline restart. From playlist details, an empty feed left the previous guide timestamp in place. Retrying with a valid feed updated the timestamp and the new guide reopened offline. The local server received zero video requests. Saved a 1080p showcase screenshot using simulated listings.

The full file added 39.7 MiB to the 2.8 MiB lineup and startup cache. Offline cold launches took about 5.4 seconds before and 5.4–5.5 seconds after, measured by Android’s activity manager. Sampled process PSS was about 261 MiB before and 252 MiB after. These spot checks used the same test feed. The low-storage guard was not tested by filling the SHIELD.

**PM2 complete, December 16, 2026.** Verified the signed ARM64 IPTV test release on the bedroom SHIELD (`2f800df015cd` SHA-256 prefix). With the real provider, the first full guide finished downloading and saving 42.6 seconds after startup titles were restored. After stopping the process and opening Live TV again, the full guide reopened 3.3 seconds after startup titles. Both visits used one preview stream at a time. Stopped playback and restored the previous logging setting. All 1,666 TV tests, including 200 Live TV tests, and seven shared storage tests passed. TV debug and release vital lint passed with the existing baseline. Debug lint added one free-space advisory. The guide uses currently free space and avoids asking Android to evict other cached data.

#### PM3. Independent playlist and EPG updates

- Separate channel groups, catalog, archive capabilities and logos from XMLTV downloads. Persist the mappings needed to update either independently. Keep individual Xtream schedule lookups for visible channels and catch-up independent of the full EPG interval.
- Give each enabled playlist separate **Update now**, interval and **Update on start** controls for the playlist and EPG. Both intervals default to **24 hours**. Both offer **Off**, 1, 3, 6, 12, 16 and 24 hours. The playlist also offers 48 hours. Both startup switches default off.
- Show separate playlist and EPG progress under **Connection limit**. Keep the result visible for the session, including channel count, sources checked and partial failures. Keep the last successful timestamps across restarts.
- **Guide days ahead** applies per playlist to the provider and additional feeds. Default to **All available**. Offer 1, 3, 7 and 14 days from each refresh. Keep programs that start before the cutoff in full. XMLTV can still send the entire feed. Limit the saved guide, individual schedules, visible listings and search results without shortening catch-up history. The startup title cache remains limited to the first 24 hours.
- Count startup once on the first Live TV visit for that account in a Silora session. A startup switch requests an update even if the interval has not elapsed. Check for due work on entry and while Live TV is active. Combine simultaneous requests, including manual updates. With both automatic options off, allow initial setup and manual refresh. Do not wake an idle TV.
- Use the last successful update for each timer. Back off on failure, keep the previous data and report which update failed. Skip disabled playlists, cancel obsolete work after account or playlist changes, and preserve playback and focus.
- **Exit checks.** Use a controlled clock and request counts to verify independent intervals, restart, repeated entry, overdue updates, disabled schedules, manual refresh and concurrent triggers. Confirm one failed update cannot block the other or trigger a retune.

**Implementation.** Both playlist entry points open the same two sets of controls. Profiles on the same TV share each account’s settings for that playlist. A password change, rename or reorder keeps the settings. Removing the playlist clears them. **Off** disables the interval. Startup and manual updates remain independent. A missing or unusable file can still be built during setup or repair.

A shorter guide range filters existing listings when returning to the guide. Changing the range makes each enabled source due on the next active guide check if periodic EPG updates are enabled. With the interval off, use **Update EPG now** or the independent startup option to replace an existing file. Keep the previous guide readable if a download fails.

The guide checks for due updates on entry and every 30 seconds while resumed. It uses a separate successful file timestamp for each update. When both are due, the channel request runs first so XMLTV can include newly mapped channels. If it fails, the saved catalog can still supply the mappings. Manual and scheduled requests for the same update share the download. A failed update keeps the previous file and delays automatic retries from one minute up to one hour. A manual retry can run immediately.

The saved catalog includes groups, channel order, archive days, XMLTV IDs and reusable logos. The file is versioned, checksummed and limited to 24 MiB per playlist. Signed logo URLs stay in memory. Older caches remain available while Silora builds the first complete catalog. Individual Xtream schedule requests continue even with both intervals off.

**Bedroom SHIELD, December 16, 2026.** With a simulated provider, aging either file to 25 hours triggered only its own full update. An EPG startup update ran once across repeated guide visits. With both intervals and startup switches off, restarting with 72-hour-old data triggered no full downloads. Individual schedule lookups and manual updates still worked. Canceling a stalled manual EPG update kept its timestamp and focus. Retrying succeeded.

When both timers expired in the open guide, the server saw one playlist refresh and one XMLTV download. The same preview connection remained open throughout, with focus on another channel. Forcing a playlist failure still allowed the EPG to update using the previous mappings. The showcase screenshot uses simulated subscription details.

**PM3 complete, December 16, 2026.** Verified the signed ARM64 IPTV test release on the bedroom SHIELD (`362cc23363f6` SHA-256 prefix). The real provider’s saved titles and full PM2 guide reopened with one working preview. After a cold restart, Settings showed both intervals at 24 hours and both startup switches off. The playlist timestamp advanced to 11:36 PM while the EPG retained its 11:14 PM timestamp.

**Update controls follow-up, bedroom SHIELD.** Used an isolated test app with a local 32-channel playlist and three XMLTV feeds. Both 16-hour intervals and a one-day limit survived a cold restart. A delayed source showed two of three checked. A malformed source showed one failure, and a successful retry left both totals visible when reopening the playlist. With the one-day limit, the last saved start was about 23¾ hours ahead in all three indexes. Restoring **All available** refreshed each feed once, without a playlist download, and restored starts about 46¾ hours ahead. All three retained the original day of history. No IPTV streams were opened.

#### PM4. Multiple EPG sources per playlist

- Start existing playlists with the built-in provider guide enabled and first in priority. Let viewers add named XMLTV or compressed XMLTV feeds by URL, assign several to a playlist, change their order, and disable or re-enable each without losing its configuration. Protect URLs like provider credentials.
- Honor manual channel assignments first. Otherwise match by guide ID in enabled source order. Prefer the first source with a listing and fill uncovered time with lower-priority listings. Avoid duplicates across the grid, banner, program details and Search. Disabling a feed must remove its listings from consideration, including saved titles.
- Keep channel identity, logos, playback and catch-up rights with the original playlist. An external listing cannot create an archive or redirect a stream. Check the tuned channel’s provider schedule before offering replay.
- **Exit checks.** Exercise overlapping and missing listings, duplicate IDs across playlists, conflicting times, disabled sources, gzip, malformed feeds, slow downloads, restart, priority changes and account removal. Confirm a bad source leaves the others usable and measure the storage and startup cost of several large guides.

**Implementation.** Select a playlist under Settings → Live TV → General → Playlists or open Playlists from the guide. Open **EPG sources** under Program guide updates. Each playlist starts with **Provider guide** enabled. Add a name and an HTTP or HTTPS XMLTV address. Plain XML and gzip are detected by content. Press OK on a source to toggle it or change its position. An external source can also be removed after confirmation. The TV masks addresses during entry and keeps them in the same encrypted account settings as playlist credentials.

Each enabled source follows the playlist’s EPG interval and startup switch with its own last successful file and retry timer. New feeds load on the next Live TV visit or with **Update EPG now**. Reordering or re-enabling a fresh feed reuses its index. Disable a feed to keep it for later. Remove it to delete its configuration and guide file. With all feeds disabled the guide still lists channels.

A manual channel assignment selects the stream and guide ID used for listings. Within that ID, higher-priority sources keep their whole time slot and lower sources fill only uncovered time. The built-in provider’s individual Xtream schedules participate at its position. Hiding the provider also hides its startup titles. External matches can use the tuned stream’s archive only when the provider confirms matching program times. A clipped fragment has no catch-up action.

**Bedroom SHIELD, December 16, 2026.** In an isolated test app using the production guide and settings screens, a provider and two local feeds (plain XML and gzip) supplied overlapping events, gaps and conflicting times. With the network fixture offline, moving Compass above the provider changed Atlas Nature’s listing from Polar Meridian to Compass Meridian. Disabling Vista removed its unique listing. Those choices persisted across a cold launch in a second profile. A manual assignment overrode the channel’s own guide ID. Another playlist with identical stream and guide IDs retained its own listings. Disabling all feeds hid cached titles and schedules.

With a local preview running, searching for Meridian returned one current result. The grid, search details and full-screen info panel all showed Aurora Meridian from the chosen source. The local server saw one continuous video connection from preview through full screen.

A malformed Compass replacement kept the previous Compass listing and identified the failed source while the provider and Vista updated. Holding one response open allowed the other two to populate the guide first. Discarding a disposable account removed its three indexes through the account file purger. Saved a 1080p showcase image with simulated source names.

**Storage and startup spot check.** The isolated build loaded 3,328 channels and about 319,000 listings per feed. One saved index used 39.7 MiB. Three used 134.5 MiB total, including external history. On one offline restart each, Android activity startup measured 5.59 seconds with one feed and 5.41 seconds with three. The interval from test configuration ready to full guide restore increased from 2.78 to 4.08 seconds. The provider title snapshot was available before the full indexes in both cases. No full feed was requested on either restart.

**PM4 complete, December 16, 2026.** Verified the installed SHA-256 of the signed ARM64 IPTV test release on the bedroom SHIELD (`1f0ee8dd4d3d` prefix). The existing test profile restored its saved guide and live preview. Opening Playlists from the guide showed one enabled provider guide on the inspected playlist. Both intervals remained 24 hours and both startup switches remained off. External feeds were tested with local fixtures only. The full TV suite passed 1,694 tests, plus nine shared storage checks. TV debug lint reported zero errors.

### Multiview milestones

Start with two live MPEG-TS channels on Android TV. Normal guide preview and full-screen viewing continue to use one stream. Only an explicit choice to add a channel can start another. Keep catch-up, recording and HLS outside the first version. The December 15 HLS experiment showed that closing sockets could leave sessions visible on the provider panel.

#### MV1. Prove two players on the bedroom SHIELD

- Use an isolated test build with two controlled local MPEG-TS feeds and no provider login. Start one channel full screen, add the second beside it, switch sound repeatedly, expand either one and exit. Reuse the original player and its video surface across layout changes. Keep the picture aspect ratio and show the selected channel.
- Start the second player with audio tracks disabled. Give one controller ownership of sound and remote input. Move sound by releasing the previous audio track before enabling the next. Check AAC stereo, AC-3 5.1 and mixed pairs. Record the actual output path because the two-player catch-up experiment changed passthrough to PCM and stalled the first show.
- Count active media requests and total opens at the local server. Measure rendered frames, dropped frames, audio changes, stalls, errors and memory. Check what happens when the second feed fails and when the viewer presses Back or Home.
- **Local exit criteria.** Both pictures advance, one channel is audible at a time, an audio switch never retunes video, and expanding a tile preserves its connection. Peak at two streams, return to one on collapse and zero on exit. Failures must leave the original usable. Document any limits before integrating. A real-provider check with two connections requires separate approval.

**Local results, December 16, 2026.** The [isolated MV1 probe](scripts/multiview/README.md) ran two real-time H.264 feeds on the bedroom SHIELD using separate NVIDIA hardware decoders. A was 1080p30 and B was 720p60. Adding B preserved A's playback and audio path. Each run opened one request per feed, peaked at two, returned to one on collapse and reached zero on Home. Back kept A, OK expanded B, and dropping the selected B feed restored A's passthrough without retuning. No IPTV account or provider connection was used.

The release build used a fixed three-second startup delay and a 96 MiB load-control budget per player. Each pair had seven deliberate audio switches. Media3 reported one enabled audio renderer at most. The table measures time from selection to audio position advancing. SurfaceFlinger gaps measure consecutive presented frames on the picture gaining sound, excluding startup.

| Audio pair | Median switch | Slowest switch | Longest display gap |
| --- | ---: | ---: | ---: |
| AAC stereo on both | 228 ms | 252 ms | 200 ms |
| AC-3 5.1 passthrough on both | 500 ms | 1,408 ms | 400 ms |
| AC-3 decoded to 5.1 PCM on both | 337 ms | 379 ms | 267 ms |
| AC-3 passthrough and AAC stereo, feed failure run | 314 ms | 500 ms | Unmeasured |
| AC-3 passthrough and AAC stereo, repeat | 347 ms | 475 ms | 417 ms |

After the seven switches in the repeat, two bursts of seven rapid Left/Right presses settled on the final selection each time. Home closed both feeds directly from split view. Process memory (PSS) sampled at 69 MiB with A alone, 86 MiB after adding B and 95 MiB after rapid switching. These short runs do not establish a long-term memory limit. The PCM pair dropped 11 video frames across both players. The other release runs reported none. The selected B feed failure took 364 ms from its end event to A's audio advancing, after B's buffered data drained.

**Decision.** Two pictures are feasible. The brief pause on the picture gaining sound (up to 417 ms here) is acceptable. Revisit it if it gets worse. PCM shortened the worst Dolby handoff in this sample but still hitched, so keep passthrough available. Do not change single-channel audio. Check audible output and lip sync with a viewer. The callback times do not measure the receiver or speakers.

#### MV2. Enforce connection and playback limits

- Track active and starting requests per subscription across preview, full screen, recovery and multiview. Use the existing lineup identity and channel key. Reject duplicate channels. Reserve a slot before opening, close before replacing, and release it on error, cancellation or disposal. Never count a muted tile as free.
- Check Xtream account limits and reported active usage before adding a channel. Account for the existing stream once. Counts can lag and other devices can start watching. Honor known single-connection or full accounts. Default unknown limits to one unless the viewer configures a verified per-playlist limit. Never override a known lower provider cap.
- Share a device memory budget and limit simultaneous video decoders. Start with two tiles at most. Preserve the original session, including its rewind history where possible. Keep additional tiles free of Timeshift, adaptive buffering and preloading. Avoid a second audio focus owner. If resources run out, close the added tile, explain why and keep the survivor playing.
- **Exit criteria.** Exercise one, two, full, missing and stale limits with controlled responses. Verify cancellation during tuning, bounded retries and replacement without a third request. Confirm ordinary playback still has its original buffer and audio behavior.

**Implementation and local checks, December 16, 2026.** The [MV2 probe](scripts/multiview/README.md#mv2-connection-checks) drives the production TV player against simulated Xtream accounts and live MPEG-TS feeds. At MV2, only the probe exposed an add action. The primary retains its player, audio focus and Timeshift allocation. The second tile starts muted, uses a share of the remaining load budget and makes one attempt. The primary keeps its existing bounded reconnect policy. Refuse the second tile on a low-memory TV, under memory pressure, with fewer than two reported hardware decoder instances or without 24 MiB per tile after rewind and queued samples.

The first bedroom SHIELD runs briefly reached three requests on the local server when replacing the extra channel or retuning the primary. The server observed socket closure roughly a second after cancellation. MV2 initially waited 1.5 seconds after releasing an extra tile before reusing its slot, including across a primary retune. MV3 extends this interval to 2.5 seconds after a repeated replacement test. Check usage again before adding an extra channel. This wait applies only after a second player was active. The local delay cannot guarantee when a real provider will retire a session.

The corrected release runs peaked at two media requests and finished at zero. Replacing the extra, cancelling it during preparation, moving between preview and full screen, rejecting a tune and timing out a check left the original stream connected. A forced primary disconnect released the extra and recovered the original with one retry. With adaptive buffering off, A kept AC-3 passthrough. With it on, the initial AC-3 channel used six-channel PCM. A retune from split view waited for release, kept the three-second startup delay and reached 0.97× after the rolling sample window.

Missing counts blocked additions by default. A simulated viewer-confirmed limit allowed an unknown account but could not override a known lower limit. The tests used no IPTV provider connections. Device resource denials were tested with controlled inputs. Actual decoder reclamation and provider accounting remain to be qualified.

#### MV3. Ship the two-channel controls

- Add **Multiview** beside Search and Settings in full-screen live Player tools. Offer the current group, Favorites and Recents in a channel picker with no preview or autoplay. Start with one playlist. Cancel returns to the original channel without changing guide position or history.
- Show the reason for refused or failed additions. When counts are missing, let the viewer explicitly confirm or clear a verified connection limit for this playlist. MV2 stores the value with the account's encrypted playlist and clears it when the lineup identity changes. Preserve provider limits and show that other devices can consume the remaining slots.
- Show two equal, uncropped pictures with a theme-colored outline and speaker marker. Left and Right move focus and sound. OK opens actions to change, remove or expand a channel. Hold OK expands directly. Back dismisses a picker or actions first, then returns to the original channel. Expanding a tile releases the other one. Keep the active channel’s normal controls and guide return behavior after expansion.
- **Exit criteria.** Verify D-pad presses and holds, audio focus, guide preview on and off, session history, disabled actions and a failed second tune. Keep ordinary channel surfing, shortcuts, captions and player tools unchanged outside multiview.

**Implementation and local checks, December 16, 2026.** From full-screen live MPEG-TS playback, open **Player tools → Multiview**. Browse Current group, Favorites or Recents from the playing playlist. Only selecting an available channel starts the account check. A channel in either picture is disabled. The subscription limit starts on Auto. With missing counts, a viewer can explicitly confirm a known limit in Add channel. Return to that picker in single-channel mode to clear it. A reported lower limit still wins.

Left and Right move the outline and sound together. OK opens Full screen, Change channel and Remove channel. Hold OK expands directly. Back dismisses a dialog first, then exits the split to the original stream. If the viewer replaced the original channel, Back keeps the surviving stream. Only the primary owns audio focus. Moving sound never changes the guide tune or watch history. Expanding the second picture transfers its player and connection to the full-screen controls, restores its buffer budget and starts fresh Timeshift history if enabled. The split never starts a second rewind writer.

The [MV3 guide probe](scripts/multiview/README.md#mv3-viewer-controls) exercised the production guide and player on the bedroom SHIELD with local MPEG-TS feeds and simulated account responses. Picker browsing and cancellation kept one media request. Missing counts blocked the second tune until confirmation, and switching back to Auto blocked it again. A full account refused the add. A forced HTTP 503 failed once, showed an explanation and left the original stream running. Preview on kept the expanded stream in the guide. Preview off restored its row and closed playback.

The picker could trap focus inside the channel list, and changing the original picture could reject a replacement while the survivor briefly buffered after audio was re-enabled. The picker now permits movement to its tabs and limit control. When changing the original picture, wait for the old player to release and the survivor to resume before checking usage again. Back cancels the pending add. A release run with two consecutive changes briefly reached three requests on the local server. The old request disappeared 218 ms after its replacement started. The release wait now starts after the outgoing player releases its transport and lasts 2.5 seconds. The guide owns that timer so turning off preview and returning quickly cannot cancel it. This wait applies only when reusing a released split slot. The initial add and ordinary playback keep their existing start behavior.

On the corrected signed release probe, four consecutive replacements alternating left and right produced six media opens in total, with a peak of two. Each outgoing stream closed before the next account check. Android showed one active audio track after each change. Home left zero audio tracks and zero media requests. A separate expansion check successfully rewound 15 seconds locally on the promoted channel without reopening it. These checks used synthetic 1080p30 AC-3 5.1 and 720p60 AAC stereo feeds, with no provider streams. Real-provider accounting, listening and lip sync checks remain for qualification.

**Provider check, December 16, 2026.** On the bedroom SHIELD, a signed MV3 IPTV test build with temporary counters played MS NOW alongside ABC East. Both pictures advanced. Moving the speaker between pictures left one Android audio track started at each check. Replacing ABC East with ABC West released the outgoing player 5.68 seconds before creating its replacement. Holding OK on ABC West released MS NOW and kept ABC West in full screen without creating another player. Back returned to the guide on ABC West. Leaving Live TV released the final player and left zero active audio tracks. The uninstrumented signed test APK was restored and verified.

Both successful add checks reported a maximum of three but zero active streams even with MS NOW playing. The separate background checks timed out, including the check after exit. Keep counting local reservations even when the provider undercounts. This run used at most two bedroom players. It did not establish provider-side release timing, other-device usage or audible lip sync.

#### MV4. Add layouts and playlists

- Offer two-channel picture-in-picture, one large picture with two smaller ones and a four-channel grid. Qualify each layout independently on the device. Cap the menu by decoder capacity, memory and available subscriptions. Start with local feeds for each new size.
- Add channels from other enabled playlists with separate subscription budgets. Show the source when names overlap. Prevent duplicate subscriptions from bypassing limits. Allow directional navigation between neighboring pictures, layout changes and swapping positions without opening more streams.
- **Exit criteria.** Check mixed resolutions and frame rates, focus after removing a tile and fallback to fewer pictures when the TV cannot sustain the layout. Never test four connections on a three-connection line.

**Implementation, December 16, 2026.** Open **Player tools → Multiview** from full-screen live MPEG-TS playback. In the picker, move Up from the channel list through the tabs to the playlist selector. Left and Right change playlists without tuning. After adding the second channel, press OK for **Add channel**, **Picture in picture** or **Swap positions**. Two pictures can return to side by side. Three place a larger picture on the left and two on the right. Four use a grid. The D-pad moves focus and sound between neighbors. Hold OK to expand. Back keeps the original channel if it is still playing. Removing the original promotes a survivor.

The menu limits additions by hardware decoder count, memory remaining after Timeshift and known subscription limits. Each picture needs at least 24 MiB of the shared playback budget. Existing queues can reduce the available slots. An explicit selection reserves a slot and checks current provider usage before opening media. Count the larger of reported usage and Silora's own streams on that subscription. Missing data permits at most one per subscription unless the viewer verifies a cap. Enabled playlists sharing a host and username, or identical credentials across hosts, share the lowest applicable limit. Unrelated logins cannot be identified as a shared line from the playlist data alone.

**Local bedroom SHIELD checks.** The [MV4 fixture](scripts/multiview/README.md#mv4-layouts-and-mixed-playlists) served synthetic H.264 MPEG-TS channels at 1080p30, 720p60 and 720p30 with AC-3 5.1 and AAC stereo. The debug build switched from side by side to picture-in-picture and swapped the inset without additional media requests. Adding the third and fourth channels reached four requests in four opens. Swapping grid positions kept that count. Removing the original closed only its request. Replacing the new primary closed it before opening its replacement. Disconnecting the selected secondary left both survivors playing with one active Android audio track and a dismissible message.

A duplicate playlist marked both playing channels unavailable. With the simulated server reporting a two-connection limit and zero usage, a third selection through the duplicate was refused before opening media. An independent second account with overlapping IDs and names supplied two more channels. The grid identified each playlist. Expanding a channel from the other account kept its stream and returned to its own highlighted guide row with preview still playing. Home left zero requests and no active audio track. These tests used no real IPTV connections. Actual decoder reclamation, long sessions and subjective audio checks remain for MV5.

**Signed release probe.** The mixed-account run opened four media requests in total through side by side, inset, swap, three and grid. Android reported one started audio track. Two SurfaceFlinger samples showed all four layers advancing at approximately 59.94, 30, 30 and 30 fps. The local generator later exited, interrupting all four inputs together. After restarting it, a separate run with one synthetic four-slot account traversed all four pictures with the D-pad. One 30 fps layer measured 27.79 fps in the first sample and 30 in the second. Home from the grid closed all four requests and left zero audio tracks. These are short samples. Measure sustained performance in MV5. The probe and its reverse mapping were removed. The regular signed MV3 IPTV test APK remained installed.

#### MV5. Qualify reliability and recovery

Run MV5A and MV5C before the four endurance sessions. Keep the one-stream default. Use local feeds for fault injection and high stream counts. Verify provider accounting separately with permission and within the line’s available connections.

##### MV5A. Stress, failure recovery and cleanup

**Bedroom SHIELD, December 16, 2026.** Signed release probe at `4af6fa4db`, 1.2.0 (3), using local H.264 MPEG-TS at 1080p30 with AC-3 5.1 and 720p60 or 720p30 with AAC stereo. No provider logins.

- The original channel kept its request through a [stalled second feed](scripts/multiview/README.md#mv5-stalled-playback), HTTP 503 and cancellation during a three-second delay. The stalled request closed after 20.0 seconds with its byte count unchanged. A fresh delayed tune succeeded. Eight rapid replacement commands followed by four paced replacements stayed within two open requests. Dropping the original closed the extra before the original reopened and resumed.
- Switched between side by side and inset, swapped pictures and grew to three and four. Short process memory samples measured 186 MiB PSS with two pictures and 223 MiB with four. After 16 rapid D-pad moves the grid had one started Android audio track. Dropping the selected fourth feed left three requests and one audio track with an error dialog. Sleep closed all three and stopped audio. Wake reopened only the original in full screen.
- After wake, we repeated the same sequence three times. Each time we added a channel, switched sound and pressed Back. The original request stayed open throughout. Home from a fourth pair closed both requests and left zero started audio tracks.
- Temporary tests with synthetic accounts exercised profile change, sign-out and the playlist manager before removal. Each released three idle Media3 players and their transports, canceled a fourth pending check and restored the original buffer budget. These tests used a simulated Android environment without live decoding or changes to saved accounts on the SHIELD.

##### MV5C. Regression, provider and device checks

**Bedroom SHIELD, December 16, 2026.** Same signed local probe as MV5A with Timeshift, adaptive buffering and guide preview enabled.

- Back from a pair kept the original AC-3 feed. Timeshift moved back 15 seconds, Live returned to the current picture, and the original request continued through the guide preview and back to full screen.
- A temporary fixture supplied a fourth channel with 720p and 360p H.264 video at 24 fps, two AAC audio tracks and an archive. Holding OK expanded it without reopening the stream. Adaptive buffering resumed at 0.97×, reset during a track change and resumed again for 42 seconds before the next change. Long-term buffer performance remains for MV5B.
- Changing from English stereo to Spanish mono changed PCM output from two channels to one. Selecting 360p changed the picture and returning to Auto restored 720p. Live TV Search found Coast Travel for `Coast`. Back returned to playback. Neither track selection nor Search opened another media request.
- The first archive attempt used cached listings from the live-only fixture and showed replay unavailable. After clearing only the isolated probe and repeating the promotion with fresh listings, holding Left at Now offered the previous program. Catch-up played, skipped forward 30 seconds and returned to Live. The live player released before the replay player started. The loopback server briefly counted three HTTP handlers during the transition, including a range read at the end of the file. This count includes requests finishing after player release. It does not establish a provider connection count. Home left no open requests or started audio.
- The TV debug build, debug lint and all 1,652 TV unit tests passed. The tests cover low-memory and insufficient decoder limits. A physical lower-memory TV and actual decoder reclamation remain unverified. The Google TV Streamer check was deferred at that point.

**Provider check, December 16, 2026.** A signed IPTV test build from the same revision with temporary counters played ABC West in the guide, then full screen. Adding ABC East brought the bedroom total to two players for about 39 seconds. Both pictures advanced and Android reported one started audio track at each sound-switch check. Back released the extra player. The original returned to guide preview without a new player. Leaving Live TV released it and left zero started audio tracks.

**Still open.** The provider accepted the second stream. Background account requests timed out during playback and after exit. We ran without the reseller panel, so the provider's active count and time to release a slot remain unknown. Keep counting local reservations even when provider data is missing or stale. Check panel counts separately when an observer is available.

The local generator, ADB reverse mapping and probe were removed. The original bedroom IPTV test APK was restored and verified by SHA-256.

**Google TV Streamer, December 18.** The [9D.1 local Multiview run](Silora-IPTV-Milestone-9D.1.md#multiview) on the signed TV candidate covered two, inset, three and four pictures, audio selection, promotion and release. Four hardware decoders remained active. The 60 fps picture varied under load. On a real-time source without an initial burst the first sound selection into a new tile could briefly pause its picture for up to a second. Later selections and sources with an initial burst fared better. Revisit the startup tradeoff with a viewer. These were short checks.

##### MV5B. Endurance runs saved for last

- [ ] Side by side, one hour.
- [ ] Picture in picture, one hour.
- [ ] Three channels, one hour.
- [ ] Four-channel grid, one hour.

For each run record memory over time, temperature, frame drops, lip sync, passthrough, audio handoff, request counts and final cleanup. Short checks in MV5A and MV5C do not count toward these sessions.

### Decisions to revisit after the pilot

Decide separately whether to pursue provider VOD or recording.

## Third-pass plan

**Android phone support.** Keep Silo sign-in and direct provider access. Share the Android implementation in 3A, then add phone setup and touch screens in `androidApp`. Keep the current TV pilot separate from migration builds. The pre-migration TV reference is `backup/iptv-tv` at `a71beab5c`. The [9D pilot](#9d-android-tv-pilot), remaining provider checks and Multiview endurance runs stay open.

| Milestone | Work and verification |
| --- | --- |
| [3A. Shared IPTV logic](#3a-shared-iptv-logic) **Complete** | Shared provider, storage, guide and playback logic in `android-shared`. TV screens and remote handling remain in `androidTvApp`. See [upgrade and regression results](#3a10-ready-for-phone-setup). |
| [3B. Phone setup and Live TV home](#3b-phone-setup-and-live-tv-home) **Complete** | Add opt-in access, playlist management, a playlist picker and a channel group home. Check profile isolation and sign-out. |
| [3C. Channel browser and schedule](#3c-channel-browser-and-schedule) **Complete** | Browse channels vertically, then open one channel’s schedule. Preserve the selected group, row and scroll position. |
| [3D. Phone player](#3d-phone-player) **Complete** | Put video and the schedule together in portrait and landscape. Add a dedicated full-screen Live TV overlay using Silora controls. Keep a single stream through layout changes. |
| [3E. Catch-up and Timeshift](#3e-catch-up-and-timeshift) **Complete** | Connect restart, the program timeline, optional memory-only rewind, previous and next programs, catch-up and return to Live. Repeat the 9B checks on touch. |
| [3F. Search and channel management](#3f-search-and-channel-management) **Complete** | Find channels and programs, edit Favorites and channel order, and assign listings on phone. Configure display names and past guide days by playlist on phone and TV. |
| [3G. Mobile lifecycle](#3g-mobile-lifecycle) **Complete** | Keep one player through picture-in-picture, handle screen lock and audio interruptions, and verify network recovery and cleanup on exit. |
| [3H. Phone pilot](#3h-phone-pilot) **In progress** | Qualify a signed build on phones, check playback, interruptions and account isolation, then repeat library and TV regressions. Keep the beta review open separately. |

### 3A. Shared IPTV logic

**Scope.** Use `org.siloserver.silo.common.livetv` in `android-shared` for code both Android apps can use. The existing `common.store` helpers still own account-scoped files and cleanup. Keep TV settings, resources, Compose screens, D-pad focus, preview layout and Multiview controls in `androidTvApp`. Let each app supply its own configuration, HTTP identity and lifecycle. Keep IPTV traffic separate from the Silo client. Credentials and viewing history stay local to each device. Leave the phone app's navigation and playback unchanged until 3B.

**How to verify each move.** Move the relevant tests with the implementation. Keep TV integration tests exercising the shared code. Build both apps and check saved TV data, live tuning, replay and release on exit after each step. Use synthetic accounts and local feeds first. Count media requests, allow one at a time by default and check for zero after exit. Explicit Multiview and catch-up preload remain opt-in. Repeat affected SHIELD checks for storage, networking and playback changes. Record which checks ran on hardware. Keep each step independently reversible and stop on a data, privacy or playback regression.

| Step | Move and verify |
| --- | --- |
| [3A.1 Channel identity and saved lineups](#3a1-channel-identity-and-saved-lineups) **Complete** | Share groups, logos, playlist-scoped channel keys, channels, lineup mappings and the `PlaylistCatalog` reader and writer. Read a TV v1 catalog and write identical bytes. Check overlapping stream IDs, provider order, archive days, signed logo exclusion and corrupt or interrupted writes. |
| [3A.2 Programs and replay timing](#3a2-programs-and-replay-timing) **Complete** | Move `GuideProgram`, stable genre IDs, normalization, replay requests, seek limits and program boundaries. Separate timing calculations from the TV banner and cursor. Check overlapping listings, missing metadata, previous/next programs, growing recordings and the live threshold. |
| [3A.3 Guide sources and indexing](#3a3-guide-sources-and-indexing) **Complete** | Share source validation, update policy, XMLTV parsing, the persistent index, title snapshots and query matching. Reopen existing indexes, check source priority, time zones and guide-day limits, and retain the last good guide on failure or cancellation. |
| [3A.4 Xtream provider](#3a4-xtream-provider) **Complete** | Move the client, subscription and connection checks, typed errors, and live and replay requests. Supply the app-specific HTTP client at the boundary. Verify the TV User-Agent, login failures, URL encoding, panel-local archive times, MPEG-TS default, live-only HLS and cancellation. Check that external EPG sources never receive provider credentials. |
| [3A.5 Account and playlist storage](#3a5-account-and-playlist-storage) **Complete** | Move playlist identity, encrypted settings access, profile data and cache coordination. Separate stored schedule entries from the TV guide. Preserve existing keys, password changes, per-playlist transport and update settings. Repeat 9C with overlapping IDs, two accounts, profile changes, sign-out, server removal and late writes. |
| [3A.6 Schedules, refresh and search](#3a6-schedules-refresh-and-search) **Complete** | Move schedule loading, source fallback, refresh coordination and search results behind the TV screen state. Leave lifecycle triggers, labels, focus and voice input in the app. Check cold and warm starts, simultaneous refreshes, offline browsing, search cancellation and playlist filters. |
| [3A.7 Live stream ownership and recovery](#3a7-live-stream-ownership-and-recovery) **Complete** | Share transport, connection accounting, retry and release logic. Keep the TV surface and remote routing in the app. Count opens during tune, rapid changes, interrupted reads, guide/full-screen handoff and exit. Repeat applicable 9A and Multiview cleanup checks. |
| [3A.8 Buffering, tracks and Timeshift](#3a8-buffering-tracks-and-timeshift) **Complete** | Extract buffer policies, adaptive and manual delay accounting, track choices and memory/storage rewind. Let each device supply its decoder, audio route, storage grants and memory budget. Check Smart startup, adaptive off/on, stereo and surround, local seeks, storage failure and return to Live. |
| [3A.9 Catch-up playback](#3a9-catch-up-playback) **Complete** | Share replay windows, extractors, growing source, reconnect, continuation and optional data preload. Repeat 9B on controlled recordings, including timeout, seek, two program boundaries and return to Live. Verify default single-stream release and cancellation of opt-in preload. Keep the proposed duration fallback deferred. |
| [3A.10 Ready for phone setup](#3a10-ready-for-phone-setup) **Complete** | Run both app builds and shared, TV and phone tests. Upgrade a signed TV test installation with existing data, repeat critical 9A–9C checks and check regular library playback. Confirm the phone app still has no IPTV entry point or automatic provider traffic. Record remaining device and provider gaps before starting 3B. |

#### 3A.1 Channel identity and saved lineups

The TV client and Multiview probe now import [shared channel models](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/GuideLineup.kt). A channel keeps its identity when its name or group changes. Two subscriptions can reuse the same stream ID without sharing Favorites or history. The [shared catalog reader and writer](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/PlaylistCatalog.kt) use the existing account and playlist directories. Only the shared module handles the raw catalog bytes.

[PlaylistCatalogTest](android-shared/src/androidUnitTest/kotlin/org/siloserver/silo/common/livetv/PlaylistCatalogTest.kt) opens a synthetic TVC v1 file generated by the TV writer at `a71beab5c`. It removes the file, writes a new one and compares every byte including the checksum. The sample covers provider order, an accented name, archive days, a guide ID without a named stream and exclusion of a signed logo. Keep this reference independent of the current writer.

**December 17 automated checks.** The Android shared module passed 2,641 tests, TV passed 1,706 and phone passed 1,021. Coverage included restoring saved lineups, playlist and profile isolation, tuning requests, replay recovery and stream cleanup. Both debug apps and the separate Multiview probe built. The phone APK contained the shared models and excluded the TV player. Both regular APKs excluded the probe. No physical device or subscription was used. The signed TV upgrade check remains in 3A.10.

#### 3A.2 Programs and replay timing

The [shared program model](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/GuideProgram.kt) keeps schedule times in Unix seconds and playback offsets in milliseconds. [Genre IDs](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/GuideGenre.kt) keep their saved values. [Listing rules](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/ProgramListings.kt) preserve source priority across overlaps. Only matching program starts on the tuned channel supply catch-up metadata.

[Replay requests](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/ReplayRequest.kt) and [seek ranges](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/ProgramSeekRange.kt) share the 60-second live threshold and program boundaries. The seekbar measures manual rewind from the buffered live edge. Archive availability follows wall time. The proposed fallback for unknown media duration remains deferred. TV still owns cursor movement, banner focus, remote controls and Media3 playback.

**December 17 automated checks.** Both debug apps built. The shared module passed 2,665 tests, TV passed 1,689 and phone passed 1,021. A separate comparison against the previous TV build matched all 65,179 sampled results, including missing archive data, gaps between shows, growing recordings and adaptive delay. The simulated growing replay held at most one media request at a time and released the last request on close. The phone APK contained the shared types and excluded the TV player. No physical device or subscription was used.

#### 3A.1 and 3A.2 bedroom SHIELD regression

**December 17, signed ARM64 IPTV test release.** Upgraded in place from APK `a7c8ec2dc453` to `950665039f67` (verified SHA-256 prefixes). The existing test profile retained both enabled playlists, MPEG-TS, update settings, ABC East in Favorites and ABC West in All Channels. Saved titles and the full guide reopened. Genre colors, future program details, a rapid Up/OK selection, preview to full screen and channel changes worked.

- **Live.** Nine completed live starts took 3.00–3.01 seconds with the saved 3-second delay. Down wrapped from the first channel to an unlisted ESPN event feed. It was still tuning when cancelled after 7.6 seconds. ABC East and West both played on return.
- **Controls.** At a rolling average of 18.1 seconds, adaptive buffering switched to 0.97× without enabling Live or Forward. The standalone ADB Media Pause key did not pause playback. OK on the pause control worked. A manual pause plus 15-second rewind showed 22 seconds behind. Memory Timeshift handled rewind, a seekbar jump, 30-second forward and Live on the same stream. Up opened the seekbar, another Up opened details and Back cancelled a moved marker without seeking.
- **Catch-up.** Restart, Previous, Next and return to Live worked. Seeking to 55:55 in the growing news recording took 11.36 seconds. It extended during playback and handed off to *GMA3* in 3.5 seconds with preload off. Both skips worked after the handoff. See the [brief gap in Previous availability](#previous-program-unavailable-just-after-a-show-ends).
- **Release.** All 15 players released, with one active at most and no logged stalls, retries or crashes. The bedroom socket samples showed no overlapping large media transfers. Provider-side session counts were unavailable. More than 15 seconds after exit there was no new media open, active audio or video surface. Restored the original settings and diagnostic levels. The broader upgrade and playback checks remain in 3A.10.

#### 3A.3 Guide sources and indexing

[Guide sources](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/EpgSource.kt) and [update rules](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/PlaylistUpdatePolicy.kt) keep the existing settings format. [XMLTV indexing](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/XmlGuideIndex.kt) handles plain and gzipped input. [Source priority](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/EpgIndex.kt) applies to listings and title search. The TV app still owns network requests, account files, refresh jobs, result ordering and remote input. External guide data cannot authorize catch-up.

[GuideIndexCompatibilityTest](android-shared/src/androidUnitTest/kotlin/org/siloserver/silo/common/livetv/GuideIndexCompatibilityTest.kt) reopens a full v1 guide and startup titles written by the TV code before 3A.3. Keep these samples independent of the shared writer. The tests check stream mappings, dates across midnight, genres, history and title matches. The TV refresh tests also check immediate retry after cancellation.

**December 17 automated checks.** Both debug apps built and the separate Multiview probe compiled. The shared module passed 2,678 tests, TV passed 1,680 and phone passed 1,021. Shared debug lint reported no new errors. Both APKs contained the shared guide types without duplicate TV versions. The TV player remained absent from the phone APK.

**Bedroom SHIELD.** An isolated test app saved three guide indexes and startup titles for 32 simulated channels before the move. After an in-place upgrade with the feeds offline, the new build restored all four files with matching SHA-256 prefixes. Changing source order changed the visible listings without downloading XMLTV. All four files survived malformed feeds, cancellation during two delayed requests and an offline restart. When one feed failed, the other two updated independently. The external feeds received no provider credentials.

Local MPEG-TS video played in the preview, full screen and a previous program. The server counted two live requests and one catch-up request, at most one active and zero after exit. The temporary app was removed. The installed signed IPTV test APK was unchanged. No provider subscription was used for 3A.3.

#### 3A.4 Xtream provider

The [shared Xtream client](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/XtreamProvider.kt) accepts a dedicated IPTV HTTP client from the app. TV supplies its versioned User-Agent. Subscription status, connection limits, sanitized errors, URL construction, channel and schedule parsing and cancellation moved together. Replay keeps the original panel-local time and TS endpoint even when HLS is selected for live channels.

**Verification.** Both debug apps built and 245 focused tests passed. [XtreamProviderTest](android-shared/src/androidUnitTest/kotlin/org/siloserver/silo/common/livetv/XtreamProviderTest.kt) and [ExternalGuideRequestTest](android-shared/src/androidUnitTest/kotlin/org/siloserver/silo/common/livetv/ExternalGuideRequestTest.kt) cover account checks, encoding, cancellation and credential separation. On the bedroom SHIELD an isolated app loaded three guide sources, reopened saved listings and played local MPEG-TS and catch-up. The server saw `Silora TV/1.2.0` and counted at most one media request at a time, with none left open after exit.

#### 3A.5 Account and playlist storage

[LivePlaylist](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/LivePlaylist.kt) keeps the original endpoint and username key across password rotation. [LiveTvStore](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/LiveTvStore.kt) checks the current Silo account and profile under the identity transition lock. Use `LiveTvStore.open` with the app’s encrypted preferences and storage directory when opening a session. Playlists, sources, update policy and transport stay account scoped. Favorites, history and guide position remain profile scoped. [ScheduleEntry](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/ScheduleEntry.kt) separates persisted schedule rows from the TV screen.

**Verification.** Both debug apps built. All 293 focused tests passed, including the [9C account scenarios](Silora-IPTV-Milestone-9C.md#automated-account-and-playback-checks), overlapping IDs, sign-out, server removal and rejected late writes. The isolated bedroom SHIELD installation reopened the three saved guides from 3A.4 on another profile. Purging a disposable account left zero files there and preserved the other account’s four original guide and startup file hashes. Local live and catch-up playback stayed within one media request and released on exit.

#### 3A.6 Schedules, refresh and search

[GuideSchedules](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/GuideSchedules.kt) and [PlaylistGuide](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/PlaylistGuide.kt) keep each playlist's channel IDs, assignments, cached rows and archive permissions together. [PlaylistRefreshes](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/PlaylistRefreshes.kt) coordinates automatic and manual updates. [LiveSearch](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/LiveSearch.kt) ranks results and verifies matches against the tuned channel. The app supplies the lifecycle owner, visit triggers and provider. TV still owns navigation, labels, voice input and the visible channel limit.

**Verification.** Both debug apps built and all 247 focused tests passed. [LiveSearchTest](android-shared/src/androidUnitTest/kotlin/org/siloserver/silo/common/livetv/LiveSearchTest.kt) checks cancellation between channel reads, a replacement query and playlist filtering. On the bedroom SHIELD, the local provider returned HTTP 503 for all six schedule requests. The app still restored the three guide files and found *Polar Meridian* across the 32-channel catalog without opening video. After the server came back, live and replay worked. All four media requests closed, with one at most.

#### 3A.7 Live stream ownership and recovery

[LiveTune](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/LiveTune.kt) owns the pending open, transport and retry job for one primary stream. [LiveMultiview](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/LiveMultiview.kt) keeps its connection reservations through recovery and drains an old tile before another tune. [ChannelTransport](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/ChannelTransport.kt) and [LiveHls](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/LiveHls.kt) keep provider addresses out of Media3's public media item. The TV app still owns the decoder, surfaces and D-pad actions.

**Verification.** Both apps built and 249 focused tests passed. On the bedroom SHIELD the local server dropped a live transfer after seven seconds. The player drained its buffer, waited 500 ms and resumed. Preview to full screen reused that connection. Four quick changes through channels 32, 31, 32 and 1 closed each previous request. The server counted six live and three archive requests, nine closes, one active at most and zero rejected overlaps. Multiview accounting and cancellation ran in automated tests only.

#### 3A.8 Buffering, tracks and Timeshift

[LivePlaybackOptions](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/LivePlaybackOptions.kt) keeps the saved values for Smart and fixed delays distinct. [LiveLoadControl](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/LiveLoadControl.kt) and [AdaptiveLiveBuffer](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/AdaptiveLiveBuffer.kt) use the app's memory and audio capabilities. [LivePlaybackDelay](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/LivePlaybackDelay.kt) separates manual rewind from automatic delay. [LiveAudioTrackSelector](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/LiveAudioTrackSelector.kt) and [LiveTracks](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/LiveTracks.kt) choose supported tracks and apply overrides. The memory and storage Timeshift engines are shared. TV retains the storage picker, track labels, remote controls and device budget.

**Verification.** Both debug apps built and 259 focused tests passed, including [RewindStorageTest](android-shared/src/androidUnitTest/kotlin/org/siloserver/silo/common/livetv/RewindStorageTest.kt) for rotation, slow or missing media and write failures. The bedroom SHIELD used a local two-track stream. It selected AAC stereo by default and DD 5.1 when requested. Both Smart starts took 4.01 seconds. After 30 samples averaging 3.82 seconds, adaptive speed changed to 0.97×. Live and Forward stayed disabled until a manual pause. The 15-second memory seek and Live reused the stream. Catch-up also played. Five requests closed with a peak of one. Physical folder and drive tests were outside this run.

#### 3A.9 Catch-up playback

[ReplaySession](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/ReplaySession.kt) keeps one recording on its original program clock through seeks, network retries and manual reconnect. [ReplayPlayback](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/ReplayPlayback.kt) handles panel-local offsets and [GrowingReplaySource](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/GrowingReplaySource.kt) extends a recording still on air. [ReplayPreload](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/ReplayPreload.kt) stays opt-in. TV applies the session events to its player controls and owns the screen lifecycle. The proposed unknown-duration fallback remains deferred.

**Verification.** Both debug apps built and all 261 focused tests passed. The bedroom SHIELD played two consecutive ten-second recordings and continued into a growing archive with preloading off. A 15-second seek and return to Live worked. The local server counted 16 opens and closes with one request at a time. A separate forced timeout recovered automatically, displayed the first frame after 10.46 seconds and advanced to the next show. [ReplayWindowTest](android-shared/src/androidUnitTest/kotlin/org/siloserver/silo/common/livetv/ReplayWindowTest.kt) covers pause and cancellation at a boundary. TV tests cover a rejected preload and manual reconnect. A separate 60-second recording initially reported 29.9 seconds, corrected to 60 and handed off at the full minute. None of the three runs overlapped requests or left media open.

#### 3A.10 Ready for phone setup

The shared Android implementation is ready for 3B. A review of phone sources and merged manifests found no Live TV entry point, startup refresh or provider client initialization. Both debug APKs contained all 27 sampled shared types. Only TV contained the TV player, and only the separate Multiview build contained its probe. Recheck network traffic on a physical phone when adding setup.

**Checks.** Both debug apps and the isolated Multiview probe built. The full debug suite passed all 8,072 tests across six modules, including 2,832 Android shared, 1,533 TV and 1,021 phone tests. Both supply-chain checks passed. Debug and release-vital lint passed with existing baselines and outstanding warnings. The initial lint run flagged the Media3 receiver on the callback in [ReplaySession](android-shared/src/androidMain/kotlin/org/siloserver/silo/common/livetv/ReplaySession.kt). The TV host now calls its existing preloader from a callback that receives the program, timestamp and byte limit. The change preserves the original preloader and cancellation rules.

**Bedroom SHIELD.** Installed the signed ARM64 IPTV test release over the 3A.2 build without clearing data. The APK SHA-256 prefixes were `950665039f67` before and `78241e5bec01` for the first upgrade. The first profile retained ABC West, cached guide data and the three-second playback delay. ABC East was in that profile’s Favorites only. The second profile used the existing provider login and had empty Favorites on the same playlist. Switching profiles stopped playback, and both starting groups were restored. A regular library episode resumed, paused, rewound ten seconds and resumed with audio before returning to Home.

Preview to full screen kept one request. Channel changes between ABC West and ABC East, restart of a still-airing program, forward 30 seconds, back 15 seconds, Previous, Next and Live all worked with preloading off. Playback resumed in 138 ms after the forward skip and 116 ms after the backward skip.

**Final build.** With the callback change, the isolated local fixture preloaded a second show and handed off to its first frame in 125 ms. Exiting cancelled the following preload. The server saw one active request at most, no rejected overlaps and zero after exit. The signed release `762de4be0c63` then upgraded in place. The installed SHA-256 matched the local APK. Holding Left in the guide selected the previous ABC West listing. *Tamron Hall* started in 2.85 seconds. A seek to 5:49 used the provider's 5:00 window and took 9.91 seconds to resume. Pause, resume, Live and the guide exit prompt worked. All three traced players released, with a peak of one, no retries, stalls or preloads and no new media opens, audio or video surface more than 15 seconds after exit. Restored the diagnostic levels and screen saver.

**Limits.** SHIELD socket samples showed no overlapping large transfers. Provider session counts were unavailable. Multi-account sign-out and server removal used synthetic accounts in automation. A physical phone, removable storage, HLS provider sessions and simultaneous streams were outside this run. Keep 9D, extended Multiview testing and the proposed catch-up duration fallback separate.

### Phone design direction

Use the Televizo references for the browsing flow. Keep Silora’s typography, icons, profile theme and shared Media3 playback. The four screens are **Live TV home → channel browser → channel player with schedule → full-screen player**. Portrait and landscape are two layouts of the same channel player. Use a vertical schedule for one channel at a time on phones. Leave the TV grid and D-pad behavior unchanged.

### 3B. Phone setup and Live TV home

- [x] Add an opt-in Live TV entry to phone navigation. Require a signed-in Silo account. Guide first-time users through adding a playlist, with a path back to playlist management for edits, refreshes and guide sources. Keep credentials encrypted on the device and verify cleanup on sign-out.
- [x] Show the playlist name and an **All Playlists** option, with Search and Live TV Settings in the header. Keep this area limited to channels. Leave movies and series in Silora’s existing libraries.
- [x] Put **All Channels**, **Recently Watched** and **Favorites** above the provider’s groups. Show channel counts and distinguish combined Favorites from one playlist’s Favorites. Preserve group order. Remember the last selected group and scroll position for each profile and playlist selection.
- [x] Check setup with no playlists, one playlist and multiple playlists with overlapping channel IDs. Verify that profiles share playlists within an account and keep separate Favorites, history and browsing positions.

**Verified on the phone emulator.** With Live TV off there was no provider traffic. Enabled it on a dedicated test account, added two local Xtream fixtures with overlapping stream IDs, refreshed their data and edited the source order. The combined view showed 288 channels. Disabling, reordering and enabling playlists preserved identity. Two profiles shared the lineup and kept different Favorites and browsing positions. Returning to the first profile restored both Favorites with the same stream ID and the original list position. Signing out removed all seven lineup files. Signing in again opened first-run setup. See 3D for the Recently Watched playback check.

### 3C. Channel browser and schedule

- [x] Use a vertically scrolling channel list. Show the logo, optional group-relative number, channel name, current program in the theme accent, a thin elapsed bar and a catch-up indicator where available. Enable genre tinting per playlist under **EPG sources**. Keep channels without listings playable and omit misleading progress. Hold a row for Favorites and channel management actions.
- [x] Selecting a channel opens the channel player. **Live** starts at Now and lists upcoming programs. **Catch-up** lists available past programs by date. Show titles, local airtimes and durations. Open details for future listings without retuning. Keep a way back to Now. Browsing either list leaves playback alone.
- [x] Test long names, missing logos and guide data, unavailable catch-up, large groups and the transition between shows. Back from the player restores the same channel and scroll position. Back from the channel list restores its group.

**Verified with local listings.** On the phone emulator, a one-minute listing advanced to the next show without interaction. Checked artwork fallback, missing listings, long titles, no catch-up, program details, date headings, Back to Now, two rotations with a scrolled Catch-up tab, and holding a channel for Favorites and playlist details. Searching for channel 15 kept its number. Back restored the filter, group and position. On the tablet emulator a 3,200-channel group restored its row after repeated flings and opening a schedule. Search reached channel 3,198. These checks opened zero media requests. See 3D for live playback and 3E for archive playback.

### 3D. Phone player

- [x] In portrait, place video above current program information, time remaining, the timeline and controls, then the scrollable schedule. In landscape, keep video and controls on the left with the schedule on the right. Enter full screen explicitly. Rotation alone leaves the schedule open.
- [x] Use only the restart icon for **Start from beginning** in portrait, landscape and full screen. Keep the full action name as the accessibility label.
- [x] Reuse one playback session and switch layouts without retuning. Preserve pause state, selected tracks, live or replay position, schedule tab and scroll position. Check repeated rotations, full-screen entry and exit, and release when leaving playback.
- [x] Build a Live TV overlay using the main Silora phone player’s controls and the TV player’s live information. Use black fades over video with themed controls. Include channel identity, current and next program, available resolution, frame rate and audio format badges, play/pause, and the program timeline. Keep audio, subtitles, Favorites and optional Nerd Statistics within reach. Hide missing format badges.
- [x] Tap video to show or hide controls. Double-tap left to rewind 15 seconds and right to skip the configured forward interval when available. Swipe vertically on the right for volume. Pinch to change video fit. Swipe down in the center or use Back to leave full screen for the channel schedule. Keep large seeks on the visible timeline. Check gesture conflicts with scrolling, system navigation and controls.

**Verified on the phone emulator.** The embedded and full-screen layouts share a Media3 player. The restart action uses just the icon and a screen-reader label. The Live TV overlay reuses Silora’s themed controls, skip icons and track sheets. On local MPEG-TS, paused playback, the selected AAC 5.1 track, the schedule tab and the scrolled list survived rotation and full-screen changes. Checked repeated entry and exit, auto-hide, the right-side volume gesture, center dismissal, pinch to fill and fit, audio selection and Nerd Statistics. A manual pause counter now advances even with the schedule hidden. Channels without listings played without a false timeline.

On a channel with no archive, a 15-second rewind and the configured forward gesture used memory Timeshift. One 347-second connection covered those gestures, track changes and rotations. The server logged a peak of one and zero overlap attempts. All three live requests closed. The first profile had three recent channels after playback, the second had zero. Both retained the same lineup. Device checks used the test account and generated media. The physical phone pilot stays in 3H.

### 3E. Catch-up and Timeshift

**Phone storage policy.** Leave Timeshift off by default. When enabled, keep only a bounded history in memory or use the stream's own HLS window. Never write a rolling video buffer to internal or removable storage on mobile. The folder picker and the 30, 60 and 120 minute storage choices stay on TV. Keep ordinary playback buffering and pause available independently.

- [x] Use the entire current program for the timeline. Mark the live edge and constrain seeking to available time. Prefer local Timeshift, then provider catch-up where supported. Without catch-up, clamp rewind to stored history. Keep automatic buffering delay separate from manual rewind.
- [x] Connect **Start from beginning**, previous and next program controls, **Live** and reconnect. Keep live and catch-up on one active stream by default. Preserve the program clock across remote seeks and retries.
- [x] Repeat 9B on touch with completed and still-airing recordings, two consecutive program transitions, pause, timeout recovery, return to Live and exit. Check that rotation and full-screen changes during a seek do not start another stream.

**Verified with generated broadcasts.** On the phone emulator, a 15-second rewind and return to Live used the same memory Timeshift connection. On a channel without an archive, rewind stopped at the retained history. A seek beyond memory used the tuned channel’s archive. Checked restart, previous and next program, Live, disabled controls over a guide gap, HLS live playback switching to a transport stream recording and back, and leaving during a slow tune.

Two short recordings advanced into a third without input. When a one-minute recording reported only 30 seconds, a paused skip from 00:58 continued at 00:13 of the following show. A growing recording played past its first 25-second snapshot. A paused remote seek kept its program position through rotation and full screen. A forced timeout recovered automatically. After a sustained outage, Reconnect returned to 29:49 in a completed one-hour show. Keep the proposed unknown-duration fallback separate.

Checked both sizes of the foldable emulator. The tablet reopened a paused recording at 27:36 after rotation, backgrounding and return. On the phone, a simulated provider set its archive flag only after the broadcast ended. The paused show resumed at 19:19, but the cached schedule hid the playing row. The corrected signed build kept the row visible as **Playing**. Selecting it opened details without another media request. Other programs still require an available archive.

**Final checks, December 17.** The signed test APK upgraded in place, preserving the playlist, recent channel, theme and playback settings. The installed SHA-256 matched the build. A second playlist with the same stream ID opened the correct program. Returning to Live and leaving the player released playback. Across the mobile checks all 169 media requests closed, including archive range reads and HLS segments. The local servers saw at most one active transfer and no attempted overlaps.

All 8,073 unit tests, both debug builds, the signed phone release build, lint with the existing baselines and the supply-chain checks passed. The generated streams allowed audio track selection checks but had silent audio. Verification on physical phones, audible output and real provider playback remain for the pilot in 3H.

### 3F. Search and channel management

- [x] Open **Search Live TV** from the phone Live TV home or search within the current channel list. Filter combined results by playlist without changing the home selection. Show **Channels**, **On now**, **Upcoming** and **Catch-up**. Confirm recordings against the tuned channel before offering playback.
- [x] Keep the query, selected tab, playlist filter and list position during playback. Dismiss the keyboard on Search or Back. Return from the player to results, then to the original list. Do not persist search text across sessions.
- [x] Long-press a channel to toggle a Favorite, assign or reset its guide, or manage its playlist. In a channel list, **Manage Favorites** supports batch edits. **Reorder channels** offers arrows and direct position entry. Keep Recently Watched chronological. Confirm unsaved edits on exit.
- [x] Keep Favorites and ordering profile-specific. Keep EPG assignments local to one playlist across profiles. Use the original channel for playback and catch-up, even with another channel’s listings.

**Emulator checks.** Used two local playlists with the same stream IDs. Checked search across both, the playlist filter, keyboard dismissal, playback of a search result and Back navigation. Verified single and batch Favorites edits, both reorder controls, guide assignment and reset, and original-name search with prefixes hidden. Clearing both rules restored provider labels without losing Favorites or order. A one-day history limit removed an older recording from only the selected playlist. Checked both playlist controls in the TV app with D-pad input. Physical device and real-provider coverage remains in 3H.

### 3G. Mobile lifecycle

**Playback.** When the viewer leaves Silora with live or catch-up video playing, use the existing picture-in-picture setting and Android permission. Show only the video. Expanding restores the embedded or full-screen view without retuning. Paused, buffering and unavailable streams do not trigger automatic entry. Back leaves full screen first and then closes the channel.

**Interruptions.** Release the stream, audio and pending retries when the player stops, closes or the screen turns off. Resume only when visible and unlocked. Restore the catch-up position if still available. Live returns to the live edge because leaving releases the phone's memory history. Respect manual pause through reconnects and restoration. Let Media3 handle audio focus. Temporary focus loss can resume on regain unless the viewer paused. Permanent loss leaves playback paused.

**December 17 verification.** A Pixel 7 emulator ran the phone player in an isolated test activity with synthetic MPEG-TS live and catch-up streams. Entering and expanding PiP kept the same media request in both layouts. Pausing, disabling the setting or denying Android permission prevented automatic entry. Closing PiP, Back and screen off stopped the audio track and released the request. Checked wake with the player visible and in PiP, temporary and permanent focus loss, a 20-second read timeout, manual reconnect while paused and leaving during a retry.

**Network handoff.** Wi-Fi to emulated mobile data and back recovered on both live and catch-up. OkHttp logged the failed read ending before the next request began. The local server briefly counted two sockets until the old network timed out. All 12 live and 28 catch-up requests closed, including range probes. During 3H repeat on a physical phone with a secure lock, audible interruptions and real mobile data, and check how long a provider counts a stale socket. No provider connection was used in these emulator checks.

All 8,074 unit tests, both debug builds, debug and release vital lint with existing baselines, and supply-chain checks passed.

### EPG history (TV and phone, 3F)

- [x] **Past days to keep** is independent of **Guide days ahead**. **Automatic** keeps the provider schedule and uses the playlist’s longest catch-up window for XMLTV as before. Choose 1, 3, 7 or 14 days to limit history by program start time. Preserve a show still on air. Retaining listings never extends a channel’s archive rights.

### Channel name editor (TV and phone, 3F)

- [x] In playlist details, **Channel name editor** accepts separate semicolon-delimited lists of prefixes and suffixes to hide. Use the longest case-sensitive match at each end and keep the original label if the result would be blank. Leave both empty by default. Match only at the corresponding end of the name, preserve spaces in each rule and ignore empty entries. For example, `US ;` displays `US MS NOW` as `MS NOW` and leaves `USA Network` intact.
- [x] Apply the display name consistently in the guide, Favorites, Search, Recents and player. Keep the original name searchable and preserve provider data, channel IDs, favorites and EPG assignments. Clearing the rules restores the original labels.

### 3H. Phone pilot

**3H.1–3H.5 automated and emulator run completed December 18.** [Test results, build hashes and remaining coverage](Silora-IPTV-Milestone-3H.md). The final local phone and TV APKs use `e6c0e1688`. Rechecked late archive availability, unsupported AC-3 playback, secure unlock and profile selection after fixes. The [TV report](Silora-IPTV-Milestone-9D.1.md) records the matching SHIELD regression. Hardware checks below still need a physical phone. Keep 3H.6, the Android TV beta review and the four MV5B runs open.

**How to run the checks**

- Use the same source revision for phone and TV. Record the commit, signed APK names, SHA-256 hashes, device models and Android versions. Verify the test package `org.silora.app.iptvtest` and signing certificate before upgrading. Use the signed app through its normal navigation for end-to-end checks.
- Start with controlled feeds and the dedicated Silo test account. Use **one IPTV connection at a time** across the test devices. Count TV preview as playback. Leave Multiview and catch-up preloading off. Confirm the previous stream has closed before moving to another device. Keep guide and artwork downloads separate from video counts.
- Record each result as **Passed**, **Failed** or **Pending**, with the build, steps, expected and actual behavior, and evidence. Distinguish emulator, physical device and provider results. If a device or service is unavailable, leave that check pending and continue independent work. Keep credentials, provider URLs and personal account details out of reports and screenshots.

#### 3H.1 Device compatibility and upgrades

- [x] Test a fresh install and an in-place upgrade from the previous signed test build. Use a disposable device or emulator for the fresh install. Verify regular Silora stays installed separately. Confirm the upgrade retains playlists, settings, Favorites and browsing position.
- [x] Cover a compact phone and a larger phone across an older supported Android version and a current one. Repeat layout checks on a tablet and both foldable screens. Record physical phone coverage separately.
- [x] Check the opt-in, first playlist setup, guide refresh, large groups, long labels and missing listings. Rotate with the keyboard open, results scrolled and video full screen. Verify controls remain reachable and Back restores the correct group, query, tab and row.

#### 3H.2 Live TV, catch-up and Timeshift

- [x] Tune from a group, Favorites and Search. Check channel changes, a live program boundary, stereo and surround selection, subtitles, Smart startup and adaptive buffering off and on. Confirm automatic delay alone never activates **Live** or skip forward.
- [x] Repeat the [9B replay checks](Silora-IPTV-Milestone-9B.md) on touch. Start completed and still-airing shows, pause, seek during rotation, use Previous and Next, cross two consecutive boundaries, recover from a timeout and return to Live. Opening a recording from Search should go directly to that recording.
- [x] With Timeshift off and on, verify memory rewind, fallback to an eligible archive and the rewind limit on a channel without catch-up. Check that mobile writes no rolling video buffer to storage.
- [ ] Repeat live and available replay checks on a physical phone with real provider streams and audible audio. Record provider limitations separately. Verify one active stream at most and none after exit.

#### 3H.3 Interruptions and network changes

- [x] Enter and expand PiP from both layouts during live and catch-up playback. Check that the stream stays open without retuning. Repeat while paused and with PiP disabled or denied. Closing PiP or exiting during a retry must stop playback and pending retries.
- [x] On an emulator, check secure unlock while playing and paused, incoming calls, and transient and permanent focus loss.
- [ ] On a physical phone, check secure lock and unlock, an incoming call, another audio app taking focus, and Bluetooth headphones connecting and disconnecting. Listen for stray or doubled audio. Preserve manual pause. After screen-off release, resume live at the live edge and catch-up at its saved position when available.
- [x] Switch Wi-Fi → emulated LTE → Wi-Fi on both live and catch-up. Compare recovery time, Android socket closure and stale local server requests.
- [ ] Repeat on real cellular data. Check provider session counts where visible, battery use and heat during normal viewing.

#### 3H.4 Account and profile isolation

- [x] Repeat [9C](Silora-IPTV-Milestone-9C.md) with two profiles and two playlists that reuse stream IDs. Verify shared playlists, guide assignments and display rules. Keep Favorites, order, Recents and browsing positions specific to each profile.
- [x] Check playlist filters, original and edited names, independent guide history limits and guide assignment reset. Verify playback and archive rights always belong to the selected channel.
- [x] Use automated accounts for switching accounts on the same server, sign-out and server removal. Check that playback stops, old credentials and cached listings cannot cross accounts, and late refreshes cannot restore removed data.

#### 3H.5 Regular Silora and TV regression

- [x] Run the full debug unit suite, both app builds, debug and release-vital lint and the supply-chain checks. Record failures and rerun affected checks after fixes.
- [x] On phone and the bedroom SHIELD, leave Live TV, resume a library movie and episode, pause, seek and check audio. Check library PiP on phone. Return to Live TV and verify only one player opens.
- [x] Upgrade the bedroom SHIELD in place. Repeat guide navigation, preview to full screen, channel changes, search, Favorites, catch-up, reconnect and exit. Check the shared channel name editor and past-days setting against phone behavior. Restore temporary test settings and verify stream cleanup.
- [x] Summarize failures, fixes, retests and remaining physical-device or provider checks for 3H.6. Keep the pilot open until the feedback review.

#### 3H.6 Beta feedback and release decision

**Open.** After Matt and the phone testers have used the candidate normally, collect their build, device, Android version, network type and reproduction steps. Compare reports with 3H.1–3H.5, investigate reproducible issues and retest fixes on the affected devices. Record remaining gaps and the decision to widen testing, issue another candidate or hold.
