package com.vladimir.messenger.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil.compose.AsyncImage
import coil.decode.BitmapFactoryDecoder
import coil.request.ImageRequest
import com.vladimir.messenger.ui.motion.animationPreferences

/** Coil's bitmap decoder reads only the first frame when motion is disabled. */
@Composable
fun MotionImage(model: Any?, contentDescription: String?, modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit, alpha: Float = 1f,
    picker: Boolean = false, sticker: Boolean = false) {
    val context = LocalContext.current
    val preferences = animationPreferences()
    val animate = if (sticker) {
        if (picker) preferences.stickerPicker else preferences.stickerChat
    } else if (picker) preferences.gifPicker else preferences.gifChat
    val request = remember(context, model, animate) {
        ImageRequest.Builder(context).data(model).apply {
            if (!animate) {
                decoderFactory(BitmapFactoryDecoder.Factory())
                memoryCacheKey("apu-static:$model")
            }
        }.build()
    }
    AsyncImage(model = request, contentDescription = contentDescription, modifier = modifier, contentScale = contentScale, alpha = alpha)
}
