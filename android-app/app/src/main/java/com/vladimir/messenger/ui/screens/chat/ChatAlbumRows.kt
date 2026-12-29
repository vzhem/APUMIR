package com.vladimir.messenger.ui.screens.chat

/**
 * Альбомы на стороне получателя (п. T 2026-12-27): пачка файлов, отправленная
 * одним выбором из галереи, показывается одним пузырём-сеткой, как в Telegram,
 * а не цепочкой одиночных пузырей.
 *
 * Метки альбома в проводе нет и не будет: протокол не меняем, старые телефоны
 * получают те же отдельные файлы. Группировка — чисто экранная: подряд идущие
 * строки с картинками от одного отправителя с малым разрывом по времени.
 * Пачка из галереи вставляется секундами; вручную посланные подряд фото —
 * тоже могут сложиться в альбом, это безвредно и похоже на телеграмное.
 *
 * Альбом собирается, только когда все его файлы «улеглись» (COMPLETE/PREPARED/
 * SENT): пока идёт приём или подготовка, каждая карточка показывает свой
 * прогресс и полоску состояния, а не прячется в сетку.
 */
internal data class ChatAlbumPlan(
    /** Индекс первой строки альбома -> индексы всех его строк. */
    val starts: Map<Int, List<Int>>,
    /** Индексы непервых строк альбомов: их пузыри рисовать не надо. */
    val members: Set<Int>,
)

private val ALBUM_SETTLED_STATES = setOf("COMPLETE", "PREPARED", "SENT")

/** Соседние кадры одного выбора лежат секундами друг от друга; минутный запас — на перекодирование видео и медленный приём. */
private const val ALBUM_MAX_GAP_MS = 60_000L

internal fun chatAlbumPlan(
    rows: List<ChatRow>,
    reactedIds: Set<String>,
    allow: Boolean = true,
): ChatAlbumPlan {
    if (!allow) return ChatAlbumPlan(emptyMap(), emptySet())
    val starts = mutableMapOf<Int, List<Int>>()
    val members = mutableSetOf<Int>()
    var index = 0
    while (index < rows.size) {
        if (!rows[index].isAlbumMedia()) {
            index++
            continue
        }
        var last = index
        while (last + 1 < rows.size) {
            val next = rows[last + 1]
            val gap = next.orderMs - rows[last].orderMs
            if (!next.isAlbumMedia() || gap !in 0..ALBUM_MAX_GAP_MS) break
            if (next.transfer?.direction != rows[index].transfer?.direction) break
            last++
        }
        if (last > index) {
            val run = (index..last).toList()
            // Реакции на непервых кадрах рендерятся строкой под их пузырём;
            // прятать такую строку нельзя, поэтому альбом с ними не собираем.
            val hiddenReactions = run.drop(1).any { rows[it].message?.id in reactedIds }
            if (!hiddenReactions) {
                starts[index] = run
                members += run.drop(1)
            }
            index = last + 1
        } else {
            index++
        }
    }
    return ChatAlbumPlan(starts, members)
}

/** Картинка, готовая лечь в альбом: не стикер, не гифка-«плавающая», передача улеглась. */
private fun ChatRow.isAlbumMedia(): Boolean {
    val transfer = transfer ?: return false
    message ?: return false
    if (transfer.state !in ALBUM_SETTLED_STATES) return false
    if (!transfer.mediaType.startsWith("image/", ignoreCase = true)) return false
    val name = transfer.displayName.lowercase()
    if (transfer.displayName.startsWith(com.vladimir.messenger.data.file.STICKER_FILE_PREFIX, ignoreCase = true)) return false
    if (name.endsWith(".webp") || name.endsWith(".webm")) return false
    return true
}
