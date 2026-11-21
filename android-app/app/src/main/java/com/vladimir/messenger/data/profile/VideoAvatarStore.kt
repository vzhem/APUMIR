package com.vladimir.messenger.data.profile

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Свой видеоаватар: короткий ролик в приватной папке приложения и выбранная
 * форма. Постер ставится обычным JPEG-аватаром; ролик отдельно доставляется
 * контактам и второму устройству. Поле подписи сохраняется для совместимости
 * со старым профилем и зеркалом, но редактор аватара его больше не показывает.
 */
object VideoAvatarStore {
    private const val PREFS = "p2p_prefs"
    private const val KEY = "my_video_avatar_path"
    private const val KEY_CAPTION = "my_video_avatar_caption"
    private const val KEY_CIRCLE = "my_video_avatar_circle"

    /** Что лежит в хранилище: файл, старое поле подписи и форма показа. */
    data class State(
        val path: String?,
        val caption: String,
        val circle: Boolean,
    ) {
        val isActive: Boolean get() = !path.isNullOrBlank()
    }

    private val _path = MutableStateFlow<String?>(null)
    val path: StateFlow<String?> = _path.asStateFlow()

    private val _caption = MutableStateFlow("")
    val caption: StateFlow<String> = _caption.asStateFlow()

    /**
     * Круг или обычный формат. Как и в историях, это маска показа, а не обрезка
     * файла: круг показывает центральную часть кадра, обычный сохраняет
     * пропорции внутри круглой рамки аватара.
     */
    private val _circle = MutableStateFlow(true)
    val circle: StateFlow<Boolean> = _circle.asStateFlow()

    fun init(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _path.value = prefs.getString(KEY, null).orEmpty().ifBlank { null }
        _caption.value = prefs.getString(KEY_CAPTION, null).orEmpty()
        _circle.value = prefs.getBoolean(KEY_CIRCLE, true)
    }

    /** Снимок хранилища: нужен установщику и проверкам, где поток излишен. */
    fun snapshot(): State = State(_path.value, _caption.value, _circle.value)

    /**
     * Записать видеоаватар. [path] = null убирает видео (обычная картинка
     * остаётся): подпись и форма чистятся вместе с ним, чтобы следующий аватар
     * не унаследовал чужую подпись.
     */
    fun set(context: Context, path: String?, caption: String = "", circle: Boolean = true) {
        val active = path?.takeIf { it.isNotBlank() }
        val previous = _path.value
        val previousCircle = _circle.value
        val storedCaption = if (active == null) "" else caption.take(VideoAvatarPolicy.MAX_CAPTION_CHARS)
        write(context, active, storedCaption, circle)
        // Контакты узнают о новом ролике (или его снятии) сразу, а не к следующему
        // анонсу: мост к координатору обмена видеоаватарами.
        //
        // Только когда ролик ДЕЙСТВИТЕЛЬНО сменился (или человек сменил форму
        // показа — её видно в кружке у собеседника). Каждое зеркальное
        // обновление подписи/формы (ProfileMirror), каждая установка того же
        // пути и повторный `set` из редактора раньше объявляли видео заново
        // всем контактам. Отчёт `сервер7` (2026-11-21): «объявления: принято
        // 17 123, не ушло сразу 49 259» — то есть объявления уходили чаще,
        // чем раз в две минуты, и каждое публиковалось в брокер.
        if (previous != active || previousCircle != circle) {
            com.vladimir.messenger.data.avatavideo.AvatarVideoGossip.onMyVideoChanged(context)
        }
    }

    /**
     * Записать видеоаватар, приехавший ЗЕРКАЛОМ со второго устройства.
     *
     * Отличие от [set] ровно одно и важное: объявления контактам здесь нет.
     * Второе устройство той же личности — не новый ролик для друзей, и
     * повторный анонс на каждое зеркальное обновление профиля превращался в
     * шторм служебных кадров (см. [set]).
     */
    fun setMirrored(context: Context, path: String?, caption: String, circle: Boolean) {
        val active = path?.takeIf { it.isNotBlank() }
        write(
            context,
            active,
            if (active == null) "" else caption.take(VideoAvatarPolicy.MAX_CAPTION_CHARS),
            circle,
        )
    }

    private fun write(context: Context, active: String?, storedCaption: String, circle: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, active.orEmpty())
            .putString(KEY_CAPTION, storedCaption)
            .putBoolean(KEY_CIRCLE, circle)
            .apply()
        _path.value = active
        _caption.value = storedCaption
        _circle.value = circle
    }

    /** Убрать видеоаватар, не трогая обычную картинку. */
    fun clear(context: Context) = set(context, null)
}
