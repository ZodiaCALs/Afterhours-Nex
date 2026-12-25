package app.afterhours.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.afterhours.resources.Res

/** The colours of the Afterhours web app, light and dark. */
@Immutable
data class Look(
    val bg: Color, val bg2: Color, val side: Color, val bar: Color, val fill: Color, val fill2: Color,
    val text: Color, val text2: Color, val text3: Color, val sep: Color,
    val accent: Color, val accentInk: Color, val accentSoft: Color, val on: Color, val pop: Color, val dark: Boolean,
)

val LightLook = Look(
    bg = Color(0xFFFFFFFF), bg2 = Color(0xFFF5F5F7), side = Color(0xFFF2F2F5), bar = Color(0xD1FAFAFC),
    fill = Color(0x1A767680), fill2 = Color(0x2E767680), text = Color(0xFF1D1D1F), text2 = Color(0xFF5E5E64), text3 = Color(0xFF737379),
    sep = Color(0x1F3C3C43), accent = Color(0xFFC8326C), accentInk = Color.White, accentSoft = Color(0x1AC8326C), on = Color(0xFF34C759),
    pop = Color.White, dark = false,
)

val DarkLook = Look(
    bg = Color(0xFF111114), bg2 = Color(0xFF1B1B1F), side = Color(0xFF17171B), bar = Color(0xC21E1E23),
    fill = Color(0x2E9A9AA6), fill2 = Color(0x479A9AA6), text = Color(0xFFF4F4F7), text2 = Color(0xFFBDBDC5), text3 = Color(0xFF9A9AA3),
    sep = Color(0x1CFFFFFF), accent = Color(0xFFFF82AE), accentInk = Color(0xFF2B0715), accentSoft = Color(0x2EFF82AE), on = Color(0xFF34D058),
    pop = Color(0xFF232328), dark = true,
)

val LocalLook = staticCompositionLocalOf { LightLook }
/** The left and right margin of a page: 4% of its width, between 20 and 48 points, as on the web. */
val LocalGutter = staticCompositionLocalOf { 20.dp }
/** True on phone-sized windows. */
val LocalCompact = staticCompositionLocalOf { true }
/** Room left at the bottom of a page for the floating player. */
val LocalBottomSpace = staticCompositionLocalOf { 0.dp }
/** How see-through the sidebar, player and tab bar are: 0 solid, 1 the most glass-like (Settings › Appearance). */
val LocalGlass = staticCompositionLocalOf { 0.2f }
/** True on tablets and phones, where the layouts and controls are the ones made for touch. */
val LocalTouch = staticCompositionLocalOf { false }
/** Room at the top of a page for the bar that floats over it, and at its left for the sidebar (touch layouts). */
val LocalTopSpace = staticCompositionLocalOf { 0.dp }
val LocalSideSpace = staticCompositionLocalOf { 0.dp }

val look: Look @Composable @ReadOnlyComposable get() = LocalLook.current
val gutter: Dp @Composable @ReadOnlyComposable get() = LocalGutter.current

/** A set of text styles. These are the web app's sizes; [forTouch] has the ones for tablets and phones. */
@Immutable
data class TypeSet(
    val pageTitle: TextStyle = TextStyle(fontSize = 34.sp, lineHeight = 37.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.022).em),
    val pageSub: TextStyle = TextStyle(fontSize = 17.sp, lineHeight = 23.sp),
    val sectionTitle: TextStyle = TextStyle(fontSize = 21.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.015).em),
    val sectionSub: TextStyle = TextStyle(fontSize = 14.sp, lineHeight = 19.sp),
    val epTitle: TextStyle = TextStyle(fontSize = 16.5.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold),
    val epDesc: TextStyle = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
    val meta: TextStyle = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold),
    val pill: TextStyle = TextStyle(fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold),
    val body: TextStyle = TextStyle(fontSize = 15.sp, lineHeight = 21.sp),
    val cardTitle: TextStyle = TextStyle(fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold),
    val cardSub: TextStyle = TextStyle(fontSize = 13.sp, lineHeight = 17.sp),
    val nav: TextStyle = TextStyle(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium),
    val navHead: TextStyle = TextStyle(fontSize = 11.5.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold),
    val brand: TextStyle = TextStyle(fontSize = 18.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.015).em),
    val tab: TextStyle = TextStyle(fontSize = 11.sp, lineHeight = 13.sp, fontWeight = FontWeight.SemiBold),
    val headline: TextStyle = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
) {
    companion object {
        private fun style(size: Float, line: Float, weight: FontWeight, tracking: Float, family: FontFamily?) =
            TextStyle(fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = tracking.em, fontFamily = family)

        /** iPadOS's text styles (Large Title, Title 2, Headline, Body, Subhead, Footnote, Caption), set in [family]. */
        fun forTouch(family: FontFamily?) = TypeSet(
            pageTitle = style(34f, 41f, FontWeight.Bold, -0.022f, family), pageSub = style(17f, 22f, FontWeight.Normal, -0.012f, family),
            sectionTitle = style(22f, 28f, FontWeight.Bold, -0.019f, family), sectionSub = style(15f, 20f, FontWeight.Normal, -0.009f, family),
            epTitle = style(17f, 22f, FontWeight.SemiBold, -0.013f, family), epDesc = style(15f, 20f, FontWeight.Normal, -0.009f, family),
            meta = style(12.5f, 16f, FontWeight.SemiBold, 0f, family), pill = style(15f, 20f, FontWeight.SemiBold, -0.009f, family),
            body = style(17f, 22f, FontWeight.Normal, -0.013f, family), cardTitle = style(15f, 20f, FontWeight.SemiBold, -0.009f, family),
            cardSub = style(13f, 18f, FontWeight.Normal, -0.003f, family), nav = style(17f, 22f, FontWeight.Medium, -0.013f, family),
            navHead = style(15f, 20f, FontWeight.SemiBold, -0.009f, family), brand = style(20f, 25f, FontWeight.Bold, -0.017f, family),
            tab = style(10.5f, 13f, FontWeight.SemiBold, 0.005f, family), headline = style(17f, 22f, FontWeight.SemiBold, -0.013f, family))
    }
}

/** Where the typeface for tablets and phones is, weight by weight, for a platform that reads it before the first page needs it. */
fun typefaceFiles(): Map<FontWeight, String> = mapOf(FontWeight.Normal to "regular", FontWeight.Medium to "medium", FontWeight.SemiBold to "semibold", FontWeight.Bold to "bold")
    .mapValues { Res.getUri("font/inter_${it.value}.ttf") }

/** The text styles in use. */
object Type {
    /** Replaced once, as the app starts, on tablets and phones. */
    var set by mutableStateOf(TypeSet())
    val pageTitle get() = set.pageTitle
    val pageSub get() = set.pageSub
    val sectionTitle get() = set.sectionTitle
    val sectionSub get() = set.sectionSub
    val epTitle get() = set.epTitle
    val epDesc get() = set.epDesc
    val meta get() = set.meta
    val pill get() = set.pill
    val body get() = set.body
    val cardTitle get() = set.cardTitle
    val cardSub get() = set.cardSub
    val nav get() = set.nav
    val navHead get() = set.navHead
    val brand get() = set.brand
    val tab get() = set.tab
    /** A bar's or a sheet's title. */
    val headline get() = set.headline
}

private fun scheme(l: Look) = if (l.dark) darkColorScheme(
    primary = l.accent, onPrimary = l.accentInk, primaryContainer = l.accentSoft, onPrimaryContainer = l.text,
    secondaryContainer = l.fill2, onSecondaryContainer = l.text, background = l.bg, onBackground = l.text, surface = l.bg, onSurface = l.text,
    surfaceVariant = l.bg2, onSurfaceVariant = l.text2, outline = l.sep, outlineVariant = l.sep,
    surfaceContainer = l.pop, surfaceContainerHigh = l.pop, surfaceContainerHighest = l.pop, surfaceContainerLow = l.bg2,
) else lightColorScheme(
    primary = l.accent, onPrimary = l.accentInk, primaryContainer = l.accentSoft, onPrimaryContainer = l.text,
    secondaryContainer = l.fill2, onSecondaryContainer = l.text, background = l.bg, onBackground = l.text, surface = l.bg, onSurface = l.text,
    surfaceVariant = l.bg2, onSurfaceVariant = l.text2, outline = l.sep, outlineVariant = l.sep,
    surfaceContainer = l.pop, surfaceContainerHigh = l.pop, surfaceContainerHighest = l.pop, surfaceContainerLow = l.bg2,
)

private fun typography(t: TypeSet) = Typography(
    headlineMedium = t.pageTitle, titleLarge = t.sectionTitle, titleMedium = t.epTitle, titleSmall = t.cardTitle,
    bodyLarge = t.body, bodyMedium = t.epDesc, bodySmall = t.cardSub, labelLarge = t.pill, labelMedium = t.meta,
)

@Composable
fun AfterhoursTheme(theme: String, content: @Composable () -> Unit) {
    val dark = when (theme) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
    CompositionLocalProvider(LocalArtText provides rememberTextMeasurer(cacheSize = 64)) { LookProvider(if (dark) DarkLook else LightLook, content) }
}

/** Applies a set of colours to everything inside, Material components included. */
@Composable
fun LookProvider(l: Look, content: @Composable () -> Unit) {
    val set = Type.set
    CompositionLocalProvider(LocalLook provides l) {
        MaterialTheme(colorScheme = remember(l) { scheme(l) }, typography = remember(set) { typography(set) }) {
            val indication = if (LocalTouch.current) Highlight else LocalIndication.current
            CompositionLocalProvider(LocalContentColor provides l.text, LocalIndication provides indication, content = content)
        }
    }
}
