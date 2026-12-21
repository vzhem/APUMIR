package com.vladimir.messenger.ui.screens.channels

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.vladimir.messenger.data.group.MemberSummary
import kotlinx.coroutines.delay

/** Eligibility changes when either the roster or the owner's silence changes. */
@Composable
internal fun ChannelOwnershipRefresh(viewModel: ChannelViewModel, ownerId: String?, members: List<MemberSummary>) {
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, viewModel, ownerId, members) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                viewModel.refreshOwnership()
                delay(60_000L)
            }
        }
    }
}
