package dev.xrayvpn.ui

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import dev.xrayvpn.R

@OptIn(ExperimentalTextApi::class)
internal val HrayInter = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map { weight ->
        Font(R.font.inter, weight = weight, variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))
    },
)

internal val HrayTypography = Typography(
    headlineLarge = text(28, 34, FontWeight.Bold),
    headlineMedium = text(24, 30, FontWeight.Bold),
    headlineSmall = text(21, 26, FontWeight.Bold),
    titleLarge = text(21, 26, FontWeight.Bold),
    titleMedium = text(17, 22, FontWeight.Bold),
    titleSmall = text(14, 18, FontWeight.SemiBold),
    bodyLarge = text(15, 20),
    bodyMedium = text(13, 18),
    bodySmall = text(12, 16),
    labelLarge = text(13, 17, FontWeight.SemiBold),
    labelMedium = text(12, 15, FontWeight.SemiBold),
    labelSmall = text(11, 14, FontWeight.SemiBold),
)

private fun text(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) = TextStyle(
    fontFamily = HrayInter,
    fontSize = size.sp,
    lineHeight = line.sp,
    fontWeight = weight,
    letterSpacing = 0.sp,
)
