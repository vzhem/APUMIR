package com.vladimir.messenger.ui.screens.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Pets
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vladimir.messenger.R
import com.vladimir.messenger.data.pet.PetNamePolicy
import com.vladimir.messenger.data.pet.PetProgressStore
import com.vladimir.messenger.data.referral.ReferralRankStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.vladimir.messenger.ui.components.ApuBackButton
import com.vladimir.messenger.ui.components.ApuPremiumButton
import com.vladimir.messenger.ui.components.ApuBubbleField
import com.vladimir.messenger.ui.components.ApuPremiumSwitch
import com.vladimir.messenger.ui.components.ApuSettingsDialog
import com.vladimir.messenger.ui.components.ApuTextAction
import com.vladimir.messenger.ui.components.ApuSettingsCard
import com.vladimir.messenger.ui.components.ApuSettingsHeader
import com.vladimir.messenger.ui.components.ChatWallpaper
import com.vladimir.messenger.ui.components.PetShowcase
import com.vladimir.messenger.ui.components.pet.CatShowcase

private data class PetOption(val id: String, val name: Int, val image: Int, val unlockLevel: Int)

private val petOptions = listOf(
    PetOption(PetProgressStore.PET_GINGER_CAT, R.string.pet_name_ginger, R.drawable.pet_option_ginger_cat, unlockLevel = 1),
    PetOption(PetProgressStore.PET_SUNBEAM, R.string.pet_name_sunbeam, R.drawable.pet_option_sunbeam, unlockLevel = 2),
    PetOption(PetProgressStore.PET_SKY_DRAGON, R.string.pet_name_dragon, R.drawable.pet_option_sky_dragon, unlockLevel = 3),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PetScreen(onBackClick: () -> Unit) {
    val context = LocalContext.current
    val revision by PetProgressStore.revision.collectAsStateWithLifecycle()
    val progress = remember(context, revision) { PetProgressStore.read(context) }
    val selected = petOptions.firstOrNull { it.id == progress.selectedPet } ?: petOptions.first()
    val defaultName = stringResource(selected.name)
    // Своё имя питомцу — с третьего ранга (владелец 2026-12-24: «Питомцу
    // можно ставить имя если у тебя есть третий ранг или выше»). Пока имя не
    // задано, показываем стандартное имя выбранного питомца.
    val selectedName = progress.petName.ifEmpty { defaultName }
    var canNamePet by remember { mutableStateOf(false) }
    var nameDialog by remember { mutableStateOf(false) }
    var nameDraft by remember { mutableStateOf("") }
    LaunchedEffect(revision) {
        canNamePet = withContext(Dispatchers.IO) {
            runCatching { PetNamePolicy.canNamePet(ReferralRankStore.qualifiedDirectCount(context)) }.getOrDefault(false)
        }
    }
    Box(Modifier.fillMaxSize()) {
        ChatWallpaper()
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                    title = { ApuSettingsHeader(stringResource(R.string.pet_title)) },
                    navigationIcon = { ApuBackButton(onClick = onBackClick) },
                )
            },
        ) { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                item {
                    ApuSettingsCard(highlighted = true) {
                        Column(
                            Modifier.fillMaxWidth().padding(18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (selected.id == PetProgressStore.PET_GINGER_CAT) {
                                CatShowcase(
                                    contentDescription = selectedName,
                                    active = progress.enabled && progress.animationEnabled,
                                )
                            } else {
                                PetShowcase(
                                    imageRes = selected.image,
                                    contentDescription = selectedName,
                                    active = progress.enabled && progress.animationEnabled,
                                )
                            }
                            Text(selectedName, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                            if (progress.petName.isNotEmpty()) {
                                Text(
                                    stringResource(R.string.pet_name_default_is, defaultName),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                stringResource(R.string.pet_level, progress.level, PetProgressStore.MAX_LEVEL),
                                style = MaterialTheme.typography.titleMedium,
                                color = Color(0xFF8C5A16),
                            )
                            if (canNamePet) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ApuTextAction(
                                        label = stringResource(
                                            if (progress.petName.isEmpty()) R.string.pet_name_set else R.string.pet_name_change,
                                        ),
                                        onClick = {
                                            nameDraft = progress.petName
                                            nameDialog = true
                                        },
                                    )
                                    if (progress.petName.isNotEmpty()) {
                                        ApuTextAction(
                                            label = stringResource(R.string.pet_name_clear),
                                            onClick = { PetProgressStore.clearPetName(context) },
                                            danger = true,
                                        )
                                    }
                                }
                            } else {
                                Text(
                                    stringResource(R.string.pet_name_rank_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                )
                            }
                        }
                    }
                }
                item {
                    ApuSettingsCard {
                        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(stringResource(R.string.pet_section_title), fontWeight = FontWeight.Bold)
                                    Text(
                                        if (progress.enabled) stringResource(R.string.pet_enabled_bonus, (progress.level - 1).coerceAtLeast(0))
                                        else if (progress.points > 0) stringResource(R.string.pet_disabled_bonus, (progress.level - 1).coerceAtLeast(0))
                                        else stringResource(R.string.pet_disabled_prompt),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                ApuPremiumSwitch(
                                    checked = progress.enabled,
                                    onCheckedChange = { PetProgressStore.setEnabled(context, it) },
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(stringResource(R.string.pet_animation_title), fontWeight = FontWeight.SemiBold)
                                    Text(
                                        stringResource(R.string.pet_animation_hint),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                ApuPremiumSwitch(
                                    checked = progress.animationEnabled,
                                    onCheckedChange = { PetProgressStore.setAnimationEnabled(context, it) },
                                )
                            }
                            Text(stringResource(R.string.pet_progress_rules))
                            LinearProgressIndicator(
                                progress = if (progress.points >= PetProgressStore.MAX_POINTS) 1f else progress.pointsIntoLevel / 100f,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                if (progress.points >= PetProgressStore.MAX_POINTS)
                                    stringResource(R.string.pet_progress_max, progress.points, PetProgressStore.MAX_POINTS)
                                else stringResource(R.string.pet_progress_next, progress.pointsIntoLevel, progress.points),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                (1..PetProgressStore.MAX_LEVEL).forEach { level ->
                                    val active = progress.level >= level
                                    Text(
                                        stringResource(R.string.pet_level_badge, level) + if (active) " ✓" else "",
                                        modifier = Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                                            .background(if (active) Color(0xFFFFE6A8) else Color(0xFFF1EEE8))
                                            .padding(vertical = 8.dp),
                                        color = Color(0xFF674619),
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                    )
                                }
                            }
                        }
                    }
                }
                item {
                    ApuSettingsCard {
                        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Pets, contentDescription = null, tint = Color(0xFFD18B25))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.pet_daily_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            }
                            Text(stringResource(R.string.pet_daily_description))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    if (progress.dailyTaskDone) stringResource(R.string.pet_daily_done)
                                    else stringResource(R.string.pet_daily_counter, progress.dailyFriendsCount, PetProgressStore.DAILY_FRIENDS_REQUIRED),
                                    modifier = Modifier.weight(1f),
                                    fontWeight = FontWeight.SemiBold,
                                )
                                if (progress.dailyTaskDone) Icon(Icons.Default.CheckCircle, contentDescription = stringResource(R.string.pet_daily_done), tint = Color(0xFF388E3C))
                            }
                            if (!progress.enabled) {
                                Text(stringResource(R.string.pet_daily_enable_hint), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                item {
                    ApuSettingsCard {
                        Column(
                            Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(stringResource(R.string.pet_choose_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text(stringResource(R.string.pet_levels_intro), style = MaterialTheme.typography.bodySmall)
                            Text(stringResource(R.string.pet_local_progress), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                items(petOptions.size) { index ->
                    val option = petOptions[index]
                    val isSelected = option.id == progress.selectedPet
                    val unlocked = progress.level >= option.unlockLevel
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable(enabled = unlocked) {
                            PetProgressStore.selectPet(context, option.id)
                        },
                        shape = RoundedCornerShape(22.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = if (isSelected) Color(0xFFFFF4D9).copy(alpha = .96f) else Color.White.copy(alpha = if (unlocked) .92f else .68f),
                        ),
                        elevation = CardDefaults.cardElevation(defaultElevation = if (isSelected) 5.dp else 2.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Image(painterResource(option.image), stringResource(option.name), Modifier.size(78.dp).graphicsLayer { alpha = if (unlocked) 1f else .42f })
                            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                Text(stringResource(option.name), fontWeight = FontWeight.Bold)
                                Text(
                                    when {
                                        !unlocked -> stringResource(R.string.pet_unlock_level, option.unlockLevel)
                                        isSelected -> stringResource(R.string.pet_selected)
                                        else -> stringResource(R.string.pet_available_select)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            if (isSelected) Icon(Icons.Default.CheckCircle, contentDescription = stringResource(R.string.pet_selected_description), tint = Color(0xFF388E3C))
                        }
                    }
                }
                item {
                    ApuPremiumButton(
                        label = stringResource(if (progress.enabled) R.string.pet_turn_off else R.string.pet_turn_on),
                        onClick = { PetProgressStore.setEnabled(context, !progress.enabled) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        // Окно ввода имени живёт ПОВЕРХ экрана, а не строкой списка. Список
        // здесь ленивый (LazyColumn): его нижняя строка не создаётся, пока до
        // неё не прокрутишь, и окно появлялось только после прокрутки вниз
        // (владелец 2026-12-24: «Нажимаю на дать имя и окно с полем смены
        // имени появляется если только когда прокручиваешь экран вниз»).
        if (nameDialog) {
            PetNameDialog(
                draft = nameDraft,
                onDraft = { nameDraft = it },
                onDismiss = { nameDialog = false },
                onSave = { name ->
                    PetProgressStore.setPetName(context, name)
                    nameDialog = false
                },
            )
        }
    }
}

/**
 * Окно ввода имени питомца. Поле одно, подпись внутри — второй такой же
 * надписи сверху нет (владелец 2026-12-24 отдельно просил не дублировать
 * подписи в полях).
 */
@Composable
private fun PetNameDialog(
    draft: String,
    onDraft: (String) -> Unit,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    ApuSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pet_name_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ApuBubbleField(
                    value = draft,
                    onValueChange = { onDraft(it.take(PetNamePolicy.MAX_NAME_CHARS)) },
                    placeholder = { Text(stringResource(R.string.pet_name_placeholder)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = { if (PetNamePolicy.isValid(draft)) onSave(draft) },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(R.string.pet_name_hint, PetNamePolicy.MAX_NAME_CHARS),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            ApuTextAction(
                label = stringResource(R.string.action_save),
                enabled = PetNamePolicy.isValid(draft),
                onClick = { onSave(draft) },
            )
        },
        dismissButton = {
            ApuTextAction(label = stringResource(R.string.action_cancel), onClick = onDismiss)
        },
    )
}
