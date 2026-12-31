package com.vladimir.messenger.ui.screens.chat

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.ui.components.apuBubbleSurface
import com.vladimir.messenger.ui.components.apuPremiumGloss
import com.vladimir.messenger.ui.components.apuPremiumLift
import com.vladimir.messenger.ui.components.apuPremiumThread

/**
 * Пузырь верхней панели главного экрана (задача 61): ранг с сердечками и
 * кнопки поиска/QR/меню лежат на одной премиальной поверхности во всю
 * ширину — той же, что у полоски вкладок под ней. Вынесена сюда, потому что
 * ChatListScreen у потолка god-файла.
 */
@Composable
internal fun Modifier.chatListTopBubble(): Modifier {
    val shape = RoundedCornerShape(18.dp)
    // Статус-бар сверху — не под пузырём (задача 63): без этого отступа
    // поверхность пузыря заходила под часы/антенну/батарею и закрывала их.
    // TopAppBar при этом сам инсеты не применяет (windowInsets = 0 в экране).
    return statusBarsPadding()
        .padding(horizontal = 12.dp, vertical = 6.dp)
        .apuPremiumLift(6.dp, shape)
        .apuBubbleSurface(shape = shape)
        .apuPremiumThread(shape = shape, inset = 18.dp)
        // Глянец здесь убран почти в ноль (задача 62): на светлой поверхности
        // 0.45 белела пузырь и замывала значки поиска/QR/меню и текст ранга.
        .apuPremiumGloss(shape, intensity = 0.12f, topFraction = 0.45f)
}
