# House Tuner sources in Silora Live TV

Project brief for Matt and Kyle. Nothing here is built yet. The plan and the decisions marked
**Decided** were agreed by Kyle and Matt on December 16.

## Outcome

A Silora TV can add a [House Tuner](https://github.com/kyle95wm/house-tuner) server as a Live TV
source next to Xtream Codes playlists. The viewer picks the server, pairs once, and the same guide,
preview, full-screen player, search and catch-up work on its channels. House Tuner keeps the
provider logins, stream limits, guide and favourites; Silora plays what the server hands out.

No House Tuner server changes are needed. Its TV API is HTTPS + JSON with a bearer token, has no
version gate, and checks the app's package only for app updates (a foreign package gets no update
offers, which is what Silora wants).

## How it differs from Xtream

| | Xtream playlist (today) | House Tuner source |
|---|---|---|
| Sign-in | Address, username, password per Silo account | Pairing code approved on the House Tuner dashboard; no password on the TV |
| Trust | Normal TLS or plain HTTP | Self-signed certificate, pinned at setup and confirmed with a check code |
| Channels and groups | `player_api.php` per group, cached | One `GET /api/v1/lineup` (providers → categories → channels), refreshed when `/lineup/version` changes |
| Guide | Per-channel short EPG plus full XMLTV download | `/epg/grid` (150 channels × 26 h per call) and `/epg/now-next`; no XMLTV |
| Search | Local XMLTV index plus per-channel history | `/epg/search` on the server |
| Favourites | Local, per Silo profile | On the server, per House Tuner account (see [Favourites](#favourites-and-profiles)) |
| Stream | URL built on the TV | `POST /streams/tune` grants a lease and a URL; heartbeat every 10 s; release on stop |
| Stream limits | One connection, enforced by structure | Server enforces each provider's limit, offers takeovers and falls back to the same channel on another provider |
| Catch-up | Xtream `/timeshift/` URL in panel-local time | `tune` with `catchup_start`/`catchup_end` (epoch seconds); server returns the URL |
| Night Mode | Silora's own | Server flags channels and sends compressor/limiter settings; applied on the TV |
| Guide fixes (Assign EPG) | On the TV, per playlist | On the server ("borrow another provider's guide"); hide on the TV |

## Setup flow

Settings → Live TV → **Playlists** becomes **Sources** (sidebar entry too). **Add source** opens a
**Protocol** choice:

- **Xtream Codes**: today's form (name, address, username, password).
- **House Tuner**:
  1. Silora scans the TV's /24 for servers on port 8787 (`GET /api/v1/hello`, `service ==
     "housetuner"`), lists what it finds, and offers **Enter address** for other networks.
  2. Silora reads the server's certificate and pins it to this source.
  3. Silora registers and shows the **pairing code** and the certificate **check code**, and asks
     the viewer to approve the TV on the House Tuner dashboard after confirming the check code
     matches. It polls `register` every 3 s.
  4. On approval Silora stores the token, loads the lineup and opens the guide.

House Tuner has no QR pairing; the code pair is its pairing method.

## Favourites and profiles

**Decided: one pairing per Silo profile.**

- **Per profile (chosen).** Each Silo profile pairs as its own House Tuner device (own device
  ID, claim secret and token). On the dashboard each pairing is assigned to a House Tuner account,
  so that profile sees and edits that account's favourites on every TV and in the web player.
  Costs: one approval per profile per TV; the dashboard lists one device per profile (Silora sends
  `model` as `<TV model> · <profile name>` so they're easy to tell apart, and the admin names
  them); switching profiles releases the stream first; priority is per pairing.
- **Per TV (not chosen).** One pairing shared by every profile. Simplest, but all profiles share
  one account's favourites.

With per-profile pairing, the source itself (server address, pinned certificate, name, enabled,
order) stays account-level like today's playlists, and each profile's pairing lives under its
profile. Opening a source the current profile hasn't paired shows the pairing screen in place of
its channels.

**Decided: the main list plus groups.**

- The account's main House Tuner **Favourites** list is the source's Favorites view and feeds
  Silora's global Favorites. **Add/Remove from Favorites** in the channel menu calls
  `PUT`/`DELETE /favourites/{main}/channels/{id}`.
- Other House Tuner lists and folders show as groups under the source, above the provider
  categories (as House Tuner's own app does).
- Silora's local channel order and Manage Favorites stay off for House Tuner sources at first;
  order comes from the server (`/move` endpoints can follow later).
- Recents stay local per Silo profile, as today.

## Architecture

The branch has no provider abstraction: `XtreamProvider` is used directly by the store, guide,
refresh, playlist manager, search and player, and `GuideProgram`/`ReplayWindow` carry Xtream's
panel-time strings. The plan introduces one seam and keeps Xtream's behaviour unchanged.

1. **`LiveSource` interface** with `XtreamSource` (wrapping today's `XtreamProvider`) and
   `HouseTunerSource`. It covers groups, channels in a group, the guide lineup, schedules for a set
   of channels over a window, search, and opening a stream session. `TvLiveScreen`'s existing
   `openProvider` parameter becomes `openSource`, keeping the test seam.
2. **Model changes.** `LivePlaylist` gains a kind and a House Tuner record (server URL, pinned
   certificate, name). `ChannelKey(playlist, id)` already fits: House Tuner channel IDs are
   integers. The source key for House Tuner is a hash of the pinned certificate, so a server that
   changes address keeps its key. `GuideProgram.archiveStart` becomes a source-neutral replay
   reference.
3. **`LiveStreamSession`** replaces "build a URL": `open(channel | replay)` returns a URL, the HTTP
   client and headers to use, and a `release()`. Xtream's session is today's URL builder.
   House Tuner's session tunes, runs the heartbeat, and releases the lease (`DELETE`) from the
   player's existing `onPauseOrDispose`, so leaving Live TV, Back, a main tab or a profile switch
   all release it.
4. **Networking.** A per-source OkHttp client that trusts only the pinned certificate (byte-for-byte
   leaf match, hostname check off, as House Tuner's app does) and adds `Authorization`,
   `X-App-Version: Silora TV <version> (<code>)`, `X-App-Package: org.silora.app` and the
   `Silora TV/<version>` User-Agent. Proxied streams play through this client with the bearer
   header; direct streams use the public client with the `user_agent` the server returns.
5. **Guide.** `GuideSchedules` asks the source for windows, not single channels. House Tuner
   batches visible rows into `/epg/grid` calls (≤150 channels, ≤26 h) and skips XMLTV and the title
   snapshot. The existing memory/disk schedule cache and visible-first loading stay.

## Stream handling

| Server reply | Silora behaviour |
|---|---|
| 200, `fallback` set | Play, and show "Playing *channel* from *provider*: *original* is full/not working" |
| 200, `took_over` set | Play, and say which TV was taken over |
| 409 `full` | Dialog listing what's using the provider (`in_use`), with **Take over** where `can_take_over`; re-tune with `takeover_lease_id` |
| 403 `lower_priority` | "*Device* has priority on this provider" |
| 503 `provider_down` / `standby` | Provider or server unavailable message; keep the guide |
| Heartbeat 410 `taken_over` / `stopped` | Stop and show `by` and `message` |
| Heartbeat 410 `expired` / `replaced`, or 404 | Re-tune quietly |
| Any 401 | Mark this profile's pairing lost and show the pairing screen |
| Certificate mismatch | Stop and offer to re-pair; never trust a new certificate silently |

Channel surfing stays one stream: the server frees the TV's previous lease on each tune, and
Silora releases it as well. The preview and full-screen player keep sharing one session.

## Catch-up, start over and pause

- **Catch-up:** a programme can replay when its channel's `catchup_days` covers it and it has
  ended. Tune with `catchup_start`, `catchup_end` and `catchup_title`.
- **Start from beginning:** tune with the current programme's start. **Verify** how the server and
  providers handle an end time in the future, and whether Silora's growing-recording logic is needed
  or the server's `catchup.ts` covers it.
- **Pause and rewind (decided):** use Silora's Instant rewind (in-memory) for both stream modes.
  House Tuner's server-side pause (`/pause` + `/shift` HLS, up to 3 h, proxy mode only) comes
  later.

## Milestones

1. **Source seam, no behaviour change.** Introduce `LiveSource`, move Xtream behind it, rename
   Playlists to Sources. Existing Live TV tests pass, with only their on-screen labels updated.
   `LiveStreamSession` moves to milestone 5: the player builds stream URLs synchronously on
   every open, retry and growing-recording refresh, and a House Tuner lease needs a tune first.
2. **Add and pair a House Tuner source.** Protocol choice, LAN scan and manual address, pinned
   certificate, pairing and check codes, token storage, removal, re-pair after 401 or certificate
   change.
3. **Browse.** Lineup to groups and channels, logos, lineup-version polling while Live TV is open,
   server favourites (read).
4. **Guide and search** through `/epg/grid`, `/epg/now-next` and `/epg/search`.
5. **Play.** Add `LiveStreamSession` and open streams through it. Tune, heartbeat, release, direct and proxied streams, every reply in
   [Stream handling](#stream-handling), takeover dialog, fallback notice.
6. **Catch-up and start over.**
7. **Favourites editing, Night Mode and Send to TV.**
   - Apply the lineup's per-channel `night_mode` flag and settings with Silora's Night Mode audio
     processing.
   - **Send to TV:** while Live TV is open, long-poll `/devices/listen` with the current profile's pairing
     and tune the channel sent from a phone or the web player, taking over its stream.
8. **Qualify on the SHIELD** against a House Tuner server with one Xtream provider in direct mode
   and one in proxy mode: pairing, two profiles with different accounts, surfing, a full provider
   with takeover, fallback, catch-up, revoke, server restart, and Xtream playlists unaffected.
   Qualified on December 16 on a SHIELD against a House Tuner server on the same network: every
   item above passed, along with favourites editing, Night Mode and Send to TV.

Later, if wanted: server-side pause, Sports and a backup server.

Dropped (December 16): server-moved detection. A server that changes address stays unreachable
until its source is removed and added again at the new address, and each profile pairs again.
Give the server a fixed address (a DHCP reservation) to avoid this.

## Data, privacy and sign-out

- Tokens, claim secrets and pinned certificates go in the encrypted, account-scoped Live TV store,
  so account sign-out and server removal erase them with the rest of Live TV's data.
- House Tuner has no API for a TV to unregister, so a removed source or signed-out profile leaves a
  device on the dashboard for the admin to revoke. Say so in the removal confirmation.
- Each profile keeps its device ID and claim secret for a server after unpairing or removing the
  source, until account sign-out. Pairing again registers the same device, so the server can deny a
  revoked one until the admin removes it.
- Keep tokens and proxied stream URLs out of diagnostics and debug logging, as for Xtream logins.

## Tests

Following the repo's guidance, add focused tests only for the high-risk parts: certificate pinning
and check codes, the pairing state machine, lineup mapping (groups, favourites, IDs), and the lease
lifecycle (heartbeat replies, release on dispose, takeover). Fake the server with an OkHttp
interceptor, like `XtreamProviderTest`.

## Docs to update with the work

- `Silora-Live-TV-Plan.md`: the "TV connects directly to the IPTV provider" decision answered
  "Silo Server or Silora?"; reword it so House Tuner sources fit.
- `FORK_DIFFERENCES.md` and `fork-fixes.md`: extend the `tv-iptv` entry (Sources, House Tuner).
- Other clients: N/A. Live TV is a Silora Android TV fork feature.
