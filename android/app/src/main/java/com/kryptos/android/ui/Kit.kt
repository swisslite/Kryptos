package com.kryptos.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBackIosNew
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.floor

object KShape {
    val corner = 20.dp
    val cornerSmall = 14.dp
    val cardShape = RoundedCornerShape(corner)
    val smallShape = RoundedCornerShape(cornerSmall)
}

val LocalTabBarInset = compositionLocalOf { 0.dp }

@Composable
fun ScreenBackground(modifier: Modifier = Modifier) {
    val accent = K.accent
    val bg = K.bg
    Box(
        modifier
            .fillMaxSize()
            .background(bg)
            .drawWithCache {
                val glow = Brush.radialGradient(
                    colors = listOf(accent.copy(alpha = 0.16f), Color.Transparent),
                    center = Offset(size.width, 0f),
                    radius = size.width * 1.05f,
                )
                onDrawBehind { drawRect(glow) }
            }
    )
}

@Composable
fun KScreen(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    backLabel: String? = null,
    onBack: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scroll = rememberScrollState()
    val titleBottom = remember { mutableFloatStateOf(0f) }
    val scrolled = remember(scroll) { { scroll.value } }
    Box(modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .then(if (onBack != null) Modifier.fadeUnderBackBar(scrolled) else Modifier)
                .verticalScroll(scroll)
                .imePadding()
                .readableWidth()
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Spacer(Modifier.height(2.dp))
            if (onBack != null) BackLink(backLabel, onBack)
            ScreenTitle(title, titleBottom)
            if (subtitle != null) {
                Text(subtitle, fontSize = 14.sp, lineHeight = 19.sp, color = K.textSecondary)
            }
            content()
            Spacer(Modifier.height(8.dp + LocalTabBarInset.current))
        }
        if (onBack != null) {
            BackBar(
                title, backLabel, onBack, scrolled, titleBottom,
                Modifier.readableWidth().padding(horizontal = 20.dp),
            )
        }
    }
}

@Composable
fun KLazyScreen(
    title: String,
    modifier: Modifier = Modifier,
    backLabel: String? = null,
    onBack: (() -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    val list = rememberLazyListState()
    val titleBottom = remember { mutableFloatStateOf(0f) }
    val scrolled = remember(list) {
        { if (list.firstVisibleItemIndex > 0) Int.MAX_VALUE else list.firstVisibleItemScrollOffset }
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val side = maxOf(20.dp, (maxWidth - READABLE_WIDTH) / 2 + 20.dp)
        LazyColumn(
            Modifier
                .fillMaxSize()
                .then(if (onBack != null) Modifier.fadeUnderBackBar(scrolled) else Modifier)
                .padding(horizontal = side),
            state = list,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Spacer(Modifier.height(2.dp))
                    if (onBack != null) BackLink(backLabel, onBack)
                    ScreenTitle(title, titleBottom)
                }
            }
            content()
            item { Spacer(Modifier.height(8.dp + LocalTabBarInset.current)) }
        }
        if (onBack != null) {
            BackBar(title, backLabel, onBack, scrolled, titleBottom, Modifier.padding(horizontal = side))
        }
    }
}

@Composable
private fun BackLink(label: String?, onBack: () -> Unit) {
    Row(
        Modifier.quietClickable(onClick = onBack),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Default.ArrowBackIosNew, null,
            Modifier.size(15.dp).mirrorForRtl(), tint = K.accent,
        )
        Spacer(Modifier.width(3.dp))
        Text(
            label ?: "",
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = K.accent,
        )
    }
}

@Composable
private fun ScreenTitle(title: String, bottom: MutableFloatState) {
    Text(
        title,
        modifier = Modifier.onPlaced { bottom.floatValue = it.positionInParent().y + it.size.height },
        autoSize = keepWordsWhole(30.sp),
        fontWeight = FontWeight.Bold,
        color = K.textPrimary,
    )
}

private val BACK_BAR_HEIGHT = 56.dp
private val BACK_BAR_SOFT_EDGE = 24.dp
private val BACK_LINK_FADE = 20.dp
private val BACK_BAR_FADE = 16.dp
private val BACK_BAR_TITLE_FADE = 16.dp

@Composable
private fun BackBar(
    title: String,
    backLabel: String?,
    onBack: () -> Unit,
    scrolled: () -> Int,
    titleBottom: FloatState,
    modifier: Modifier,
) {
    val density = LocalDensity.current
    val linkFade = with(density) { BACK_LINK_FADE.toPx() }
    val fade = with(density) { BACK_BAR_FADE.toPx() }
    val bar = with(density) { BACK_BAR_HEIGHT.toPx() }
    val titleFade = with(density) { BACK_BAR_TITLE_FADE.toPx() }
    val shown by remember(scrolled, linkFade) { derivedStateOf { scrolled() > linkFade } }
    if (!shown) return
    Row(
        modifier
            .fillMaxWidth()
            .height(BACK_BAR_HEIGHT)
            .pointerInput(Unit) {}
            .graphicsLayer { alpha = ((scrolled() - linkFade) / fade).coerceIn(0f, 1f) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlassIconButton(Icons.Default.ArrowBackIosNew, backLabel, size = 40.dp, mirrored = true, onClick = onBack)
        Spacer(Modifier.width(10.dp))
        Text(
            title,
            modifier = Modifier
                .weight(1f)
                .graphicsLayer {
                    val start = titleBottom.floatValue - bar - titleFade
                    alpha = ((scrolled() - start) / titleFade).coerceIn(0f, 1f)
                },
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = K.textPrimary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(10.dp))
        Spacer(Modifier.size(40.dp))
    }
}

private fun Modifier.fadeUnderBackBar(scrolled: () -> Int): Modifier =
    graphicsLayer {
        compositingStrategy = if (scrolled() > 0) CompositingStrategy.Offscreen else CompositingStrategy.Auto
    }.drawWithContent {
        drawContent()
        val reveal = (scrolled() / BACK_LINK_FADE.toPx()).coerceIn(0f, 1f)
        if (reveal > 0f) {
            val bar = BACK_BAR_HEIGHT.toPx()
            val fade = BACK_BAR_SOFT_EDGE.toPx()
            val kept = Color.Black.copy(alpha = 1f - reveal)
            drawRect(kept, size = Size(size.width, bar), blendMode = BlendMode.DstIn)
            drawRect(
                Brush.verticalGradient(listOf(kept, Color.Black), startY = bar, endY = bar + fade),
                topLeft = Offset(0f, bar),
                size = Size(size.width, fade),
                blendMode = BlendMode.DstIn,
            )
        }
    }

private val READABLE_WIDTH = 640.dp

private fun Modifier.readableWidth(): Modifier =
    wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = READABLE_WIDTH).fillMaxWidth()

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    padding: Dp = 18.dp,
    spacing: Dp = 12.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = KShape.cardShape
    Column(
        modifier
            .fillMaxWidth()
            .shadow(6.dp, shape, ambientColor = Color.Black.copy(alpha = 0.5f), spotColor = Color.Black.copy(alpha = 0.5f))
            .clip(shape)
            .background(K.card)
            .border(1.dp, K.hairline, shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(spacing),
    ) { content() }
}

@Composable
fun CardDivider() {
    HorizontalDivider(color = K.hairline, thickness = 1.dp)
}

@Composable
fun FieldLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        modifier = modifier,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.8.sp,
        color = K.textSecondary,
    )
}

@Composable
fun monoValueStyle(): TextStyle = LocalTextStyle.current.copy(
    fontFamily = FontFamily.Monospace,
    textDirection = TextDirection.Ltr,
    textAlign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) TextAlign.Right else TextAlign.Left,
)

@Composable
fun shrinkToFit(maxSize: TextUnit, minPhysicalSp: Float): TextAutoSize {
    val fontScale = LocalDensity.current.fontScale
    return remember(maxSize, minPhysicalSp, fontScale) {
        val min = floor(minPhysicalSp / fontScale / SHRINK_STEP_SP) * SHRINK_STEP_SP
        TextAutoSize.StepBased(minFontSize = min.sp, maxFontSize = maxSize, stepSize = SHRINK_STEP_SP.sp)
    }
}

private const val SHRINK_STEP_SP = 0.25f

@Composable
fun keepWordsWhole(maxSize: TextUnit): TextAutoSize = remember(maxSize) { WholeWords(maxSize) }

private data class WholeWords(val maxSize: TextUnit) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit {
        val min = maxSize.value * WHOLE_WORDS_MIN_SCALE
        var size = maxSize.value
        while (size > min) {
            val layout = performLayout(constraints, text, size.sp)
            if (WordBreaks.keepWhole(text.text, IntArray(layout.lineCount - 1) { layout.getLineEnd(it) })) {
                return size.sp
            }
            size -= SHRINK_STEP_SP
        }
        return min.sp
    }
}

private const val WHOLE_WORDS_MIN_SCALE = 0.5f

fun pageTransition(forward: Boolean): ContentTransform =
    if (forward) {
        (slideInHorizontally { it } + fadeIn()) togetherWith
            (slideOutHorizontally { -it / 3 } + fadeOut())
    } else {
        (slideInHorizontally { -it / 3 } + fadeIn()) togetherWith
            (slideOutHorizontally { it } + fadeOut())
    }

@Composable
fun SectionHeader(text: String) {
    FieldLabel(text, Modifier.padding(start = 4.dp, top = 6.dp))
}

@Composable
fun FooterText(text: String) {
    Text(
        text,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        color = K.textSecondary,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}

@Composable
fun KTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    password: Boolean = false,
    mono: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = Int.MAX_VALUE,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    error: String? = null,
) {
    val shape = KShape.smallShape
    val singleLine = minLines == 1 && (password || maxLines == 1)
    val style = TextStyle(
        fontSize = if (mono) 13.sp else 16.sp,
        fontFamily = if (mono) FontFamily.Monospace else null,
        color = K.textPrimary,
        textDirection = TextDirection.Content,
    )
    val masked = remember { PasswordVisualTransformation() }
    val failing = error != null
    val fill by animateColorAsState(
        if (failing) K.danger.copy(alpha = FIELD_ERROR_FILL).compositeOver(K.fieldFill) else K.fieldFill,
        tween(FIELD_ERROR_MS),
        label = "fieldFill",
    )
    val outline by animateColorAsState(
        if (failing) K.danger else K.hairline,
        tween(FIELD_ERROR_MS),
        label = "fieldOutline",
    )
    var lastError by remember { mutableStateOf("") }
    SideEffect { if (error != null) lastError = error }
    Column(modifier) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(fill)
                .border(1.dp, outline, shape)
                .semantics { if (error != null) this.error(error) }
                .padding(horizontal = 14.dp, vertical = 13.dp),
            textStyle = style,
            cursorBrush = SolidColor(K.accent),
            visualTransformation = if (password) masked else VisualTransformation.None,
            keyboardOptions = keyboardOptions,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = if (singleLine) 1 else maxLines,
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) {
                        Text(placeholder, style = style.copy(color = K.textSecondary))
                    }
                    Box(Modifier.fillMaxWidth(), propagateMinConstraints = true) { inner() }
                }
            },
        )
        AnimatedVisibility(
            visible = failing,
            enter = fadeIn(tween(FIELD_ERROR_MS)) + expandVertically(tween(FIELD_ERROR_MS)),
            exit = fadeOut(tween(FIELD_ERROR_MS)) + shrinkVertically(tween(FIELD_ERROR_MS)),
        ) {
            Text(
                error ?: lastError,
                fontSize = 13.sp,
                lineHeight = 17.sp,
                color = K.danger,
                modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 6.dp),
            )
        }
    }
}

private const val FIELD_ERROR_FILL = 0.08f
private const val FIELD_ERROR_MS = 180

@Composable
fun KSegmented(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val track = RoundedCornerShape(12.dp)
    Row(
        modifier
            .fillMaxWidth()
            .clip(track)
            .background(K.fieldFill)
            .border(1.dp, K.hairline, track)
            .padding(3.dp)
    ) {
        options.forEachIndexed { i, label ->
            val sel = i == selected
            val chip = RoundedCornerShape(10.dp)
            Box(
                Modifier
                    .weight(1f)
                    .then(if (sel) Modifier.shadow(3.dp, chip) else Modifier)
                    .clip(chip)
                    .background(if (sel) K.segment else Color.Transparent)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onSelect(i) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    fontSize = 14.sp,
                    fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (sel) K.textPrimary else K.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun PrimaryButton(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    busy: Boolean = false,
    onClick: () -> Unit,
) {
    val shape = KShape.smallShape
    val active = enabled && !busy
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction, active)
    val dim by animateFloatAsState(if (active) 1f else 0.45f, tween(200), label = "dim")
    val bright = K.accentBright
    val base = K.accent
    val gradient = remember(dim, bright, base) {
        Brush.verticalGradient(listOf(bright.copy(alpha = dim), base.copy(alpha = dim)))
    }
    Row(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .heightIn(min = 50.dp)
            .then(
                if (active) Modifier.shadow(
                    8.dp, shape,
                    ambientColor = K.accent.copy(alpha = 0.55f),
                    spotColor = K.accent.copy(alpha = 0.55f),
                ) else Modifier
            )
            .clip(shape)
            .background(gradient)
            .clickable(interactionSource = interaction, indication = null, enabled = active, onClick = onClick)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
        } else {
            if (icon != null) {
                Icon(icon, null, Modifier.size(18.dp), tint = Color.White)
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun SecondaryButton(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    danger: Boolean = false,
    accent: Boolean = false,
    onClick: () -> Unit,
) {
    val shape = KShape.smallShape
    val tint = when {
        danger -> K.danger
        accent -> K.accentInk
        else -> K.textPrimary
    }
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction, enabled)
    Row(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .heightIn(min = 50.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .clip(shape)
            .background(if (accent) K.accent.copy(alpha = 0.14f) else K.card)
            .border(
                if (accent) 1.5.dp else 1.dp,
                if (accent) K.accent.copy(alpha = 0.45f) else K.hairline,
                shape,
            )
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(18.dp), tint = tint)
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun GlassIconButton(
    icon: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    tint: Color = K.accent,
    filled: Boolean = false,
    enabled: Boolean = true,
    mirrored: Boolean = false,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction, enabled, pressedScale = 0.9f)
    val dim by animateFloatAsState(if (enabled) 1f else 0.55f, tween(200), label = "dim")
    val bright = K.accentBright
    val base = K.accent
    val card = K.card
    val fill = remember(filled, bright, base, card) {
        if (filled) Brush.verticalGradient(listOf(bright, base)) else SolidColor(card)
    }
    Box(
        modifier
            .size(size)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .alpha(dim)
            .then(
                if (filled) Modifier.shadow(
                    8.dp, CircleShape,
                    ambientColor = K.accent.copy(alpha = 0.5f),
                    spotColor = K.accent.copy(alpha = 0.5f),
                ) else Modifier
            )
            .clip(CircleShape)
            .background(fill)
            .border(1.dp, if (filled) Color.Transparent else K.hairline, CircleShape)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon, contentDescription,
            Modifier.size(size * 0.45f).mirrorForRtl(mirrored),
            tint = if (filled) Color.White else tint,
        )
    }
}

@Composable
fun Modifier.mirrorForRtl(enabled: Boolean = true): Modifier =
    if (enabled && LocalLayoutDirection.current == LayoutDirection.Rtl) graphicsLayer { scaleX = -1f } else this

enum class BannerKind { Error, Success, Warning }

@Composable
fun Banner(text: String, kind: BannerKind, modifier: Modifier = Modifier) {
    val color = when (kind) {
        BannerKind.Error -> K.danger
        BannerKind.Success -> K.success
        BannerKind.Warning -> Color(0xFFD9940F)
    }
    val icon = when (kind) {
        BannerKind.Error, BannerKind.Warning -> Icons.Default.Warning
        BannerKind.Success -> Icons.Default.CheckCircle
    }
    val shape = KShape.smallShape
    Row(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(color.copy(alpha = 0.12f))
            .border(1.dp, color.copy(alpha = 0.35f), shape)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = color)
        Spacer(Modifier.width(10.dp))
        Text(text, fontSize = 14.sp, lineHeight = 19.sp, color = K.textPrimary, modifier = Modifier.weight(1f))
    }
}

@Composable
fun Avatar(name: String, size: Dp = 44.dp) {
    val accent = K.accent
    val fill = remember(accent) {
        Brush.linearGradient(listOf(accent.copy(alpha = 0.26f), accent.copy(alpha = 0.12f)))
    }
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(fill)
            .border(1.dp, accent.copy(alpha = 0.25f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            name.trim().take(1).uppercase().ifEmpty { "•" },
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = K.accent,
        )
    }
}

@Composable
fun ToggleRow(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.5f)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = K.textPrimary, lineHeight = 20.sp, autoSize = keepWordsWhole(15.sp))
            if (subtitle != null) {
                Text(subtitle, lineHeight = 16.sp, color = K.textSecondary, autoSize = keepWordsWhole(12.sp))
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = K.accent,
                checkedBorderColor = Color.Transparent,
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = K.textPrimary.copy(alpha = 0.12f),
                uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

@Composable
fun NavRow(
    title: String,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    value: String? = null,
    titleHead: String? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(20.dp), tint = K.accent)
            Spacer(Modifier.width(10.dp))
        }
        if (value != null) {
            TitleAndValue(
                title = { Text(title, fontSize = 15.sp, color = K.textPrimary) },
                value = {
                    Text(
                        value,
                        fontSize = 14.sp,
                        color = K.textSecondary,
                        style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
                    )
                },
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 6.dp),
            )
        } else if (titleHead != null) {
            TitleWithNote(title, titleHead, Modifier.weight(1f))
        } else {
            Text(title, fontSize = 15.sp, color = K.textPrimary, modifier = Modifier.weight(1f))
        }
        Text("›", fontSize = 17.sp, color = K.textSecondary)
    }
}

@Composable
private fun TitleWithNote(title: String, head: String, modifier: Modifier) {
    val style = LocalTextStyle.current.merge(TextStyle(fontSize = 15.sp, color = K.textPrimary))
    val measurer = rememberTextMeasurer()
    val note = if (title.startsWith(head)) title.substring(head.length).trimStart() else ""
    BoxWithConstraints(modifier) {
        val fits = note.isEmpty() ||
            measurer.measure(title, style, softWrap = false, maxLines = 1).size.width <= constraints.maxWidth
        if (fits) {
            Text(title, style = style)
        } else {
            Column {
                Text(head, style = style)
                Text(note, style = style)
            }
        }
    }
}

@Composable
private fun TitleAndValue(
    title: @Composable () -> Unit,
    value: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    Layout(contents = listOf(title, value), modifier = modifier) { (titles, values), constraints ->
        val titleItem = titles.single()
        val valueItem = values.single()
        val gap = TITLE_VALUE_GAP.roundToPx()
        val titleWidth = titleItem.maxIntrinsicWidth(Constraints.Infinity)
        val valueWidth = valueItem.maxIntrinsicWidth(Constraints.Infinity)
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else titleWidth + gap + valueWidth
        if (titleWidth + gap + valueWidth <= width) {
            val titlePlaced = titleItem.measure(Constraints(maxWidth = titleWidth))
            val valuePlaced = valueItem.measure(Constraints(maxWidth = width - titleWidth - gap))
            val height = constraints.constrainHeight(maxOf(titlePlaced.height, valuePlaced.height))
            layout(width, height) {
                titlePlaced.placeRelative(0, (height - titlePlaced.height) / 2)
                valuePlaced.placeRelative(width - valuePlaced.width, (height - valuePlaced.height) / 2)
            }
        } else {
            val titlePlaced = titleItem.measure(Constraints(maxWidth = width))
            val valuePlaced = valueItem.measure(Constraints(maxWidth = width))
            val top = titlePlaced.height + TITLE_VALUE_STACK_GAP.roundToPx()
            layout(width, constraints.constrainHeight(top + valuePlaced.height)) {
                titlePlaced.placeRelative(0, 0)
                valuePlaced.placeRelative(0, top)
            }
        }
    }
}

private val TITLE_VALUE_GAP = 8.dp
private val TITLE_VALUE_STACK_GAP = 2.dp

@Composable
fun ObscuredTouchGuard() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.rootView.filterTouchesWhenObscured = true
        onDispose {}
    }
}

@Composable
fun MenuRow(
    title: String,
    options: List<String>,
    selected: Int,
    onPick: (Int) -> Unit,
    optionEnabled: (Int) -> Boolean = { true },
) {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { open = true }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TitleAndValue(
            title = { Text(title, fontSize = 15.sp, color = K.textPrimary) },
            value = {
                Box {
                    Text(options.getOrNull(selected) ?: "", fontSize = 14.sp, color = K.textSecondary)
                    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                        ObscuredTouchGuard()
                        options.forEachIndexed { i, label ->
                            val enabled = optionEnabled(i)
                            DropdownMenuItem(
                                enabled = enabled,
                                text = {
                                    Text(
                                        (if (i == selected) "✓ " else "") + label,
                                        color = when {
                                            !enabled -> K.textSecondary.copy(alpha = 0.5f)
                                            i == selected -> K.accent
                                            else -> K.textPrimary
                                        },
                                    )
                                },
                                onClick = { open = false; onPick(i) },
                            )
                        }
                    }
                }
            },
            modifier = Modifier
                .weight(1f)
                .padding(end = 2.dp),
        )
        Icon(Icons.Default.UnfoldMore, null, Modifier.size(16.dp), tint = K.textSecondary)
    }
}

@Composable
fun PromptDialog(
    title: String,
    initial: String,
    placeholder: String,
    confirmLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var value by remember(initial) { mutableStateOf(initial) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = K.surface,
        titleContentColor = K.textPrimary,
        textContentColor = K.textSecondary,
        title = {
            ObscuredTouchGuard()
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        },
        text = {
            KTextField(
                value, { value = it },
                Modifier.fillMaxWidth(),
                placeholder = placeholder,
                maxLines = 1,
            )
        },
        confirmButton = {
            val enabled = value.isNotBlank()
            Text(
                confirmLabel,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) K.accent else K.textSecondary,
                modifier = Modifier
                    .quietClickable(enabled = enabled) { onDismiss(); onConfirm(value) }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            )
        },
        dismissButton = {
            Text(
                stringResource(com.kryptos.android.R.string.cancel),
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = K.accent,
                modifier = Modifier
                    .quietClickable(onClick = onDismiss)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            )
        },
    )
}

@Composable
fun ShareButton(text: String, plaintext: Boolean, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var confirm by remember { mutableStateOf(false) }
    PrimaryButton(
        stringResource(com.kryptos.android.R.string.share),
        modifier,
        icon = Icons.Default.Share,
    ) {
        if (plaintext) confirm = true else shareText(context, text)
    }
    if (confirm) {
        ConfirmDialog(
            title = stringResource(com.kryptos.android.R.string.share_plain_title),
            text = stringResource(com.kryptos.android.R.string.share_plain_text),
            confirmLabel = stringResource(com.kryptos.android.R.string.share),
            onConfirm = { shareText(context, text) },
            onDismiss = { confirm = false },
        )
    }
}

@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = K.surface,
        titleContentColor = K.textPrimary,
        textContentColor = K.textSecondary,
        title = {
            ObscuredTouchGuard()
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        },
        text = { Text(text, fontSize = 14.sp, lineHeight = 19.sp) },
        confirmButton = {
            Text(
                confirmLabel,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = K.danger,
                modifier = Modifier
                    .quietClickable { onDismiss(); onConfirm() }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            )
        },
        dismissButton = {
            Text(
                stringResource(com.kryptos.android.R.string.cancel),
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = K.accent,
                modifier = Modifier
                    .quietClickable(onClick = onDismiss)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            )
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KSheet(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = K.surface,
        contentColor = K.textPrimary,
        dragHandle = null,
    ) {
        ObscuredTouchGuard()
        BottomSheetDefaults.DragHandle(Modifier.align(Alignment.CenterHorizontally))
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                title,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = K.textPrimary,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
            content()
            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
fun Modifier.quietClickable(enabled: Boolean = true, onClick: () -> Unit): Modifier =
    clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        enabled = enabled,
        onClick = onClick,
    )

@Composable
fun rememberPressScale(interaction: MutableInteractionSource, enabled: Boolean = true, pressedScale: Float = 0.97f): Float {
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) pressedScale else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
        label = "pressScale",
    )
    return scale
}
