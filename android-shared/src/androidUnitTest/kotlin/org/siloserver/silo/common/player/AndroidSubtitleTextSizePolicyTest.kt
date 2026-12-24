package org.siloserver.silo.common.player

import org.siloserver.silo.model.settings.SubtitleFontSizePreset
import kotlin.test.Test
import kotlin.test.assertEquals

class AndroidSubtitleTextSizePolicyTest {
    @Test
    fun televisionUsesFixedCouchReadableSpLadder() {
        val expected = mapOf(
            SubtitleFontSizePreset.XSmall to 14f,
            SubtitleFontSizePreset.Small to 18f,
            SubtitleFontSizePreset.Medium to 22f,
            SubtitleFontSizePreset.Large to 26f,
            SubtitleFontSizePreset.XLarge to 32f,
            SubtitleFontSizePreset.XXLarge to 40f,
        )

        expected.forEach { (preset, sp) ->
            assertEquals(
                AndroidSubtitleTextSize.FixedSp(sp),
                androidSubtitleTextSize(AndroidSubtitlePresentation.Television, preset, 1280, 720),
            )
        }
    }

    @Test
    fun phoneKeepsSmallAsMinimumAtReferenceSize() {
        val expected = mapOf(
            SubtitleFontSizePreset.XSmall to 22.5f,
            SubtitleFontSizePreset.Small to 22.5f,
            SubtitleFontSizePreset.Medium to 29.25f,
            SubtitleFontSizePreset.Large to 36f,
            SubtitleFontSizePreset.XLarge to 45f,
            SubtitleFontSizePreset.XXLarge to 54f,
        )

        expected.forEach { (preset, pixels) ->
            val size = androidSubtitleTextSize(AndroidSubtitlePresentation.Phone, preset, 1280, 720)
            assertEquals(pixels, (size as AndroidSubtitleTextSize.FixedPx).px, absoluteTolerance = 0.0001f)
        }
    }
}
