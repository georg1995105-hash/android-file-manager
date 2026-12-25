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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.personal.filemanager.data.settings.NexusTheme
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Shared surface palettes: all geometry and readable content roles stay the same. */
private data class NexusSurfaces(
    val backgroundTop: Color, val background: Color,
    val cardTop: Color, val card: Color, val surface: Color, val navigation: Color,
    val border: Color, val divider: Color, val active: Color,
) {
    // The full-window root owns this single continuous gradient.
    val backdrop = Brush.linearGradient(listOf(backgroundTop, background))
    val matteCard = Brush.linearGradient(listOf(cardTop, card))
}

private val nexusSurfaces = mapOf(
    // Approved Nexus Fluid surfaces, darkened by approximately 5% RGB.
    NexusTheme.NEXUS_FLUID to NexusSurfaces(
        Color(0xFF243749), Color(0xFF0E151D), Color(0xFF324455), Color(0xFF1F2A36),
        Color(0xFF273643), Color(0xFF2D3E4F), Color(0xFF587083), Color(0xFF486072),
        Color(0xFF405A71),
    ),
    NexusTheme.OBSIDIAN to NexusSurfaces(
        Color(0xFF25262B), Color(0xFF0C0D10), Color(0xFF35363D), Color(0xFF202126),
        Color(0xFF292A31), Color(0xFF2E3036), Color(0xFF5B5D65), Color(0xFF464851),
        Color(0xFF40434C),
    ),
    NexusTheme.DEEP_OCEAN to NexusSurfaces(
        Color(0xFF173A40), Color(0xFF091A1C), Color(0xFF254A50), Color(0xFF152F34),
        Color(0xFF1D3D42), Color(0xFF214047), Color(0xFF477077), Color(0xFF365B60),
        Color(0xFF31565F),
    ),
)

/** Direct draw/composition consumers observe the same palette as MaterialTheme. */
object AppColors {
    private var selectedTheme by mutableStateOf(NexusTheme.NEXUS_FLUID)
    internal val theme: NexusTheme get() = selectedTheme
    internal fun applyTheme(theme: NexusTheme) { selectedTheme = theme }
    private val colors get() = nexusSurfaces.getValue(selectedTheme)

    val BackgroundTop get() = colors.backgroundTop
    val Background get() = colors.background
    val CardTop get() = colors.cardTop
    val Card get() = colors.card
    val Surface get() = colors.surface
    val CardBorder get() = colors.border
    val Accent = Color(0xFFB7D6EF)
    val ActionStart = Color(0xFFD0E7F7)
    val ActionEnd = Color(0xFF8FB5DC)
    val AccentContainer get() = colors.active
    val OnAccentContainer = Color(0xFFEDF4FC)
    val Navigation get() = colors.navigation
    val TextPrimary = Color(0xFFEDF4FC)
    val TextSecondary = Color(0xFFA9BFD3)
    val Divider get() = colors.divider
    val Danger = Color(0xFFFF9095)
    val Backdrop get() = colors.backdrop
    val MatteCard get() = colors.matteCard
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

private fun schemeFor(palette: NexusSurfaces) = darkColorScheme(
    primary = AppColors.Accent,
    onPrimary = Color(0xFF081C36),
    primaryContainer = palette.active,
    onPrimaryContainer = AppColors.OnAccentContainer,
    secondary = AppColors.Accent,
    onSecondary = Color(0xFF102536),
    secondaryContainer = palette.active,
    onSecondaryContainer = AppColors.OnAccentContainer,
    tertiary = AppColors.ActionEnd,
    onTertiary = Color(0xFF102536),
    tertiaryContainer = palette.navigation,
    onTertiaryContainer = AppColors.TextPrimary,
    background = palette.background,
    onBackground = AppColors.TextPrimary,
    surface = palette.surface,
    onSurface = AppColors.TextPrimary,
    surfaceVariant = palette.card,
    onSurfaceVariant = AppColors.TextSecondary,
    surfaceContainer = palette.surface,
    surfaceContainerLow = palette.surface,
    surfaceContainerLowest = palette.background,
    surfaceTint = AppColors.Accent,
    surfaceContainerHigh = palette.card,
    surfaceContainerHighest = palette.card,
    outline = palette.border,
    outlineVariant = palette.divider,
    error = AppColors.Danger,
)

private val schemes = nexusSurfaces.mapValues { (_, palette) -> schemeFor(palette) }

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

@Composable
fun FileManagerTheme(content: @Composable () -> Unit) =
    FileManagerTheme(NexusTheme.NEXUS_FLUID, content)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileManagerTheme(theme: NexusTheme, content: @Composable () -> Unit) {
    // A single snapshot update changes the Material scheme and cached draws
    // together, without reconstructing the navigation or first resetting data.
    LaunchedEffect(theme) { AppColors.applyTheme(theme) }
    MaterialTheme(colorScheme = schemes.getValue(AppColors.theme), typography = typography, shapes = shapes) {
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
