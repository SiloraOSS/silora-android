package org.siloserver.silo.tv.ui.screens.settings

import kotlin.test.Test
import kotlin.test.assertEquals

class TvSettingsCategoryTest {
    @Test
    fun railPlacesSiloraControlsBeforeAccountAndSupport() {
        assertEquals(
            listOf(
                TvSettingsCategory.General,
                TvSettingsCategory.Appearance,
                TvSettingsCategory.Playback,
                TvSettingsCategory.Subtitles,
                TvSettingsCategory.RemoteShortcuts,
                TvSettingsCategory.LiveTv,
                TvSettingsCategory.Updates,
                TvSettingsCategory.AccountServer,
                TvSettingsCategory.SupportAbout,
            ),
            TvSettingsCategory.entries,
        )
    }

    @Test
    fun supportAndAboutStaysVisibleEvenWhenDiagnosticsIsIneligible() {
        // Support & About always carries About (Version, Acknowledgements, Legal)
        // even when Diagnostics reporting is hidden for an ineligible profile.
        assertEquals(
            TvSettingsCategory.entries - TvSettingsCategory.LiveTv,
            tvSettingsVisibleCategories(diagnosticsEligible = false),
        )
        assertEquals(
            TvSettingsCategory.entries - TvSettingsCategory.LiveTv,
            tvSettingsVisibleCategories(diagnosticsEligible = true),
        )
    }

    @Test
    fun eligibleCategoriesKeepFocusWhenDiagnosticsEligibilityChanges() {
        for (category in TvSettingsCategory.entries) {
            assertEquals(
                category,
                tvSettingsCategoryForEligibility(
                    current = category,
                    liveTvEnabled = true,
                    diagnosticsEligible = false,
                ),
            )
            assertEquals(
                category,
                tvSettingsCategoryForEligibility(
                    current = category,
                    liveTvEnabled = true,
                    diagnosticsEligible = true,
                ),
            )
        }
    }

    @Test
    fun disablingLiveTvRemovesOnlyItsRowAndRestoresGeneralIfNeeded() {
        assertEquals(
            TvSettingsCategory.entries,
            tvSettingsVisibleCategories(diagnosticsEligible = false, liveTvEnabled = true),
        )
        for (category in TvSettingsCategory.entries) {
            assertEquals(
                if (category == TvSettingsCategory.LiveTv) TvSettingsCategory.General else category,
                tvSettingsCategoryForEligibility(category, diagnosticsEligible = true, liveTvEnabled = false),
            )
        }
    }
}
