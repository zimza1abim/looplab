package app.looplab.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.looplab.R

/** The look: near-black studio, white ink, and one violet-to-pink accent. */
internal object Look {
    val Base = Color(0xFF09090D)
    val Ink = Color(0xFFF5F4FA)
    val Dim = Color(0xFFA09EB2)
    val Faint = Color(0xFF78768C)
    val Violet = Color(0xFF8E7CFF)
    val Pink = Color(0xFFFF6FB1)
    val Good = Color(0xFF4FE0A0)
    val Warn = Color(0xFFFFB454)
    val Glass = Color.White.copy(alpha = 0.065f)
    val GlassStrong = Color.White.copy(alpha = 0.11f)
    val Accent = Brush.linearGradient(listOf(Violet, Pink))

    /** Lit top edge fading to nothing, like light catching a pane of glass. */
    val Edge = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.03f)))

    // Typography 6-step scale
    val TypeCaption = 12.sp
    val TypeBody = 14.sp
    val TypeEmphasis = 16.sp
    val TypeCta = 17.sp
    val TypeEmptyTitle = 26.sp
    val TypeMetric = 30.sp

    // Spacing scale: 4 / 8 / 12 / 18 / 24 / 32dp
    val SpaceXs = 4.dp
    val SpaceSm = 8.dp
    val SpaceMd = 12.dp
    val SpaceLg = 18.dp
    val SpaceXl = 24.dp
    val Space2xl = 32.dp

    // Radius 3-step scale
    val RadiusCard = 34.dp
    val RadiusControl = 24.dp
    val RadiusPill = 999.dp

    // Motion 4-step scale (ms)
    const val MotionEnter = 180
    const val MotionPress = 120
    const val MotionCrossfade = 900
    const val MotionLoop = 8000

    // Depth
    val ElevationCard = 36.dp
}

/** Shrinks slightly while pressed, and runs [onClick] on release. */
internal fun Modifier.pressable(
    enabled: Boolean = true,
    role: Role? = Role.Button,
    onClickLabel: String? = null,
    contentDescription: String? = null,
    onClick: () -> Unit,
): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium), label = "press")
    val base = if (contentDescription != null) {
        semantics(mergeDescendants = true) { this.contentDescription = contentDescription }
    } else {
        Modifier
    }
    base.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }.clickable(
        interactionSource = source,
        indication = null,
        enabled = enabled,
        onClickLabel = onClickLabel,
        role = role,
        onClick = onClick,
    )
}

internal fun Modifier.glass(corner: Dp, strong: Boolean = false): Modifier =
    clip(RoundedCornerShape(corner))
        .background(if (strong) Look.GlassStrong else Look.Glass)
        .border(BorderStroke(1.dp, Look.Edge), RoundedCornerShape(corner))

/** Frosted panel that groups related settings. */
@Composable
internal fun GlassCard(modifier: Modifier = Modifier, corner: Dp = Look.RadiusCard, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.glass(corner).padding(horizontal = Look.SpaceLg, vertical = Look.SpaceLg),
        verticalArrangement = Arrangement.spacedBy(Look.SpaceLg), content = content,
    )
}

/** Small spaced-out caption that names a group or a setting. */
@Composable
internal fun Caption(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, color = Look.Dim, fontSize = Look.TypeCaption, letterSpacing = 0.6.sp, fontWeight = FontWeight.Normal)
}

/** A row of equal segments with a white thumb that springs to the selected one. */
@Composable
internal fun <T> Segmented(
    items: List<Pair<String, T>>,
    selected: T,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    height: Dp = 48.dp,
    onSelect: (T) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    BoxWithConstraints(modifier.height(height).clip(CircleShape).background(Color.White.copy(alpha = 0.08f)).padding(4.dp)) {
        val segment = maxWidth / items.size
        val index = items.indexOfFirst { it.second == selected }.coerceAtLeast(0)
        val offset by animateDpAsState(segment * index, spring(Spring.DampingRatioLowBouncy, Spring.StiffnessMediumLow), label = "thumb")
        Box(Modifier.offset(x = offset).width(segment).fillMaxHeight().clip(CircleShape).background(Look.Ink))
        Row(Modifier.fillMaxWidth().fillMaxHeight()) {
            for ((label, value) in items) {
                val active = value == selected
                val color by animateColorAsState(if (active) Look.Base else Look.Dim, label = "segment")
                Box(
                    Modifier.weight(1f).fillMaxHeight().clip(CircleShape)
                        .semantics { this.selected = active }
                        .clickable(
                            enabled = enabled,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClickLabel = stringResource(R.string.cd_select_option, label),
                            role = Role.Tab,
                        ) {
                            if (!active) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelect(value)
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, color = color, fontSize = Look.TypeBody, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
    }
}

/** A captioned row of choices that scrolls sideways, with the current value on the right. */
@Composable
internal fun <T> PillRow(title: String, items: List<Pair<String, T>>, selected: T, enabled: Boolean, onSelect: (T) -> Unit) {
    val haptics = LocalHapticFeedback.current
    Column(verticalArrangement = Arrangement.spacedBy(Look.SpaceMd)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Caption(title, Modifier.weight(1f))
            Text(items.firstOrNull { it.second == selected }?.first ?: "", color = Look.Pink, fontSize = Look.TypeBody, fontWeight = FontWeight.SemiBold)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Look.SpaceSm)) {
            for ((label, value) in items) {
                val active = value == selected
                val background by animateColorAsState(if (active) Look.Ink else Color.White.copy(alpha = 0.08f), label = "pill")
                val foreground by animateColorAsState(if (active) Look.Base else Look.Ink, label = "pillText")
                Box(
                    Modifier.height(48.dp).clip(CircleShape).background(background)
                        .semantics { this.selected = active }
                        .pressable(enabled = enabled, role = Role.RadioButton, onClickLabel = stringResource(R.string.cd_select_titled_option, title, label)) {
                            if (!active) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelect(value)
                            }
                        }.padding(horizontal = Look.SpaceLg),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, color = foreground, fontSize = Look.TypeBody, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
    }
}
