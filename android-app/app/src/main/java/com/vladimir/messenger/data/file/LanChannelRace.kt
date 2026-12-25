package com.vladimir.messenger.data.file

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select

/**
 * Поднять прямой канал с собеседником в локальной сети.
 *
 * Зачем отдельный файл. Раньше `FileTransferRouter` искал канал ПО ОЧЕРЕДИ:
 * сначала слал сигнал через внешние брокеры (`awaitChannel` → `lan-seek`), и
 * только когда тот не удавался — искал соседа сканированием своей подсети
 * (`discoverPeer`). Из-за этого два телефона в одной Wi-Fi сети с работающим
 * интернетом ВСЕГДА сначала шли через Cloudflare и публичные брокеры, хотя
 * могли соединиться напрямую: запрос и offer летели через полмира, чтобы
 * телефонам в одной комнате обменяться адресами.
 *
 * Владелец 2026-12-25: «Мы можем сделать так чтобы телефоны общались между
 * собой без внешних серверов или хотя бы довести до такого минимального
 * соединения с внешними ресурсами чтобы телефоны максимально стабильно
 * работали сами».
 *
 * Теперь оба пути идут ОДНОВРЕМЕННО. Сосед в той же сети находится напрямую,
 * без единого внешнего сервера; если он не рядом — сигнал через брокеры
 * продолжает работать как прежде. Победивший путь отменяет проигравшего,
 * поэтому лишнего ожидания не появляется: раньше сигнал и так ждал до
 * пяти секунд (`SEEK_ENDPOINT_TIMEOUT_MS`).
 *
 * Логика вынесена сюда, потому что `FileTransferRouter.kt` — god-файл с
 * потолком размера (`check-god-files.py`): новый код живёт рядом, а не внутри.
 */
internal suspend fun establishLanChannel(
    lan: LanDirectChannel,
    recipientId: String,
    signalSend: suspend (String) -> Boolean,
): Boolean = coroutineScope {
    val signalJob = async {
        lan.awaitChannel(recipientId, System.currentTimeMillis(), signalSend)
    }
    val localJob = async { lan.discoverPeer(recipientId) }
    awaitFirstChannelSuccess(signalJob, localJob)
}

/**
 * Дождаться, пока ЛЮБОЙ из двух путей поднимет прямой канал.
 *
 * Оба пути уже запущены и работают параллельно. Ждём первый успех и отменяем
 * второй, чтобы не держать радио до конца скана подсети, когда сосед уже
 * найден. Если первый завершился неудачей — честно ждём второй: неудача
 * локального поиска не отменяет сигнал через брокеры и наоборот.
 */
internal suspend fun awaitFirstChannelSuccess(
    first: Deferred<Boolean>,
    second: Deferred<Boolean>,
): Boolean {
    while (true) {
        if (first.isCompleted) {
            if (first.await()) {
                second.cancel()
                return true
            }
            return second.await()
        }
        if (second.isCompleted) {
            if (second.await()) {
                first.cancel()
                return true
            }
            return first.await()
        }
        // Ни один ещё не завершился — ждём ближайшего из двух и проверяем снова.
        select<Unit> {
            first.onAwait { }
            second.onAwait { }
        }
    }
}
