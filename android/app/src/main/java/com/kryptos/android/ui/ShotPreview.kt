package com.kryptos.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp

@Stable
class ShotPreview {
    var shot by mutableStateOf<PreviewShot?>(null)
        private set
    var closing by mutableStateOf(false)
        private set
    val progress = Animatable(0f)

    fun open(shot: PreviewShot) {
        if (this.shot != null || shot.bounds.isEmpty) return
        closing = false
        this.shot = shot
    }

    fun close() {
        if (shot != null) closing = true
    }

    fun finish() {
        shot = null
        closing = false
    }

    fun thumbAlpha(key: Any): Float {
        val current = shot ?: return 1f
        if (current.key != key) return 1f
        return if (current.blend) 1f - (progress.value / SHOT_BLEND).coerceIn(0f, 1f) else 0f
    }
}

class PreviewShot(val key: Any, val painter: Painter, val bounds: Rect, val blend: Boolean)

val LocalShotPreview = staticCompositionLocalOf<ShotPreview?> { null }

@Composable
fun ShotImage(painter: Painter, key: Any, modifier: Modifier = Modifier) {
    val preview = LocalShotPreview.current
    val coords = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val density = LocalDensity.current
    val statusTop by rememberUpdatedState(WindowInsets.statusBars.getTop(density))
    val bottomInset by rememberUpdatedState(with(density) { LocalTabBarInset.current.toPx() })
    val tap = if (preview == null) Modifier else Modifier.pointerInput(preview, key, painter) {
        detectTapGestures {
            val placed = coords[0]?.takeIf { it.isAttached } ?: return@detectTapGestures
            val bounds = Rect(placed.positionInWindow(), Size(placed.size.width.toFloat(), placed.size.height.toFloat()))
            val root = placed.findRootCoordinates().size
            val top = statusTop + SHOT_BAR_BAND.toPx()
            val bottom = root.height - bottomInset
            preview.open(PreviewShot(key, painter, bounds, blend = bounds.top < top || bounds.bottom > bottom))
        }
    }
    Image(
        painter,
        contentDescription = null,
        modifier = modifier
            .graphicsLayer { alpha = preview?.thumbAlpha(key) ?: 1f }
            .onGloballyPositioned { coords[0] = it }
            .then(tap)
            .clip(KShape.smallShape)
            .border(1.dp, K.hairline, KShape.smallShape),
        contentScale = ContentScale.Fit,
    )
}

@Composable
fun ShotPreviewLayer(preview: ShotPreview) {
    val shot = preview.shot ?: return
    val closing = preview.closing
    LaunchedEffect(shot, closing) {
        if (closing) {
            preview.progress.animateTo(0f, shotMotion)
            preview.finish()
        } else {
            preview.progress.animateTo(1f, shotMotion)
        }
    }
    BackHandler(enabled = !closing) { preview.close() }
    val density = LocalDensity.current
    val insets = WindowInsets.safeDrawing
    val hairline = K.hairline
    var origin by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { origin = it.positionInWindow() }
            .drawBehind { drawRect(Color.Black, alpha = SHOT_DIM * preview.progress.value) }
            .pointerInput(preview) { detectTapGestures { preview.close() } },
        contentAlignment = AbsoluteAlignment.TopLeft,
    ) {
        val margin = with(density) { SHOT_MARGIN.toPx() }
        val area = Rect(
            insets.getLeft(density, LayoutDirection.Ltr) + margin,
            insets.getTop(density) + margin,
            constraints.maxWidth - insets.getRight(density, LayoutDirection.Ltr) - margin,
            constraints.maxHeight - insets.getBottom(density) - margin,
        )
        val image = shot.painter.intrinsicSize
        val scale = minOf(area.width / image.width, area.height / image.height)
        val target = Rect(
            Offset(area.center.x - image.width * scale / 2, area.center.y - image.height * scale / 2),
            Size(image.width * scale, image.height * scale),
        )
        val ratio = target.width / shot.bounds.width
        val shape = RoundedCornerShape(with(density) { KShape.cornerSmall.toPx() } * ratio)
        Image(
            shot.painter,
            contentDescription = null,
            modifier = Modifier
                .size(with(density) { target.width.toDp() }, with(density) { target.height.toDp() })
                .graphicsLayer {
                    val p = preview.progress.value
                    val source = shot.bounds.translate(-origin)
                    val width = lerp(source.width, target.width, p)
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = width / target.width
                    scaleY = width / target.width
                    translationX = lerp(source.left, target.left, p)
                    translationY = lerp(source.top, target.top, p)
                    alpha = if (shot.blend) (p / SHOT_BLEND).coerceIn(0f, 1f) else 1f
                    this.shape = shape
                    clip = true
                }
                .border(1.dp * ratio, hairline, shape),
            contentScale = ContentScale.FillBounds,
        )
    }
}

private const val SHOT_BLEND = 0.005f
private const val SHOT_DIM = 0.45f
private val SHOT_MARGIN = 20.dp
private val SHOT_BAR_BAND = 80.dp
private val shotMotion = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 632f, visibilityThreshold = 0.0002f)
