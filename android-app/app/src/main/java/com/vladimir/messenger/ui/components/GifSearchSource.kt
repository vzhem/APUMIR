package com.vladimir.messenger.ui.components

import android.content.Context
import com.vladimir.messenger.data.gif.GifSearchCache
import com.vladimir.messenger.service.BotApi

internal fun gifSearchSource(context: Context, api: BotApi) = GifSearchSession(
    fetch = api::gifSearch,
    save = { term, page -> GifSearchCache.save(context, term, page.first, page.second) },
    load = { term -> GifSearchCache.load(context, term) },
)
