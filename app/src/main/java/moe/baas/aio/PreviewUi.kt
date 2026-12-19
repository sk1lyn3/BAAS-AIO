package moe.baas.aio

import android.widget.FrameLayout
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.MarqueeSpacing
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/** Hosts the preview SurfaceView container (kept as a real View so letterboxing and touch mapping are unchanged). */
@Composable
fun SurfaceHost(host: FrameLayout, modifier: Modifier = Modifier) {
    AndroidView(factory = { (host.parent as? android.view.ViewGroup)?.removeView(host); host }, modifier = modifier)
}

private val PreviewScrim = Color(0x99060B14)
private val PreviewBarHeight = 26.dp
private val PreviewBarShape = RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp)
private val CaptureTouch = 44.dp
private val CaptureTopInset = CaptureTouch / 2 - 14.dp

/** The full-screen controls follow the letterboxed game surface. */
@Composable
internal fun FullscreenPreview(host: FrameLayout, status: String, takeoverVisible: Boolean, takeoverEnabled: Boolean, takeoverText: String, onTakeover: () -> Unit,
                      captureEnabled: Boolean?, onCapture: () -> Unit, bounds: IntRect) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        SurfaceHost(host, Modifier.fillMaxSize())
        // Chosen on the 1280 × 720 game canvas, flush with its top edge.
        val cameraX = bounds.width * 234 / 1280
        val stripLimit = with(LocalDensity.current) { (bounds.width - 2 * cameraX).toDp() - CaptureTouch }
        PreviewTopBar(status, TaskRuntime.state, takeoverVisible, takeoverEnabled, takeoverText, onTakeover,
            modifier = Modifier.align(Alignment.TopCenter)
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Top))
                .widthIn(max = if (captureEnabled == null || bounds.isEmpty) 344.dp else stripLimit.coerceAtLeast(128.dp)))
        if (captureEnabled != null && !bounds.isEmpty) {
            FullscreenCapture(captureEnabled, Modifier.absoluteOffset {
                IntOffset(bounds.left + cameraX - CaptureTouch.roundToPx() / 2, bounds.top - CaptureTopInset.roundToPx())
            }, onCapture)
        }
    }
}

@Composable
private fun FullscreenCapture(enabled: Boolean, modifier: Modifier, onCapture: () -> Unit) {
    // A direct hit on the game surface wins over Compose's automatic touch expansion.
    // Lay out the whole target and limit the 48dp minimum only for this button.
    val interaction = remember { MutableInteractionSource() }
    val view = LocalViewConfiguration.current
    val cameraView = remember(view) {
        object : ViewConfiguration by view {
            override val minimumTouchTargetSize = DpSize(CaptureTouch, CaptureTouch)
        }
    }
    CompositionLocalProvider(LocalViewConfiguration provides cameraView) {
        Box(modifier.size(CaptureTouch)
            .clickable(interaction, null, enabled = enabled, role = Role.Button, onClick = onCapture)
            .graphicsLayer { alpha = if (enabled) 1f else .45f }, contentAlignment = Alignment.Center) {
            // Align the tab with the status strip without moving the icon or its touch target.
            Box(Modifier.align(Alignment.TopCenter).padding(top = CaptureTopInset)
                .size(32.dp, PreviewBarHeight).clip(PreviewBarShape).background(PreviewScrim)
                .indication(interaction, androidx.compose.material3.ripple()))
            androidx.compose.material3.Icon(CameraIcon, stringResource(R.string.preview_capture),
                Modifier.size(16.dp), tint = Ui.PreviewAccent)
        }
    }
}

/**
 * Centered 26dp strip with a flexible status area and a collapsible takeover button.
 * The status text lets touches through to the game surface.
 */
@Composable
fun PreviewTopBar(status: String, state: String, takeoverVisible: Boolean, takeoverEnabled: Boolean, takeoverText: String,
                  onTakeover: () -> Unit, modifier: Modifier = Modifier) {
    val dot by animateColorAsState(when (state) {
        "running", "starting" -> Color(0xFF3EE6A8); "failed" -> Color(0xFFFF6B75); "paused", "pausing" -> Color(0xFFFFC857)
        else -> Color(0xFFFFC857)
    }, tween(150), label = "dot")
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val active = takeoverVisible && takeoverEnabled
    // Button zone collapses to 0 when absent and expands over 200ms when it appears; the pill stays centered,
    // so whenever the button is present it always sits in the same spot.
    val zone by animateDpAsState(if (takeoverVisible) 84.dp else 0.dp, tween(200), label = "zone")
    var lastTake by remember { mutableStateOf(takeoverText) }
    if (takeoverVisible) lastTake = takeoverText
    Box(modifier) {
        Row(Modifier.height(PreviewBarHeight).clip(PreviewBarShape).background(PreviewScrim),
            verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f, fill = false).width(260.dp).padding(start = 10.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(6.dp).background(dot, CircleShape))
                Crossfade(status, Modifier.padding(start = 6.dp).weight(1f), animationSpec = tween(150), label = "status") { text -> MarqueeText(text) }
            }
            // The fixed-width label would otherwise spill into the status area as the button shrinks.
            if (zone > 0.dp) Box(Modifier.width(zone).fillMaxHeight().clipToBounds()
                .background(if (pressed) Color.White.copy(alpha = .28f) else Color.White.copy(alpha = .16f)),
                contentAlignment = Alignment.Center) {
                Crossfade(lastTake, Modifier.requiredWidth(84.dp), animationSpec = tween(150), label = "take") { text ->
                    androidx.compose.material3.Text(text, Modifier.fillMaxWidth(), style = textStyle(12f, Ui.PreviewAccent.copy(alpha = if (takeoverEnabled) 1f else .5f)),
                        maxLines = 1, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
        }
        if (takeoverVisible) Box(Modifier.align(Alignment.TopEnd).size(84.dp, 48.dp)
            .clickable(interaction, null, enabled = active, role = Role.Button, onClickLabel = takeoverText) { onTakeover() }
            .semantics { contentDescription = takeoverText })
    }
}

/** Static when it fits; otherwise scrolls (marquee, 1s initial delay) with soft edge fades. */
@Composable
private fun MarqueeText(text: String) = androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
    val limit = constraints.maxWidth
    var overflow by remember(text) { mutableStateOf(false) }
    val style = textStyle(12f, Color.White)
    val fade = Modifier.graphicsLayer(compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen).drawWithContent {
        drawContent()
        val e = 10.dp.toPx() / size.width
        drawRect(androidx.compose.ui.graphics.Brush.horizontalGradient(0f to Color.Transparent, e to Color.Black, 1 - e to Color.Black, 1f to Color.Transparent),
            blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
    }
    androidx.compose.material3.Text(text,
        (if (overflow) Modifier.layout { m, c ->
            // Widen by the lead gap and shift left by it, so at rest the first glyph sits exactly where static text would.
            val lead = 12.dp.roundToPx()
            val p = m.measure(c.copy(minWidth = c.minWidth + lead, maxWidth = c.maxWidth + lead))
            layout(p.width - lead, p.height) { p.place(-lead, 0) }
        }.then(fade).basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1000, repeatDelayMillis = 1200, spacing = MarqueeSpacing(20.dp))
            // 12dp lead gap (> 10dp edge fade) scrolls with the text: first glyph is never faded at rest; 20 + 12 = 32dp loop gap.
            .padding(start = 12.dp) else Modifier),
        style = style, maxLines = 1, softWrap = false,
        onTextLayout = { if (!overflow && (it.didOverflowWidth || it.size.width > limit)) overflow = true })
}


/** Material Outlined.PhotoCamera, inlined to avoid pulling in material-icons-extended. */
private val CameraIcon = androidx.compose.ui.graphics.vector.ImageVector.Builder("PhotoCamera", 24.dp, 24.dp, 24f, 24f).addPath(
    androidx.compose.ui.graphics.vector.addPathNodes("M14.12,4l1.83,2L20,6v12L4,18L4,6h4.05l1.83,-2h4.24M15,2L9,2L7.17,4L4,4c-1.1,0 -2,0.9 -2,2v12c0,1.1 0.9,2 2,2h16" +
        "c1.1,0 2,-0.9 2,-2L22,6c0,-1.1 -0.9,-2 -2,-2h-3.17L15,2zM12,9c1.65,0 3,1.35 3,3s-1.35,3 -3,3 -3,-1.35 -3,-3 1.35,-3 3,-3m0,-2" +
        "c-2.76,0 -5,2.24 -5,5s2.24,5 5,5 5,-2.24 5,-5 -2.24,-5 -5,-5z"),
    fill = androidx.compose.ui.graphics.SolidColor(Color.Black)).build()

/** Icon-only capture button: [visual] circle inside a 48dp touch target. */
@Composable
fun CaptureButton(visual: androidx.compose.ui.unit.Dp, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val captureLabel = stringResource(R.string.preview_capture)
    val interaction = remember { MutableInteractionSource() }
    Ui.Ripples {
        Box(modifier.size(48.dp).clickable(interaction, null, enabled = enabled, role = Role.Button, onClickLabel = captureLabel) { onClick() }
            .semantics { contentDescription = captureLabel }, contentAlignment = Alignment.Center) {
            Box(Modifier.size(visual).graphicsLayer { alpha = if (enabled) 1f else .45f }
                .background(Ui.Card, CircleShape).border(1.dp, Ui.Border, CircleShape).clip(CircleShape)
                .indication(interaction, androidx.compose.material3.ripple()), contentAlignment = Alignment.Center) {
                androidx.compose.material3.Icon(CameraIcon, null, Modifier.size(visual * .56f), tint = Ui.Blue)
            }
        }
    }
}
