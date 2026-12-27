package com.vladimir.messenger.util

/**
 * Раунд 155: человекочитаемые предпросмотры для списков чатов и тем -
 * служебные строки не должны светиться буквами и цифрами на главной
 * (владелец, скрин 2026-09-24: «APUGIFREF1|b11…» у группы, «APUSTK1|ask»
 * в личном чате, «🖼 39513698-…» у файловой визитки).
 *
 * Внутри чата всё рендерится как надо (карточка гифки и т.п.), чистим
 * ТОЛЬКО предпросмотры: список чатов, список тем, поиск.
 */
object ChatPreviews {

    private const val GIF_LABEL = "\uD83D\uDDBC Гифка"

    /** Файловая визитка с uuid-именем: «🖼 39513698-… (1.2 МБ)». */
    private val UUID_FILE = Regex(
        "^\uD83D\uDDBC\\s+[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}" +
            "-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}.*"
    )
    private val VIDEO_FILE = Regex("""^🎬 .+\.(mp4|m4v|webm|mov|mkv|3gp|avi)(?: \(.*\))?$""", RegexOption.IGNORE_CASE)

    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "bmp", "heic", "heif", "avif")
    private val VIDEO_EXTENSIONS = setOf("mp4", "m4v", "webm", "mov", "mkv", "3gp", "avi")

    // Легаси-подпись «📎 имя.jpg (1.3 МБ)» уже лежит в базе тем/чатов:
    // расширение в самом конце (с размером в формате formatSize или без него).
    private val LEGACY_FILE_EXT = Regex(
        """\.([A-Za-z0-9]{2,5})(?:\s*\(\d+(?:\.\d+)?\s*(?:Б|КБ|МБ|ГБ|B|KB|MB|GB)\))?$"""
    )

    /**
     * Раунд 156: служебные конверты роя (каталог стикеров APUSTK1 и
     * провод гифок APUGIF1 - миниатюры/порции) - НЕ сообщения: не должны
     * звонить в уведомлениях и накручивать непрочитанные (решение
     * владельца). Ссылки APUGIFREF1 - настоящие сообщения-карточки, их
     * не трогаем.
     */
    fun isServiceEnvelope(raw: String?): Boolean {
        if (raw == null) return false
        val t = raw.trim()
        return t.startsWith("APUSTK1|") || t.startsWith("APUGIF1|") || t.startsWith("APUTYP1|")
    }

    /**
     * р239/р247: служебный пакет приложения, которому в переписке не место.
     * ACK v140 ходит обычным P2P-пакетом, поэтому фильтруется отдельно от
     * маршрутизаторов транспорта; это последний страж перед записью в Room.
     *
     * Список шире, чем [isServiceEnvelope]: страховка на самом сохранении
     * сообщения (ChatRepository.saveIncomingMessage). Живой пример ошибки:
     * r235 поставил разбор «печатает…» только в резервный путь приёма, и
     * пакет APUTYP1|1 лёг в чат сообщением с уведомлением (владелец, 30.09).
     * Карточки-сообщения (ссылка на гифку, «переслано») здесь НЕ перечислены -
     * это настоящие сообщения.
     */
    private val SERVICE_PACKETS = listOf(
        "ack|",          // подтверждение доставки (r243), страховка от утечки (r247)
        "APUTYP1|",      // «печатает…» (r235)
        "APUINVREJ1|",   // «приглашение отклонено настройками получателя»
        "APURANKREQ1|",  // запрос ранга собеседника
        "APUSTK1|",      // рой стикеров
        "APUGIF1|",      // провод гифок
        "APUCALL1|",     // звонковая сигнализация
        "APUCALLHS1|",   // завершение звонка
        "APUDEL1|",      // «удали у всех»
        "APUEDIT1|",     // правка своего сообщения в личном чате
        "APUDELQ1|",     // очередь удаления
        "APUREACT1|",    // реакции
        "APUREAD1|",     // «прочитано»
        "APUHEART1|",    // сердечки профиля
        "APUVIEW1|",     // просмотры постов
        "APUGRP1|",      // групповые конверты
        "APUDMR1|",      // цитаты-ответы личных сообщений
        "APUBSP1|",      // рассылка поста
        "APUUDP01|",     // обнаружение устройств в сети
        "APUMIR1|",      // зеркальные кадры, попавшие в поток сообщений
        "APUBAK1|",      // копия азбуки адресов
        "APUBK1|",       // роевая копия азбуки адресов
        "APUCTRST1|",    // сброс контакта (ContactResetWire)
        "APUDVA1|",      // привязка профиля на устройстве (DeviceProfileAnchor)
        "APUREF1|",      // реферальная атрибуция
        "APUSEAL1|",     // конверт (не вскрылся - значит, не нам)
    )

    /** Служебный пакет? true - сохранять его как сообщение нельзя. */
    fun isServicePacket(raw: String?): Boolean {
        if (raw == null) return false
        val t = raw.trim()
        // Ранг собеседника проверяем ДО общего списка: конверт едет в обёртке
        // «печатает…», а это чужой префикс - если обёртка когда-нибудь сменится,
        // служебная строка всё равно не останется в переписке.
        if (com.vladimir.messenger.data.rank.RankWire.isRankPacket(t)) return true
        // В v140+ ACK идёт по прямому каналу в формате обычного сообщения;
        // этот общий страж закрывает путь, который пропустил транспортный разборщик.
        return SERVICE_PACKETS.any { t.startsWith(it) }
    }

    /**
     * Служебная строка -> короткая человеческая подпись; обычный текст
     * возвращается как был (null проходит насквозь).
     */
    fun human(
        raw: String?,
        voiceLabel: String = "Голосовое сообщение",
        videoNoteLabel: String = "Видеосообщение",
    ): String? {
        if (raw == null) return null
        // Тихое сообщение: в списке и в уведомлении показываем сам текст.
        if (QuietMessage.isQuiet(raw)) return human(QuietMessage.strip(raw), voiceLabel, videoNoteLabel)
        // Тревога SOS: в списке виден сам сигнал, без служебного префикса.
        if (com.vladimir.messenger.util.SosMessage.isSos(raw)) {
            return human(com.vladimir.messenger.util.SosMessage.strip(raw), voiceLabel, videoNoteLabel)
        }
        // Запись о звонке в личном чате: «📞 Исходящий звонок · 2:15».
        com.vladimir.messenger.data.call.CallLogMarker.parse(raw)
            ?.let { return it.previewLabel() }
        val t = raw.trim()
        // Имена вложений остаются в протоколе, но в списке чатов нужны
        // человеческие подписи. Проверяем имя внутри стандартной визитки
        // файла (включая уже сохранённые до исправления сообщения).
        val voiceName = Regex("""voice_[0-9]{32}_[0-9]{1,4}\.m4a""").find(t)?.value
        if (voiceName != null && VoiceNote.parse(voiceName) != null) return voiceLabel
        // Фото из чата с подписью (имя несёт подпись - PhotoCaption): в списке
        // чатов и в уведомлениях показываем «Фото: <подпись>», а не имя файла.
        val photoName = Regex("""APU_IMG_[0-9]{8}_[0-9]{6}(?:~[A-Za-z0-9_-]+)?\.jpg""").find(t)?.value
        if (photoName != null && PhotoCaption.isPhoto(photoName)) {
            val caption = PhotoCaption.parse(photoName)
            return if (caption != null) "\uD83D\uDDBC " + caption else "\uD83D\uDDBC Фото"
        }
        val videoName = Regex("""video_note_[A-Za-z0-9-]{1,64}\.mp4""").find(t)?.value
        if ((videoName != null && VideoNote.isVideoNote(videoName)) || VIDEO_FILE.matches(t)) return videoNoteLabel
        // Ссылка на гифку (раунд 128): «APUGIFREF1|<sha256>».
        // Раунд 203: пересылка - шапка-источник вместо служебной строки.
        if (t.startsWith("APUFWD1|")) {
            ForwardMarker.parseRef(t)?.let { return "↩ Переслано из «" + it.label + "»" }
        }
        if (t.startsWith(LocationShare.PREFIX)) return "\uD83D\uDCCD Геопозиция"
        if (t.startsWith("APUGIFREF1|")) return GIF_LABEL
        if (com.vladimir.messenger.data.group.GroupInviteRequestWire.isPacket(t)) return "Приглашение в сообщества"
        // История (APUSTORY1): в переписке не хранится, но предпросмотр не должен светить пакет.
        if (t.startsWith(com.vladimir.messenger.data.story.StoryStore.PREFIX)) return "История"
        // Ранг собеседника (р246): едет в обёртке «печатает…», поэтому проверяем
        // его раньше - иначе в предпросмотре стояло бы чужое «печатает…».
        if (com.vladimir.messenger.data.rank.RankWire.isRankPacket(t)) return "знак VIP"
        // «Печатает…» (р235/р239): строка мимолётная, в списке чатов её быть
        // не должно - показываем человеческое слово.
        if (t.startsWith("APUTYP1|")) return "печатает…"
        // Конверт стикер-роя (раунд 139): «APUSTK1|ask|…».
        if (t.startsWith("APUSTK1|")) return "Стикеры"
        // Раунд 165: визитка стикера в группе/канале (имя «Стикер…») -
        // «🖼 Стикер» вместо sha/имени в уведомлениях и списках.
        // Владелец 2026-12-27: обычное фото в списке тем подписывалось
        // «Screenshot_20261224-161238.png (1.3 МБ)» — цифрами и буквами
        // вместо картинки. Как в Telegram: сначала слова автора, иначе
        // метка по типу файла; имя с размером остаётся только документам.
        GroupFileMarker.parse(t)?.let { info ->
            if (info.displayName.startsWith("Стикер")) return "\uD83D\uDDBC Стикер"
            val words = GroupFileMarker.stripCaption(t, info)
                .lineSequence()
                .filterNot { it.trim().startsWith(GroupFileMarker.PREFIX) }
                .joinToString("\n")
                .trim()
            if (words.isNotBlank()) return words.replace('\n', ' ')
            return when {
                GroupFileMarker.isGif(info) -> GIF_LABEL
                info.mediaType.startsWith("image/", ignoreCase = true) -> "\uD83D\uDDBC Фотография"
                info.mediaType.startsWith("video/", ignoreCase = true) -> "\uD83C\uDFAC Видео"
                info.mediaType.startsWith("audio/", ignoreCase = true) -> "\uD83C\uDFB5 Аудио"
                else -> GroupFileMarker.caption(info)
            }
        }
        // Легаси-превью в базе («📎 IMG_…jpg (183.7 КБ)»): лечим по расширению
        // на показе — список тем, чатов и уведомления без миграции базы.
        val legacy = t.removePrefix("📎").trim()
        if (legacy.length <= 100 && !legacy.contains('\n')) {
            val ext = LEGACY_FILE_EXT.find(legacy)?.groupValues?.get(1)?.lowercase()
            if (ext != null) {
                when (ext) {
                    "gif" -> return GIF_LABEL
                    in IMAGE_EXTENSIONS -> return "\uD83D\uDDBC Фотография"
                    in VIDEO_EXTENSIONS -> return "\uD83C\uDFAC Видео"
                }
            }
        }
        // Визитка файла с uuid-именем (гифки-блобы) - имя в предпросмотре
        // не нужно: внутри и так карточка.
        if (UUID_FILE.matches(t)) return GIF_LABEL
        // Раунд 166: подпись визитки стикера («📎 Стикер.webp (76.6 КБ)»)
        // - именно её получают уведомления.
        if (t.startsWith("\ud83d\udcce Стикер") || t.startsWith("\uD83D\uDCC8 Стикер")) {
            return "\uD83D\uDDBC Стикер"
        }
        return raw
    }
}
