package com.vladimir.messenger.data.group

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * Result of local send calls. `accepted` means Rust accepted a direct send or
 * retained an offline relay copy; it is not a remote-peer delivery receipt.
 */
data class DeliveryReport(
    val attempted: Int,
    val accepted: Int,
    val notAccepted: List<String>,
) {
    val allAccepted: Boolean get() = notAccepted.isEmpty()
    val acceptedRatio: Double get() = if (attempted == 0) 1.0 else accepted.toDouble() / attempted
}

/**
 * Как групповой конверт доходит до участников.
 *
 * Это единственное место, где группа касается транспорта. Сейчас реализация
 * одна — [PerMemberFanoutDelivery] поверх существующей отправки 1:1. Когда в
 * Rust-ядре появится групповой gossip-фанаут, добавится вторая реализация
 * этого же интерфейса, и ни репозиторий, ни UI меняться не будут.
 */
interface GroupDelivery {
    val name: String

    /**
     * @param groupId идентификатор группы; транспорт использует его как chatId,
     *   поэтому одна и та же отправка 1:1 остаётся пригодной для групп.
     */
    suspend fun deliver(
        groupId: String,
        envelope: String,
        recipients: List<String>,
        wakeOnUnreachable: Boolean = false,
    ): DeliveryReport
}

/**
 * Отправка каждому участнику отдельно тем же транспортом, что и личные чаты.
 *
 * Ограничение ширины ([maxConcurrent] или [concurrency]) нужно по двум
 * причинам: не забить очередь ядра при большом списке участников и не держать
 * в памяти сразу весь веер копий. [gate] - общий на телефон бюджет пакетов
 * (см. `data/swarm/SwarmBudget`): перед каждой отправкой веер ждёт жетон,
 * поэтому пост с шестью фото в группу на двести человек уходит в разрешённом
 * темпе, а не залпом.
 */
class PerMemberFanoutDelivery(
    override val name: String = "per-member-fanout",
    private val maxConcurrent: Int = 8,
    /** True means the local Rust send API accepted the direct send or offline custody, not peer ACK. */
    private val send: suspend (groupId: String, recipientId: String, envelope: String) -> Boolean,
    /**
     * Порядок обхода получателей: свои, проверенные, стабильные, остальные;
     * внутри яруса - лучшие по рейтингу первыми.
     *
     * По умолчанию порядок не меняется - так веер остаётся проверяемым
     * обычным JVM-тестом, без Android и без накопленной статистики.
     */
    private val order: suspend (List<String>) -> List<String> = { it },
    /** Ширина веера на момент отправки; по умолчанию - постоянная [maxConcurrent]. */
    private val concurrency: () -> Int = { maxConcurrent },
    /** Ожидание жетона перед каждой отправкой; по умолчанию - без ожидания. */
    private val gate: suspend () -> Unit = {},
    /** Неблокирующий пост-хук (push-пробуждение недоступных и обмен эпохами). */
    private val afterDelivery: (
        groupId: String,
        envelope: String,
        orderedRecipients: List<String>,
        report: DeliveryReport,
        wakeOnUnreachable: Boolean,
    ) -> Unit = { _, _, _, _, _ -> },
) : GroupDelivery {

    override suspend fun deliver(
        groupId: String,
        envelope: String,
        recipients: List<String>,
        wakeOnUnreachable: Boolean,
    ): DeliveryReport =
        coroutineScope {
            // Сначала свои и надёжные: при обрыве связи на середине веера
            // данные успеют уйти хотя бы тем, кто раздаст дальше.
            val targets = order(recipients.filter { it.isNotBlank() }.distinct())
            if (targets.isEmpty()) return@coroutineScope DeliveryReport(0, 0, emptyList())

            val width = concurrency().coerceAtLeast(1)
            val notAccepted = ArrayList<String>()
            var accepted = 0

            targets.chunked(width).forEach { batch ->
                val results = batch.map { id ->
                    async {
                        id to runCatching {
                            gate()
                            send(groupId, id, envelope)
                        }.getOrDefault(false)
                    }
                }.awaitAll()
                results.forEach { (id, ok) ->
                    if (ok) accepted++ else notAccepted.add(id)
                }
            }

            DeliveryReport(targets.size, accepted, notAccepted).also { report ->
                runCatching { afterDelivery(groupId, envelope, targets, report, wakeOnUnreachable) }
            }
        }
}
