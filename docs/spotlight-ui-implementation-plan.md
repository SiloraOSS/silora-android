# Spotlight TV UI implementation plan

Status: first TV implementation reviewed on the bedroom Shield. The signed
build verified the movie detail actions and return focus, and the library
preview followed the focused poster. Entering Continue Watching now reveals
the full Home panel. Up from the second queue card can drop focus, and Right
from Resume can jump back to Favorites. The library menu scrolls away with the grid and returns when it takes focus.

## Goal and scope

Give Silora TV a more focused way to browse: a large selected poster and title
information, a compact Continue Watching queue, and the other Home sections
below. Carry the same visual language into movie and series details and library
browsing. The approved library direction includes a preview panel.

The reference mockups are concept art, not a specification for actual movie
data, branding, focus, or available actions. Use real server data and existing
Silora artwork. This plan is TV-first: do not offer Spotlight in phone Settings
until a phone design is separately agreed and implemented. The shared style
enum currently feeds both selectors, so platform-specific options need explicit
handling. Keep the existing phone styles and layouts intact.

## Behavior and design

- Use a dark blue-black palette, restrained cyan accents, legible text, and a
  single clear focus indicator. Preserve the real Silora wordmark and avatar.
- Keep the existing TV top navigation order, capability-gated entries, library
  switching, profile menu, and search. Mockup navigation labels and invented
  controls do not override existing product behavior.
- On Home, show a portrait poster, title, available metadata and progress for
  the featured item, with a short Continue Watching queue alongside it. Focus
  on a queue item updates the featured poster, text, progress and actions as one
  selection. Keep server-provided Home sections and their configured order
  accessible below; do not invent a recommendation row or hide sections.
- Provide Resume or Play only where the existing playback pathway supports it.
  Select on a queue item opens the correct item or episode detail, preserving
  current Continue Watching behavior. A separately focused Resume/Play action
  starts playback. Retain existing long-press/card actions.
- For movie details, use a large poster, readable title and synopsis, existing
  available actions, a compact information area, and related content below.
  For series, adapt the same composition while retaining season selection,
  episodes, correct episode playback and focus restoration. Preserve all
  existing capabilities and gated actions rather than copying mockup buttons.
- On the full movie library Browse view, retain the real catalog grid and add
  the approved side preview for the currently focused movie. Update preview
  title, artwork and available metadata when focus moves. Keep existing sort,
  filters, alphabet navigation, pagination and library switching. Use the
  existing server-side movie scope; do not introduce series into this view.
  Apply a sensible equivalent to series and mixed libraries where appropriate,
  without changing their contents or supported navigation.
- Use the Spotlight palette for other screens and Up Next, but retain their
  established structure and functionality unless explicitly redesigned here.
  No TV Reading or ebook entry points.

## Implementation sequence

1. Recheck the working tree and current behavior before editing. Add a stable
   Spotlight style ID, localized label, palette and TV selection. Adjust the
   shared style selection plumbing so the TV-only choice is not presented on
   phone. Preserve all existing saved IDs and default/Silo behavior; make
   selection immediate and persistent across launches as today.
2. Extend the existing Home data and selection path to drive the selected
   preview. Start with `TvHomeScreen.kt`, `TvSkylineSectionFeed` and
   `TvMediaRow.kt`; reuse existing resolved sections, item identifiers, actions
   and navigation instead of creating a second data source. Keep selected item
   data synchronized and cancel or ignore stale asynchronous detail/artwork
   responses. Handle missing artwork, empty Continue Watching, loading, error,
   and titles without progress or logo art.
3. Implement the detail composition around existing
   `TvItemDetailScreen.kt` state and actions. Avoid duplicating playback,
   watchlist, favorite, trailer, season, episode or permission logic.
4. Add the library preview to `TvLibraryDetailScreen.kt` using its existing
   ViewModel and focused grid item. Keep the current top-bar section cascade:
   the extra in-page navigation drawn by the mockup is illustrative, not a
   requirement to duplicate the existing controls. Fetch additional preview
   data only if the currently loaded item cannot provide it; limit and cancel
   requests as focus moves, with graceful fallback.
5. Follow existing TV sizing and lazy-list patterns. Ensure selection and focus
   survive returning from details or playback, including after refresh, filter,
   profile change, and item removal. Preserve loading/error and empty states,
   accessible labels, reduced motion and readable contrast.
6. Update both `FORK_DIFFERENCES.md` and
   `.agents/skills/silora-upstream-merge/references/fork-fixes.md` together
   under the existing `ui-style` ID, including actual implementation pointers
   and merge verification guidance.

## Validation and acceptance

- Build `:androidTvApp:assembleDebug`; build `:androidApp:assembleDebug` too
  because the selector and style definitions are shared. Run focused existing
  tests for any changed high-risk selection, focus or shared logic; add tests
  only where they protect critical behavior.
- On the bedroom Shield, review Home, full movie library and movie and series
  detail with real data. Capture and inspect the visible result and D-pad
  motion. Check left/right/up/down, Select, Back, first entry, return from
  detail/playback, progress, the queue, sort/filter/A-Z and pagination. Check
  empty/missing-artwork cases and switching away from and back to the style.
- Verify all existing styles, the unaltered Silo preset, phone selection and TV
  navigation still behave as before. Use the dedicated test profile for
  playback; obtain permission before playing from a personal/default profile.
- The user reviews the actual Shield result and can request refinements before
  considering the style complete. Installation, commit, release and
  publication are separate actions and need their own authorization.

## Other clients

The proposed layout is Android TV-specific; phone/tablet/foldable are not
offered this style in this plan. Apple, Roku and Web are outside this optional
Silora TV presentation; reassess parity if implementation changes shared
product behavior rather than only this platform-specific layout. If a pull
request is later requested, record the applicable other-client outcomes there.
