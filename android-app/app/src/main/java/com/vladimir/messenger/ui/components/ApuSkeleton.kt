package com.vladimir.messenger.ui.components

import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.composed
import androidx.compose.ui.unit.dp

/**
 * Мягкая «переливающаяся» заливка для заглушек загрузки: вместо пустого экрана
 * пользователь видит очертания будущих сообщений — так делают премиальные мессенджеры.
 */
fun Modifier.apuSkeleton(): Modifier = composed {
    // Заглушка загрузки статична: если сеть долгая, она не должна крутить
    // бесконечный перелив и греть телефон.
    val shift = com.vladimir.messenger.ui.motion.decorativePhaseState(0.35f, 1800)
    val base = Color(0xFFE6ECF3)
    val glow = Color.White.copy(alpha = 0.85f)
    drawWithCache {
        val stripe = Brush.linearGradient(
            colors = listOf(base, glow, base),
            start = Offset.Zero,
            end = Offset(300f, 0f),
        )
        onDrawBehind {
            val x = shift.value * 400f
            // Движется только кисть, границы прямоугольника остаются на месте.
            translate(left = x) { drawRect(stripe, topLeft = Offset(-x, 0f), size = size) }
        }
    }
}

/** Заглушка одной строки сообщения: аватар и две полосы текста. */
@Composable
fun ApuSkeletonMessageRow(incoming: Boolean, modifier: Modifier = Modifier) {
    val bubble = RoundedCornerShape(18.dp)
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = if (incoming) Arrangement.Start else Arrangement.End,
    ) {
        if (incoming) {
            Spacer(Modifier.size(36.dp).clip(CircleShape).apuSkeleton())
            Spacer(Modifier.width(8.dp))
        }
        Column(
            modifier = Modifier
                .width(if (incoming) 200.dp else 170.dp)
                .clip(bubble)
                .apuSkeleton()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Spacer(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)).apuSkeleton())
            Spacer(Modifier.fillMaxWidth(0.6f).height(10.dp).clip(RoundedCornerShape(5.dp)).apuSkeleton())
        }
    }
}

/** Экран загрузки ленты: несколько заглушек с чередованием входящих и исходящих. */
@Composable
fun ApuSkeletonChatFeed(modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth().padding(top = 8.dp)) {
        repeat(6) { index ->
            ApuSkeletonMessageRow(incoming = index % 2 == 0)
        }
    }
}
