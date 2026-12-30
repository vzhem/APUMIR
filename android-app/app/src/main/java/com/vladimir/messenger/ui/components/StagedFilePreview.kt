package com.vladimir.messenger.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.data.group.GroupFileMarker
import com.vladimir.messenger.data.group.GroupFilePreviewStore

/**
 * Задача 75: ведущий элемент чипа staged-вложения (группа и канал).
 * У статичной картинки — миниатюра из preview-стора (stage() генерирует её
 * сразу при прикреплении): человек видит фото, которое собирается отправить,
 * а не только значок файла. У прочих файлов — прежний значок по типу.
 * Не загрузилась миниатюра — откат к значку, вложение не теряется.
 */
@Composable
fun StagedFileLeading(info: GroupFileMarker.Info, tint: Color = Color.Unspecified) {
    val context = LocalContext.current
    val previewPath = remember(info.sha256) {
        if (GroupFileMarker.isStaticImage(info)) {
            GroupFilePreviewStore.previewFile(context, info.sha256)?.absolutePath
        } else {
            null
        }
    }
    var bitmap by remember(previewPath) {
        mutableStateOf(AvatarBitmaps.cachedFile(previewPath, sampleSize = 4))
    }
    LaunchedEffect(previewPath) {
        if (bitmap == null && previewPath != null) {
            bitmap = AvatarBitmaps.loadFile(previewPath, sampleSize = 4)
        }
    }
    val bmp = bitmap
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)),
        )
    } else {
        Icon(
            fileIconFor(info.mediaType),
            contentDescription = null,
            modifier = Modifier.size(22.dp),
            tint = tint,
        )
    }
}
