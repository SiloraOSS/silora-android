package org.siloserver.silo.tv.ui.screens.livetv

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import org.siloserver.silo.common.livetv.PlaylistRefreshes

@Composable
internal fun playlistRefreshes(): PlaylistRefreshes =
    viewModel(viewModelStoreOwner = LocalActivity.current as ViewModelStoreOwner) { PlaylistRefreshes() }
