package com.vladimir.messenger.ui.screens.groups

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.vladimir.messenger.R
import com.vladimir.messenger.data.group.GroupRepository
import com.vladimir.messenger.ui.components.ApuBubble
import com.vladimir.messenger.ui.components.ApuBubbleMutedColor
import com.vladimir.messenger.ui.components.ApuPremiumButton
import com.vladimir.messenger.ui.components.DiagnosticsActionStyle

/** Claim affordance only; final eligibility remains checked by the repository and DAO. */
@Composable
internal fun GroupOwnershipClaimCard(ownership: GroupRepository.OwnershipState?, onClaim: () -> Unit) {
    if (ownership?.canClaim != true) return
    ApuBubble {
        Column {
            val silentDays = (ownership.silenceMs ?: 0L) / (24L * 60 * 60 * 1000)
            Text(
                if (ownership.noAdmins) stringResource(R.string.ga_owner_silent_no_admins, silentDays.toInt())
                else stringResource(R.string.ga_owner_silent, silentDays.toInt()),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(stringResource(R.string.admin_claim_body), style = MaterialTheme.typography.bodySmall, color = ApuBubbleMutedColor)
            ApuPremiumButton(label = stringResource(R.string.admin_claim_owner), onClick = onClaim, style = DiagnosticsActionStyle.PRIMARY)
        }
    }
}
