package com.vladimir.messenger.ui.components

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.vladimir.messenger.R
import com.vladimir.messenger.data.photo.ChatPhotoEncoder
import com.vladimir.messenger.data.rank.FeatureRankPolicy
import com.vladimir.messenger.data.rank.RankCapability
import com.vladimir.messenger.data.referral.ReferralRankStore
import com.vladimir.messenger.data.story.StoryPhoto
import com.vladimir.messenger.data.video.VideoQuality
import com.vladimir.messenger.data.video.VideoTranscoder
import com.vladimir.messenger.util.PhotoCaption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Фото в переписке и в канале: снять камерой или взять из галереи, поправить,
 * подписать и отправить (владелец 2026-12-24: «Нужно чтобы можно было прям из
 * чата сделать фотографию и прикрепить её подписать комментарий и отправить»,
 * затем «Нужно сделать и в группах и в каналах. Нужно чтобы это было доступно с
 * третьего ранга. И сделай чтобы когда из галереи прикрепляешь тяжёлое фото то
 * оно тоже чтобы отправлялось максимально лёгкое но качественное»).
 *
 * Держит всё в одном месте, потому что экраны чата, группы и канала — тяжёлые
 * файлы под потолком god-файлов: от экрана требуется одна-две строки.
 *
 * Право снимать и отправлять фото — с ранга «Круг друзей» (3), ровно как все
 * вложения (`FileTransferRankPolicy`); до этого ранга кнопки камеры нет.
 */
class ChatPhotoAttachState internal constructor() {
    internal var showCamera by mutableStateOf(false)
    internal var editorSource by mutableStateOf<Bitmap?>(null)
    internal var errorRes by mutableStateOf<Int?>(null)
    internal var permissionRequest by mutableStateOf<(() -> Unit)?>(null)
    internal var pendingUri by mutableStateOf<Uri?>(null)
    /** Откуда взят снимок: исходный файл нужен, чтобы не пережимать его зря. */
    internal var originalUri by mutableStateOf<Uri?>(null)
    /** Открыт ли редактор: канал забирает готовый кадр себе, а не отправляет файлом. */
    internal var onComposed: ((ComposedPhoto) -> Unit)? = null
    /** Есть ли право на фото: ранг «Круг друзей» и выше. */
    internal var allowed by mutableStateOf(false)
    /** Идёт подготовка пачки из галереи: пережимаем фото и перекодируем видео. */
    internal var preparing by mutableStateOf(false)
    /** Открыта ли телеграм-пикер галереи (ChatMediaPickerSheet). */
    internal var showMediaPicker by mutableStateOf(false)
    internal var mediaMultiSelect by mutableStateOf(false)
    internal lateinit var context: Context

    /** Снять фото: спросит разрешение на камеру, если его ещё нет. */
    fun openCamera() {
        permissionRequest?.invoke()
    }

    /** Открыть галерею в телеграм-стиле: выбор кадров кружками с порядком. */
    fun openMediaPicker(multiSelect: Boolean = false) {
        mediaMultiSelect = multiSelect
        showMediaPicker = true
    }

    /** Поправить выбранное в галерее фото перед отправкой. */
    fun openEditor(uri: Uri) {
        editorSource = null
        originalUri = uri
        pendingUri = uri
    }

    /**
     * Выбранный файл — картинка? Тогда открываем редактор с подписью и
     * возвращаем true; прочие файлы экран отправляет прежним путём.
     *
     * Тип спрашиваем не только у системы: некоторые галереи и файловые
     * менеджеры отдают `application/octet-stream` на обычный JPEG, и такое фото
     * уходило собеседнику тяжёлым файлом, минуя сжатие. Поэтому смотрим ещё на
     * имя файла и на первые байты.
     */
    fun openEditorIfImage(uri: Uri): Boolean {
        if (!isImage(context, uri)) return false
        openEditor(uri)
        return true
    }

    companion object {
        /** Картинка ли это: по типу, по имени и по первым байтам файла. */
        fun isImage(context: Context, uri: Uri): Boolean {
            val type = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty()
            if (type.equals("image/gif", true)) return false
            if (type.startsWith("image/")) return true
            val name = runCatching {
                context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            }.getOrNull().orEmpty().lowercase()
            if (name.endsWith(".gif")) return false
            if (IMAGE_SUFFIXES.any { name.endsWith(it) }) return true
            return hasImageSignature(context, uri)
        }

        private val IMAGE_SUFFIXES = listOf(".jpg", ".jpeg", ".png", ".webp", ".heic", ".heif", ".bmp")

        /** Первые байты файла: JPEG, PNG, WebP, BMP или HEIC. */
        private fun hasImageSignature(context: Context, uri: Uri): Boolean {
            val head = runCatching {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    val buffer = ByteArray(16)
                    var read = 0
                    while (read < buffer.size) {
                        val chunk = input.read(buffer, read, buffer.size - read)
                        if (chunk <= 0) break
                        read += chunk
                    }
                    buffer.copyOf(read)
                }
            }.getOrNull() ?: return false
            if (head.size < 12) return false
            fun at(index: Int) = head[index].toInt() and 0xFF
            val jpeg = at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF
            val png = at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4E && at(3) == 0x47
            val webp = at(0) == 'R'.code && at(1) == 'I'.code && at(2) == 'F'.code && at(3) == 'F'.code &&
                at(8) == 'W'.code && at(9) == 'E'.code && at(10) == 'B'.code && at(11) == 'P'.code
            val bmp = at(0) == 'B'.code && at(1) == 'M'.code
            val heic = at(4) == 'f'.code && at(5) == 't'.code && at(6) == 'y'.code && at(7) == 'p'.code
            return jpeg || png || webp || bmp || heic
        }
    }
}

/**
 * Можно ли человеку снимать и отправлять фото.
 *
 * Право живёт в одном месте — `RankCapability.SEND_PHOTO` («Отправка фото из
 * галереи, камеры и вставкой из буфера», с ранга «Круг друзей», 3): решение
 * владельца от 2026-12-24 «Нужно чтобы это было доступно с третьего ранга».
 * До третьего ранга кнопки камеры нет, а отправка дополнительно проверяется
 * той же политикой в `FileTransferRankPolicy.requireCanSend`.
 */
@Composable
fun rememberPhotoAllowed(): Boolean {
    val context = LocalContext.current.applicationContext
    var allowed by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        allowed = withContext(Dispatchers.IO) {
            runCatching {
                FeatureRankPolicy.isAllowed(
                    ReferralRankStore.qualifiedDirectCount(context),
                    RankCapability.SEND_PHOTO,
                )
            }.getOrDefault(false)
        }
    }
    return allowed
}

@Composable
fun rememberChatPhotoAttach(onReady: (Uri) -> Unit): ChatPhotoAttachState =
    rememberChatPhotoAttach(onReady = onReady, onComposed = null)

/**
 * @param onReady готовый файл (личный чат и группа отправляют фото файлом).
 * @param onComposed готовый кадр (канал кладёт его в пост сам); если задан,
 *   файловая отправка не запускается.
 */
@Composable
fun rememberChatPhotoAttach(
    onReady: (Uri) -> Unit,
    onComposed: ((ComposedPhoto) -> Unit)? = null,
    onReadyBatch: ((List<Uri>) -> Unit)? = null,
): ChatPhotoAttachState {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember { ChatPhotoAttachState() }
    state.context = context
    state.onComposed = onComposed
    val ready by androidx.compose.runtime.rememberUpdatedState(onReady)
    val allowed = rememberPhotoAllowed()
    state.allowed = allowed

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) state.showCamera = true else state.errorRes = R.string.chat_photo_no_camera
    }
    state.permissionRequest = {
        val grantedCamera = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (grantedCamera) state.showCamera = true else permission.launch(Manifest.permission.CAMERA)
    }

    // Выбранное в галерее фото открывается в редакторе: отправлять его «как
    // есть» больше не нужно — владелец просил правку и сжатие для любого
    // снимка, и снятого, и прикреплённого.
    val pending = state.pendingUri
    androidx.compose.runtime.LaunchedEffect(pending) {
        if (pending == null) return@LaunchedEffect
        state.pendingUri = null
        val decoded = withContext(Dispatchers.IO) {
            runCatching { ChatPhotoEncoder.decodeForEdit(context, pending) }.getOrNull()
        }
        if (decoded != null) state.editorSource = decoded else state.errorRes = R.string.chat_photo_failed
    }

    val error = state.errorRes
    androidx.compose.runtime.LaunchedEffect(error) {
        if (error == null) return@LaunchedEffect
        state.errorRes = null
        Toast.makeText(context, context.getString(error), Toast.LENGTH_LONG).show()
    }

    ChatPhotoAttachHost(
        state = state,
        onReady = { ready(it) },
        onReadyBatch = onReadyBatch,
        onComposed = { composed ->
            val custom = state.onComposed
            if (custom != null) {
                custom(composed)
            } else {
                scope.launch {
                    val uri = withContext(Dispatchers.IO) {
                        runCatching { outgoingUri(context, composed, state.originalUri) }.getOrNull()
                    }
                    state.originalUri = null
                    if (uri != null) ready(uri) else state.errorRes = R.string.chat_photo_failed
                }
            }
        },
    )
    return state
}

/**
 * Готовый файл к отправке.
 *
 * Если человек ничего не правил, а снимок и так лёгкий и небольшой, отдаём
 * ИСХОДНЫЕ байты без пережатия: повторное сжатие JPEG портит картинку, и
 * делать его «на всякий случай» нельзя — владелец просил «максимально лёгкое,
 * но качественное», а не «пережатое».
 */
private fun outgoingUri(context: Context, composed: ComposedPhoto, original: Uri?): Uri {
    val name = PhotoCaption.newFileName(composed.caption)
    val source = original?.takeIf { composed.untouched && it.scheme == "content" }
        ?.let { runCatching { originalBytesIfSmallEnough(context, it) }.getOrNull() }
    return ChatPhotoEncoder.writeOutgoing(context, source ?: composed.bytes, name)
}

/** Байты исходного файла, если он уже JPEG и укладывается в наши пределы. */
private fun originalBytesIfSmallEnough(context: Context, uri: Uri): ByteArray? {
    val declared = runCatching {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else -1L }
    }.getOrNull() ?: -1L
    if (declared <= 0L || declared > ChatPhotoEncoder.DEFAULT_BUDGET_BYTES) return null
    val type = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty()
    if (!type.equals("image/jpeg", true) && !type.equals("image/jpg", true)) return null
    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
    if (bytes.size > ChatPhotoEncoder.DEFAULT_BUDGET_BYTES) return null
    // Сторону проверяем по заголовку: пережимать небольшой снимок незачем.
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    if (maxOf(bounds.outWidth, bounds.outHeight) > ChatPhotoEncoder.DEFAULT_MAX_SIDE) return null
    return bytes
}

/** Камера и редактор фото: рисуются поверх экрана, когда их открыли. */
@Composable
private fun ChatPhotoAttachHost(
    state: ChatPhotoAttachState,
    onReady: (Uri) -> Unit,
    onReadyBatch: ((List<Uri>) -> Unit)?,
    onComposed: (ComposedPhoto) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Запасной путь пикера без разрешения на медиа: обычный системный выбор.
    // Задача 74 (владелец): выбранное через системный проводник фото обязано
    // прикрепиться сразу и уже сжатым (160 КБ-бюджет энкодера), а не уходить
    // 6-мегабайтным файлом и не требовать лишнего шага редактора, на котором
    // выбор терялся. Поэтому картинку и видео здесь готовим тем же путём,
    // что галерею (preparedOutgoingUri: фото — пережатие, видео — перекодировка
    // в высоком качестве), документы уходят как есть. Разрешение на чтение
    // дополнительно закрепляем: без persistable-права ряд проводников
    // отозвал доступ к моменту чтения, и вложение молча терялось.
    val fileFallback = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            val isVideo = context.contentResolver.getType(uri).orEmpty().startsWith("video/")
            if (isVideo || ChatPhotoAttachState.isImage(context, uri)) {
                state.preparing = true
                scope.launch {
                    try {
                        val prepared = withContext(Dispatchers.IO) {
                            preparedOutgoingUri(context, ChatMediaPick(uri, isVideo, VideoQuality.HIGH))
                        }
                        onReady(prepared ?: uri)
                    } finally {
                        state.preparing = false
                    }
                }
            } else {
                onReady(uri)
            }
        }
    }

    if (state.showMediaPicker) {
        ChatMediaPickerSheet(
            multiSelect = state.mediaMultiSelect,
            onDismiss = { state.showMediaPicker = false },
            onCamera = {
                state.showMediaPicker = false
                state.openCamera()
            },
            onFile = {
                state.showMediaPicker = false
                fileFallback.launch(arrayOf("*/*"))
            },
            onPicked = { picks ->
                state.showMediaPicker = false
                handleMediaPicks(picks, state, onReady, onReadyBatch, scope)
            },
        )
    }

    if (state.preparing) {
        Box(Modifier.fillMaxSize().padding(bottom = 96.dp), contentAlignment = Alignment.BottomCenter) {
            Row(
                Modifier.apuBubbleSurface(color = androidx.compose.material3.MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.size(10.dp))
                Text(stringResource(R.string.chat_media_picker_compressing))
            }
        }
    }

    if (state.showCamera) {
        StoryCameraDialog(
            onDismiss = { state.showCamera = false },
            onCaptured = { target ->
                state.showCamera = false
                state.originalUri = null
                scope.launch {
                    val decoded = withContext(Dispatchers.IO) {
                        runCatching { ChatPhotoEncoder.decodeForEdit(target.file) }.getOrNull()
                    }
                    target.delete()
                    if (decoded != null) state.editorSource = decoded
                    else state.errorRes = R.string.chat_photo_failed
                }
            },
        )
    }

    val source = state.editorSource
    if (source != null) {
        ChatPhotoComposerDialog(
            source = source,
            onCancel = {
                state.editorSource = null
                state.originalUri = null
                source.recycle()
            },
            onSend = { composed ->
                state.editorSource = null
                source.recycle()
                onComposed(composed)
            },
        )
    }
}

/**
 * Выбор из телеграм-галереи: одно фото — в редактор как раньше; пачка —
 * подготовить каждый кадр (пережать картинку, видео и гифки как есть) и
 * отдать одним списком; канал берёт первый кадр редактором себе.
 */
private fun handleMediaPicks(
    picks: List<ChatMediaPick>,
    state: ChatPhotoAttachState,
    onReady: (Uri) -> Unit,
    onReadyBatch: ((List<Uri>) -> Unit)?,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    if (picks.isEmpty()) return
    val single = picks.singleOrNull()
    if (single != null && !single.isVideo && ChatPhotoAttachState.isImage(state.context, single.uri)) {
        state.openEditor(single.uri)
        return
    }
    if (state.onComposed != null) {
        picks.firstOrNull { !it.isVideo }?.let { state.openEditor(it.uri) }
        return
    }
    scope.launch {
        state.preparing = true
        try {
            val prepared = withContext(Dispatchers.IO) {
                picks.mapNotNull { pick -> preparedOutgoingUri(state.context, pick) }
            }
            if (prepared.isEmpty()) {
                state.errorRes = R.string.chat_photo_failed
                return@launch
            }
            withContext(Dispatchers.Main) {
                state.preparing = false
                if (onReadyBatch != null) onReadyBatch(prepared) else prepared.forEach(onReady)
            }
        } finally {
            state.preparing = false
        }
    }
}

/** Готовый к отправке файл из галереи: картинку пережимаем, видео перекодируем по выбору качества. */
private fun preparedOutgoingUri(context: Context, pick: ChatMediaPick): Uri? {
    if (pick.isVideo) {
        if (pick.videoQuality == VideoQuality.ORIGINAL) return pick.uri
        // Транспайлер никогда не бросает наружу и возвращает null, если
        // пережимать нечего или не вышло: тогда уходит исходный файл.
        return try {
            VideoTranscoder.transcodeToCache(context, pick.uri, pick.videoQuality) ?: pick.uri
        } catch (e: Exception) {
            Log.w("ChatPhotoAttach", "gallery video transcode failed, sending original", e)
            pick.uri
        }
    }
    val mime = runCatching { context.contentResolver.getType(pick.uri) }.getOrNull().orEmpty()
    if (mime.equals("image/gif", true)) return pick.uri
    if (!ChatPhotoAttachState.isImage(context, pick.uri)) return pick.uri
    val bitmap = runCatching { ChatPhotoEncoder.decodeForEdit(context, pick.uri) }.getOrNull() ?: return pick.uri
    return try {
        val bytes = ChatPhotoEncoder.encode(bitmap)
        ChatPhotoEncoder.writeOutgoing(context, bytes, PhotoCaption.newFileName(null))
    } catch (e: Exception) {
        // Не теряем причину молча: контракт silent-catch запрещает голый catch;
        // исходник при этом всё равно уйдёт как есть (см. вызов выше).
        Log.w("ChatPhotoAttach", "gallery re-encode failed, sending original", e)
        null
    } finally {
        bitmap.recycle()
    }
}

/**\n * Кнопка камеры внутри поля ввода — одна на группу и на канал: экраны под
 * потолком god-файлов, поэтому кнопка живёт здесь, а не в каждом из них.
 */
@Composable
fun ChatPhotoCameraIcon(onClick: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick = onClick, modifier = modifier.size(40.dp)) {
        Icon(
            Icons.Filled.PhotoCamera,
            contentDescription = stringResource(R.string.chat_photo_take),
            tint = Color(0xFF5A6472),
        )
    }
}
