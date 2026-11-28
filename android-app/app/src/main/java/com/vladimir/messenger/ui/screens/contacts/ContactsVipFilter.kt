package com.vladimir.messenger.ui.screens.contacts

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.R
import com.vladimir.messenger.data.rank.RankWire
import com.vladimir.messenger.ui.components.ApuBubbleAccentColor
import com.vladimir.messenger.ui.components.ApuBubbleTextColor

internal fun isVipContact(row: ContactChatRow, vipPeerIds: Set<String>): Boolean =
    RankWire.canonicalNodeId(row.chat.contactId)?.let { it in vipPeerIds } ?: false

internal fun filterContacts(rows: List<ContactChatRow>, query: String, vipOnly: Boolean, vipPeerIds: Set<String>): List<ContactChatRow> {
    val q = query.trim()
    val nick = q.removePrefix("@")
    return rows.filter { row ->
        (!vipOnly || isVipContact(row, vipPeerIds)) &&
            (q.isEmpty() || row.contact.displayName.contains(q, ignoreCase = true) ||
                row.contact.username.contains(nick, ignoreCase = true))
    }
}

@Composable
internal fun VipFilterMenuItem(checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp)
            .background(ApuBubbleAccentColor.copy(alpha = if (checked) 0.14f else 0.04f), RoundedCornerShape(16.dp))
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange)
            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.Default.Star, contentDescription = null, tint = ApuBubbleAccentColor)
        Text(stringResource(R.string.contacts_vip_only), Modifier.weight(1f),
            style = MaterialTheme.typography.labelLarge, color = ApuBubbleTextColor)
        if (checked) Icon(Icons.Default.Check, contentDescription = null, tint = ApuBubbleAccentColor)
    }
}
