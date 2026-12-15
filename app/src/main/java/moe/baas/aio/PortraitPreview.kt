package moe.baas.aio

import android.content.SharedPreferences
import android.widget.FrameLayout
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val FOLD_KEY = "previewCollapsed"
private val Backdrop = Color(0xFF0D192A)
private val StripBrush = Brush.horizontalGradient(0f to Backdrop, .33f to Backdrop, 1f to Color(0xFF162A42))
private val Hint = Color(0xFFB8C7D6)

@Composable
internal fun PreviewPlaceholder(shizuku: ShizukuAccess.State, requestAccess: () -> Unit,
                                progress: () -> Float = { 0f }) {
    val ready = shizuku == ShizukuAccess.State.READY
    Box(Modifier.fillMaxSize().then(if (ready) Modifier else
        Modifier.clickable(remember { MutableInteractionSource() }, null, onClick = requestAccess)),
        contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxWidth().graphicsLayer {
            val p = progress()
            translationX = (30.dp.toPx() - size.width * .5f) * (1f - (1f - p) * (1f - p))
        }, contentAlignment = Alignment.Center) {
            PreviewRing(Modifier.size(44.dp).graphicsLayer {
                val p = progress()
                scaleX = 1f - p * (10f / 44)
                scaleY = scaleX
                translationY = -(1f - p) * (if (ready) 16.dp else 22.dp).toPx()
            })
        }
        BText(if (ready) stringResource(R.string.preview_game_not_started) else "${shizuku.label}\n${shizuku.action}",
            13f, Hint, Modifier.graphicsLayer {
                alpha = (1f - 2.8f * progress()).coerceIn(0f, 1f)
                translationY = (if (ready) 22.dp else 30.dp).toPx()
            }, align = TextAlign.Center)
    }
}

@Composable
private fun PreviewRing(modifier: Modifier) {
    Box(modifier.drawBehind {
        val r = size.minDimension / 2
        drawCircle(Color.White.copy(alpha = .22f), r - .75.dp.toPx(), style = Stroke(1.5.dp.toPx()))
        drawCircle(Ui.PreviewRing.copy(alpha = .65f), r * .7f, style = Stroke(2.5.dp.toPx()))
    })
}

/** The same SurfaceView stays at the expanded size. Only its render layer and the space
 * reserved for it move, so a drag never resizes the game buffer or reattaches the broker. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PortraitPreview(host: FrameLayout, available: Boolean, shizuku: ShizukuAccess.State,
                             preferences: SharedPreferences, requestAccess: () -> Unit,
                             summary: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 3.dp, top = 6.dp, end = 3.dp)) {
        val density = LocalDensity.current
        val width = constraints.maxWidth
        val full = (width * 9f / 16f).roundToInt().coerceAtLeast(2)
        val compact = maxOf(full / 3, with(density) { 54.dp.roundToPx() }).coerceAtMost(full - 1)
        val travel = (full - compact).toFloat()
        val fold = remember(travel, density) {
            AnchoredDraggableState(
                initialValue = preferences.getBoolean(FOLD_KEY, false),
                anchors = DraggableAnchors { true at 0f; false at travel },
                // Both directions share the same midpoint, including a slow release just beyond it.
                positionalThreshold = { it * .5f },
                velocityThreshold = { with(density) { 180.dp.toPx() } },
                snapAnimationSpec = spring(dampingRatio = 1f, stiffness = 620f, visibilityThreshold = .65f),
                decayAnimationSpec = exponentialDecay()
            )
        }
        val collapsed = fold.settledValue
        LaunchedEffect(collapsed) {
            if (preferences.getBoolean(FOLD_KEY, false) != collapsed)
                preferences.edit().putBoolean(FOLD_KEY, collapsed).apply()
        }
        LaunchedEffect(TaskRuntime.state) {
            if (TaskRuntime.state == "pausing") fold.animateTo(false)
        }
        val scope = rememberCoroutineScope()
        val progress = remember(fold) { { fold.progress(false, true) } }
        val inset = minOf(with(density) { 8.dp.toPx() }, compact / 4f)
        val thumbScale = (compact - 2 * inset) / full
        val surfaceScale = { 1f - progress() * (1f - thumbScale) }
        val shape = RoundedCornerShape(16.dp)
        val cover by remember(fold) { derivedStateOf { fold.settledValue || fold.requireOffset() < travel || fold.isAnimationRunning } }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth().testTag("portrait-preview").softShadow(10.dp, shape, .22f)
                .clip(shape).background(Backdrop)) {
                // Paint the rings at a fixed size. Only fade and clip the layer during a drag.
                Box(Modifier.matchParentSize().wrapContentHeight(Alignment.Top, unbounded = true)
                    .height(with(density) { full.toDp() })
                    .graphicsLayer { alpha = progress(); compositingStrategy = CompositingStrategy.ModulateAlpha }
                    .drawBehind {
                        drawRect(StripBrush)
                        val c = Offset(size.width - 38.dp.toPx(), -9.dp.toPx())
                        drawCircle(Ui.PreviewAccent.copy(alpha = .14f), 61.dp.toPx(), c, style = Stroke(1.4.dp.toPx()))
                        drawCircle(Ui.PreviewAccent.copy(alpha = .075f), 35.dp.toPx(), c, style = Stroke(5.5.dp.toPx()))
                    })
                Box(Modifier.layout { measurable, _ ->
                    val child = measurable.measure(Constraints.fixed(width, full))
                    val h = compact + fold.requireOffset().roundToInt().coerceIn(0, full - compact)
                    layout(width, h) {
                        child.placeWithLayer(0, 0) {
                            val p = progress()
                            transformOrigin = TransformOrigin(0f, 0f)
                            scaleX = surfaceScale()
                            scaleY = scaleX
                            translationX = p * inset
                            translationY = p * inset
                        }
                    }
                }) {
                    SurfaceHost(host, Modifier.fillMaxSize().drawWithContent { if (available) drawContent() })
                    // Keep the visible corner radius continuous while the layer itself scales down.
                    if (available) Box(Modifier.matchParentSize().roundedMask(Backdrop) {
                        (16f - 7f * progress()).dp / surfaceScale()
                    })
                }
                if (!available) Box(Modifier.matchParentSize().then(if (cover) Modifier.clearAndSetSemantics {} else Modifier)) {
                    Box(Modifier.matchParentSize().graphicsLayer { alpha = 1f - progress() }.background(Color(0xFF060B14)))
                    PreviewPlaceholder(shizuku, requestAccess, progress)
                }
                val start = if (available) with(density) { (width * thumbScale).toDp() } + 20.dp else 60.dp
                // Keep the two labels measured so starting a gesture doesn't compose or measure text.
                Box(Modifier.align(Alignment.Center).fillMaxWidth().graphicsLayer {
                    val p = progress()
                    val fadeStart = if (available) .69f else .47f
                    alpha = ((p - fadeStart) / (1f - fadeStart)).coerceIn(0f, 1f)
                    translationX = if (available) (1f - p) * width * (1f - thumbScale)
                        else (1f - p) * (1f - p) * (width / 2 - 30.dp.toPx())
                }.padding(start = start, end = 14.dp).then(if (collapsed) Modifier else Modifier.clearAndSetSemantics {})) {
                    summary()
                }
                if (cover) {
                    // Shield the thumbnail from game input, also during settling.
                    Box(Modifier.matchParentSize().anchoredDraggable(fold, Orientation.Vertical)
                        .clickable(remember { MutableInteractionSource() }, null, role = Role.Button,
                            onClickLabel = stringResource(R.string.preview_unfold)) { scope.launch { fold.animateTo(false) } })
                }
                if (available) Box(Modifier.matchParentSize().roundedMask(Ui.BgTop) { 16.dp })
            }
            val interaction = remember { MutableInteractionSource() }
            val dragged by interaction.collectIsDraggedAsState()
            val pressed by interaction.collectIsPressedAsState()
            val emphasis by animateFloatAsState(if (dragged || pressed) 1f else 0f, label = "handle")
            val action = stringResource(if (collapsed) R.string.preview_unfold else R.string.preview_collapse)
            Box(Modifier.size(148.dp, 12.dp).testTag("preview-handle")
                .anchoredDraggable(fold, Orientation.Vertical, interactionSource = interaction)
                .clickable(interaction, null, role = Role.Button) { scope.launch { fold.animateTo(!fold.targetValue) } }
                .semantics { contentDescription = action }
                .drawBehind {
                    val w = (32f + 8f * emphasis).dp.toPx()
                    drawLine(lerp(Ui.Muted.copy(alpha = .5f), Ui.Blue, emphasis),
                        Offset(center.x - w / 2, center.y), Offset(center.x + w / 2, center.y),
                        4.dp.toPx(), StrokeCap.Round)
                })
        }
    }
}

@Composable
internal fun PreviewSummary(title: String, subtitle: String, dot: Color, time: String?) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            BText(title, 14f, Color.White, weight = FontWeight.SemiBold, padding = NoPadding, maxLines = 1)
            if (subtitle.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(6.dp).background(dot, CircleShape))
                Spacer(Modifier.width(6.dp))
                BText(subtitle, 12f, Hint, padding = NoPadding, maxLines = 1)
            }
        }
        if (time != null) BText(time, 13f, Ui.PreviewAccent, Modifier.padding(start = 8.dp),
            weight = FontWeight.Medium, padding = NoPadding, maxLines = 1)
    }
}
