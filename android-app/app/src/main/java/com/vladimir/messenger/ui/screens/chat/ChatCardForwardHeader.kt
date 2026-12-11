package com.vladimir.messenger.ui.screens.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.components.ApuBubbleLinkColor
import com.vladimir.messenger.ui.components.apuBubbleSurface
import com.vladimir.messenger.util.ForwardMarker

@Composable
internal fun ChatCardForwardHeader(
    hasHeader: Boolean,
    source: ForwardMarker.Ref?,
    originalContent: String,
    onOpenSource: (ForwardMarker.Ref) -> Unit,
) {
    if (!hasHeader) return
    val label = source?.label ?: ForwardMarker.plainHeaderLabel(originalContent)
    Text(
        stringResource(R.string.fwd_from_label, label),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        textDecoration = TextDecoration.Underline,
        color = ApuBubbleLinkColor,
        modifier = Modifier
            .apuBubbleSurface()
            .clickable(enabled = source != null) { source?.let(onOpenSource) }
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}
