package dev.sceneview.samples.meshy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * One look for the whole sample, the same as the living-character HUD: a dark obsidian studio,
 * one orange accent, white text. A dark stage makes the PBR highlights (a gold visor, glossy
 * paint) read at first glance, where a light card flattens them.
 */
internal val StudioObsidian = Color(0xFF0B0F1A)
internal val StudioSurface = Color(0xFF121826)
internal val StudioAccent = Color(0xFFF97316)
internal val StudioText = Color(0xFFF8FAFC)
internal val StudioMuted = Color(0xFF94A3B8)
internal val StudioHairline = Color.White.copy(alpha = .12f)

internal val StudioColorScheme: ColorScheme =
    darkColorScheme(
        primary = StudioAccent,
        onPrimary = Color.White,
        primaryContainer = Color(0xFF3B1D0A),
        onPrimaryContainer = Color(0xFFFFDCC7),
        secondary = StudioMuted,
        onSecondary = StudioObsidian,
        background = StudioObsidian,
        onBackground = StudioText,
        surface = StudioObsidian,
        onSurface = StudioText,
        surfaceVariant = StudioSurface,
        onSurfaceVariant = StudioMuted,
        surfaceContainer = StudioSurface,
        surfaceContainerHigh = Color(0xFF172033),
        outline = Color.White.copy(alpha = .22f),
        outlineVariant = StudioHairline,
        error = Color(0xFFF87171),
    )

/** The product stage behind a model: a soft studio glow in the middle, obsidian at the edges. */
internal val StudioStageBrush: Brush =
    Brush.radialGradient(
        0f to Color(0xFF1E293B),
        .55f to Color(0xFF172033),
        1f to StudioObsidian,
    )

/** A small smoked-glass label, for a fact about the model (its state, its size). */
@Composable
internal fun StudioPill(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier
            .clip(CircleShape)
            .background(StudioObsidian.copy(alpha = .74f))
            .border(1.dp, Color.White.copy(alpha = .14f), CircleShape)
            .heightIn(min = 28.dp)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = StudioText,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}
