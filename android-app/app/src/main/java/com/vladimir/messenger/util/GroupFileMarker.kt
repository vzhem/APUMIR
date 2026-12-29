package com.vladimir.messenger.util

import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale

/**
 * Файл, приложенный к сообщению группы (рой, этап 9).
 *
 * Сам файл по группе не рассылается: он идёт зашифрованными кусками
 * (`FileTransfer`) от того, у кого он есть, к тому, кто попросил. А вот
 * сообщение темы несёт только «визитку» файла - служебную строку
 * `APUFILE1:<sha256>:<байт>:<b64url(тип)>:<b64url(имя)>` последней строкой
 * текста. По ней участник понимает, что за файл обещан, и просит его у
 * автора и соседей (`fwant`), а получив - раздаёт дальше сам.
 *
 * Перед служебной строкой автор кладёт человеческую подпись
 * «📎 имя (размер)»: телефон старой версии служебных строк этого вида не
 * знает и показывает текст как есть - подпись делает такое сообщение
 * понятным и там. Новые версии подпись прячут ([stripCaption]) и рисуют
 * карточку файла.
 *
 * Разбор строгий: любое отклонение - «файла нет», строка остаётся текстом.
 */
object GroupFileMarker {

    const val PREFIX = "APUFILE1:"

    /** Имя файла в визитке - не длиннее, чем принимает манифест передачи. */
    const val MAX_NAME_BYTES = 255

    /** Тип файла (MIME) в визитке - как в манифесте передачи. */
    const val MAX_MEDIA_TYPE_BYTES = 127

    /** Больше этого размера визитка не описывает: терабайт - явно мусор. */
    const val MAX_SIZE_BYTES = 1L shl 40

    data class Info(
        val sha256: String,
        val sizeBytes: Long,
        val mediaType: String,
        val displayName: String,
    )

    /** Служебная строка визитки. */
    fun build(info: Info): String {
        require(isSha256(info.sha256)) { "Bad file sha256" }
        require(info.sizeBytes in 0..MAX_SIZE_BYTES) { "Bad file size" }
        require(info.displayName.isNotBlank()) { "Blank file name" }
        return PREFIX + info.sha256 + ":" + info.sizeBytes + ":" +
            encode(info.mediaType.ifBlank { "application/octet-stream" }) + ":" +
            encode(info.displayName)
    }

    /** Человеческая подпись, которую видят и старые версии. */
    fun caption(info: Info): String = "📎 " + info.displayName + " (" + formatSize(info.sizeBytes) + ")"

    /** Есть ли в тексте визитка файла. */
    fun has(text: String): Boolean = parse(text) != null

    /** GIF (анимация): по MIME или по имени - не все проводники ставят image/gif. */
    fun isGif(info: Info): Boolean =
        info.mediaType.equals("image/gif", ignoreCase = true) ||
            info.displayName.trimEnd().endsWith(".gif", ignoreCase = true)

    /** Раунд 166: анимированная картинка (гифка или анимированный webp). */
    fun isAnimatedImage(info: Info): Boolean =
        isGif(info) ||
            info.mediaType.equals("image/webp", ignoreCase = true) ||
            info.displayName.trimEnd().endsWith(".webp", ignoreCase = true)

    /**
     * Статичная картинка (jpg/png/bmp/heic): для неё делается долговечная
     * миниатюра ([com.vladimir.messenger.data.group.GroupFilePreviewStore]),
     * потому что полная копия умирает по сроку передачи. Гифки/webp/sticker
     * сюда не входят — им нужна анимация полного файла.
     */
    fun isStaticImage(info: Info): Boolean {
        if (!info.mediaType.startsWith("image/", ignoreCase = true)) return false
        if (isGif(info) || isSticker(info)) return false
        val name = info.displayName.trimEnd().lowercase()
        return listOf(".jpg", ".jpeg", ".png", ".bmp", ".heic", ".heif").any { name.endsWith(it) }
    }

    /**
     * Раунд 169: это стикер («Стикер.webp» от наших отправителей или любая
     * webp-картинка) - рисуется без пузыря и рамок, анимированной картинкой.
     */
    fun isSticker(info: Info): Boolean =
        info.displayName.trimStart().startsWith("Стикер", ignoreCase = true) ||
            info.displayName.trimEnd().lowercase().endsWith(".webp")

    /** Сама строка визитки из текста (как есть) или null, если её нет или она испорчена. */
    fun line(text: String): String? =
        text.lineSequence().firstOrNull { it.startsWith(PREFIX) }?.takeIf { parse(it) != null }

    /**
     * Текст сообщения с файлом: слова автора (если есть), затем подпись для
     * старых версий, затем визитка последней строкой.
     */
    fun compose(words: String, info: Info): String {
        val lines = ArrayList<String>(3)
        val body = words.trim()
        if (body.isNotEmpty()) lines.add(body)
        lines.add(caption(info))
        lines.add(build(info))
        return lines.joinToString("\n")
    }

    /** Разобрать визитку из текста сообщения; null - её нет или она испорчена. */
    fun parse(text: String): Info? {
        val line = text.lineSequence().firstOrNull { it.startsWith(PREFIX) } ?: return null
        val cells = line.substring(PREFIX.length).trimEnd().split(':')
        if (cells.size != 4) return null
        val sha = cells[0]
        if (!isSha256(sha)) return null
        val size = cells[1].toLongOrNull() ?: return null
        if (size < 0 || size > MAX_SIZE_BYTES) return null
        val mediaType = decode(cells[2])?.takeIf { it.isNotBlank() && it.toByteArray(StandardCharsets.UTF_8).size <= MAX_MEDIA_TYPE_BYTES }
            ?: return null
        val name = decode(cells[3])?.takeIf { it.isNotBlank() && it.toByteArray(StandardCharsets.UTF_8).size <= MAX_NAME_BYTES }
            ?: return null
        if (name.any { it < ' ' } || mediaType.any { it <= ' ' } || !mediaType.contains('/')) return null
        return Info(sha, size, mediaType, name)
    }

    /**
     * Текст без автоматической подписи «📎 имя (размер)»: новые версии
     * рисуют карточку и повторять подпись словами незачем. Подпись
     * пользователя (если он что-то дописал) остаётся.
     */
    fun stripCaption(bodyText: String, info: Info): String {
        val caption = caption(info)
        val lines = bodyText.split('\n')
        val index = lines.indexOfFirst { it.trim() == caption }
        if (index < 0) return bodyText
        return lines.filterIndexed { i, _ -> i != index }.joinToString("\n").trim()
    }

    /** Ключ файла в пределах группы: один и тот же файл в двух группах - два разных дела. */
    fun key(groupId: String, sha256: String): String = "$groupId:$sha256"

    /**
     * Метка группы в манифесте файла группы (K2, v11.70.25): в поле
     * получателя вместо адреса узла стоит `grp_<id группы>` - один манифест,
     * один ключ и одни куски на всех участников, поэтому файл качается
     * полосами у нескольких сидов. Ядро принимает только буквы, цифры и
     * `-_.:` (`file_transfer::is_group_scope`); идентификаторы групп - UUID,
     * а на всякий случай посторонний идентификатор заменяется его хэшем.
     */
    const val SCOPE_PREFIX = "grp_"

    fun scope(groupId: String): String {
        val safe = groupId.isNotEmpty() && groupId.length <= 100 && groupId.all {
            it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' || it == '.' || it == ':'
        }
        if (safe) return SCOPE_PREFIX + groupId
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(groupId.toByteArray(StandardCharsets.UTF_8))
        return SCOPE_PREFIX + digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }.take(32)
    }

    /** Поле получателя манифеста - метка группы, а не узел. */
    fun isScope(recipient: String): Boolean = recipient.startsWith(SCOPE_PREFIX)

    fun isSha256(value: String): Boolean =
        value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }

    /**
     * Размер для подписи. Всегда с точкой (Locale.ROOT): подпись пишет один
     * телефон, а прячет другой - с иным языком системы она иначе не совпала бы.
     */
    fun formatSize(totalBytes: Long): String = when {
        totalBytes >= 1024 * 1024 -> String.format(Locale.ROOT, "%.1f МБ", totalBytes / (1024.0 * 1024.0))
        totalBytes >= 1024 -> String.format(Locale.ROOT, "%.1f КБ", totalBytes / 1024.0)
        else -> "$totalBytes Б"
    }

    private fun encode(value: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(StandardCharsets.UTF_8))

    private fun decode(value: String): String? = try {
        String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8)
    } catch (_: IllegalArgumentException) {
        null
    }
}
