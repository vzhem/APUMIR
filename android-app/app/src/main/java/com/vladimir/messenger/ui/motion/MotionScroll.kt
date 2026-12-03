package com.vladimir.messenger.ui.motion

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.PagerState

/** Scrolling is navigation, not delivery; static mode jumps without an animation. */
suspend fun LazyListState.scrollToItemWithMotion(index: Int) {
    if (AnimationSettings.effectiveState.value.transitions) animateScrollToItem(index) else scrollToItem(index)
}

@OptIn(ExperimentalFoundationApi::class)
suspend fun PagerState.scrollToPageWithMotion(index: Int) {
    if (AnimationSettings.effectiveState.value.transitions) animateScrollToPage(index) else scrollToPage(index)
}
