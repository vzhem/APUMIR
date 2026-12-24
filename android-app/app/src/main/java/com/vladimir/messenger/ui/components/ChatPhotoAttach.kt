package com.vladimir.messenger.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.vladimir.messenger.R
import com.vladimir.messenger.data.photo.ChatPhotoEncoder
import com.vladimir.messenger.util.PhotoCaption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Фото из чата: снять камерой или взять из галереи, поправить, подписать и
 * отправить (владелец 2026-12-24: «Нужно чтобы можно было прям из чата сделать
 * фотографию и прикрепить её подписать комментарий и отправить»).
 *
 * Держит всё в одном месте, потому что экраны чата — тяжёлые файлы под потолком
 * god-файлов: от экрана требуется две строки — открыть и нарисовать хост.
 */
class ChatPhotoAttachState internal constructor() {
    internal var showCamera by mutableStateOf(false)
    internal var editorSource by mutableStateOf<Bitmap?>(null)
    internal var errorRes by mutableStateOf<Int?>(null)
    internal var permissionRequest by mutableStateOf<(() -> Unit)?>(null)

    /** Снять фото: спросит разрешение на камеру, если его ещё нет. */
    fun openCamera() {
        permissionRequest?.invoke()
    }

    /** Поправить выбранное в галерее фото перед отправкой. */
    fun openEditor(uri: Uri) {
        editorSource = null
        pendingUri = uri
    }

    /**
     * Выбранный файл — картинка? Тогда открываем редактор с подписью и
     * возвращаем true; прочие файлы экран отправляет прежним путём.
     */
    fun openEditorIfImage(uri: Uri): Boolean {
        val type = context.contentResolver.getType(uri).orEmpty()
        if (!type.startsWith("image/") || type.equals("image/gif", ignoreCase = true)) return false
        openEditor(uri)
        return true
    }

    internal lateinit var context: android.content.Context

    internal var pendingUri by mutableStateOf<Uri?>(null)
}

@Composable
fun rememberChatPhotoAttach(onReady: (Uri) -> Unit): ChatPhotoAttachState {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember { ChatPhotoAttachState() }
    state.context = context
    val ready by androidx.compose.runtime.rememberUpdatedState(onReady)

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) state.showCamera = true else state.errorRes = R.string.chat_photo_no_camera
    }
    state.permissionRequest = {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) state.showCamera = true else permission.launch(Manifest.permission.CAMERA)
    }

    // Выбранное в галерее фото открывается в редакторе: отправлять его «как
    // есть» больше не нужно — владелец просил правку и для снятого, и для
    // прикреплённого снимка.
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

    ChatPhotoAttachHost(state) { composed ->
        scope.launch {
            val uri = withContext(Dispatchers.IO) {
                runCatching {
                    val name = PhotoCaption.newFileName(composed.caption)
                    ChatPhotoEncoder.writeOutgoing(context, composed.bytes, name)
                }.getOrNull()
            }
            if (uri != null) ready(uri) else state.errorRes = R.string.chat_photo_failed
        }
    }
    return state
}

/** Камера и редактор фото: рисуются поверх экрана чата, когда их открыли. */
@Composable
private fun ChatPhotoAttachHost(state: ChatPhotoAttachState, onComposed: (ComposedPhoto) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    if (state.showCamera) {
        StoryCameraDialog(
            onDismiss = { state.showCamera = false },
            onCaptured = { target ->
                state.showCamera = false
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
