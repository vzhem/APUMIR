package com.vladimir.messenger.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.CallMade
import androidx.compose.material.icons.filled.CallMissed
import androidx.compose.material.icons.filled.CallReceived
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.R
import com.vladimir.messenger.data.call.CallLogMarker
import java.text.DateFormat
import java.util.Date

/**
 * Запись о звонке в личном чате (как карточка звонка в Telegram): значок,
 * «Исходящий звонок», ниже — когда и сколько длился разговор. Пропущенные и
 * отклонённые — красным. Центрированная служебная строка, не пузырь.
 */
@Composable
fun CallLogEntryBubble(
    entry: CallLogMarker.Entry,
    timestampMs: Long,
    modifier: Modifier = Modifier,
) {
    val isBad = entry.kind == CallLogMarker.Kind.MISSED ||
        entry.kind == CallLogMarker.Kind.DECLINED ||
        entry.kind == CallLogMarker.Kind.FAILED
    val titleRes = when (entry.kind) {
        CallLogMarker.Kind.OUT -> R.string.call_log_outgoing
        CallLogMarker.Kind.IN -> R.string.call_log_incoming
        CallLogMarker.Kind.MISSED -> R.string.call_log_missed
        CallLogMarker.Kind.DECLINED -> R.string.call_log_declined
        CallLogMarker.Kind.FAILED -> R.string.call_log_failed
    }
    val icon: ImageVector = when {
        entry.video -> Icons.Filled.Videocam
        entry.kind == CallLogMarker.Kind.OUT -> Icons.Filled.CallMade
        entry.kind == CallLogMarker.Kind.IN -> Icons.Filled.CallReceived
        entry.kind == CallLogMarker.Kind.MISSED -> Icons.Filled.CallMissed
        entry.kind == CallLogMarker.Kind.DECLINED -> Icons.Filled.CallEnd
        else -> Icons.Filled.Call
    }
    val whenText = remember(timestampMs) {
        DateFormat.getDateTimeInstance(
            DateFormat.MEDIUM,
            DateFormat.SHORT,
        ).format(Date(timestampMs))
    }
    val subtitle = if (entry.durationSec > 0L) {
        whenText + " · " + CallLogMarker.formatDuration(entry.durationSec)
    } else {
        whenText
    }
    val accent = if (isBad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    val titleColor = if (isBad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .apuBubbleSurface()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(10.dp))
        Column {
            Text(
                stringResource(titleRes),
                color = titleColor,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                subtitle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
