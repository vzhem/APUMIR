package com.vladimir.messenger.data.file

import android.util.Log
import com.vladimir.messenger.data.diagnostics.Counters
import com.vladimir.messenger.data.diagnostics.DiagnosticsReport
import com.vladimir.messenger.data.diagnostics.OperationalDiagnostics
import com.vladimir.messenger.data.diagnostics.OperationalCounter
import com.vladimir.messenger.data.diagnostics.TransferDiagnostics
import com.vladimir.messenger.data.local.dao.FileTransferDao
import com.vladimir.messenger.data.local.entity.FileTransferEntity
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Production sender-side owner for prepared direct file transfers (F3).
 *
 * Pumping is windowed against receiver file-ACKs so a phone-owned relay queue never carries an
 * unbounded fan of a large file: offer first, then at most [MAX_INFLIGHT_MESSAGES] chunk-fragment
 * messages beyond the receiver-confirmed contiguous chunk prefix. Everything rides the existing
 * durable text transport, so multi-day offline custody, restart resume and mesh dedup come from
 * the M8 machinery itself; packet message IDs are deterministic, making re-pumps idempotent.
 *
 * Honest states: PREPARED -> TRANSFERRING -> SENT (all packets handed to transport at least
 * once) -> COMPLETE (receiver's final file ACK). Transfers never claim SENT for delivery itself.
 */
class FileTransferSender(
    private val transferDao: FileTransferDao,
    private val chunkStore: FileTransferChunkStore,
    private val transport: PacketTransport,
    private val ownBindingProvider: () -> ByteArray?,
    private val nowMs: () -> Long = System::currentTimeMillis,
    /** Параллельный QUIC-поток: (recipientId, payload) -> true если доставлено напрямую. */
    val directTransport: ((String, String) -> Boolean)? = null,
    /**
     * Наблюдение для рейтинга узлов: сколько байт ушло напрямую и за сколько
     * времени, и удалась ли попытка. По умолчанию ничего не делает, чтобы
     * JVM-тесты обходились без Android.
     */
    private val onDirectSend: (peerId: String, bytes: Long, millis: Long, ok: Boolean) -> Unit =
        { _, _, _, _ -> },
    /**
     * K3: бинарный канал — (recipientId, transferIdHex, chunkIndex,
     * chunkOffset, ciphertextChunkLen, ciphertextRange) -> доставлено ли
     * APUF-кадр. Используется, только если получатель подтвердил FCAP
     * ([markBinaryCapable]); иначе куски идут текстовыми фрагментами.
     */
    private val binaryTransport: ((String, String, Long, Int, Int, ByteArray) -> Boolean)? = null,
    /** Resolve chat scope once; the returned check is repeated immediately before each packet. */
    private val prepareClearGuard: suspend (FileTransferEntity) -> (() -> Boolean) = { { false } },
) {
    /** Ни прямой канал, ни брокер не приняли кадр — передача ждёт следующего цикла. */
    class RecipientOfflineException(val transferId: String) : Exception("Recipient offline")

    /**
     * Круг кончился раньше, чем передача. Не отказ и не «получателя нет»:
     * состояние не меняется, остаток окна уедет следующим кругом.
     */
    class PumpBudgetExhausted : Exception("Pump budget exhausted")
    private class ClearedTransferException : Exception("Transfer cleared")

    data class PumpSummary(
        val transfersPumped: Int,
        val packetsSent: Int,
        val failures: Int,
    )

    private val mutex = Mutex()
    private val ackedContiguous = ConcurrentHashMap<String, Long>()
    private val lastPumpAt = ConcurrentHashMap<String, Long>()
    private val lastPumpAcked = ConcurrentHashMap<String, Long>()
    /** Capability confirmed by the recipient's FCAP. F4 remains opt-in per transfer, while the
     * ordinary binary APUF route stays available for an older four-byte FCAP. */
    private data class BinaryCapability(
        val maxFramePayload: Int,
        val authenticatedDirectSession: Boolean,
    )

    private val binaryCapable = ConcurrentHashMap<String, BinaryCapability>()

    /**
     * K3: получатель принял наше предложение и ответил FCAP: с следующего
     * цикла куски этой передачи идут бинарными APUF-кадрами по прямому
     * QUIC. Вызывается из FileTransferReceiver (событие FCAP).
     */
    suspend fun markBinaryCapable(
        transferIdHex: String,
        maxFramePayload: Int,
        authenticatedDirectSession: Boolean = false,
    ) {
        FileTransferWire.requireValidTransferId(transferIdHex)
        if (maxFramePayload in 1..FileTransferWire.BINARY_MAX_FRAME_PAYLOAD) {
            // A v2 FCAP is delivered after the regular binary hook. Upgrade the same transfer
            // rather than letting the earlier F3 capability permanently mask F4.
            binaryCapable.compute(transferIdHex) { _, existing ->
                when {
                    existing == null -> BinaryCapability(maxFramePayload, authenticatedDirectSession)
                    authenticatedDirectSession -> BinaryCapability(maxFramePayload, true)
                    else -> existing
                }
            }
        }
    }

    /**
     * docs/SWARM_MOBILE.md: прямой режим на узле — UDP (мобильная). APUF-кадры
     * идут только по QUIC: снимаем бинарную метку, чтобы следующий цикл
     * пумпа шёл текстовыми фрагментами (те же данные, но по UDP). Вызывается
     * из FileTransferRouter.binarySend.
     */
    fun demoteBinary(transferIdHex: String) {
        if (binaryCapable.remove(transferIdHex) != null) {
            Log.i(TAG, "Transfer $transferIdHex demoted to text path (peer via UDP)")
        }
    }

    /**
     * Receiver file-ACK: remembers the confirmed contiguous prefix (window advance) and, when the
     * receiver confirms the whole file, flips the transfer COMPLETE. The local chunk copies stay
     * on disk until TTL cleanup; no SENT/DELIVERED claim is inferred from transport accepts.
     */
    suspend fun onReceiverAck(transferIdHex: String, contiguousChunks: Long) {
        FileTransferWire.requireValidTransferId(transferIdHex)
        if (contiguousChunks < 0L) return
        mutex.withLock {
            val transfer = transferDao.getTransfer(transferIdHex) ?: return
            if (transfer.direction != "OUTGOING" || transfer.state == "COMPLETE") return
            if (contiguousChunks > transfer.chunkCount) return
            val current = ackedContiguous[transferIdHex] ?: 0L
            if (contiguousChunks > current) {
                ackedContiguous[transferIdHex] = contiguousChunks
            }
            if (contiguousChunks == transfer.chunkCount) {
                advance(transfer, newState = "COMPLETE")
                Log.i(TAG, "File transfer COMPLETE by receiver ACK: $transferIdHex")
                OperationalDiagnostics.tracker.fileComplete(false, transfer.totalBytes, nowMs() - transfer.createdAtMs)
                TransferDiagnostics.count(Counters.FILE_COMPLETED)
                TransferDiagnostics.recordSuccess(
                    "file",
                    "отправка подтверждена получателем: " +
                        "${DiagnosticsReport.formatBytes(transfer.totalBytes)}, от начала " +
                        "${DiagnosticsReport.formatDuration((nowMs() - transfer.createdAtMs).coerceAtLeast(0L))}",
                )
            }
        }
    }

    /** Бюджет круга; 0 — без ограничения (тесты проверяют логику, не время). */
    var pumpBudgetMs: Long = PUMP_TIME_BUDGET_MS

    /** Когда текущий круг обязан закончиться (Long.MAX_VALUE — без предела). */
    private var pumpDeadlineAt: Long = Long.MAX_VALUE

    /**
     * Круг упёрся в бюджет, а не закончился сам.
     *
     * Нужен, чтобы [RecipientOfflineException] не выдавал обрыв бюджета за
     * «получателя нет в сети»: иначе передача уходила бы в
     * `WAITING_RECIPIENT`/`CUSTODIED` и мирно ждала получателя, хотя файл
     * просто не успели дослать за 20 секунд.
     *
     * Проверка дедлайна раньше стояла ТОЛЬКО до куска. Один кадр (до 4 КиБ
     * текстом, до 256 КиБ бинарно) мог ждать отправителя сколько угодно: в
     * отчётах `сервер7` это 69 889 411 мс в `файлы` против 738 отказов — круг
     * держал замок насоса минутами.
     */
    private var pumpBudgetExpired: Boolean = false

    suspend fun pumpOnce(): PumpSummary = mutex.withLock {
        var pumped = 0
        var packets = 0
        var failures = 0
        val now = nowMs()
        // Дедлайн круга: один медленный собеседник не должен держать замок
        // насоса и не давать двигаться остальным передачам. В отчёте `сервер3`
        // (2026-11-21) `op=file_pump max_ms=190 747` при `in_flight=0` — один
        // круг шёл больше трёх минут. Остаток подхватит следующий круг:
        // идентификаторы кадров детерминированы, повтор ничего не дублирует.
        pumpDeadlineAt = if (pumpBudgetMs > 0) now + pumpBudgetMs else Long.MAX_VALUE
        pumpBudgetExpired = false
        try {
            for (transfer in transferDao.getActiveOutgoing(now)) {
                if (!shouldPumpNow(transfer.transferId, now)) continue
                if (pumpBudgetExpired || nowMs() > pumpDeadlineAt) {
                    if (!pumpBudgetExpired) {
                        Log.i(TAG, "File pump budget reached; remaining transfers wait for the next cycle")
                    }
                    pumpBudgetExpired = true
                    break
                }
                if (lastPumpAt.containsKey(transfer.transferId)) OperationalDiagnostics.tracker.count(OperationalCounter.FILE_RETRY)
                lastPumpAt[transfer.transferId] = now
                lastPumpAcked[transfer.transferId] = ackedContiguous[transfer.transferId] ?: 0L
                val result = runCatching { pumpTransfer(transfer) }
                result.getOrNull()?.let { pumped++; packets += it }
                if (result.isFailure) {
                    val error = result.exceptionOrNull()
                    if (error is java.net.SocketTimeoutException || error is java.util.concurrent.TimeoutException) OperationalDiagnostics.tracker.count(OperationalCounter.FILE_TIMEOUT)
                    if (error is ClearedTransferException) {
                        Log.i(TAG, "Cleared file transfer stopped")
                    } else if (error is PumpBudgetExhausted) {
                        // Не отказ: передача продолжится следующим кругом.
                        Log.i(TAG, "File pump budget reached mid-transfer; the rest goes in the next cycle")
                    } else if (error is RecipientOfflineException) {
                        OperationalDiagnostics.tracker.count(OperationalCounter.FILE_WAIT_ATTEMPTS)
                        // Файл уже у хранителя: получатель заберёт у него, а мы
                        // лишь изредка пробуем напрямую - состояние остаётся
                        // «у хранителя», а не «ждём получателя».
                        val waitState = if (transfer.custodianNodeId.isNotBlank()) "CUSTODIED" else "WAITING_RECIPIENT"
                        advance(transfer, newState = waitState)
                        Log.i(TAG, "Transfer ${transfer.transferId} waiting for recipient online ($waitState)")
                    } else {
                        failures++
                        Log.w(TAG, "File transfer pump failed for ${transfer.transferId}: ${error?.message}")
                        TransferDiagnostics.count(Counters.FILE_FAILED)
                        TransferDiagnostics.recordWarning(
                            "file",
                            "отправка не удалась: ${error?.message ?: "причина неизвестна"}",
                        )
                    }
                }
            }
        } finally {
            pumpDeadlineAt = Long.MAX_VALUE
            pumpBudgetExpired = false
        }
        return PumpSummary(pumped, packets, failures)
    }

    private suspend fun pumpTransfer(transfer: FileTransferEntity): Int {
        val transferIdHex = transfer.transferId
        val cleared = prepareClearGuard(transfer)
        if (cleared()) throw ClearedTransferException()
        val manifestBytes = chunkStore.readManifest(transferIdHex)
            ?: throw IllegalStateException("Manifest missing for $transferIdHex")
        val keyEnvelope = chunkStore.readKeyEnvelope(transferIdHex)
            ?: throw IllegalStateException("Key envelope missing for $transferIdHex")
        val ownBinding = ownBindingProvider()
            ?: throw IllegalStateException("Local file exchange binding unavailable")
        var sentPackets = 0

        // 1) Offer (idempotent message IDs; mesh dedups re-pushed fragments).
        sentPackets += sendItem(
            FileTransferPacketCodec.Type.OFFER,
            transferIdHex,
            itemIndex = 0L,
            payload = FileOfferPdu.encode(manifestBytes, keyEnvelope, ownBinding),
            messageIdFor = { fragment -> FileTransferWire.offerMessageId(transferIdHex, fragment) },
            transfer = transfer,
            cleared = cleared,
        )

        // 2) Windowed chunks beyond the receiver-confirmed contiguous prefix.
        val acked = ackedContiguous[transferIdHex] ?: 0L
        if (transfer.chunkCount > 0L && acked >= transfer.chunkCount) return sentPackets
        // K3: получатель подтвердил FCAP — куски уезжают бинарными
        // APUF-кадрами, окно меряется байтами, а не фрагментами.
        val useBinary = binaryTransport != null && binaryCapable.containsKey(transferIdHex)
        val fragmentsPerChunk = maxOf(
            1,
            (transfer.chunkSize + FileTransferChunkStore.AEAD_TAG_BYTES +
                FileTransferPacketCodec.MAX_FRAGMENT_PAYLOAD_BYTES - 1) /
                FileTransferPacketCodec.MAX_FRAGMENT_PAYLOAD_BYTES,
        )
        // Гигабайтные файлы: большие чанки (≥1 МиБ) получают расширенное окно —
        // данные льются потоком, а не по капле; мелкие остаются консервативными.
        val inflightBudget = if (transfer.chunkSize >= LARGE_CHUNK_BYTES) {
            MAX_INFLIGHT_MESSAGES_LARGE
        } else {
            MAX_INFLIGHT_MESSAGES
        }
        val windowChunks = if (useBinary) {
            // Связующее окно QUIC — пара мегабайт: слать больше — значит
            // просто остановиться на пото-контроле. Получатель гонит ACK
            // на каждый собранный кусок, окно движется быстро.
            maxOf(
                1L,
                BINARY_INFLIGHT_BYTES /
                    (transfer.chunkSize.toLong() + FileTransferChunkStore.AEAD_TAG_BYTES).coerceAtLeast(1L),
            )
        } else {
            maxOf(1L, (inflightBudget / fragmentsPerChunk).toLong())
        }
        val windowEnd = minOf(transfer.chunkCount, acked + windowChunks)
        for (chunkIndex in acked until windowEnd) {
            if (cleared()) throw ClearedTransferException()
            // Круг насоса ограничен: остаток окна уедет следующим кругом
            // (состояние останется TRANSFERRING, идентификаторы кусков те же).
            if (nowMs() > pumpDeadlineAt) {
                pumpBudgetExpired = true
                break
            }
            val ciphertext = chunkStore.readEncryptedChunk(transferIdHex, chunkIndex)
                ?: throw IllegalStateException("Chunk $chunkIndex missing for $transferIdHex")
            try {
                sentPackets += if (useBinary) {
                    try {
                        sendBinaryChunk(transfer, transferIdHex, chunkIndex, ciphertext, cleared)
                    } catch (_: RecipientOfflineException) {
                        // Прямой кадр оборвался: тот же кусок — текстовым путём
                        // (LAN / брокер). Иначе фото зависает на половине, а
                        // отправитель уже считает «всё ушло».
                        sendItem(
                            FileTransferPacketCodec.Type.CHUNK,
                            transferIdHex,
                            itemIndex = chunkIndex,
                            payload = ciphertext,
                            messageIdFor = { fragment ->
                                FileTransferWire.chunkMessageId(transferIdHex, chunkIndex, fragment)
                            },
                            transfer = transfer,
                            cleared = cleared,
                        )
                    }
                } else {
                    sendItem(
                        FileTransferPacketCodec.Type.CHUNK,
                        transferIdHex,
                        itemIndex = chunkIndex,
                        payload = ciphertext,
                        messageIdFor = { fragment ->
                            FileTransferWire.chunkMessageId(transferIdHex, chunkIndex, fragment)
                        },
                        transfer = transfer,
                        cleared = cleared,
                    )
                }
            } finally {
                ciphertext.fill(0)
            }
        }

        if (cleared()) throw ClearedTransferException()
        // «SENT» = все кадры хотя бы раз отданы транспорту. Если круг кончился
        // на бюджете, это неправда: остаток окна ещё не уходил, и передача
        // должна остаться TRANSFERRING (раньше она объявлялась SENT, хотя
        // уехал один кусок из сорока).
        val targetState = if (!pumpBudgetExpired && windowEnd >= transfer.chunkCount) "SENT" else "TRANSFERRING"
        if (transfer.state != targetState || targetState == "TRANSFERRING") {
            advance(transfer, newState = targetState, errorCode = transfer.errorCode)
        }
        return sentPackets
    }

    private suspend fun sendItem(
        type: FileTransferPacketCodec.Type,
        transferIdHex: String,
        itemIndex: Long,
        payload: ByteArray,
        messageIdFor: (Int) -> String,
        transfer: FileTransferEntity,
        cleared: () -> Boolean,
    ): Int {
        val transferId = hexToBytes(transferIdHex)
        val fragments = FileTransferPacketCodec.fragment(type, transferId, itemIndex, payload)
        for ((fragmentIndex, encodedFragment) in fragments.withIndex()) {
            if (cleared()) throw ClearedTransferException()
            if (nowMs() > pumpDeadlineAt) {
                // Бюджет круга кончился ВНУТРИ передачи. Это не «получателя нет
                // в сети»: пакеты уже уходят, остаток окна уедет следующим
                // кругом (идентификаторы те же, повтор идемпотентен).
                pumpBudgetExpired = true
                throw PumpBudgetExhausted()
            }
            val text = FileTransferWire.encodeEncodedPacket(encodedFragment)
            // Сначала прямой путь (LAN/UDP/QUIC). Если его нет — durable
            // брокер: иначе при пропавшем «в сети» фото остаётся на 3/6,
            // хотя отправитель уже показал «ушло».
            var delivered = false
            if (directTransport != null) {
                val startedAt = nowMs()
                delivered = directTransport.invoke(transfer.peerNodeId, text)
                runCatching {
                    onDirectSend(
                        transfer.peerNodeId,
                        text.length.toLong(),
                        (nowMs() - startedAt).coerceAtLeast(1),
                        delivered,
                    )
                }
            }
            if (!delivered) {
                if (cleared()) throw ClearedTransferException()
                delivered = transport.send(
                    messageIdFor(fragmentIndex),
                    transfer.chatId,
                    transfer.peerNodeId,
                    text,
                )
                if (!delivered) {
                    // Бюджет ловим первым: если круг уже просрочен, «не
                    // доставлено» ничего не говорит о собеседнике.
                    if (nowMs() > pumpDeadlineAt) {
                        pumpBudgetExpired = true
                        throw PumpBudgetExhausted()
                    }
                    Log.i(TAG, "Recipient not reachable — pausing transfer")
                    throw RecipientOfflineException(transfer.transferId)
                }
            }
        }
        return fragments.size
    }

    /**
     * K3: весь зашифрованный кусок — бинарными APUF-кадрами по прямому
     * QUIC (без base64, без потолка брокера). Кусок делится на диапазоны
     * под лимит кадра получателя; каждый диапазон — отдельный стрим, и
     * порядок не важен: приёмник клеит их по (chunkIndex, offset, len).
     *
     * Возвращает число кадров. Любое недоставленное — [RecipientOfflineException]
     * (как в текстовом пути): передача замирает и повторится со следующего
     * цикла; принятые диапазоны приёмник просто перезапишет (идемпотентно).
     */
    private fun sendBinaryChunk(
        transfer: FileTransferEntity,
        transferIdHex: String,
        chunkIndex: Long,
        ciphertext: ByteArray,
        cleared: () -> Boolean,
    ): Int {
        val transport = checkNotNull(binaryTransport) { "binary transport unset" }
        val capability = binaryCapable[transferIdHex]
            ?: BinaryCapability(FileTransferWire.BINARY_MAX_FRAME_PAYLOAD, false)
        val maxFramePayload = capability.maxFramePayload
        val maxRange = (maxFramePayload - FileTransferWire.BINARY_CHUNK_PREFIX_BYTES)
            .coerceIn(1, maxFramePayload)
        // The high bit is a local FFI preference only. Rust strips it before it ever reaches an
        // APUF frame, and falls back to the existing direct path if its F4 prerequisites are absent.
        val ciphertextLengthForTransport = ciphertext.size or
            if (capability.authenticatedDirectSession) {
                FileTransferWire.F4_PREFERRED_CIPHERTEXT_LENGTH_FLAG
            } else {
                0
            }
        val startedAt = nowMs()
        var ok = false
        var frames = 0
        try {
            var offset = 0
            while (offset < ciphertext.size) {
                if (cleared()) throw ClearedTransferException()
                if (nowMs() > pumpDeadlineAt) {
                    pumpBudgetExpired = true
                    throw PumpBudgetExhausted()
                }
                val end = minOf(ciphertext.size, offset + maxRange)
                val range = ciphertext.copyOfRange(offset, end)
                val delivered = runCatching {
                    transport.invoke(
                        transfer.peerNodeId,
                        transferIdHex,
                        chunkIndex,
                        offset,
                        ciphertextLengthForTransport,
                        range,
                    )
                }.getOrDefault(false)
                if (capability.authenticatedDirectSession) {
                    // Только служебные факты: в отчёте не должно быть ни
                    // шифротекста, ни имён, ни ключей, ни адресов. Счётчики
                    // растут на каждом диапазоне, а в журнал попадает лишь
                    // каждый 16-й - иначе передача вытеснила бы из журнала
                    // всё остальное (см. TransferDiagnostics.recordProgress).
                    val bytes = range.size.toLong()
                    if (delivered) {
                        TransferDiagnostics.count(Counters.F4_BYTES_SENT, bytes)
                        TransferDiagnostics.recordProgress(
                            key = Counters.F4_RANGES_SENT,
                            everyN = 16,
                            area = "F4",
                            detail = {
                                "прямой канал: отдан кусок=$chunkIndex смещение=$offset " +
                                    "байт=${range.size}"
                            },
                        )
                    } else {
                        TransferDiagnostics.count(Counters.F4_RANGE_FAILURES)
                        TransferDiagnostics.recordWarning(
                            "F4",
                            "прямой канал не принял диапазон (кусок=$chunkIndex смещение=$offset) — " +
                                "передача встала на паузу",
                        )
                    }
                }
                if (!delivered) {
                    if (nowMs() > pumpDeadlineAt) {
                        pumpBudgetExpired = true
                        throw PumpBudgetExhausted()
                    }
                    Log.i(TAG, "Recipient not directly reachable (binary) — pausing transfer")
                    throw RecipientOfflineException(transferIdHex)
                }
                frames++
                offset = end
            }
            ok = true
            return frames
        } finally {
            // Скорость и надёжность узла берём из настоящей отправки —
            // весь кусок одним наблюдением (аналог фрагментного пути).
            runCatching {
                onDirectSend(
                    transfer.peerNodeId,
                    ciphertext.size.toLong(),
                    (nowMs() - startedAt).coerceAtLeast(1),
                    ok,
                )
            }
        }
    }

    private suspend fun advance(
        transfer: FileTransferEntity,
        newState: String,
        errorCode: String? = null,
    ) {
        val updated = transferDao.advanceProgress(
            transferId = transfer.transferId,
            state = newState,
            completedChunks = transfer.completedChunks,
            transferredBytes = transfer.transferredBytes,
            updatedAtMs = nowMs(),
            errorCode = errorCode,
        )
        if (updated != 1) {
            Log.w(TAG, "State flip to $newState rejected for ${transfer.transferId}")
        }
    }

    private fun shouldPumpNow(transferIdHex: String, now: Long): Boolean {
        val last = lastPumpAt[transferIdHex] ?: return true
        val acked = ackedContiguous[transferIdHex] ?: 0L
        if (acked > 0L && lastPumpAcked[transferIdHex] != acked) return true
        return now - last >= REPUMP_INTERVAL_MS
    }

    private fun hexToBytes(transferIdHex: String): ByteArray =
        ByteArray(16) { index ->
            transferIdHex.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }

    companion object {
        private const val TAG = "FileTransferSender"
        const val MAX_INFLIGHT_MESSAGES = 120
        const val MAX_INFLIGHT_MESSAGES_LARGE = 360
        const val LARGE_CHUNK_BYTES = 1024 * 1024
        // 30s: re-pumps are cheap (deterministic IDs, local dedup) and lossy channels open
        // short windows — the 2-minute cadence kept transfers waiting far longer than needed.
        const val REPUMP_INTERVAL_MS = 30_000L
        /**
         * Сколько один круг насоса поймает передач по стене времени.
         *
         * 20 секунд — это ещё быстрый шаг (`ServiceIdleCadence`), поэтому
         * следующий круг придёт вовремя, но один медленный собеседник больше
         * не держит все остальные передачи. Замок насоса отпускается.
         */
        const val PUMP_TIME_BUDGET_MS = 20_000L
        // K3: сколько шифртекста (без обёртки кадра) допускается в полёте
        // по бинарному каналу. Жёсткий предел всё равно держит пото-контроль
        // QUIC; это лишь окно нашего насоса, чтобы писать вперёд на разумную
        // длину, а не «на весь файл».
        const val BINARY_INFLIGHT_BYTES = 2 * 1024 * 1024
    }
}
