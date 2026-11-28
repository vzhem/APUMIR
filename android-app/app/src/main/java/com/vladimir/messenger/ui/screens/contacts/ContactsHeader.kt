package com.vladimir.messenger.ui.screens.contacts

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SortByAlpha
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.components.ApuBackButton
import com.vladimir.messenger.ui.components.ApuHeaderIconBubble
import com.vladimir.messenger.ui.components.ApuSettingsHeader

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ContactsHeader(
    sortOrder: ContactSortOrder,
    onBack: () -> Unit,
    onSort: (ContactSortOrder) -> Unit,
    onInvite: () -> Unit,
    onAdd: () -> Unit,
    vipOnly: Boolean = false,
    onVipFilterChange: (Boolean) -> Unit = {},
) {
    var sortMenuExpanded by remember { mutableStateOf(false) }
    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = Color.Transparent,
        ),
        title = { ApuSettingsHeader(stringResource(R.string.contacts_title)) },
        navigationIcon = { ApuBackButton(onClick = onBack) },
        actions = {
            Box {
                ApuHeaderIconBubble(
                    onClick = { sortMenuExpanded = true },
                    contentDescription = stringResource(R.string.contacts_sort_desc, stringResource(sortOrder.titleRes)),
                ) { Icon(Icons.Default.SortByAlpha, contentDescription = null) }
                ContactSortMenu(
                    expanded = sortMenuExpanded,
                    selected = sortOrder,
                    vipOnly = vipOnly,
                    onVipFilterChange = { onVipFilterChange(it); sortMenuExpanded = false },
                    onDismiss = { sortMenuExpanded = false },
                    onSelect = { order -> onSort(order); sortMenuExpanded = false },
                )
            }
            ApuHeaderIconBubble(onClick = onInvite, contentDescription = stringResource(R.string.contacts_invite_friend)) {
                Icon(Icons.Default.Share, contentDescription = null)
            }
            ApuHeaderIconBubble(onClick = onAdd, contentDescription = stringResource(R.string.chat_add_contact)) {
                Icon(Icons.Default.Add, contentDescription = null)
            }
        },
    )
}
