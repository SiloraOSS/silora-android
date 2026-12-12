# Library Wall TV UI implementation plan

Status: design plan, not implemented. Library Wall and Spotlight are separate
styles; this plan can be completed without implementing Spotlight.

## Goal and scope

Make browsing a large collection the priority: display a dense but readable
wall of posters and a persistent preview of the focused item. The user has
confirmed that the preview panel should be part of the design. Library Wall is
an alternative selectable style, not a replacement for Spotlight or the
existing styles.

This is a TV-first design. Do not offer it in phone Settings until a phone
version is separately agreed and implemented. The shared style enum currently
feeds both selectors, so platform-specific options need explicit handling. Keep
existing phone styles and layouts intact. Generated mockup artwork and sample
metadata are illustrative; use real server data and Silora branding.

## Behavior and design

- Use restrained dark charcoal and green accents, clear spacing, readable text,
  and a single high-contrast focus indicator. Keep the Silora wordmark, saved
  avatar and current TV top navigation order and capability gates.
- Home becomes a denser, clearly labeled browsing wall with multiple visible
  rows and a side preview for the focused item. Preserve the actual server
  sections, their configured order, and their separate identities; do not
  merge everything into an unlabelled grid or replace curated rows with a
  fabricated catalog. Continue Watching needs progress, correct episode
  information, its existing actions, and proper artwork fallbacks.
- On a full library Browse page, make the poster grid the primary area, with a
  narrow persistent preview showing the focused item's artwork, title and
  available metadata. Moving focus updates the panel; Select opens the item
  detail. Keep movie, series and mixed-library scopes correct. Preserve the
  existing sort, filters, A–Z rail, pagination, library switching and actions.
- Use the wall's visual language on movie and series details without reducing
  functionality: a compact poster, information and existing actions, with
  seasons, episodes and related rows where applicable. Keep playback, menus,
  watch state and capability-gated features working. Other screens and Up Next
  receive the palette and focus treatment while retaining their structures.
- Long titles, variable poster shapes, missing metadata and non-movie sections
  must not break layout. Do not expose Reading or ebooks on TV.

## Implementation sequence

1. Recheck the working tree and current app behavior. Add a stable Library
   Wall style ID, localized label, palette and TV selection. Adjust the shared
   selection plumbing so the TV-only choice is not presented on phone. Keep
   existing style IDs and default/Silo behavior; apply and save the selection
   using the existing device-local store.
2. Build a focused-item preview that can consume existing card data and update
   when focus moves. Use normal image loading and available metadata; if extra
   detail is required, cancel or ignore stale requests and limit work during
   rapid D-pad movement. Display a useful fallback for missing artwork or data.
   If Spotlight is already implemented, reuse suitable presentation and focus
   plumbing without coupling either style to the other.
3. Adapt `TvHomeScreen.kt`, `TvSkylineSectionFeed` and `TvMediaRow.kt` to show
   denser, labeled sections while preserving server-resolved section ordering,
   row-specific actions, initial focus, detail navigation and Explore all.
   Use lazy composition and stable keys rather than rendering the whole
   collection at once.
4. Adapt `TvLibraryDetailScreen.kt` Browse to prioritize the poster grid and
   keep its side preview synchronized with focus. Preserve its ViewModel,
   server scope, controls, A–Z rail, loading, errors and incremental loading.
   The top-bar cascade already owns library section selection; do not duplicate
   it merely because the concept picture shows an extra row of tabs.
5. Adapt `TvItemDetailScreen.kt` presentation around the existing state and
   actions, preserving series seasons, episodes and return-focus behavior. Keep
   selection, scroll position and focus stable after Back, playback, filtering,
   refreshed content, profile switching and item removal.
6. Update `FORK_DIFFERENCES.md` and
   `.agents/skills/silora-upstream-merge/references/fork-fixes.md` together
   under `ui-style`, with actual code pointers and merge checks.

## Validation and acceptance

- Build `:androidTvApp:assembleDebug` and `:androidApp:assembleDebug` for
  shared style and selector changes. Run relevant existing tests for changed
  selection, focus and shared logic; add focused tests only for critical
  behavior that needs protection.
- Review on the bedroom Shield with real data. Verify the user can read the
  smaller cards, identify focus, and move predictably between rows, preview,
  controls and top navigation. Check returning from details and playback,
  series and movie views, sort/filter/A–Z, pagination, missing artwork, empty
  rows, long titles, and rapid focus movement without stale previews or jank.
- Check default and existing styles, the unaltered Silo preset, TV navigation
  and phone selection for regressions. Use the dedicated test profile for
  playback; obtain permission before playing from a personal/default profile.
- The user reviews the result on the Shield and can request refinements before
  completion. Installation, commit, release and publication are separate
  actions and need their own authorization.

## Other clients

This is an optional Android TV presentation. Phone/tablet/foldable are not
offered the style in this plan; Apple, Roku and Web are outside its platform
scope. Reassess parity if implementation changes shared product behavior rather
than presentation. If a pull request is later requested, record the applicable
other-client outcomes there.
