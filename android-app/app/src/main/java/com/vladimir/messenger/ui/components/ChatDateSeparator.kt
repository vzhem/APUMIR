package com.vladimir.messenger.ui.components

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.vladimir.messenger.R
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal enum class ChatDayLabel { TODAY, YESTERDAY, DATE }

internal fun sameChatDay(first: Long, second: Long, zone: TimeZone): Boolean {
    fun day(ms: Long) = Calendar.getInstance(zone).apply { timeInMillis = ms }
    val a = day(first); val b = day(second)
    return a.get(Calendar.ERA) == b.get(Calendar.ERA) && a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
        a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
}

internal fun chatDayLabel(timestamp: Long, now: Long, zone: TimeZone): ChatDayLabel {
    if (sameChatDay(timestamp, now, zone)) return ChatDayLabel.TODAY
    val yesterday = Calendar.getInstance(zone).apply { timeInMillis = now; add(Calendar.DAY_OF_YEAR, -1) }
    return if (sameChatDay(timestamp, yesterday.timeInMillis, zone)) ChatDayLabel.YESTERDAY else ChatDayLabel.DATE
}

/** One event-driven clock per open feed; no frame loop or polling. */
@Composable
fun rememberChatDateRevision(): Long {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var revision by remember { mutableLongStateOf(System.currentTimeMillis()) }
    DisposableEffect(context, owner) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { revision = System.currentTimeMillis() }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) revision = System.currentTimeMillis() }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); context.unregisterReceiver(receiver) }
    }
    return revision
}

/** Part of the existing message row: it never changes lazy-list indexes or keys. */
@Composable
fun ChatDateSeparator(timestamp: Long, previousTimestamp: Long?, now: Long) {
    val zone = TimeZone.getDefault()
    val startsDay = remember(timestamp, previousTimestamp, zone.id) {
        previousTimestamp == null || !sameChatDay(timestamp, previousTimestamp, zone)
    }
    if (!startsDay) return
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.let {
        androidx.core.os.ConfigurationCompat.getLocales(it)[0] ?: Locale.getDefault()
    }
    val day = remember(timestamp, now, zone.id) { chatDayLabel(timestamp, now, zone) }
    val label = when (day) {
        ChatDayLabel.TODAY -> stringResource(R.string.msg_today)
        ChatDayLabel.YESTERDAY -> stringResource(R.string.msg_yesterday)
        ChatDayLabel.DATE -> remember(timestamp, locale, zone.id) {
            SimpleDateFormat("d MMMM yyyy", locale).apply { timeZone = zone }.format(Date(timestamp))
        }
    }
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
        Text(
            label,
            modifier = Modifier
                .background(ApuBubbleSurfaceColor.copy(alpha = 0.76f), RoundedCornerShape(50))
                .padding(horizontal = 12.dp, vertical = 5.dp),
            color = ApuBubbleTextColor,
            style = MaterialTheme.typography.labelMedium,
        )
    }
}
