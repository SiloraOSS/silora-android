# Milestone 3 · Android TV program guide

Members should be able to pick up the TV remote, see what’s on now or coming up, tune a channel, and reopen the guide on the tuned channel. Sparkle TV is the reference for the guide experience.

# In scope

- Opening Favorites, All Channels or a provider channel group takes members straight into the guide for those channels.

- Show what is on now and every upcoming listing the provider supplies for each channel. Members can browse across midnight and into later days wherever listings are available.

- Left and Right browse programs by time. Up and Down change channels while keeping the time the member was browsing. For example, moving down through a 7:00–9:30 movie while browsing 8:00 keeps focus at 8:00 on the next channel.

- Press Left on the current program to open the channel group sidebar. Up and Down move through Favorites, All Channels, and provider groups. Right or Back closes the sidebar and restores the highlighted listing. OK opens the selected category at the current time. Browsing categories keeps the tuned channel in the preview.

- Left and Right continue across midnight, one program at a time. The Now action brings the guide back to the current time on the channel being browsed. Date selection is outside Milestone 3.

- Tune directly from the guide. Back from live playback focuses Now on the channel playing. Catch-up opened from history returns to the original guide time.

- Pressing OK on an upcoming program opens its details. The member can choose Watch channel live to tune to what is airing on that channel now.

- Verify the available schedule range, displayed dates and times, and scrolling across channels and days with the provider’s real lineup. The December 12 results below record the observed coverage.

# Implementation and acceptance checks

Repeat these checks in a signed TV release build with the dedicated Silo test profile when the guide or its provider changes. The December 12 results below describe the earlier controls. See [the updated controls and roadmap](Silora-Live-TV-Plan.md) for Milestones 4 and 5.

## 1. Match the real schedule to the lineup

Extend the TV’s existing Xtream provider client to read program titles, start and end times, and available details. First compare the provider’s schedule sources and choose one that exposes its full upcoming listings. Use provider identifiers to match channels, including saved favorites. Keep provider credentials and request URLs out of diagnostics.

**SHIELD check.** Compare a few named channels with a trusted listing for the same feed. Check the current show, the following show and one that crosses local midnight. Record the TV time zone and the last listing actually supplied. A consistent time offset or a show on the wrong channel needs resolving before grid testing.

## 2. Open Favorites and groups in the guide

Use the existing profile favorites and group lineup as the rows of the grid. Start at the current time. Align programs to a shared time axis and show their dates as the guide crosses midnight. Load the visible rows and times first so a large group can open promptly. Keep favorite controls reachable with the remote. Keep a channel visible and tunable when its schedule is missing.

**SHIELD check.** Open Favorites and a large provider group. Compare channel membership with the saved lineup, add or remove a favorite, and check that the grid remains usable while listings load. Include a channel without listings if the provider has one.

## 3. Move through channels and time

Keep the browsing time separate from the start of the highlighted program. Left and Right select adjacent programs, Up and Down retain the browsing time, and Now returns to the current time on the same channel. Keep focus visible as rows and columns scroll.

**SHIELD check.** Move down through a long movie into a row of short programs. Verify the selected program covers the original time. Hold the arrows through a large group, cross midnight, browse to the last supplied listing and use Now. Check for lost focus, skipped channels and unexpected jumps.

## 4. Tune and return to the guide

Use the existing live player. On a current listing, OK tunes the preview. OK on the previewed channel expands it. Hold OK on the grid for the selected channel’s favorite action or Jump to Now. OK on a future listing shows its details and offers Watch channel live. Browsing leaves the tuned stream alone. Reopening the grid after full-screen live playback focuses the tuned channel at Now. Returning from a replay opened in history keeps the original guide time until the viewer taps Back again. See the [guide navigation rules](Silora-Live-TV-Plan.md#pinned-and-free-scroll-navigation).

**SHIELD check.** From a future listing, open details, choose Watch channel live, use a channel key in playback, dismiss the banner and press Back. Verify that the current listing for the newly tuned channel is visible and focused. Repeat from a current listing and check that dismissing details returns to the same cell.

## 5. Verify the milestone on the real lineup

Run the complete flow in the existing one-connection setup. Record the build, displayed time zone, observed schedule coverage and any channel-specific gaps. Update the milestone record and both `tv-iptv` fork references after verification.

**SHIELD check.** Open Favorites after a cold start, browse to a later day if supplied, tune, and verify that Back returns to Now. With preview enabled, verify that moving focus leaves the tuned stream playing, that switching between preview and full screen reuses the connection, and that another client can use it after leaving Live TV. Record the results separately from the earlier Milestone 1 and 2 tests.

# December 12, 2026 qualification

The SHIELD used its local time zone, `America/Los_Angeles`, and the side-by-side arm64 debug app, `org.silora.app.iptvtest`. The guide uses the provider stream ID for both groups and saved favorites. It loads the per-channel schedule for visible rows and joins XMLTV programs through the lineup’s `epg_channel_id`. The TV keeps the full XMLTV text in a temporary session file and reads the selected channels on demand. It releases the file when the viewer leaves Live TV.

| Feed | Last XMLTV program on Monday, December 14 | End in Pacific time |
| --- | --- | --- |
| ABC East (WABC) | Jeopardy! | 4:30 PM |
| ABC West (KABC) | Eyewitness News 4PM | 5:00 PM |
| CBS East (WCBS) | Inside Edition | 4:30 PM |
| CBS West (KCBS) | CBS LA at 4pm | 5:00 PM |
| FOX East (WNYW) | Extra | 4:30 PM |
| FOX West (KTTV) | FOX Local Los Angeles | 5:00 PM |

On these six feeds the short endpoint returned four programs per channel. The longer per-channel endpoint ended Monday between 10:30 and 11:00 AM Pacific. During the evening check XMLTV supplied seven to ten additional programs per channel. Coverage varies by feed and refresh.

On ABC East the guide showed the Heisman Trophy presentation at 4:00 PM Pacific, NBA Tip-Off at 5:00 and Knicks–Heat at 5:30. Those match the New York feed after conversion from Eastern time. CBS West showed Rams 360 at 11:35 PM Saturday through 12:05 AM Sunday. [WABC schedule](https://tv-guide.org/regions/us/channels/wabc-abc-7-new-york) · [ABC Eastern listings](https://www.tvpassport.com/tv-listings/stations/abc-eastern/38235/2026-12-12) · [KCBS listings](https://www.tvpassport.com/tv-listings/stations/cbs-kcbs-los-angeles-ca/2172)

## SHIELD results before the preview

Milestone 3 passed on the dedicated test profile.

- The installed arm64 debug APK had SHA-256 `2d603461f6cbf1c6bd2ad2d9da3e2f0bab5015035967f79cd78d48b2608d8b2f`. The standard debug build and the side-by-side test build each passed 13 IPTV tests.
- After a cold start, Favorites opened with the two saved ABC feeds. On ABC East, the remote reached Sunday’s *Good Morning America* at 5:00 AM. Back from details restored the same cell. Choosing **Watch channel live**, switching channels in the player and pressing Back restored the original channel, time, rows and columns. OK on the current listing also tuned directly and Back returned to the guide.
- Repeated Right presses stopped on Monday’s 4:00 PM *Jeopardy!* in Favorites. Holding OK and choosing **Now** returned to Saturday’s live basketball on ABC East.
- A second client received MPEG-TS video on the one-connection trial while the TV browsed and after it closed playback. The trial reported zero active streams on both checks.
- All 232 ordered channel IDs and names in the TV’s saved US Entertainment group matched the provider lineup. The **Now** and favorite controls stayed on FOX East. A held Down arrow and ten more Down presses landed on the expected channel. From a scrolled row, tuning and switching in playback returned to the same Adult Swim East listing and viewport.
- At 7:00 PM, moving Down from AMC East selected *Elf* on AMC West, which had started at 6:00 PM. Moving Down again selected *Mad Men* on AMC Stories, which had started at 6:36 PM. The cursor stayed at 7:00 PM through both moves.
- Rapid Down presses from row 23 to row 206 preserved the 7:00 PM cursor. US This Old House Makers had no guide identifier or program listings. Its row showed **No listing**, OK played video, and Back returned to that row.

# Guide refinements

The preview opens on the first focused row. Moving focus to another channel or opening a different group leaves the tuned channel playing. In Milestone 3, choosing a current program or **Watch channel live** opened full screen immediately. Back from live playback focuses Now on the tuned channel and shows it in the corner. The same player renders both sizes. Leaving Live TV or sending the app to the background releases playback.

The focus outline glides and changes width across programs. The time ruler scrolls with the grid. A lighter fill extends through past cells and through the elapsed portion of the current cell. Xtream `stream_icon` artwork sits beside the channel name in a fixed-width space. Groups and Favorites share the account’s lineup artwork by stream ID. Signed image URLs stay in memory.

## December 12 SHIELD verification

- Reopening Favorites after watching CBS East started ABC East. Its video continued while focus moved to ABC West, into a future listing, and across groups. Back from full screen restored the highlighted program and time. Returning to the guide and opening the same channel again reused the player.
- Leaving Live TV released the player, and a second client then received MPEG-TS video on the single-connection trial. Pressing Home from the guide also released the player.
- A 60 fps remote-navigation recording showed the outline moving through intermediate positions on Right and Left. On ALLBLK Gems, the guide shaded the entire listing before 6:10 PM and just the elapsed portion of the 6:10–6:45 PM listing. The channel logos appeared beside the names. All 232 cached logo URLs in US Entertainment matched the provider lineup.
- Both TV debug build variants passed all 15 targeted IPTV tests.

## Fullscreen Now Playing banner

Tuning in full screen shows the channel logo and name, current and upcoming listings, scheduled airtime, and minutes remaining. The progress bar tracks the live broadcast schedule. The banner fades after five seconds of uninterrupted playback. Any direction or OK brings focus to Play/Pause. Left and Right move between controls and OK activates the focused one. Only dedicated channel keys switch channels. Back hides the banner first. With the banner hidden, Back returns to the guide. Milestone 6 keeps unavailable controls visible and dimmed. See the [current playback controls](Silora-Live-TV-Plan.md#6-full-screen-playback-controls). The video format supplies the resolution and frame rate. When the stream omits the frame rate, a stable estimate from frame timestamps appears with an ≈ prefix.

On the .173 SHIELD, ABC East showed the Knicks–Heat game with *Inside the NBA* up next, 1280×720 resolution, and approximately 60 fps. Pause stopped video frames and Play resumed them. After switching to ABC West, Back restored the same ABC East guide cell and browsing time while ABC West continued in the preview. CA-FR AFRICA had no listing. The banner showed “No program information,” 896×504 and approximately 25 fps, and omitted the airtime bar.

Milestone 7C adds **Settings → Live TV → Program Guide → Show channel preview**. Preview defaults on. When it is off, selecting a live channel opens full screen directly. Returning to the guide releases the player.

# Follow-ups

- [Milestone 7H](Silora-Live-TV-Plan.md#7h-multiple-playlists-in-the-guide) added expandable playlist names above each provider’s groups.
- The [second-pass plan](Silora-Live-TV-Plan.md#second-pass-plan) tracks genre colors and other guide improvements.
