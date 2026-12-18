package com.vladimir.messenger.data.diagnostics

/**
 * Раздел [push] отчёта «Логи». Вынесен рядом с `DiagnosticsReport.kt`, чтобы не
 * растить god-файл (контракт `check-god-files.py`).
 *
 * Зачем раздел нужен: провал теста на двух телефонах (v11.74.512) дал отчёт, в
 * котором о push не было ни строки, поэтому «приём выключен» выглядел как
 * «тихое приложение». Раздел показывает, на каком из трёх шагов оборвалось:
 * приём включён → маршрут зарегистрирован → сигнал пришёл и был обработан.
 *
 * Приватность: счётчики, перечисления, отметки времени — без токена,
 * отпечатка, маршрута и идентификаторов.
 *
 * Файл чистый (без Android), поэтому компилируется тем же JVM-прогоном, что и
 * `DiagnosticsReport.kt`, и раздел проверяется до выпуска, а не на телефоне.
 */
/**
 * Грубая фаза регистрации в push-службе: только эти значения, без адресов и кодов.
 */
enum class PushPhase {
    UNKNOWN, DISABLED, NOT_CONFIGURED, NO_PLAY_SERVICES, REGISTERED, PARTIAL, FAILED,
    /** Регистрировать было некого: ни одного собеседника с закреплением. */
    NO_TARGETS,
}

/** Итог последней попытки разбудить собеседника. */
enum class PushWakeOutcome {
    NONE, ACCEPTED, WITHIN_BUDGET, NOT_REGISTERED, UNAVAILABLE, SKIPPED,
    /**
     * Собеседник ещё не присылал свою эпоху, поэтому адресовать пробуждение
     * нечем. Отдельно от [NOT_REGISTERED]: там не готова своя регистрация,
     * здесь — нечего адресовать на его стороне.
     */
    NO_PEER_EPOCH,
}

/**
 * Снимок состояния push для отчёта. Чистый JVM-тип: ни Android, ни Firebase, ни
 * секретов. Значения собирает `PushDiagnostics` (Android), печатает [appendPush].
 */
data class PushSnapshot(
    val gateOpen: Boolean,
    /** Принимает ли сборка входящие сигналы вообще. */
    val receiveEnabled: Boolean,
    /** Записан ли отпечаток токена (сам токен сюда не попадает). */
    val tokenRecorded: Boolean,
    /**
     * Задан ли адрес службы в этой сборке.
     *
     * Факт сборки, а не состояние: если он ложен, гейт открыт быть не может, и
     * никакая регистрация не состоится. Отдельная строка нужна потому, что
     * «гейт закрыт» и «адрес не задан» — разные причины, и обе выглядят как
     * пустой раздел.
     */
    val endpointConfigured: Boolean,
    /** Сколько маршрутов в индексе; null — индекс не читается. */
    val registeredRoutes: Int?,
    val phase: PushPhase,
    /**
     * Why the last registration pass ended where it did.
     *
     * Separate from [phase] on purpose: `failed` used to name a service
     * refusal, an unreachable network and an unprepared exchange key at once,
     * so the hint below it listed all three and answered none. This is the one
     * line that says which of them actually happened.
     */
    val registrationReason: PushRegisterReason = PushRegisterReason.NONE,
    /**
     * Чем именно отказало локальное хранилище регистрации; null — отказа не было
     * или его причина не записана этой сборкой.
     *
     * Одной строки `причина=storage_unavailable` не хватало: она одинаково
     * называла кончившееся место, отозванный ключ защиты и неоткрывающуюся
     * базу. Это фиксированный код, без пути файла и текста исключения.
     */
    val storageReason: String? = null,
    val lastRegisterAtMs: Long,
    val signalsReceived: Long,
    val signalsRejected: Long,
    val lastSignalAtMs: Long,
    val wakeAttempts: Long,
    /**
     * Сколько попыток реально дошло до службы (принята или отказ).
     *
     * [wakeAttempts] включает и погашенные бюджетом `within_budget`, которые до
     * сети не идут: 30 722 при 16 принятых читались как поток запросов
     * (отчёты server7/server10, 2026-12-18). Это число отвечает на вопрос
     * «сколько отправлено на самом деле».
     */
    val wakeNetworkAttempts: Long = 0L,
    val lastWake: PushWakeOutcome,
    val lastWakeAtMs: Long,
    /**
     * Когда входящий сигнал нашёл ЖИВОЙ процесс и ядро подтолкнули на месте.
     *
     * Отдельно от [lastWakeAtMs] намеренно: «пробуждение» в этом разделе — это
     * запрос к службе ради СОБЕСЕДНИКА (исходящее), а здесь — вход на своём
     * телефоне. Ноль значит «не случалось».
     */
    val inProcessWakeAtMs: Long = 0L,
    /** Когда вместо этого пришлось ставить фоновую задачу (ядра не было). */
    val workerWakeAtMs: Long = 0L,
    /**
     * Код последней неудачи с токеном провайдера, если она была.
     *
     * Только фиксированное имя (`SERVICE_NOT_AVAILABLE`, `unknown`, …): причина
     * в виде текста исключения унесла бы в отчёт идентификаторы проекта.
     */
    val tokenError: String? = null,
    val inboxPending: String,
    /**
     * Сколько эпох собеседников лежит в защищённом журнале; null — не читается.
     *
     * Это вторая половина адреса: без эпохи собеседника пробуждение некуда
     * отправить, и ноль объясняет «зарегистрирован, а сигналов нет» лучше
     * любого предположения.
     */
    val peerEpochs: Int? = null,
    /** Когда последний раз проверяли /health; 0 — не проверяли. */
    val endpointCheckedAtMs: Long = 0L,
    /** Когда служба последний раз ПРИНИМАЛА запрос на пробуждение; 0 — не было. */
    val lastWakeAcceptedAtMs: Long = 0L,
    /** null — проверка доступности службы не проводилась. */
    val endpointReachable: Boolean?,
    val lastError: String,
    /**
     * Как уходил НАШ анонс эпохи: сколько раз через обычное сообщение, сколько
     * через ящик и сколько раз не ушло вовсе.
     *
     * Без этих счётчиков «эпох_собеседников=0» на обеих сторонах читается
     * одинаково, хотя причины разные: анонс не отправлялся, отправлялся и не
     * дошёл, или дошёл и был отвергнут при приёме.
     */
    val epochOfferMessage: Long = 0L,
    val epochOfferMailbox: Long = 0L,
    val epochOfferBlocked: Long = 0L,
    /** Фиксированное имя причины, по которой анонс не ушёл; `-` — не было. */
    val epochOfferBlockReason: String = "-",
    /** Что стало с анонсами собеседников при приёме. */
    val epochImportApplied: Long = 0L,
    /** Повтор уже принятой эпохи: обмен был, нового адреса не было. */
    val epochImportDuplicate: Long = 0L,
    val epochImportRejected: Long = 0L,
    /** Фиксированное имя последней причины отказа приёма; `-` — не было. */
    val epochImportReason: String = "-",
    /**
     * Сколько раз объявление эпохи не ушло из-за отсутствия строки чата: обычный
     * путь ядра (единственный, который переживает заморозку) без неё недоступен.
     */
    val epochOfferNoChat: Long = 0L,
    /** Сколько раз мы просили собеседника прислать его эпоху. */
    val epochRequests: Long = 0L,
    /**
     * Сколько просьб погасил ограничитель на пару, не отправив кадр.
     *
     * «Просили N» отвечает, сколько ушло. Это число отвечает, сколько раз
     * телефон чуть не начал тот же круг заново. Одно без другого не проверяет
     * ограничитель: снаружи он выглядит просто как «просьб стало меньше».
     */
    val epochRequestsThrottled: Long = 0L,
    /** Когда просили последний раз; 0 — не просили. */
    val lastEpochRequestAtMs: Long = 0L,
    /** Почему доверие к собеседнику не сложилось в последней попытке побудки. */
    val lastWakeDetail: String = "-",
    /**
     * Сколько раз маршрут восстанавливали по триггеру и когда.
     *
     * `фаза=registered` — это ЛОКАЛЬНАЯ фаза. Серверная регистрация живёт
     * 30 суток, и телефон, вернувшийся из месячного офлайна, показывал
     * `registered` при давно истёкшем маршруте. Число отвечает на вопрос
     * «восстановление вообще запускалось?», имя — на какой из трёх триггеров
     * (`start` / `network` / `mailbox_403`).
     */
    val recoveryTriggers: Long = 0L,
    val lastRecovery: String = "-",
    val lastRecoveryAtMs: Long = 0L,
    /** Исходящие попытки разбудить недоступных участников групп и каналов. */
    val groupWakeAttempts: Long = 0L,
    /** Сколько из них принято службой (202 Accepted; не равно доставке). */
    val groupWakeAccepted: Long = 0L,
    val recentStages: List<Pair<Long, String>> = emptyList(),
)

/**
 * `DiagnosticsFacts.push`: единственный раздел, где видно, дошёл ли сигнал.
 *
 * `0 сигналов` при открытом гейте и `off` приёме — это и есть диагноз.
 */
internal fun StringBuilder.appendPush(facts: DiagnosticsFacts) {
    val push = facts.push
    appendLine("[push]")
    if (push == null) {
        appendLine("состояние=нет данных: раздел не собран в этом отчёте")
        appendLine()
        return
    }
    appendLine("гейт=${if (push.gateOpen) "открыт" else "закрыт"}")
    appendLine("приём=${if (push.receiveEnabled) "on" else "off"}")
    appendLine("адрес_службы=${if (push.endpointConfigured) "задан" else "НЕ ЗАДАН"}")
    appendLine("токен=${if (push.tokenRecorded) "записан" else "нет"}")
    if (!push.tokenRecorded && !push.tokenError.isNullOrBlank()) {
        appendLine("причина_отказа_токена=${push.tokenError}")
    }
    appendLine("маршрутов=${push.registeredRoutes ?: "не читается"}")
    appendLine("фаза=${push.phase.name.lowercase()} (локальный статус, не проверка доставки push)")
    // Одна подсказка на самую частую путаницу: «failed» без пояснения читается
    // и как «сервер отказал», и как «регистрировать было некого».
    when (push.phase) {
        PushPhase.NO_TARGETS -> appendLine(
            "  ↳ регистрировать некого: ни у одного собеседника нет закрепления",
        )
        PushPhase.FAILED -> if (push.registrationReason == PushRegisterReason.NONE) appendLine(
            "  ↳ регистрация не завершена; точный шаг не записан",
        )
        else -> Unit
    }
    appendLine("последний_статус_регистрации=${agoOrNever(facts.createdAtMs, push.lastRegisterAtMs)}")
    // Маршрут на сервере живёт 30 суток, а локальная фаза об этом не знает.
    // Строка отвечает, запускалось ли восстановление и по какому поводу; если
    // не запускалось ни разу, месячный офлайн выглядит как «registered».
    if (push.recoveryTriggers > 0L) {
        appendLine(
            "восстановление_маршрута=${push.recoveryTriggers} раз · " +
                "последнее=${triggerView(push.lastRecovery)} " +
                "(${agoOrNever(facts.createdAtMs, push.lastRecoveryAtMs)})",
        )
    } else if (push.phase == PushPhase.REGISTERED) {
        appendLine("  ↳ восстановление маршрута не запускалось: серверная запись могла истечь молча")
    }
    // Причина печатается рядом с фазой, а не вместо неё: фаза — что вышло, причина — на каком шаге.
    // Раньше "failed" одновременно обозначал и отказ службы, и недоступную сеть, и неготовый ключ обмена,
    // поэтому подсказка выше перечисляла все три сразу — то есть ни одну.
    if (push.registrationReason != PushRegisterReason.NONE) {
        appendLine(
            "причина=${push.registrationReason.name.lowercase()} " +
                "(${push.registrationReason.hint})",
        )
    }
    // «Хранилище отказало» — это три разные поломки под одним словом: кончилось
    // место, отозван ключ защиты, не открывается база. Печатаем только когда
    // причина именно про хранилище: старый код от прошлого отказа иначе лёг бы
    // рядом с уже удачной регистрацией.
    if (push.registrationReason == PushRegisterReason.STORAGE_UNAVAILABLE) {
        val reason = push.storageReason
        appendLine(
            "причина_хранилища=" +
                (reason?.let { "$it (${storageReasonView(it)})" } ?: "не записана"),
        )
    }
    appendLine("сигналов=${push.signalsReceived} · отклонено=${push.signalsRejected}")
    appendLine("  ↳ отметки ниже относятся к последним событиям каждого типа, не обязательно к одному push")
    appendLine("сигнал_назад=${agoOrNever(facts.createdAtMs, push.lastSignalAtMs)}")
    // «Готов принимать» и «меня никто не будил» — разные состояния, и раньше
    // они выглядели одинаково: ноль сигналов при успешной регистрации.
    if (push.phase == PushPhase.REGISTERED && push.signalsReceived == 0L) appendLine(
        "  ↳ телефон не зафиксировал входящих push; были ли попытки отправки, по этому отчёту неизвестно",
    )
    // Прямой ответ на вопрос «разбудили или нет»: раньше этот факт нигде не
    // печатался, и по отчёту нельзя было отличить «сигнала не было» от
    // «сигнал пришёл, но разбудить не удалось».
    appendLine(
        "разбудили_на_месте=" + when (push.inProcessWakeAtMs) {
            0L -> "нет подтверждённого пробуждения на месте"
            else -> "да (${agoOrNever(facts.createdAtMs, push.inProcessWakeAtMs)})"
        },
    )
    if (push.workerWakeAtMs > 0L) {
        // agoOrNever уже говорит «назад»: второй «назад» давал
        // «9 ч 58 мин назад назад» в отчёте 536.
        appendLine("фоновая_задача_пробуждения=${agoOrNever(facts.createdAtMs, push.workerWakeAtMs)} (запрос планировщику, не запуск)")
    }
    // Причина рядом с исходом: not_registered у собеседника без закреплённого
    // ключа и not_registered при неготовом своём ключе обмена — разные поломки.
    val wakeDetail = if (push.lastWakeDetail == "-") "" else " · ${trustView(push.lastWakeDetail)}"
    appendLine(
        "исходящие_попытки_пробуждения=${push.wakeAttempts} · из них в службу=${push.wakeNetworkAttempts} " +
            "(с момента обновления) · последнее=${push.lastWake.name.lowercase()}$wakeDetail " +
            "(${agoOrNever(facts.createdAtMs, push.lastWakeAtMs)})",
    )
    // Отдельно от «пробуждения»: там попытки, здесь — сколько из них служба
    // приняла. Без этой строки «30 попыток» читается и как «30 запросов
    // ушло», и как «30 раз не смогли даже начать».
    //
    // Это ТОЛЬКО про пробуждения. Отчёт CUBOT KINGKONG 9 (2026-12-05): рядом
    // стояли `фаза=failed`, `последний_статус_регистрации=7 с` и `принято_службой=9 дн
    // назад`, хотя регистрация как раз прошла. Читалось как «служба отказала
    // в регистрации», а на самом деле это была дата последнего удачного
    // пробуждения. Теперь пустая метрика и её смысл названы прямо.
    if (push.lastWakeAcceptedAtMs > 0L) {
        appendLine(
            "принято_службой=${agoOrNever(facts.createdAtMs, push.lastWakeAcceptedAtMs)} " +
                "(пробуждение; принятие заявки — не доставка)",
        )
    } else {
        appendLine("принято_службой=не было (ни одно пробуждение служба ещё не приняла)")
    }
    if (push.groupWakeAttempts > 0L) {
        appendLine(
            "пробуждения_групп=${push.groupWakeAttempts} · принято=${push.groupWakeAccepted}",
        )
    }
    val serviceState = when (push.endpointReachable) {
        true -> "отвечала"
        // Недоступность отсюда больше не выводится: отдельная проба /health шла
        // мимо транспорта приложения (и мимо прокси) и объявляла службу
        // недоступной рядом с только что принятой регистрацией.
        false -> "не отвечала"
        null -> "нет записи"
    }
    // Отметка времени обязательна: без неё прошлый ответ читается как текущее
    // состояние службы.
    val probedAt = if (push.endpointCheckedAtMs > 0L) {
        " · отметка ${agoOrNever(facts.createdAtMs, push.endpointCheckedAtMs)}"
    } else {
        ""
    }
    appendLine("служба=$serviceState$probedAt (сохранённое наблюдение, не текущая проверка)")
    appendLine("эпох_собеседников=${push.peerEpochs ?: "не читается"}")
    if (push.peerEpochs == 0) appendLine(
        "  ↳ ни один собеседник ещё не присылал свою эпоху: пробуждение некуда отправить",
    )
    appendLine(
        "эпоха_своя: обычным_сообщением=${push.epochOfferMessage} через_ящик=${push.epochOfferMailbox} " +
            "не_ушла=${push.epochOfferBlocked} (${epochOfferView(push.epochOfferBlockReason)})",
    )
    appendLine(
        "эпоха_чужая: принято=${push.epochImportApplied} отклонено=${push.epochImportRejected} " +
            "(${epochImportView(push.epochImportReason)})",
    )
    // «Принято=105» при пяти собеседниках читалось как сотня обменов. Повтор
    // печатается отдельно: он доказывает, что собеседник жив и шлёт, но нового
    // адреса у него нет (владелец 2026-11-18).
    if (push.epochImportDuplicate > 0L) appendLine(
        "эпоха_чужая: повтор=${push.epochImportDuplicate} (та же эпоха, что уже сохранена)",
    )
    if (push.epochImportApplied == 0L && push.epochImportRejected > 0L) appendLine(
        "  ↳ анонсы доходили, но не прошли проверку: доверие или формат",
    )
    // Симметрия «своё объявлений ≈ чужое повторов» — не обмен, а пинг-понг:
    // просьба об эпохе и объявление — ОДИН кадр, и каждая просьба добавляет
    // durable-копию в relay-очередь. В отчёте 2026-12-04 это 2277 при 2177.
    if (epochLoopSuspected(push.epochOfferMessage, push.epochImportDuplicate)) {
        appendLine(
            "  ↳ число объявлений почти равно числу повторов чужой эпохи: " +
                "просьба и объявление — один кадр, обмен замкнулся; " +
                "это не доставка, а встречные копии",
        )
    }
    if (push.epochOfferNoChat > 0L) appendLine(
        "эпоха_своя: не_ушла_без_чата=${push.epochOfferNoChat} " +
            "(у пары нет строки чата — обычный путь ядра недоступен, остаётся прямой кадр)",
    )
    // Просьба об эпохе — отдельный факт: «эпохи нет» и «просили, ответа нет»
    // чинятся по-разному, и второе почти всегда значит старую сборку на том
    // телефоне (владелец 2026-11-18).
    if (push.epochRequests > 0L || push.epochRequestsThrottled > 0L) appendLine(
        "просьб_об_эпохе=${push.epochRequests} " +
            "(последняя ${agoOrNever(facts.createdAtMs, push.lastEpochRequestAtMs)})" +
            if (push.epochRequestsThrottled > 0L) {
                // Погашенные на месте: сколько раз ограничитель не дал начать
                // тот же круг заново. Рядом с «просили N» это и есть проверка,
                // что ограничитель работает, а не что просьбы просто кончились.
                " · придержано ограничителем=${push.epochRequestsThrottled}"
            } else {
                ""
            },
    )
    appendLine("ящик_пробуждения=${push.inboxPending}")
    appendLine("последняя_ошибка=${push.lastError}")
    appendLine("этапы_push (до 16 исходящих и 32 входящих отметок текущего процесса; время Unix в мс; не квитанции доставки):")
    if (push.recentStages.isEmpty()) appendLine("  нет записей")
    push.recentStages.forEach { (at, stage) -> appendLine("  $at $stage") }
    appendLine()
}

/**
 * Фиксированный код отказа хранилища регистрации → короткая фраза для владельца.
 *
 * Только коды, которые выдаёт `PushRegistrationStore`: другой код здесь не
 * появится, а неизвестное значение честно показывается как «не записана».
 */
internal fun storageReasonView(tag: String): String = when (tag) {
    "sqlite_full" -> "место в хранилище кончилось"
    "sqlite_locked" -> "база занята другим процессом"
    "sqlite_cant_open" -> "файл базы не открывается"
    "sqlite_io" -> "файл базы повреждён или диск недоступен"
    "sqlite" -> "ошибка базы регистраций"
    "keystore" -> "ключ защиты недоступен или отозван"
    "cipher" -> "шифрование или расшифровка не удались"
    "io" -> "файл не читается или не пишется"
    "state" -> "запись или ключ в неверном состоянии"
    "storage" -> "прочий сбой хранилища"
    else -> "причина не записана"
}

/** Фиксированное имя причины отказа анонса → короткая фраза для владельца. */
internal fun epochOfferView(tag: String): String = when (tag) {
    "deferred" -> "ящик отложил отправку"
    "not_ready" -> "своя эпоха не готова к анонсу"
    "throttled" -> "ящик придержал по своему лимиту"
    "failed" -> "служба не приняла анонс"
    "no_mailbox" -> "ящик недоступен, обычное сообщение не ушло"
    "no_text" -> "анонс не собрался из записи"
    "ready" -> "анонс ушёл"
    else -> "-"
}

/** Фиксированное имя причины отказа приёма → короткая фраза. */
internal fun epochImportView(tag: String): String = when (tag) {
    "applied" -> "эпоха собеседника принята"
    "duplicate" -> "повтор уже принятой эпохи"
    "rejected" -> "доверие не совпало"
    "not_applicable" -> "не наш пакет, не запечатан или чужой отправитель"
    "unavailable" -> "хранилище эпох недоступно"
    else -> "-"
}

/**
 * Похоже ли на встречные копии, а не на обмен адресами.
 *
 * Просьба об эпохе и объявление — один и тот же кадр, поэтому у пары, которая
 * просит и получает только повторы, число своих объявлений почти равно числу
 * повторов чужой эпохи. В отчёте 2026-12-04 это 2277 против 2177 (разница
 * 4,4 %), и обе строки стояли рядом без связи — 2277 читалось как «столько
 * адресов доставлено».
 *
 * Порог относительный: абсолютная разница не годится, потому что при сотнях
 * тысяч кадров даже 5 % — это тысячи. Годится только отношение, и только когда
 * оба числа вообще есть.
 */
internal fun epochLoopSuspected(offers: Long, duplicates: Long): Boolean {
    if (offers <= 0L || duplicates <= 0L) return false
    val larger = maxOf(offers, duplicates)
    val smaller = minOf(offers, duplicates)
    // 70 % — граница «почти равно»; ниже уже обычная асимметрия, когда
    // собеседник просто присылает эпоху чаще, чем мы объявляем.
    return smaller * 10L >= larger * 7L
}

/** Какой повод запустил восстановление маршрута: только фиксированные имена. */
internal fun triggerView(tag: String): String = when (tag) {
    "start" -> "запуск приложения"
    "network" -> "вернулась сеть"
    "mailbox_403" -> "ящик ответил 403 (сервер не помнит маршрут)"
    else -> "-"
}

/** Почему доверие к собеседнику не сложилось. */
internal fun trustView(tag: String): String = when (tag) {
    "no_pin" -> "у собеседника нет закреплённого ключа"
    "no_secret" -> "свой ключ обмена не готов"
    "no_binding" -> "своя привязка обмена не готова"
    "no_node" -> "свой узел ещё не известен"
    "same_key" -> "закреплён собственный ключ"
    "bad_key" -> "ключ неподходящего размера"
    "unreadable" -> "хранилище доверия не читается"
    "ready" -> "доверие есть"
    // Почему чужой эпохи нет: «собеседник ещё не присылал» чинится на его
    // телефоне, «запись не совпала с привязками» — на нашем, и раньше это
    // было одно слово no_peer_epoch.
    "epoch_missing" -> "собеседник ещё не присылал свою эпоху"
    "epoch_unreadable" -> "запись эпохи не совпала с привязками этой пары"
    "epoch_revoked" -> "собеседник отозвал свою эпоху"
    "epoch_malformed" -> "эпоха собеседника неполная"
    "no_material" -> "из эпохи не выводится маршрут"
    "signal_not_registered" -> "маршрут не зарегистрирован в бюджете пробуждений"
    // Эпохи нет, но мы уже просили: ждать от собеседника нечего, пока он не
    // обновится или не запустится — это и есть ответ на «почему server67 не
    // будится» (владелец 2026-11-18).
    "epoch_missing_requested" ->
        "эпоху просили — собеседник не ответил (вероятно, старая сборка или приложение не запускалось)"
    "no_chat" -> "у пары нет открытой переписки: обычный путь недоступен"
    // Отчёт v11.74.583 (2026-12-05, Samsung SM-G9980): `пробуждения=10071 ·
    // последнее=unavailable` без единого пояснения. Тег был `no_material`, и
    // он ЕСТЬ в списке выше, но пояснения не появилось. Причина в вызывающем:
    // ветка «служба отказала» (`Attempt(Outcome.Unavailable)` без detail)
    // пишет причину `-`, и `-` неотличим от «старая сборка не записала».
    // Эти два тега закрывают исход, который раньше молчал.
    "wake_rejected_429" -> "служба ограничила частоту (429): пауза у нас, не поломка"
    "wake_rejected_4xx" -> "служба отклонила заявку (4xx): подпись или запрос не подошли"
    "wake_rejected_5xx" -> "нет точной причины: прежняя запись не различает HTTP и сбой соединения"
    "wake_http_503" -> "служба вернула HTTP 503; причина на стороне службы не определена"
    "wake_http_5xx" -> "служба вернула другую ошибку HTTP 5xx"
    "wake_transport_error" -> "сбой запроса без подтверждённого HTTP-ответа (например, DNS, TLS или таймаут)"
    "wake_unexpected_status" -> "неожиданный HTTP-ответ; заявка не подтверждена"
    "wake_failed" -> "исключение до ответа службы (сеть/шифрование)"
    else -> "-"
}

/** «5 мин назад» или «не было»: отсутствие события — тоже факт. */
internal fun agoOrNever(nowMs: Long, atMs: Long): String =
    if (atMs <= 0L) "не было" else "${DiagnosticsReport.formatDuration((nowMs - atMs).coerceAtLeast(0L))} назад"

/**
 * «Своих снято-по-ACK=N» из самой свежей сводки очереди; null — сводки нет.
 *
 * Зеркалит `numericValueAfter` отчёта, потому что это поле читается там же, где
 * печатается, а сам парсер живёт в отдельном файле из-за потолка god-файла.
 */
/** Порог «старейшая своя запись старая»: сутки. */
private const val SLOW_DRAIN_SECS = 24L * 60L * 60L

internal fun relayQueueOwnDrained(lines: List<String>): Long? {
    for (line in lines.asReversed()) {
        if (!line.contains("Relay-очередь: своих=")) continue
        val marker = "снято-по-ACK="
        val at = line.indexOf(marker).takeIf { it >= 0 } ?: continue
        val digits = line.substring(at + marker.length).takeWhile { it.isDigit() }
        digits.toLongOrNull()?.let { return it }
    }
    return null
}

/**
 * Одна строка о разгрузке своей очереди ядра — рядом с push, потому что это тот
 * же вопрос «дойдёт ли до спящего телефона».
 *
 * «Своих=предел» при «снято=0» означает застрявшую очередь, а не медленную.
 */
internal fun StringBuilder.appendOwnQueueDrain(facts: DiagnosticsFacts) {
    val drained = facts.relayQueueOwnDrained ?: return
    val oldest = facts.relayQueueOwnOldestSecs
    // One snapshot cannot compare enqueue and drain rates.
    val atLimitWithoutAck = facts.relayQueueOwn != null && facts.relayQueueOwn == facts.relayQueueOwnLimit && drained == 0L
    val hasOldEntry = oldest != null && oldest >= SLOW_DRAIN_SECS
    appendLine(
        "очередь ядра: снято по подтверждению=$drained " +
            when {
                atLimitWithoutAck -> "(в сводке очередь на пределе, снятий по ACK не зафиксировано)"
                hasOldEntry && oldest != null ->
                    "(скорость по одному снимку неизвестна; старейшая своя запись " +
                        "${DiagnosticsReport.formatDuration(oldest * 1000L)})"
                else -> "(подтверждение снимает запись; это не прочтение)"
            },
    )
}

/**
 * Числа раздела `[помощники]`, вынесенные из god-файла отчёта.
 *
 * Печатаются ровно в прежнем порядке: отчёт читают глазами по строкам, и
 * перестановка ломает сравнение с прошлым снимком.
 */
internal fun appendHelperRouteCounts(out: StringBuilder, helper: HelperRouteDiagnostics) {
    out.appendLine("attempts_after_direct_failure=${helper.attempts}")
    out.appendLine("selected_helper_slots_total=${helper.selectedCandidates}")
    out.appendLine("attempts_without_candidates=${helper.attemptsWithoutCandidates}")
    out.appendLine("attempts_skipped_identity_pending=${helper.attemptsSkippedIdentityPending}")
    out.appendLine("route_unavailable=${helper.routeUnavailable}")
    out.appendLine("route_unavailable_runtime=${helper.routeUnavailableRuntime}")
    out.appendLine("route_unavailable_local_identity=${helper.routeUnavailableLocalIdentity}")
    out.appendLine("route_unavailable_recipient_identity=${helper.routeUnavailableRecipientIdentity}")
    out.appendLine("relay_packet_rejected=${helper.packetPreparationRejected}")
    out.appendLine("attempts_not_prepared=${helper.attemptsNotPrepared}")
    HelperRouteReports.identityPendingHint(helper)?.let { out.appendLine(it) }
}
