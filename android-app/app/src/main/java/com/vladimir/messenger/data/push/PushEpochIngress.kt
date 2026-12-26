package com.vladimir.messenger.data.push

import android.content.Context
import java.util.concurrent.CancellationException
import java.util.logging.Logger

/**
 * The narrow, authenticated exception to the push-control quarantine.
 *
 * Every receive path in `CoreServerService` throws away the reserved
 * `APUPUSH…` family, because a plaintext service packet must never reach a chat,
 * create a contact, mirror, ACK or run another handler. This object exists so
 * exactly one case can be handled instead of dropped: a *sealed* envelope that
 * opens under our own key, whose embedded sender binding is the pinned key of
 * the claimed sender, and whose plaintext is an epoch packet for this pair.
 *
 * It returns true only when the packet was recognised as an epoch packet — the
 * caller must then drop it from the chat path. Any doubt (unsealed, unknown
 * sender, failed open, unreadable journal) returns false, which keeps the old
 * quarantine behaviour.
 *
 * With the feature disabled in this build it returns false before reading a
 * journal, a pin or the database.
 */
internal object PushEpochIngress {

    suspend fun accept(context: Context, senderId: String, wire: String): Boolean {
        if (senderId.isBlank() || wire.isBlank()) return false
        val app = context.applicationContext
        if (!PushServiceLocator.enabled(app)) return false
        return try {
            val importer = PushServiceLocator.shared(app).epochImport ?: return false
            val outcome = importer.import(senderId, wire)
            // Every outcome is recorded, because "the peer never offered" and
            // "the peer offered and we refused" look identical in a report that
            // only counts stored epochs.
            PushDiagnostics.noteEpochImport(
                applied = outcome == PushEpochImport.Outcome.APPLIED,
                duplicate = outcome == PushEpochImport.Outcome.DUPLICATE,
                reason = when (outcome) {
                    PushEpochImport.Outcome.APPLIED -> "applied"
                    PushEpochImport.Outcome.DUPLICATE -> "duplicate"
                    PushEpochImport.Outcome.REJECTED -> "rejected"
                    PushEpochImport.Outcome.NOT_APPLICABLE -> "not_applicable"
                    PushEpochImport.Outcome.UNAVAILABLE -> "unavailable"
                },
            )
            val accepted = outcome == PushEpochImport.Outcome.APPLIED ||
                outcome == PushEpochImport.Outcome.DUPLICATE
            // В ответ на его эпоху отправляем свою: без этого телефон, который
            // только слушает, остаётся небудимым — у нас есть КУДА будить, а у
            // него нашего адреса нет. Одного направления теперь достаточно,
            // чтобы обмен состоялся (владелец 2026-11-18).
            //
            // Отвечаем только на НОВУЮ эпоху. На повтор отвечать нельзя: два
            // телефона начинают отвечать друг другу на каждый кадр, и в отчёте
            // 536 это видно как «принято=105» при пяти собеседниках — вместе с
            // очередью из своих кадров, которую никто не подтверждал.
            //
            // Ждать «эпохи нет» при повторе тоже нельзя: повтор доказывает
            // ровно то же, что и применение — у собеседника эпоха ЕСТЬ и она
            // та же. Отчёт `сервер7` (2026-11-22): `эпоха_чужая: повтор=1132`
            // при `просьб_об_эпохе=65`; паузы снимались только на `APPLIED`,
            // хотя повтор приходит в каждом круге, — и просьба об эпохе уходила
            // к собеседнику, который её уже прислал.
            if (accepted) {
                // Повтор той же эпохи подтверждает адрес, но не должен
                // размораживать объявления и пробуждения (см.
                // notePeerEpochLearned): иначе каждый повтор разрешал новый
                // виток кадров — петля из отчёта 2026-12-22.
                PushWakePublish.notePeerEpochLearned(
                    senderId,
                    fresh = outcome == PushEpochImport.Outcome.APPLIED,
                )
            }
            if (outcome == PushEpochImport.Outcome.APPLIED) {
                // Новая эпоха может означать переустановку: наш прежний адрес
                // остался на том берегу, но не в новом журнале. Снимаем только
                // активный ограничитель, чтобы ответ ушёл сразу; повторы
                // по-прежнему не вызывают ответа (см. notePeerEpochApplied).
                PushEpochPublish.notePeerEpochApplied(senderId)
                com.vladimir.messenger.service.announceOwnEpoch(app, senderId)
            }
            accepted
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Keep the packet quarantined; never log the sender or the packet.
            Logger.getLogger("PushEpochIngress").warning("Epoch ingress failed")
            false
        }
    }
}
