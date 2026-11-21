package com.vladimir.messenger.data.mirror

// =============================================================================
// PROFILEMIRROR.KT — живой профиль: устройства одной личности всегда одинаковые
// =============================================================================
// Раунд 246 (владелец: «синхронизация профиля между устройствами онлайн;
// проверить, весь ли функционал синхронизируется и находит ли расхождения
// онлайн; всё безшовно»).
//
// Что входит в профиль: имя, @никнейм, тема (день/ночь/авто), аватар и обои.
// Раньше это разъезжалось по устройствам только полной копией (.apubak) с
// перезапуском; живое зеркало (MirrorSync) гоняло сообщения и действия, но не
// профиль. Теперь профиль едет тем же зеркальным каналом:
//  - любое изменение поля публикуется партнёру («profstate»);
//  - в hello/heartbeat идёт отпечаток профиля («pd»): увидев чужой отпечаток,
//    устройство само запрашивает полный снимок и находит расхождения;
//  - слияние по полям, last-write-wins по меткам времени (при равенстве -
//    детерминированный тай-брейк по значению, чтобы оба устройства сошлись);
//  - аватар и обои переносятся байтами («reqpbytes»/«pbytes»), как гифки.
// Применение тихо пишет в те же prefs/холдеры, поэтому UI оживает сам.
// В диагностике («Настройки → Диагностика синхронизации») видна строка
// «профиль: …» - совпадает или какие поля расходятся.
// =============================================================================

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import com.vladimir.messenger.data.profile.Birthday
import com.vladimir.messenger.data.profile.BirthdayStore
import com.vladimir.messenger.data.profile.VideoAvatarPolicy
import com.vladimir.messenger.data.profile.VideoAvatarStore
import com.vladimir.messenger.ui.theme.AvatarHolder
import com.vladimir.messenger.ui.theme.ThemeMode
import com.vladimir.messenger.ui.theme.ThemeModeHolder
import com.vladimir.messenger.ui.theme.UsernameHolder
import com.vladimir.messenger.ui.theme.WallpaperHolder
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

object ProfileMirror {

    private const val TAG = "ProfileMirror"

    const val FIELD_NAME = "name"
    const val FIELD_NICK = "nick"
    const val FIELD_THEME = "theme"
    const val FIELD_AV = "av"
    const val FIELD_WALL = "wall"
    const val FIELD_BDAY = "bday"

    /**
     * Видеоаватар: ролик едет тем же resumable каналом, что аватар и обои, но
     * потолок свой — 24 МБ против 8 МБ у картинки (`VideoAvatarPolicy`).
     */
    const val FIELD_VAV = "vav"

    private const val PREFS = "apu_profile_mirror"
    private const val MAIN_PREFS = "p2p_prefs"

    /** Потолок картинки профиля, гонимой байтами (как у гифок в зеркале). */
    const val IMAGE_MAX_BYTES = 8L * 1024 * 1024

    /** Потолок видеоаватара в зеркале: тот же, что у готового экспорта. */
    const val VIDEO_MAX_BYTES = VideoAvatarPolicy.MAX_EXPORT_BYTES

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Сейчас применяем кадр партнёра: холдеры зовут [noteLocalChange] из set(),
     * и без флага применённое значение полетело бы обратно петлёй.
     */
    @Volatile
    var applyingRemote = false
        private set

    /** Снимок профиля партнёра из последнего кадра «profstate» (диагностика). */
    @Volatile
    var partnerState: State? = null
        private set

    /** Отпечаток профиля партнёра из hello/hb (без полного снимка). */
    @Volatile
    var partnerDigest: String = ""
        private set

    /**
     * Отпечаток дня рождения партнёра из hello/hb.
     *
     * Пусто - партнёр на старой сборке, которая про день рождения не знает: это
     * не расхождение, и полный снимок из-за него не запрашивается (иначе два
     * устройства на разных версиях гоняли бы снимок профиля каждые 10 секунд).
     */
    @Volatile
    var partnerBirthdayDigest: String = ""
        private set

    fun notePartnerDigest(digest: String) {
        if (digest.isNotBlank()) partnerDigest = digest
    }

    fun notePartnerBirthdayDigest(digest: String) {
        partnerBirthdayDigest = digest.trim()
    }

    /**
     * Отпечаток видеоаватара партнёра из hello/hb. Пусто — партнёр на старой
     * сборке: расхождения нет, и снимок из-за него не запрашивается.
     */
    @Volatile
    var partnerVideoDigest: String = ""
        private set

    fun notePartnerVideoDigest(digest: String) {
        partnerVideoDigest = digest.trim()
    }

    // ── Снимок профиля ──────────────────────────────────────────────────────

    data class State(
        val name: String,
        val nick: String,
        val theme: String,
        val avName: String,
        val avSha: String,
        val wallName: String,
        val wallSha: String,
        val tName: Long,
        val tNick: Long,
        val tTheme: Long,
        val tAv: Long,
        val tWall: Long,
        /**
         * День рождения: число, месяц и галочка видимости. Год сюда не входит -
         * он остаётся на телефоне владельца и не ездит никуда (решение 2026-10-15).
         */
        val bdayDay: Int = 0,
        val bdayMonth: Int = 0,
        val bdayVisible: Boolean = false,
        val tBday: Long = 0L,
        /** Exact byte sizes let the resumable profile stream verify its final chunk. */
        val avBytes: Long = 0L,
        val wallBytes: Long = 0L,
        /**
         * Видеоаватар: имя файла, отпечаток, подпись из редактора и форма.
         * Пустой [vavSha] — видеоаватара нет.
         */
        val vavName: String = "",
        val vavSha: String = "",
        val vavBytes: Long = 0L,
        val vavCaption: String = "",
        val vavCircle: Boolean = true,
        val tVav: Long = 0L,
    ) {
        /** Отпечаток СОДЕРЖИМОГО (метки времени не входят): им сравниваются устройства. */
        fun digest(): String = sha256(
            listOf(name, nick, theme, avSha, wallSha).joinToString("|")
        ).take(32)

        /**
         * Ключ видеоаватара: файл, подпись и форма. Пусто, когда видеоаватара
         * нет, — тогда ключ одинаков у новой сборки и у партнёра без видео.
         */
        fun videoKey(): String = if (vavSha.isBlank()) "" else
            "$vavSha|$vavCaption|" + (if (vavCircle) 1 else 0)

        /**
         * Отпечаток видеоаватара — отдельной строкой («pv» в hello/hb).
         *
         * Отдельно от [digest] по той же причине, что и день рождения: старая
         * сборка про видеоаватар не знает, и общий отпечаток с ним расходился
         * бы вечно — полный снимок профиля каждые 10 секунд на ровном месте.
         */
        fun videoDigest(): String = sha256("vav|" + videoKey()).take(32)

        /** Ключ дня рождения для сравнения версий: число, месяц, видимость. */
        fun bdayKey(): String = if (Birthday.isValid(bdayDay, bdayMonth)) {
            "$bdayDay-$bdayMonth-" + (if (bdayVisible) 1 else 0)
        } else ""

        /**
         * Отпечаток дня рождения - отдельной строкой («pb» в hello/hb).
         *
         * Отдельно от [digest] намеренно: старые сборки про день рождения не
         * знают, и общий отпечаток с ним расходился бы у них с новыми вечно -
         * каждые 10 секунд полный снимок профиля на ровном месте.
         */
        fun birthdayDigest(): String = sha256("bday|" + bdayKey()).take(32)

        /** Человеко-читаемые поля, где содержимое расходится. */
        fun contentDiff(other: State): List<String> {
            val diff = ArrayList<String>(6)
            if (name != other.name) diff += "имя"
            if (nick != other.nick) diff += "никнейм"
            if (theme != other.theme) diff += "тема"
            if (avSha != other.avSha) diff += "аватар"
            if (wallSha != other.wallSha) diff += "обои"
            if (bdayKey() != other.bdayKey()) diff += "день рождения"
            if (videoKey() != other.videoKey()) diff += "видеоаватар"
            return diff
        }

        fun toJson(): JSONObject = JSONObject()
            .put("name", name)
            .put("nick", nick)
            .put("theme", theme)
            .put("avn", avName)
            .put("avs", avSha)
            .put("waln", wallName)
            .put("wals", wallSha)
            .put("tname", tName)
            .put("tnick", tNick)
            .put("ttheme", tTheme)
            .put("tav", tAv)
            .put("twall", tWall)
            .put("bdday", bdayDay)
            .put("bdmon", bdayMonth)
            .put("bdvis", bdayVisible)
            .put("tbday", tBday)
            .put("avb", avBytes)
            .put("walb", wallBytes)
            .put("vavn", vavName)
            .put("vavs", vavSha)
            .put("vavb", vavBytes)
            .put("vavcap", vavCaption)
            .put("vavcir", vavCircle)
            .put("tvav", tVav)

        companion object {
            fun fromJson(o: JSONObject): State = State(
                name = o.optString("name", ""),
                nick = o.optString("nick", ""),
                theme = o.optString("theme", ""),
                avName = o.optString("avn", ""),
                avSha = o.optString("avs", ""),
                wallName = o.optString("waln", ""),
                wallSha = o.optString("wals", ""),
                tName = o.optLong("tname", 0L),
                tNick = o.optLong("tnick", 0L),
                tTheme = o.optLong("ttheme", 0L),
                tAv = o.optLong("tav", 0L),
                tWall = o.optLong("twall", 0L),
                // Старый партнёр этих ключей не знает: пустая дата и нулевая
                // метка читаются как «ничего не менял», а не как «убрал дату».
                bdayDay = o.optInt("bdday", 0),
                bdayMonth = o.optInt("bdmon", 0),
                bdayVisible = o.optBoolean("bdvis", false),
                tBday = o.optLong("tbday", 0L),
                avBytes = o.optLong("avb", 0L),
                wallBytes = o.optLong("walb", 0L),
                // Старый партнёр ключей видеоаватара не знает: пустой отпечаток
                // читается как «нет видео», а не как «убрал видео».
                vavName = o.optString("vavn", ""),
                vavSha = o.optString("vavs", ""),
                vavBytes = o.optLong("vavb", 0L),
                vavCaption = o.optString("vavcap", ""),
                vavCircle = o.optBoolean("vavcir", true),
                tVav = o.optLong("tvav", 0L),
            )
        }
    }

    /**
     * Текущий профиль этого устройства. [localize] - дополнительно привести
     * аватар/обои к локальным файлам (иначе пресет или картинка из галереи
     * остались бы URI, который второму телефону недоступен).
     */
    fun snapshot(context: Context, localize: Boolean): State {
        val app = context.applicationContext
        val main = app.getSharedPreferences(MAIN_PREFS, Context.MODE_PRIVATE)
        val upd = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (localize) {
            localizeImage(app, FIELD_AV)
            localizeImage(app, FIELD_WALL)
        }
        val (avName, avSha) = imageState(app, FIELD_AV)
        val (wallName, wallSha) = imageState(app, FIELD_WALL)
        val video = VideoAvatarStore.snapshot()
        val videoFile = video.path?.let(::File)?.takeIf { it.isFile }
        val birthday = BirthdayStore.read(app)
        return State(
            name = main.getString("display_name", "") ?: "",
            nick = main.getString("my_username", "") ?: "",
            theme = main.getString("theme_mode", "") ?: "",
            avName = avName,
            avSha = avSha,
            wallName = wallName,
            wallSha = wallSha,
            tName = upd.getLong("upd_" + FIELD_NAME, 0L),
            tNick = upd.getLong("upd_" + FIELD_NICK, 0L),
            tTheme = upd.getLong("upd_" + FIELD_THEME, 0L),
            tAv = upd.getLong("upd_" + FIELD_AV, 0L),
            tWall = upd.getLong("upd_" + FIELD_WALL, 0L),
            bdayDay = birthday?.day ?: 0,
            bdayMonth = birthday?.month ?: 0,
            bdayVisible = birthday?.visible == true,
            tBday = upd.getLong("upd_" + FIELD_BDAY, 0L),
            avBytes = imageBytes(app, FIELD_AV, avName),
            wallBytes = imageBytes(app, FIELD_WALL, wallName),
            vavName = videoFile?.name ?: "",
            vavSha = videoFile?.let { sha256Of(it) }.orEmpty(),
            vavBytes = videoFile?.length() ?: 0L,
            vavCaption = video.caption,
            vavCircle = video.circle,
            tVav = upd.getLong("upd_" + FIELD_VAV, 0L),
        )
    }

    @Volatile private var cachedDigest: String = ""
    @Volatile private var cachedAt: Long = 0L
    @Volatile private var cachedVideoDigest: String = ""
    @Volatile private var cachedVideoAt: Long = 0L
    @Volatile private var cachedBdayDigest: String = ""
    @Volatile private var cachedBdayAt: Long = 0L

    /** Отпечаток для hello/hb: лёгкий кэш, чтобы не хэшировать на каждом кадре. */
    fun cachedDigest(context: Context): String {
        val now = System.currentTimeMillis()
        if (cachedDigest.isEmpty() || now - cachedAt > 15_000L) {
            cachedDigest = snapshot(context, localize = false).digest()
            cachedAt = now
        }
        return cachedDigest
    }

    /** Отпечаток дня рождения для hello/hb: тот же лёгкий кэш, что и у профиля. */
    fun cachedBirthdayDigest(context: Context): String {
        val now = System.currentTimeMillis()
        if (cachedBdayDigest.isEmpty() || now - cachedBdayAt > 15_000L) {
            cachedBdayDigest = snapshot(context, localize = false).birthdayDigest()
            cachedBdayAt = now
        }
        return cachedBdayDigest
    }

    /** Отпечаток видеоаватара для hello/hb: тот же лёгкий кэш. */
    fun cachedVideoDigest(context: Context): String {
        val now = System.currentTimeMillis()
        if (cachedVideoDigest.isEmpty() || now - cachedVideoAt > 15_000L) {
            cachedVideoDigest = snapshot(context, localize = false).videoDigest()
            cachedVideoAt = now
        }
        return cachedVideoDigest
    }

    private fun invalidateCache() {
        cachedDigest = ""
        cachedAt = 0L
        cachedBdayDigest = ""
        cachedBdayAt = 0L
        cachedVideoDigest = ""
        cachedVideoAt = 0L
    }

    // ── Локальные изменения ─────────────────────────────────────────────────

    /**
     * Зовётся холдерами и настройками сразу после записи поля. Ставит метку
     * времени поля и публикует снимок партнёру (с дебаунсом).
     */
    fun noteLocalChange(context: Context, field: String) {
        if (applyingRemote) return
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putLong("upd_" + field, System.currentTimeMillis())
            .apply()
        invalidateCache()
        publishSoon(context)
    }

    @Volatile private var publishJob: Job? = null

    /** Дебаунс 0.8 с: серия правок имени уезжает одним кадром. */
    fun publishSoon(context: Context) {
        publishJob?.cancel()
        val app = context.applicationContext
        publishJob = scope.launch {
            delay(800)
            publishNow(app)
        }
    }

    /** Собрать снимок (с локализацией картинок) и отдать зеркальному каналу. */
    fun publishNow(context: Context) {
        val state = snapshot(context, localize = true)
        invalidateCache()
        MirrorHub.publishProfileState(state.toJson().toString())
    }

    // ── Применение кадра партнёра ───────────────────────────────────────────

    /**
     * Пришёл «profstate». Сливаем поля (last-write-wins), возвращаем виды
     * картинок, байты которых нужно запросить («av»/«wall»).
     */
    fun onPartnerState(context: Context, incoming: State): List<String> {
        val app = context.applicationContext
        partnerState = incoming
        partnerDigest = incoming.digest()
        val mine = snapshot(app, localize = false)
        val needBytes = ArrayList<String>(3)
        applyingRemote = true
        try {
            // Текст: имя, никнейм, тема.
            if (wins(incoming.tName, incoming.name, mine.tName, mine.name)) {
                app.getSharedPreferences(MAIN_PREFS, Context.MODE_PRIVATE)
                    .edit().putString("display_name", incoming.name).apply()
                stamp(app, FIELD_NAME, incoming.tName)
            }
            if (wins(incoming.tNick, incoming.nick, mine.tNick, mine.nick)) {
                UsernameHolder.set(app, incoming.nick.ifBlank { null })
                stamp(app, FIELD_NICK, incoming.tNick)
            }
            if (wins(incoming.tTheme, incoming.theme, mine.tTheme, mine.theme)) {
                ThemeModeHolder.set(app, ThemeMode.fromStored(incoming.theme.ifBlank { null }))
                stamp(app, FIELD_THEME, incoming.tTheme)
            }
            // Картинки: решаем, чья версия побеждает; байты придут отдельно.
            if (incoming.avSha != mine.avSha &&
                wins(incoming.tAv, incoming.avSha, mine.tAv, mine.avSha)
            ) {
                stamp(app, FIELD_AV, incoming.tAv)
                if (incoming.avName.isBlank() || incoming.avSha.isBlank()) {
                    AvatarHolder.set(app, null) // у партнёра аватара нет - снимаем и здесь
                } else {
                    needBytes += FIELD_AV
                }
            }
            if (incoming.wallSha != mine.wallSha &&
                wins(incoming.tWall, incoming.wallSha, mine.tWall, mine.wallSha)
            ) {
                stamp(app, FIELD_WALL, incoming.tWall)
                if (incoming.wallName.isBlank() || incoming.wallSha.isBlank()) {
                    WallpaperHolder.set(app, null)
                } else {
                    needBytes += FIELD_WALL
                }
            }
            // Видеоаватар: ролик, подпись и форма — одно поле со своей меткой.
            // Пустой ключ у партнёра не затирает наш (правило wins(): данные
            // важнее), поэтому «снял видеоаватар» на втором телефоне не
            // повторится — так же, как не повторяется снятый аватар.
            if (incoming.videoKey() != mine.videoKey() &&
                wins(incoming.tVav, incoming.videoKey(), mine.tVav, mine.videoKey())
            ) {
                stamp(app, FIELD_VAV, incoming.tVav)
                when {
                    incoming.vavSha.isBlank() -> Unit
                    // Файл тот же — ехать нечему, обновляем только подпись и форму.
                    incoming.vavSha == mine.vavSha -> applyRemoteVideoMeta(app, incoming)
                    else -> needBytes += FIELD_VAV
                }
            }
            // День рождения: число, месяц и видимость - одно поле со своей меткой.
            if (wins(incoming.tBday, incoming.bdayKey(), mine.tBday, mine.bdayKey())) {
                applyBirthday(app, incoming.bdayDay, incoming.bdayMonth, incoming.bdayVisible)
                stamp(app, FIELD_BDAY, incoming.tBday)
            }
        } finally {
            applyingRemote = false
        }
        invalidateCache()
        return needBytes
    }

    /**
     * Подпись и форма видеоаватара от партнёра, когда сам ролик уже тот же.
     * Файла на этом устройстве может не быть (его ещё не довезли) — тогда
     * менять нечего: подпись придёт вместе с роликом.
     */
    private fun applyRemoteVideoMeta(context: Context, incoming: State) {
        val current = VideoAvatarStore.snapshot()
        if (current.path == null) return
        // Ролик тот же — это не смена видео: зеркальная запись не объявляет
        // его контактам заново (отчёт сервер7: 49 259 лишних объявлений).
        VideoAvatarStore.setMirrored(context, current.path, incoming.vavCaption, incoming.vavCircle)
    }

    /**
     * Применить день рождения партнёра (второе устройство той же личности).
     *
     * Год не трогаем: он не ездит никуда и остаётся тем, что выбрал владелец на
     * этом телефоне. Пустая дата - это «убрал»: локальная тоже убирается, иначе
     * у второго телефона дата жила бы своей жизнью.
     *
     * Запись идёт через BirthdayStore, поэтому значок дня рождения в профиле и
     * поздравления друзьям оживают сами. Петли нет: [applyingRemote] глушит
     * обратную публикацию - тем же способом, что и у имени с аватаром.
     */
    private fun applyBirthday(context: Context, day: Int, month: Int, visible: Boolean) {
        applyingRemote = true
        try {
            if (Birthday.isValid(day, month)) {
                val current = BirthdayStore.read(context)
                BirthdayStore.set(context, day, month, current?.year ?: Birthday.NO_YEAR, visible)
            } else {
                BirthdayStore.clear(context)
            }
        } finally {
            applyingRemote = false
        }
    }

    /**
     * Байты картинки профиля от партнёра: кладём файл в каноническую папку и
     * вешаем холдер на него. Имя файла берём то же, что у отправителя.
     */
    fun storeRemoteImage(context: Context, kind: String, name: String, bytes: ByteArray): Boolean {
        val app = context.applicationContext
        // Видеоаватар приходит только resumable порциями: целым куском его
        // применять нельзя — 24 МБ в памяти телефона ни к чему.
        if (kind == FIELD_VAV || bytes.size.toLong() > IMAGE_MAX_BYTES) return false
        if (!isSafeName(name)) return false
        val dir = dirFor(app, kind)
        val file = File(dir, name)
        return runCatching {
            dir.mkdirs()
            file.writeBytes(bytes)
            val uri = fileProviderUri(app, file)
            applyingRemote = true
            try {
                if (kind == FIELD_AV) AvatarHolder.set(app, uri) else WallpaperHolder.set(app, uri)
            } finally {
                applyingRemote = false
            }
            invalidateCache()
            Log.i(TAG, "profile $kind applied: ${bytes.size} B")
            true
        }.onFailure { Log.w(TAG, "storeRemoteImage($kind) failed: ${it.message}") }
            .getOrDefault(false)
    }

    data class ImageChunkResult(
        val accepted: Boolean,
        val complete: Boolean,
        val nextOffset: Long,
    )

    private val imageLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    /** Bytes already durable in the resumable profile-image staging file. */
    fun remoteImageBytesReceived(context: Context, kind: String, name: String): Long {
        if (!isTransferKind(kind) || !isSafeName(name)) return 0L
        val part = File(dirFor(context.applicationContext, kind), ".${name}.mirror.part")
        val length = part.takeIf { it.isFile }?.length() ?: 0L
        if (length > capFor(kind)) {
            runCatching { part.delete() }
            return 0L
        }
        return length
    }

    /**
     * Append one profile-image chunk at an explicit offset. Duplicate/replayed chunks are
     * compared with the durable staging file and ignored; gaps are rejected so the next request
     * can resume from the exact committed offset. The final image is only exposed after size and
     * SHA-256 verification.
     */
    fun applyRemoteImageChunk(
        context: Context,
        kind: String,
        name: String,
        expectedSha: String,
        expectedBytes: Long,
        offset: Long,
        last: Boolean,
        bytes: ByteArray,
    ): ImageChunkResult {
        val app = context.applicationContext
        if (!isTransferKind(kind) || !isSafeName(name)) {
            return ImageChunkResult(false, false, 0L)
        }
        val cap = capFor(kind)
        // expectedBytes == 0 is the compatibility form used by older peers. In that
        // form the final frame defines the length; the SHA-256 check still protects
        // the committed file and the hard cap prevents an unbounded stream.
        val sizeKnown = expectedBytes > 0L
        val finalEmpty = last && sizeKnown && offset == expectedBytes
        if ((sizeKnown && expectedBytes > cap) || offset < 0L ||
            (!finalEmpty && bytes.isEmpty()) ||
            (sizeKnown && (offset > expectedBytes || bytes.size.toLong() > expectedBytes - offset)) ||
            (!sizeKnown && (offset > cap || bytes.size.toLong() > cap - offset)) ||
            expectedSha.length != 64 || !expectedSha.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        ) {
            return ImageChunkResult(false, false, remoteImageBytesReceived(app, kind, name))
        }
        val key = kind + "|" + name
        val lock = imageLocks.computeIfAbsent(key) { Any() }
        synchronized(lock) {
            val dir = dirFor(app, kind)
            val part = File(dir, ".${name}.mirror.part")
            val target = File(dir, name)
            dir.mkdirs()
            val targetLengthMatches = target.isFile && target.length() > 0L &&
                (!sizeKnown || target.length() == expectedBytes)
            if (targetLengthMatches && sha256Of(target).equals(expectedSha, ignoreCase = true)) {
                return ImageChunkResult(true, true, target.length())
            }
            if (part.isFile && part.length() > cap) {
                runCatching { part.delete() }
            }
            var current = part.takeIf { it.isFile }?.length() ?: 0L
            var append = bytes
            if (offset > current) return ImageChunkResult(false, false, current)
            if (offset < current) {
                val overlap = minOf(bytes.size.toLong(), current - offset).toInt()
                val existing = readRange(part, offset, overlap) ?: return ImageChunkResult(false, false, current)
                if (!existing.contentEquals(bytes.copyOfRange(0, overlap))) {
                    // The prefix belongs to an older image (same filename) or
                    // was damaged. Keeping it would make every later SHA check
                    // fail, so restart from zero regardless of the offset.
                    runCatching { part.delete() }
                    if (offset != 0L) {
                        return ImageChunkResult(false, false, 0L)
                    }
                    current = 0L
                    append = bytes
                } else if (overlap == bytes.size) {
                    append = ByteArray(0)
                } else {
                    append = bytes.copyOfRange(overlap, bytes.size)
                }
            }
            if (append.isNotEmpty()) {
                runCatching {
                    java.io.FileOutputStream(part, true).use {
                        it.write(append)
                        it.flush()
                        it.fd.sync()
                    }
                }.getOrElse { return ImageChunkResult(false, false, current) }
                current += append.size
            }
            if (!last) return ImageChunkResult(true, false, current)
            if ((sizeKnown && current != expectedBytes) || current <= 0L ||
                !sha256Of(part).equals(expectedSha, ignoreCase = true)
            ) {
                // A final hash mismatch means the durable prefix itself is not
                // trustworthy. Retrying from its end would reproduce the same
                // bad digest forever, so discard it and request offset zero.
                runCatching { part.delete() }
                return ImageChunkResult(false, false, 0L)
            }
            val committed = runCatching {
                java.nio.file.Files.move(
                    part.toPath(),
                    target.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                )
                applyingRemote = true
                try {
                    applyTransferredFile(app, kind, target)
                } finally {
                    applyingRemote = false
                }
                invalidateCache()
            }.isSuccess
            return ImageChunkResult(committed, committed, if (committed) expectedBytes else current)
        }
    }

    /**
     * Положить принятый файл на место: картинка вешается на холдер по
     * FileProvider-URI, а видеоаватар — на приватный путь и в [VideoAvatarStore]
     * вместе с подписью и формой из снимка партнёра.
     */
    private fun applyTransferredFile(app: Context, kind: String, target: File) {
        if (kind == FIELD_VAV) {
            val remote = partnerState
            com.vladimir.messenger.util.AvatarFiles.pruneVideos(app, keep = target)
            // Ролик приехал зеркалом со второго устройства: файл ставим, но
            // контактам его не объявляем — они уже получили объявление от
            // того устройства, а повтор превращался в шторм служебных кадров.
            VideoAvatarStore.setMirrored(
                app,
                path = target.absolutePath,
                caption = remote?.vavCaption.orEmpty(),
                circle = remote?.vavCircle ?: true,
            )
            return
        }
        val uri = fileProviderUri(app, target)
        if (kind == FIELD_AV) AvatarHolder.set(app, uri) else WallpaperHolder.set(app, uri)
    }

    private fun readRange(file: File, offset: Long, length: Int): ByteArray? = runCatching {
        val bytes = ByteArray(length)
        java.io.RandomAccessFile(file, "r").use {
            it.seek(offset)
            it.readFully(bytes)
        }
        bytes
    }.getOrNull()

    /** Отдать файл картинки профиля (для «reqpbytes»). */
    fun imageFile(context: Context, kind: String, name: String): File? {
        if (!isSafeName(name) || !isTransferKind(kind)) return null
        val file = File(dirFor(context.applicationContext, kind), name)
        return if (file.isFile && file.length() in 1..capFor(kind)) file else null
    }

    // ── Диагностика ─────────────────────────────────────────────────────────

    /**
     * Строка в «Диагностику синхронизации»: совпадает ли профиль с партнёрским
     * устройством, а если нет - какие поля расходятся.
     */
    fun diagLine(context: Context): String {
        val partner = partnerState
        if (partner == null) {
            return "профиль: партнёрское устройство не видно"
        }
        val diff = snapshot(context, localize = false).contentDiff(partner)
        return if (diff.isEmpty()) {
            "профиль: совпадает с партнёрским устройством"
        } else {
            "профиль: расхождения - " + diff.joinToString(", ") + " (досылаются сами)"
        }
    }

    // ── Внутреннее ──────────────────────────────────────────────────────────

    /**
     * Чья версия поля побеждает: новее по метке; при равных метках - большее
     * значение (детерминированно на обоих устройствах, иначе каждое считало
     * бы правым себя и профиль бы не сошёлся).
     *
     * Защита от «пустого телефона»: пустое значение НИКОГДА не затирает
     * непустое. Без этого правила свежеустановленное устройство с пустым
     * профилем, но новой меткой времени при первой синхронизации сняло бы
     * имя, аватар и обои на полном устройстве. Цена правила: намеренно
     * очищенное поле на одном телефоне само не очистится на втором -
     * данные важнее.
     */
    private fun wins(inTs: Long, inVal: String, myTs: Long, myVal: String): Boolean =
        if (inVal == myVal) false
        else if (inVal.isBlank() && myVal.isNotBlank()) false
        else if (inTs != myTs) inTs > myTs
        else inVal > myVal

    private fun stamp(context: Context, field: String, ts: Long) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putLong("upd_" + field, ts).apply()
    }

    private fun dirFor(context: Context, kind: String): File = when (kind) {
        FIELD_AV, FIELD_VAV -> File(context.filesDir, "avatar")
        else -> File(context.filesDir, "wallpaper")
    }

    /** Виды, которые зеркало гоняет байтами: аватар, обои и видеоаватар. */
    private fun isTransferKind(kind: String): Boolean =
        kind == FIELD_AV || kind == FIELD_WALL || kind == FIELD_VAV

    /** Потолок размера для вида: у видеоаватара он свой, в 3 раза больше картинки. */
    private fun capFor(kind: String): Long =
        if (kind == FIELD_VAV) VIDEO_MAX_BYTES else IMAGE_MAX_BYTES

    /**
     * Что запросить байтами у партнёра для вида: имя файла, отпечаток и размер.
     * `null` — у партнёра этого файла нет (или он старый и поля не прислал).
     */
    fun transferOf(state: State, kind: String): Triple<String, String, Long>? {
        val (name, sha, size) = when (kind) {
            FIELD_AV -> Triple(state.avName, state.avSha, state.avBytes)
            FIELD_VAV -> Triple(state.vavName, state.vavSha, state.vavBytes)
            else -> Triple(state.wallName, state.wallSha, state.wallBytes)
        }
        return if (name.isBlank() || sha.isBlank()) null else Triple(name, sha, size)
    }

    /** Имя и отпечаток канонического файла картинки поля (пусто - картинки нет). */
    private fun imageState(context: Context, kind: String): Pair<String, String> {
        val uri = if (kind == FIELD_AV) AvatarHolder.uri.value else WallpaperHolder.uri.value
        if (uri.isNullOrBlank()) return "" to ""
        val name = Uri.parse(uri).lastPathSegment ?: return "" to ""
        val file = File(dirFor(context, kind), name)
        if (!file.isFile) return name to ""
        return name to sha256Of(file)
    }

    private fun imageBytes(context: Context, kind: String, name: String): Long {
        if (name.isBlank()) return 0L
        return File(dirFor(context, kind), name).takeIf { it.isFile }?.length() ?: 0L
    }

    /**
     * Аватар-пресет (android.resource://) или обои из галереи живут URI,
     * который второму телефону недоступен. Копируем байты в каноническую папку
     * и перевешиваем холдер на FileProvider-URI локального файла.
     */
    private fun localizeImage(context: Context, kind: String) {
        val uri = (if (kind == FIELD_AV) AvatarHolder.uri.value else WallpaperHolder.uri.value)
            ?: return
        val parsed = runCatching { Uri.parse(uri) }.getOrNull() ?: return
        val scheme = parsed.scheme ?: return
        val dir = dirFor(context, kind)
        val localName = parsed.lastPathSegment.orEmpty()
        val alreadyLocal = (scheme == "content" || scheme == "file") &&
            localName.isNotEmpty() && File(dir, localName).isFile &&
            runCatching {
                val path = if (scheme == "file") parsed.path.orEmpty() else ""
                path.isEmpty() || path.startsWith(context.filesDir.path)
            }.getOrDefault(false)
        if (alreadyLocal) return
        if (scheme == "content" && localName.isNotEmpty() && File(dir, localName).isFile) {
            // FileProvider-URI нашего же файла (аватар после кропа) - уже локален.
            return
        }
        runCatching {
            val bytes = context.contentResolver.openInputStream(parsed)?.use { it.readBytes() }
                ?: return
            if (bytes.isEmpty() || bytes.size.toLong() > IMAGE_MAX_BYTES) return
            dir.mkdirs()
            val stampMs = System.currentTimeMillis()
            val name = (if (kind == FIELD_AV) "sync_" else "wall_") + stampMs + ".jpg"
            val file = File(dir, name)
            file.writeBytes(bytes)
            val localUri = fileProviderUri(context, file)
            applyingRemote = true
            try {
                if (kind == FIELD_AV) AvatarHolder.set(context, localUri)
                else WallpaperHolder.set(context, localUri)
            } finally {
                applyingRemote = false
            }
            stamp(context, kind, stampMs)
            Log.i(TAG, "profile $kind localized: ${bytes.size} B -> $name")
        }.onFailure { Log.w(TAG, "localize $kind failed: ${it.message}") }
    }

    private fun fileProviderUri(context: Context, file: File): String =
        FileProvider.getUriForFile(
            context,
            context.packageName + ".fileprovider",
            file,
        ).toString()

    private fun isSafeName(name: String): Boolean =
        name.isNotEmpty() && name.length <= 120 &&
            !name.contains('/') && !name.contains('\\') && !name.contains("..") &&
            name.all { it.isLetterOrDigit() || it in "._-" }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { String.format("%02x", it) }

    private fun sha256Of(file: File): String = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        digest.digest().joinToString("") { String.format("%02x", it) }
    }.getOrDefault("")
}
