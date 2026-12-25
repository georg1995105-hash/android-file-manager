package io.personal.filemanager.ui.theme

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.runtime.CompositionLocalProvider
import io.personal.filemanager.ui.isTelevisionUi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Тёмно-синяя палитра по утверждённому макету. Цвета иконок разделов остаются настраиваемыми. */
object AppColors {
    val BackgroundTop = Color(0xFF263A4D)
    val Background = Color(0xFF0F161F)
    val CardTop = Color(0xFF35485A)
    val Card = Color(0xFF212C39)
    val Surface = Color(0xFF293947)
    val CardBorder = Color(0xFF587083)
    val Accent = Color(0xFFB7D6EF)
    val ActionStart = Color(0xFFD0E7F7)
    val ActionEnd = Color(0xFF8FB5DC)
    val AccentContainer = Color(0xFF405A71)
    val OnAccentContainer = Color(0xFFEDF4FC)
    val Navigation = Color(0xFF2F4153)
    val TextPrimary = Color(0xFFEDF4FC)
    val TextSecondary = Color(0xFFA9BFD3)
    val Divider = Color(0xFF486072)
    val Danger = Color(0xFFFF9095)
    val Backdrop = Brush.linearGradient(listOf(BackgroundTop, Background))
    val MatteCard = Brush.linearGradient(listOf(CardTop, Card))
    val IceAction = Brush.horizontalGradient(listOf(ActionStart, ActionEnd))
}

/** Встроенная палитра цветов значков (ключи — core/ColorKeys). */
object AccentColors {
    private val map = mapOf(
        "blue" to Color(0xFF2D8CFF),
        "blue_light" to Color(0xFF4D9DFF),
        "cyan" to Color(0xFF2EC5E8),
        "teal" to Color(0xFF1FC8A6),
        "green" to Color(0xFF35D25B),
        "lime" to Color(0xFF9BD43A),
        "orange" to Color(0xFFFFB31A),
        "red" to Color(0xFFFF3B4E),
        "pink" to Color(0xFFFF5FA2),
        "purple" to Color(0xFFB25CFF),
        "gray" to Color(0xFFC3C8D1),
        "white" to Color(0xFFF5F6F8),
    )

    val names = mapOf(
        "blue" to "Синий", "blue_light" to "Голубой", "cyan" to "Бирюзовый", "teal" to "Морской",
        "green" to "Зелёный", "lime" to "Салатовый", "orange" to "Оранжевый", "red" to "Красный",
        "pink" to "Розовый", "purple" to "Фиолетовый", "gray" to "Серый", "white" to "Белый",
    )

    fun of(key: String): Color = map[key] ?: AppColors.Accent
}

private val scheme = darkColorScheme(
    primary = AppColors.Accent,
    onPrimary = Color(0xFF081C36),
    primaryContainer = AppColors.AccentContainer,
    onPrimaryContainer = AppColors.OnAccentContainer,
    secondary = AppColors.Accent,
    onSecondary = Color(0xFF102536),
    secondaryContainer = AppColors.AccentContainer,
    onSecondaryContainer = AppColors.OnAccentContainer,
    tertiary = AppColors.ActionEnd,
    onTertiary = Color(0xFF102536),
    tertiaryContainer = AppColors.Navigation,
    onTertiaryContainer = AppColors.TextPrimary,
    background = AppColors.Background,
    onBackground = AppColors.TextPrimary,
    surface = AppColors.Surface,
    onSurface = AppColors.TextPrimary,
    surfaceVariant = AppColors.Card,
    onSurfaceVariant = AppColors.TextSecondary,
    surfaceContainer = AppColors.Surface,
    surfaceContainerLow = AppColors.Surface,
    surfaceContainerLowest = AppColors.Background,
    surfaceTint = AppColors.Accent,
    surfaceContainerHigh = AppColors.Card,
    surfaceContainerHighest = AppColors.Card,
    outline = AppColors.CardBorder,
    outlineVariant = AppColors.Divider,
    error = AppColors.Danger,
)

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

private val typography = Typography(
    headlineMedium = TextStyle(fontSize = 30.sp, fontWeight = FontWeight.Bold, lineHeight = 36.sp),
    titleLarge = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold, lineHeight = 28.sp),
    titleMedium = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold, lineHeight = 24.sp),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium, lineHeight = 20.sp),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, lineHeight = 16.sp),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, lineHeight = 14.sp),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileManagerTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = typography, shapes = shapes) {
        // The root draws the background gradient rather than a Material Surface.
        // Match its content color to the active scheme; nested Material surfaces/CTAs
        // still supply their own content colors and television ripple behavior is unchanged.
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
            if (isTelevisionUi()) {
                // Also cover standard Material controls and dialogs without bespoke TV outlines.
                CompositionLocalProvider(LocalRippleConfiguration provides RippleConfiguration(
                    color = Color.White,
                    rippleAlpha = RippleAlpha(draggedAlpha = 0.16f, focusedAlpha = 0.36f,
                        hoveredAlpha = 0.08f, pressedAlpha = 0.16f),
                ), content = content)
            } else content()
        }
    }
}
