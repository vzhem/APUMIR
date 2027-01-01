package com.vladimir.messenger.ui.components.pet

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.motion.AnimationSettings
import kotlinx.coroutines.delay

private val ACTIONS = listOf(
    "wave" to R.string.pet_cat_wave,
    "knock" to R.string.pet_cat_knock,
    "jump" to R.string.pet_cat_jump,
    "yarn" to R.string.pet_cat_yarn,
    "groom" to R.string.pet_cat_groom,
    "stretch" to R.string.pet_cat_stretch,
    "spin" to R.string.pet_cat_spin,
    "walk" to R.string.pet_cat_walk,
    "sleep" to R.string.pet_cat_sleep,
)

private val DANCES = listOf(
    "toctoc" to R.string.pet_cat_toctoc,
    "michico" to R.string.pet_cat_michico,
    "tecktonik" to R.string.pet_cat_tecktonik,
    "nohands" to R.string.pet_cat_nohands,
    "jingle" to R.string.pet_cat_jingle,
    "shoulders" to R.string.pet_cat_shoulders,
    "crab" to R.string.pet_cat_crab,
)

/** Кот на экране «Мой питомец»: кнопки действий и танцев. */
@Composable
fun CatShowcase(
    contentDescription: String,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val assets = rememberCatAssets()
    val player = remember { CatPlayer() }
    val haptics = LocalHapticFeedback.current
    val context = LocalContext.current
    remember(context) { AnimationSettings.init(context) }
    // В экономном режиме кот на экране питомца стоит неподвижно, как и раньше.
    val saving by AnimationSettings.saving.collectAsState()
    val animate = active && !saving && !systemAnimationsOff()
    var request by remember { mutableStateOf("wave") }
    var requestNumber by remember { mutableIntStateOf(0) }
    fun ask(id: String) {
        request = id
        requestNumber++
    }

    LaunchedEffect(requestNumber, animate, assets) {
        val clip = assets?.clips?.get(request) ?: return@LaunchedEffect
        if (!animate) {
            player.play("idle")
            return@LaunchedEffect
        }
        player.play(request)
        // циклические (ходьба, сон) тоже заканчиваются, чтобы не крутиться вечно
        delay(if (clip.loop) 8_000L else (clip.durationSec * 1000).toLong())
        player.play("idle")
    }

    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(260.dp)
                .semantics { this.contentDescription = contentDescription }
                .clickable(enabled = animate) { ask("happy") },
        ) {
            if (assets != null) {
                CatSprite(
                    assets = assets,
                    player = player,
                    animate = animate,
                    modifier = Modifier.size(260.dp),
                    onKnock = { haptics.performHapticFeedback(HapticFeedbackType.LongPress) },
                )
            }
        }
        if (animate) {
            ChipRow(ACTIONS, ::ask)
            Text(stringResource(R.string.pet_cat_dances))
            ChipRow(DANCES, ::ask)
        }
    }
}

@Composable
private fun ChipRow(items: List<Pair<String, Int>>, onPick: (String) -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEach { (id, label) ->
            AssistChip(onClick = { onPick(id) }, label = { Text(stringResource(label)) })
        }
    }
}
