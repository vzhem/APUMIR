package com.vladimir.messenger.data.push

/**
 * Что сделать с паузами пробуждения после ОДНОЙ попытки.
 *
 * Пробуждение вызывается на каждую отправку и на каждый круг досылки, поэтому
 * решение «поставить паузу / снять паузу / не трогать» принимается десятки раз
 * в минуту. Пока эта развилка жила внутри Android-объекта, её нельзя было
 * проверить: в отчёте владельца на `v11.74.560` она дала `пробуждения=2314`
 * при семи собеседниках, которые эпоху уже присылали, и `просьб_об_эпохе=421`.
 *
 * Правило одно и его легко переврать, поэтому оно вынесено сюда и покрыто
 * `WakePausePolicyTest`:
 *
 * - маршрута нет (`NoPeerEpoch`, любая причина) — пауза «эпохи нет»;
 * - доверия нет (`NotRegistered`) — пауза «доверия нет»;
 * - служба ПРИНЯЛА заявку (`Accepted`) — обе паузы снимаются;
 * - всё остальное (`WithinBudget`, `Skipped`, `Unavailable`) — паузы НЕ
 *   трогаются, потому что о доверии и об эпохе такой исход не говорит ничего.
 *
 * Последний пункт и был дефектом: `WithinBudget` попадал в ветку «снять всё»,
 * и каждый круг досылки обнулял десятиминутную паузу, после чего телефон снова
 * шёл в резолвер доверия и снова просил эпоху.
 */
internal object WakePausePolicy {

    /** Что именно сделать с паузами этой пары. */
    enum class Action {
        /** Пауза «эпохи нет» на [WakePausePolicy.noEpochMs]. */
        HOLD_NO_EPOCH,

        /** Пауза «доверия нет» на [WakePausePolicy.noTrustMs]. */
        HOLD_NO_TRUST,

        /** Маршрут есть и принят: обе паузы снимаются. */
        CLEAR,

        /** Исход ничего не говорит о причине: паузы остаются как были. */
        KEEP,
    }

    /**
     * Нужно ли просить эпоху после этого удержания.
     *
     * Просить имеет смысл только при `epoch_missing`: записи нет вовсе, и её
     * появление — на стороне собеседника. `epoch_unreadable` — запись есть, но
     * не сошлась с привязками: это наша поломка, просьба её не исправит, а
     * превращается в повторяющийся кадр.
     */
    fun shouldRequestEpoch(detail: String): Boolean = detail == "epoch_missing"

    fun decide(outcome: PushWakePublish.Outcome): Action = when (outcome) {
        PushWakePublish.Outcome.NoPeerEpoch -> Action.HOLD_NO_EPOCH
        PushWakePublish.Outcome.NotRegistered -> Action.HOLD_NO_TRUST
        PushWakePublish.Outcome.Accepted -> Action.CLEAR
        // Перечислены явно, а не «else»: новый исход обязан попасть сюда
        // осознанно, а не унаследовать «снять все паузы» по умолчанию.
        PushWakePublish.Outcome.WithinBudget,
        PushWakePublish.Outcome.Skipped,
        PushWakePublish.Outcome.Unavailable -> Action.KEEP
    }

    /** Пауза «эпохи нет»: десять минут. */
    const val noEpochMs: Long = 10 * 60_000L

    /** Пауза «доверия нет»: час. */
    const val noTrustMs: Long = 60 * 60_000L
}
