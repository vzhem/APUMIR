package com.vladimir.messenger.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.core.view.WindowCompat

// =============================================================================
// Палитра «индиго + золото» в тон стеклянным плиткам бренда (2026-12-21).
// Ночь: глубокий индиго-фон, золотые акценты, светлое индиго для вторичного.
// День: слоновая кость, бронзово-золотой акцент, индиго для вторичного.
// =============================================================================

// Золото APU: тот же тёплый оттенок, что в постах VK и премиальных элементах.
// Для текста и тонких контуров используется более тёмный, контрастный оттенок.
private val Gold40        = Color(0xFF845808)  // глубокое золото для текста/ссылок
private val Gold80        = ApuBrandGold      // яркое фирменное золото
private val GoldOnDark    = ApuBrandGoldInk   // читаемые тёмные чернила на золоте
private val GoldOnLight   = ApuBrandGoldInk
private val GoldContNight = Color(0xFF4A3814)
private val GoldContOnN   = Color(0xFFFFE79B)
private val GoldContDay   = Color(0xFFFFE79B)
private val GoldContOnD   = Color(0xFF463205)

// Стальная синь — вторичный акцент
private val Steel40       = Color(0xFF2B1F92)
private val Steel80       = Color(0xFF8B7FF2)
private val SteelContN    = Color(0xFF2A2270)
private val SteelContOnN  = Color(0xFFCFCAF7)
private val SteelContD    = Color(0xFFDCD7FA)
private val SteelContOnD  = Color(0xFF221A5E)

// Янтарь — третичный акцент
private val Amber40       = Color(0xFF8F4A00)
private val Amber80       = Color(0xFFFFB765)

// Ночной navy
private val NavyBg        = Color(0xFF0B0A22)
private val NavySurface   = Color(0xFF12102E)
private val NavySurfaceV  = Color(0xFF232060)
private val NavyOn        = Color(0xFFE6E4F8)
private val NavyOnVar     = Color(0xFFB7B2D8)
private val NavyOutline   = Color(0xFF453D82)
private val NavyOutlineV  = Color(0xFF282262)

// Дневная слоновая кость
private val IvoryBg       = Color(0xFFFAF7F0)
private val IvorySurface  = Color(0xFFFDFBF5)
private val IvorySurfaceV = Color(0xFFE9E2D2)
private val IvoryOn       = Color(0xFF1E2430)
private val IvoryOnVar    = Color(0xFF4A4639)
private val IvoryOutline  = Color(0xFF7B7668)
private val IvoryOutlineV = Color(0xFFD8D2C2)

// Error40 и Error80 уже объявлены в Color.kt — здесь только контейнеры.
private val ErrorContD    = Color(0xFFFFE0D9)
private val ErrorContOnD  = Color(0xFF450907)
private val ErrorContN    = Color(0xFF93000A)
private val ErrorContOnN  = Color(0xFFFFE0D9)

private val DayIvoryScheme = lightColorScheme(
    primary             = ApuBrandGold,
    onPrimary           = GoldOnLight,
    primaryContainer    = GoldContDay,
    onPrimaryContainer  = GoldContOnD,
    secondary           = Steel40,
    onSecondary         = Color.White,
    secondaryContainer  = SteelContD,
    onSecondaryContainer= SteelContOnD,
    tertiary            = Amber40,
    onTertiary          = Color.White,
    tertiaryContainer   = Color(0xFFFFDCC2),
    onTertiaryContainer = Color(0xFF2E1500),
    error               = Error40,
    onError             = Color.White,
    errorContainer      = ErrorContD,
    onErrorContainer    = ErrorContOnD,
    background          = IvoryBg,
    onBackground        = IvoryOn,
    surface             = IvorySurface,
    onSurface           = IvoryOn,
    surfaceVariant      = IvorySurfaceV,
    onSurfaceVariant    = IvoryOnVar,
    outline             = IvoryOutline,
    outlineVariant      = IvoryOutlineV,
    inverseSurface      = Color(0xFF303036),
    inverseOnSurface      = Color(0xFFF1F0F4),
    inversePrimary      = Gold80,
)

private val NightNavyScheme = darkColorScheme(
    primary             = ApuBrandGold,
    onPrimary           = GoldOnDark,
    primaryContainer    = GoldContNight,
    onPrimaryContainer  = GoldContOnN,
    secondary           = Steel80,
    onSecondary         = Color(0xFF10243A),
    secondaryContainer  = SteelContN,
    onSecondaryContainer= SteelContOnN,
    tertiary            = Amber80,
    onTertiary          = Color(0xFF4A2500),
    tertiaryContainer   = Color(0xFF6B3800),
    onTertiaryContainer = Color(0xFFFFDCC2),
    error               = Error80,
    onError             = Color(0xFF690005),
    errorContainer      = ErrorContN,
    onErrorContainer    = ErrorContOnN,
    background          = NavyBg,
    onBackground        = NavyOn,
    surface             = NavySurface,
    onSurface           = NavyOn,
    surfaceVariant      = NavySurfaceV,
    onSurfaceVariant    = NavyOnVar,
    outline             = NavyOutline,
    outlineVariant      = NavyOutlineV,
    inverseSurface      = NavyOn,
    inverseOnSurface    = NavySurface,
    inversePrimary      = Gold40,
)

// Всё закруглённое: карточки, поля, кнопки, диалоги.
private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small      = RoundedCornerShape(14.dp),
    medium     = RoundedCornerShape(18.dp),
    large      = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(30.dp),
)

/** Тёмная ли тема сейчас действует — экраны выбирают по ней подложку и арты. */
val LocalAppDarkTheme = staticCompositionLocalOf { false }

@Composable
fun P2PMessengerTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        ThemeMode.LIGHT  -> false
        ThemeMode.DARK   -> true
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val colorScheme     = if (darkTheme) NightNavyScheme else DayIvoryScheme
    val messengerColors = if (darkTheme) NightMessengerColors else DayMessengerColors

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            WindowCompat.setDecorFitsSystemWindows(window, false)
            WindowCompat.getInsetsController(window, view)
                .isAppearanceLightStatusBars = !darkTheme
        }
    }

    val fontSize by AppFontSizeHolder.size.collectAsState()
    val baseDensity = LocalDensity.current
    val scaledDensity = Density(baseDensity.density, fontSize.scale)
    CompositionLocalProvider(
        LocalMessengerColors provides messengerColors,
        LocalAppDarkTheme    provides darkTheme,
        LocalDensity         provides scaledDensity,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography  = MessengerTypography,
            shapes      = AppShapes,
            content     = content,
        )
    }
}

data class MessengerColors(
    val messageBubbleOwn: Color,
    val messageBubbleOther: Color,
    val messageBubbleOwnText: Color,
    val messageBubbleOtherText: Color,
    val statusOnline: Color,
    val statusOffline: Color,
    val statusConnecting: Color,
    val statusDegraded: Color,
)

private val DayMessengerColors = MessengerColors(
    messageBubbleOwn       = ApuBrandGold,
    messageBubbleOther     = Color(0xFFF5F7FA).copy(alpha = 0.92f),  // фирменный светлый пузырь
    messageBubbleOwnText   = ApuBrandGoldInk,
    messageBubbleOtherText = Color(0xFF1E2430),
    statusOnline           = StatusOnline,
    statusOffline          = StatusOffline,
    statusConnecting       = StatusConnecting,
    statusDegraded         = StatusDegraded,
)

private val NightMessengerColors = MessengerColors(
    messageBubbleOwn       = ApuBrandGold,
    // Раунд 41: ночью чужие пузыри тоже светлые с тёмным текстом - текст
    // читается на любой подложке (просьба владельца).
    messageBubbleOther     = Color(0xFFF5F7FA).copy(alpha = 0.92f),
    messageBubbleOwnText   = GoldOnDark,
    messageBubbleOtherText = Color(0xFF1E2430),
    statusOnline           = StatusOnline,
    statusOffline          = StatusOffline,
    statusConnecting       = StatusConnecting,
    statusDegraded         = StatusDegraded,
)

val LocalMessengerColors = staticCompositionLocalOf { DayMessengerColors }
