package com.vladimir.messenger.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vladimir.messenger.R
import com.vladimir.messenger.data.swarm.BrokerSettings
import com.vladimir.messenger.data.swarm.NetworkPathSettings
import com.vladimir.messenger.ui.components.ApuBubbleMutedColor
import com.vladimir.messenger.ui.components.ApuPremiumSwitch
import com.vladimir.messenger.ui.components.ApuFormTextField
import com.vladimir.messenger.ui.components.ApuSettingsDialog
import com.vladimir.messenger.ui.components.ApuTextAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Три выбора пути доставки прямо на экране «Сеть и подключение».
 *
 * Раньше это был отдельный диалог «Сеть сообщений» (состояние линии,
 * «Скопировать», переключатели) — владелец 2026-12-28: «этим разделом никто
 * не понимает и не умеет пользоваться; нужную информацию — в логи, здесь
 * максимум нужное обычному человеку». Поэтому: состояние линии уже написано
 * словами в карточке «Сообщения сети» выше, техника целиком живёт в отчёте
 * «Логи», а здесь остались только сами выборы без модального окна.
 *
 * Файл по-прежнему вынесен из `SettingsScreen.kt` отдельным файлом по
 * правилу AGENTS.md п. 8 (тот файл на потолке god-файлов).
 */
@Composable
fun MessagesNetworkControls() {
    val context = LocalContext.current
    // Значения читаем при входе на экран: запись по нажатию применяется сразу же.
    var relayOnly by remember { mutableStateOf(NetworkPathSettings.relayOnly(context)) }
    var saveTraffic by remember { mutableStateOf(NetworkPathSettings.saveTraffic(context)) }
    // Свой брокер: хранится в prefs, применяется сразу (см. BrokerSettings).
    var ownBroker by remember { mutableStateOf(BrokerSettings.text(context)) }
    var editingBroker by remember { mutableStateOf(false) }

    // Отступы как у соседних SettingsItem (16 кросс × 12 верт): карточка
    // сама по себе без полей, и голый Column прилипал к краям (2026-12-28).
    Column(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_network_path_section),
            fontSize = 12.sp,
            color = ApuBubbleMutedColor,
        )
        PathSwitchRow(
            title = stringResource(R.string.settings_network_relay_only_title),
            subtitle = stringResource(R.string.settings_network_relay_only_sub),
            checked = relayOnly,
            onCheckedChange = {
                relayOnly = it
                NetworkPathSettings.setRelayOnly(context, it)
            },
        )
        PathSwitchRow(
            title = stringResource(R.string.settings_network_save_traffic_title),
            subtitle = stringResource(R.string.settings_network_save_traffic_sub),
            checked = saveTraffic,
            onCheckedChange = {
                saveTraffic = it
                NetworkPathSettings.setSaveTraffic(context, it)
            },
        )
        // Hide only the control; retain the person's saved direct-network policy.
        if (com.vladimir.messenger.data.settings.Ipv6Feature.SHOW_DIRECT_TRANSPORT_SWITCH) {
            var ipv6 by remember { mutableStateOf(NetworkPathSettings.ipv6Enabled(context)) }
            PathSwitchRow(
                title = stringResource(R.string.settings_network_ipv6_title),
                subtitle = stringResource(R.string.settings_network_ipv6_sub),
                checked = ipv6,
                onCheckedChange = {
                    ipv6 = it
                    NetworkPathSettings.setIpv6Enabled(context, it)
                },
            )
        }
        BrokerRow(
            value = ownBroker,
            onChange = { editingBroker = true },
        )
        Text(
            text = stringResource(R.string.settings_network_path_note),
            fontSize = 12.sp,
            color = ApuBubbleMutedColor,
        )
    }

    if (editingBroker) {
        OwnBrokerDialog(
            initial = ownBroker,
            onDismiss = { editingBroker = false },
            onSaved = {
                ownBroker = BrokerSettings.text(context)
                editingBroker = false
            },
        )
    }
}

/**
 * Строка «Свой брокер» + текущее значение.
 *
 * Показываем человеческий текст, а не технику: «публичные брокеры» — это
 * нормальное состояние, и человек не должен думать, что чего-то не хватает.
 */
@Composable
private fun BrokerRow(value: String, onChange: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(stringResource(R.string.settings_network_broker_title))
            Text(
                text = value.ifBlank { stringResource(R.string.settings_network_broker_public) },
                fontSize = 12.sp,
                color = ApuBubbleMutedColor,
            )
            Text(
                text = stringResource(R.string.settings_network_broker_note),
                fontSize = 11.sp,
                color = ApuBubbleMutedColor,
            )
        }
        ApuTextAction(
            label = stringResource(R.string.settings_network_broker_edit),
            onClick = onChange,
        )
    }
}

/**
 * Ввод своего брокера: адрес, проверка доступности и сохранение.
 *
 * Проверка идёт в фоне (до 6 с): это сетевой вызов, на главной нитке он
 * подвесил бы интерфейс. Сохранение возможно и без проверки — иначе человек в
 * сети, где брокер пока недоступен, не смог бы вписать его заранее; но
 * результат проверки показывается рядом.
 */
@Composable
private fun OwnBrokerDialog(
    initial: String,
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf(initial) }
    var status by remember { mutableStateOf(BrokerStatus.Idle) }

    ApuSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_network_broker_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ApuFormTextField(
                    value = draft,
                    onValueChange = {
                        draft = it
                        status = BrokerStatus.Idle
                    },
                    label = stringResource(R.string.settings_network_broker_title),
                    placeholder = "broker.example.com:1883",
                    isError = status == BrokerStatus.Bad || status == BrokerStatus.Failed,
                )
                Text(
                    text = stringResource(R.string.settings_network_broker_dialog_hint),
                    fontSize = 12.sp,
                    color = ApuBubbleMutedColor,
                )
                when (status) {
                    BrokerStatus.Idle -> Unit
                    BrokerStatus.Checking -> Text(stringResource(R.string.settings_network_broker_check) + "…")
                    BrokerStatus.Ok -> Text(
                        text = stringResource(R.string.settings_network_broker_ok),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    BrokerStatus.Bad -> Text(
                        text = stringResource(R.string.settings_network_broker_bad),
                        color = MaterialTheme.colorScheme.error,
                    )
                    BrokerStatus.Failed -> Text(
                        text = stringResource(R.string.settings_network_broker_fail),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            ApuTextAction(
                label = stringResource(R.string.settings_network_broker_save),
                onClick = {
                    if (BrokerSettings.normalize(draft) == null) {
                        status = BrokerStatus.Bad
                    } else if (BrokerSettings.set(context, draft)) {
                        onSaved()
                    } else {
                        status = BrokerStatus.Bad
                    }
                },
            )
        },
        dismissButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ApuTextAction(
                    label = stringResource(R.string.settings_network_broker_check),
                    onClick = {
                        status = BrokerStatus.Checking
                        val candidate = draft
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { BrokerSettings.probe(candidate) }
                            status = when {
                                BrokerSettings.normalize(candidate) == null -> BrokerStatus.Bad
                                ok -> BrokerStatus.Ok
                                else -> BrokerStatus.Failed
                            }
                        }
                    },
                )
                ApuTextAction(label = stringResource(R.string.action_close), onClick = onDismiss)
            }
        },
    )
}

/** Состояние проверки адреса брокера в диалоге. */
private enum class BrokerStatus { Idle, Checking, Ok, Bad, Failed }

/** Строка «название + пояснение + переключатель». */
@Composable
private fun PathSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title)
            Text(text = subtitle, fontSize = 12.sp, color = ApuBubbleMutedColor)
        }
        ApuPremiumSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
