package org.siloserver.silo.android.ui.navigation

import androidx.compose.runtime.staticCompositionLocalOf

/** Keep the profile shortcut until Watch history has another verified entry point. */
val LocalOpenWatchHistory = staticCompositionLocalOf<(() -> Unit)?> { null }
