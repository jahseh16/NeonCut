package app.absentmotion.ui.adaptive

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.absentmotion.ui.editor.LocalWide

class AdaptiveSpace(val width: Dp, val height: Dp) {
    val landscape: Boolean get() = width > height
    val wide: Boolean get() = width >= WideFrom
    val columns: Int get() = ((width + Gap) / (ColumnMin + Gap)).toInt().coerceIn(1, 3)
}

val LocalAdaptiveSpace = staticCompositionLocalOf<AdaptiveSpace?> { null }

val WideFrom = 720.dp
private val ColumnMin = 340.dp
private val Gap = 24.dp
private val CardMaxWidth = 1100.dp
private val CardMaxHeight = 800.dp

fun adaptiveWindowSize(width: Dp, height: Dp): DpSize = DpSize(minOf(width, CardMaxWidth), minOf(height, CardMaxHeight))

@Composable
fun AdaptiveWindow(content: @Composable () -> Unit) {
    AdaptiveWindow(CardMaxWidth, CardMaxHeight, content = content)
}

@Composable
internal fun Modifier.scrimTap(onTap: () -> Unit): Modifier {
    val tap by rememberUpdatedState(onTap)
    return pointerInput(Unit) { detectTapGestures(onLongPress = {}) { tap() } }
}

@Composable
fun AdaptiveWindow(maxCardWidth: Dp, maxCardHeight: Dp, heightRatio: Float? = null, corner: Dp = 16.dp, onDismiss: (() -> Unit)? = null, content: @Composable () -> Unit) {
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f))
            .then(if (onDismiss != null) Modifier.scrimTap(onDismiss) else Modifier.pointerInput(Unit) { detectTapGestures { } })
            .systemBarsPadding().padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        val width = minOf(maxWidth, maxCardWidth)
        val height = minOf(maxHeight, maxCardHeight, heightRatio?.let { width * it } ?: maxCardHeight)
        Box(
            Modifier.size(width, height).shadow(24.dp, RoundedCornerShape(corner)).clip(RoundedCornerShape(corner))
                .then(if (onDismiss != null) Modifier.pointerInput(Unit) { detectTapGestures { } } else Modifier),
        ) {
            CompositionLocalProvider(LocalWide provides false, LocalAdaptiveSpace provides AdaptiveSpace(width, height)) { content() }
        }
    }
}

@Composable
fun AdaptivePanes(
    modifier: Modifier = Modifier,
    sideWeight: Float = 0.42f,
    side: @Composable ColumnScope.() -> Unit,
    main: @Composable ColumnScope.() -> Unit,
) {
    val space = LocalAdaptiveSpace.current
    if (space != null && space.wide) Row(modifier, horizontalArrangement = Arrangement.spacedBy(Gap)) {
        Column(Modifier.weight(1f - sideWeight).fillMaxHeight(), content = main)
        Column(Modifier.weight(sideWeight).fillMaxHeight(), content = side)
    } else Column(modifier) {
        main()
        side()
    }
}

@Composable
fun AdaptiveSections(sections: List<@Composable ColumnScope.() -> Unit>, modifier: Modifier = Modifier) {
    val columns = LocalAdaptiveSpace.current?.columns ?: 1
    if (columns <= 1 || sections.size <= 1) Column(modifier) { sections.forEach { it() } }
    else Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Gap)) {
        val perColumn = (sections.size + columns - 1) / columns
        sections.chunked(perColumn).forEach { part -> Column(Modifier.weight(1f)) { part.forEach { it() } } }
        repeat(columns - (sections.size + perColumn - 1) / perColumn) { Box(Modifier.weight(1f)) }
    }
}

private val LogoBackground = Color(0xFFFBFCFE)
private val LogoInk = Color(0xFF0F045E)

// Monograma NC de NeonCut (mismo trazo que el ícono del lanzador)
private val LogoMark: ImageVector = ImageVector.Builder("NeonCutLogo", 108.dp, 108.dp, 108f, 108f).apply {
    addPath(addPathNodes("M19.20,24.62 L28.13,24.62 L28.77,24.94 L58.64,66.08 L60.25,68.00 L61.93,69.38 L64.49,70.63 L67.36,71.27 L69.59,71.24 L71.50,70.92 L74.69,69.74 L76.29,68.73 L78.20,66.91 L79.79,64.93 L88.87,73.10 L89.00,73.42 L88.54,74.06 L84.90,77.65 L82.03,79.63 L78.20,81.50 L75.33,82.43 L72.14,83.11 L66.72,83.39 L62.89,82.96 L59.70,82.15 L56.83,80.92 L53.96,79.31 L51.00,76.93 L32.09,50.46 L31.32,49.68 L31.28,82.99 L30.68,83.16 L19.84,83.18 L19.02,82.99 L19.00,26.22 L19.01,24.94 Z M59.45,24.62 L67.67,24.61 L71.82,24.82 L75.33,25.53 L77.88,26.39 L81.71,28.35 L84.26,30.28 L86.58,32.60 L88.91,35.79 L88.92,36.11 L88.09,36.87 L79.16,44.01 L78.01,42.17 L76.60,40.57 L74.37,38.92 L73.10,38.29 L70.86,37.62 L66.72,37.41 L66.56,42.80 L66.58,64.81 L66.40,66.29 L59.93,58.11 L53.50,49.50 L53.49,24.94 L53.96,24.63 Z"), fill = SolidColor(LogoInk), pathFillType = androidx.compose.ui.graphics.PathFillType.EvenOdd)
}.build()

@Composable
fun AppLogo(size: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(RoundedCornerShape(size * 0.22f)).background(LogoBackground)) {
        Image(LogoMark, null, Modifier.fillMaxSize())
    }
}

@Composable
fun adaptiveWindowIsWide(): Boolean {
    val size = LocalWindowInfo.current.containerSize
    val width = with(LocalDensity.current) { size.width.toDp() }
    return size.width > size.height && width - 48.dp >= WideFrom
}
