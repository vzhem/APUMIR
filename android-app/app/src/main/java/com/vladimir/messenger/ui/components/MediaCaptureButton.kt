package com.vladimir.messenger.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.R

/**
 * Одна кнопка «фото или видео» вместо двух разных (задача 55, владелец
 * 2026-12-29: «объединить как в топовых мессенджерах, внутри выбирать фото
 * или видео, значок двойной»). Тап открывает меню из двух действий; если
 * действие одно — сразу оно. Значок рисуется сам: корпус камеры с
 * объективом и треугольник «play» в углу — фото и видео в одном символе.
 *
 * Нажатие — пружинное сжатие, как в Telegram: кнопка чуть «пружинит»
 * под пальцем (scale 0.82 с возвратом пружиной), а не просто меняет цвет.
 */
@Composable
fun MediaCaptureButton(
    onTakePhoto: (() -> Unit)?,
    onRecordVideo: (() -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    available: Boolean = true,
) {
    if (onTakePhoto == null && onRecordVideo == null) return
    var menuOpen by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.82f else 1f,
        animationSpec = spring(dampingRatio = 0.45f, stiffness = 380f),
        label = "mediaCapturePress",
    )
    Box(modifier = modifier) {
        IconButton(
            onClick = {
                if (onTakePhoto != null && onRecordVideo != null) {
                    menuOpen = true
                } else {
                    (onTakePhoto ?: onRecordVideo)?.invoke()
                }
            },
            enabled = enabled,
            interactionSource = interaction,
            modifier = Modifier
                .size(40.dp)
                .graphicsLayer { scaleX = scale; scaleY = scale },
        ) {
            MediaDualIcon(tint = if (available) Color(0xFF5A6472) else Color(0xFF9AA3AF))
        }
        if (onTakePhoto != null && onRecordVideo != null) {
            ApuActionsMenu(
                expanded = menuOpen,
                onDismiss = { menuOpen = false },
                actions = listOf(
                    ApuAction(
                        title = stringResource(R.string.chat_photo_take),
                        icon = Icons.Default.PhotoCamera,
                    ) {
                        menuOpen = false
                        onTakePhoto()
                    },
                    ApuAction(
                        title = stringResource(R.string.video_note_record),
                        icon = Icons.Default.Videocam,
                    ) {
                        menuOpen = false
                        onRecordVideo()
                    },
                ),
            )
        }
    }
}

/** Двойной значок: камера (фото) + треугольник «play» (видео) в углу. */
@Composable
private fun MediaDualIcon(tint: Color) {
    val description = stringResource(R.string.media_capture_button)
    Canvas(
        modifier = Modifier
            .size(26.dp)
            .semantics(mergeDescendants = true) { contentDescription = description }
    ) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(1.7.dp.toPx())
        // Горка видоискателя сверху корпуса.
        drawRoundRect(
            tint,
            topLeft = Offset(w * 0.32f, h * 0.14f),
            size = Size(w * 0.36f, h * 0.18f),
            cornerRadius = CornerRadius(2.dp.toPx()),
            style = stroke,
        )
        // Корпус камеры.
        drawRoundRect(
            tint,
            topLeft = Offset(w * 0.08f, h * 0.28f),
            size = Size(w * 0.68f, h * 0.52f),
            cornerRadius = CornerRadius(3.5.dp.toPx()),
            style = stroke,
        )
        // Объектив.
        drawCircle(
            tint,
            radius = minOf(w, h) * 0.135f,
            center = Offset(w * 0.42f, h * 0.54f),
            style = stroke,
        )
        // Треугольник «play» в правом нижнем углу — видео.
        val play = Path().apply {
            moveTo(w * 0.72f, h * 0.52f)
            lineTo(w * 0.72f, h * 0.86f)
            lineTo(w * 0.98f, h * 0.69f)
            close()
        }
        drawPath(play, tint)
    }
}
