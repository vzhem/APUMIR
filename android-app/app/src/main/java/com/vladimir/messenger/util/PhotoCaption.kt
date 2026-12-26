package com.vladimir.messenger.util

import android.util.Base64

/**
 * Подпись к фото в чате: «прикрепить её, подписать комментарий и отправить»
 * (владелец 2026-12-24).
 *
 * Фото уходит обычным зашифрованным файлом тем же путём, что и документы, а
 * комментарий едет В ЕГО ИМЕНИ — ровно так проект уже возит волну голосового
 * (`VoiceNote`) и метку кружка (`VideoNote`): `APU_IMG_20261224_153012~<подпись>.jpg`.
 * Протокол передачи файлов не меняется, поэтому фото с подписью доходит и до
 * собеседника со старой версией — он увидит обычное фото, просто имя файла
 * будет длиннее. Наша версия разбирает имя и показывает подпись под снимком.
 *
 * Подпись хранится в base64url (ASCII): имя файла не ломается ни на одной
 * файловой системе, а пробелы, кириллица и знаки препинания доходят точно,
 * без замен на «_», которые делает `FileTransferSourceInspector.safeDisplayName`.
 */
object PhotoCaption {
    /** Наш снимок: имя начинается с этой метки. */
    const val PREFIX = "APU_IMG_"

    /** Разделитель между отметкой времени и подписью. */
    private const val MARK = '~'

    /** Больше в имя файла не положим: предел имени визитки 255 байт. */
    const val MAX_CAPTION_CHARS = 120

    /** `APU_IMG_20261224_153012~<base64url>.jpg` */
    private val NAME = Regex("""^APU_IMG_([0-9]{8})_([0-9]{6})(?:~([A-Za-z0-9_-]+))?\.jpg$""")

    /** Готовое имя файла для снимка: отметка времени и, если есть, подпись. */
    fun fileName(stamp: String, caption: String?): String {
        val clean = caption?.trim()?.take(MAX_CAPTION_CHARS).orEmpty()
        if (clean.isEmpty()) return "$PREFIX$stamp.jpg"
        val encoded = Base64.encodeToString(
            clean.toByteArray(Charsets.UTF_8),
            Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING,
        )
        return "$PREFIX$stamp$MARK$encoded.jpg"
    }

    /** Имя для нового снимка прямо сейчас. */
    fun newFileName(caption: String?, nowMs: Long = System.currentTimeMillis()): String {
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
            .format(java.util.Date(nowMs))
        return fileName(stamp, caption)
    }

    /** Разбор имени: подпись или null, если подписи нет (или имя не наше). */
    fun parse(displayName: String): String? {
        val match = NAME.matchEntire(displayName) ?: return null
        val encoded = match.groupValues[3]
        if (encoded.isEmpty()) return null
        return runCatching {
            String(
                Base64.decode(encoded, Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING),
                Charsets.UTF_8,
            )
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /** Наш ли это снимок (с подписью или без). */
    fun isPhoto(displayName: String): Boolean = NAME.matches(displayName)

    /**
     * Имя без служебной части: его показываем там, где имя файла видно
     * человеку («Сохранить как», карточка файла до загрузки).
     */
    fun prettyName(displayName: String): String {
        val match = NAME.matchEntire(displayName) ?: return displayName
        val date = match.groupValues[1]
        val time = match.groupValues[2]
        return "Фото ${date.substring(6, 8)}.${date.substring(4, 6)} ${time.substring(0, 2)}:${time.substring(2, 4)}.jpg"
    }

    /** Сколько знаков подписи ещё можно набрать. */
    fun remainingChars(current: String): Int =
        (MAX_CAPTION_CHARS - current.length).coerceAtLeast(0)
}
