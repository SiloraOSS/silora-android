package org.siloserver.silo.common.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.em

/** Only display section titles and bullets from the bundled What Changed file. */
fun formatReleaseHighlights(markdown: String): AnnotatedString = buildAnnotatedString {
    var afterHeading = false
    for (line in markdown.lineSequence()) {
        val heading = line.startsWith("### ")
        if (!heading && !line.startsWith("- ")) continue
        if (length > 0) append(if (afterHeading) "\n" else "\n\n")
        if (heading) {
            withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = 1.1.em)) {
                append(line.removePrefix("### "))
            }
        } else {
            append("• ")
            append(line.removePrefix("- ").removeSuffix(" *(Silora)*").removeSuffix(" *(Silo upstream)*"))
        }
        afterHeading = heading
    }
}
