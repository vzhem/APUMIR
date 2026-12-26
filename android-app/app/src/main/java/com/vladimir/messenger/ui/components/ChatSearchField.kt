package com.vladimir.messenger.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.R

/**
 * Поиск по сообщениям чата, группы или канала: одна подпись внутри поля и
 * фирменная светлая подложка с золотой кромкой — поле выделено на любых
 * обоях.
 *
 * Владелец 2026-12-24 (скриншот группы): «"поиск в чате" пишется дважды и
 * поле какое-то не выделенное». Прежнее поле рисовало подпись дважды
 * (заголовок над полем и такой же текст внутри — у `ApuFormTextField`
 * placeholder по умолчанию равен label) и сливалось со светлыми обоями.
 */
@Composable
fun ChatSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .apuPremiumLift(4.dp, shape)
            .apuBubbleSurface(color = Color(0xFFF9FAFC).copy(alpha = 0.96f), shape = shape)
            .apuPremiumThread(shape = shape, inset = 14.dp)
            .apuPremiumGloss(shape, intensity = 0.35f, topFraction = 0.6f),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = ApuBubbleTextColor),
            cursorBrush = SolidColor(ApuBubbleAccentColor),
            decorationBox = { innerTextField ->
                Box(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                    if (value.isEmpty()) {
                        Text(
                            stringResource(R.string.chat_search_in_chat),
                            color = ApuBubbleMutedColor,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                    innerTextField()
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
