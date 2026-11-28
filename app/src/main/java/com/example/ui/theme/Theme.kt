package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val DarkColorScheme = darkColorScheme(
    primary = EmeraldVibrant,
    onPrimary = Color(0xFF002119),
    primaryContainer = EmeraldDeep,
    onPrimaryContainer = MintSoft,
    secondary = MintGlow,
    onSecondary = Color(0xFF00382B),
    secondaryContainer = SlateElevated,
    onSecondaryContainer = MintContainer,
    tertiary = AmberVerified,
    onTertiary = Color.White,
    background = SlateObsidian,
    onBackground = Color(0xFFE9EDEF),
    surface = SlateSurface,
    onSurface = Color(0xFFE9EDEF),
    surfaceVariant = SlateElevated,
    onSurfaceVariant = Color(0xFF8696A0),
    outline = SlateOutline,
    error = Color(0xFFF87171),
    onError = Color(0xFF450A0A)
)

private val LightColorScheme = lightColorScheme(
    primary = EmeraldPrimary,
    onPrimary = Color.White,
    primaryContainer = MintSoft,
    onPrimaryContainer = EmeraldDeep,
    secondary = EmeraldVibrant,
    onSecondary = Color.White,
    secondaryContainer = SageSurface,
    onSecondaryContainer = EmeraldDeep,
    tertiary = AmberVerified,
    onTertiary = Color.White,
    background = AlabasterBg,
    onBackground = Color(0xFF111B21),
    surface = PureCard,
    onSurface = Color(0xFF111B21),
    surfaceVariant = SageSurface,
    onSurfaceVariant = Color(0xFF54656F),
    outline = WarmDivider,
    error = CrimsonCallEnd,
    onError = Color.White
)

private val SandiChatShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp)
)

@Composable
fun SandiChatTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = SandiChatTypography,
        shapes = SandiChatShapes,
        content = content
    )
}
