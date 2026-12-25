package io.personal.filemanager.ui.theme

import androidx.compose.foundation.border
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp

/** Surface roles, not screen styles. One inexpensive light field is cached per measured shape. */
enum class NexusLayer { Instrument, Tile, Recess, Ice }

fun Modifier.nexusMaterial(shape: Shape, layer: NexusLayer = NexusLayer.Tile): Modifier {
    val bright = layer == NexusLayer.Ice
    val lip = when (layer) {
        NexusLayer.Instrument -> .27f
        NexusLayer.Ice -> .41f
        NexusLayer.Tile -> .17f
        NexusLayer.Recess -> .09f
    }
    val edge = Brush.verticalGradient(listOf(
        Color.White.copy(alpha = lip), AppColors.Accent.copy(alpha = lip * .16f),
        Color.Transparent
    ))
    return clip(shape).drawWithCache {
        val w = size.width.coerceAtLeast(1f)
        val h = size.height.coerceAtLeast(1f)
        val top = when (layer) {
            NexusLayer.Ice -> AppColors.ActionStart
            NexusLayer.Instrument -> AppColors.CardTop
            NexusLayer.Tile -> lerp(AppColors.CardTop, AppColors.Surface, .41f)
            NexusLayer.Recess -> AppColors.Surface
        }
        val floor = when (layer) {
            NexusLayer.Ice -> AppColors.ActionEnd
            NexusLayer.Instrument -> AppColors.Card
            NexusLayer.Tile -> lerp(AppColors.Card, AppColors.Surface, .20f)
            NexusLayer.Recess -> AppColors.Card
        }
        val face = Brush.linearGradient(listOf(top, floor), Offset.Zero, Offset(w * .86f, h))
        val light = Brush.radialGradient(
            listOf(AppColors.ActionStart.copy(alpha = when (layer) {
                NexusLayer.Instrument -> .13f
                NexusLayer.Ice -> .25f
                NexusLayer.Tile -> .075f
                NexusLayer.Recess -> .035f
            }), Color.Transparent),
            center = Offset(w * (if (bright) .94f else .07f), -h * .28f),
            radius = (w * .72f + h * .30f).coerceAtLeast(1f)
        )
        onDrawBehind { drawRect(face); drawRect(light) }
    }.border(.65.dp, edge, shape)
}
