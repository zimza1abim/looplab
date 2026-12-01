package app.looplab.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.looplab.BatchItem
import app.looplab.Busy
import app.looplab.ItemState
import app.looplab.MainViewModel
import app.looplab.R
import app.looplab.codec.ConvertResult
import app.looplab.codec.Converter
import app.looplab.codec.Format
import app.looplab.codec.MediaInfo
import app.looplab.codec.Quality
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The app is always dark: pictures and video read best on black, whatever the system theme. */
@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val colors = darkColorScheme(
        primary = Look.Violet, onPrimary = Color.White, secondary = Look.Pink, tertiary = Look.Pink,
        background = Look.Base, surface = Look.Base, onBackground = Look.Ink, onSurface = Look.Ink, onSurfaceVariant = Look.Dim,
        inverseSurface = Look.Ink, inverseOnSurface = Look.Base, error = Color(0xFFFF7A7A),
    )
    MaterialTheme(colorScheme = colors, content = content)
}

@Composable
fun MainScreen(model: MainViewModel) {
    val view = LocalView.current
    val busy = model.busy
    val input = model.input

    // Both pickers take several files; picking more than one opens a batch. [appendNext] says
    // whether the picked files join what is open or replace it.
    var appendNext by remember { mutableStateOf(false) }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) { model.loadMany(it, appendNext) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { model.loadMany(it, appendNext) }
    val galleryRequest = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
    val pickFromGallery = {
        appendNext = false
        gallery.launch(galleryRequest)
    }
    // Every type is offered: files saved by a browser often have no extension or a wrong one,
    // and the file's own header decides what it is.
    val pickFromFiles = {
        appendNext = false
        files.launch(arrayOf("*/*"))
    }
    val addFromGallery = {
        appendNext = true
        gallery.launch(galleryRequest)
    }
    val addFromFiles = {
        appendNext = true
        files.launch(arrayOf("*/*"))
    }

    // A conversion should not be cut short by the screen timing out.
    LaunchedEffect(busy != null) { view.keepScreenOn = busy != null }

    Box(Modifier.fillMaxSize().background(Look.Base)) {
        Backdrop(input?.ambient.orEmpty())
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Header(input != null, busy == null, pickFromGallery, pickFromFiles, model::paste)
            if (input == null) {
                EmptyState(busy, pickFromGallery, pickFromFiles, model::paste, model::cancel, Modifier.weight(1f).fillMaxWidth())
            } else {
                val batch = model.batch
                if (batch != null) {
                    BatchEditor(model, batch, addFromGallery, addFromFiles, Modifier.weight(1f))
                } else {
                    Editor(model, input, addFromGallery, addFromFiles, Modifier.weight(1f))
                }
            }
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            Notice(model, Modifier.padding(horizontal = 18.dp, vertical = 10.dp).then(if (input == null) Modifier.navigationBarsPadding() else Modifier))
            if (input != null) ActionBar(model, busy)
        }
    }
}

/** Light from the picked picture spilling onto the black: its own colours, slowly cross-fading. */
@Composable
private fun Backdrop(ambient: List<Int>) {
    val picked = if (ambient.size == 3) ambient.map { Color(it) } else listOf(Look.Violet, Look.Pink, Color(0xFF3DC8F5))
    val top by animateColorAsState(picked[0], tween(Look.MotionCrossfade), label = "top")
    val middle by animateColorAsState(picked[1], tween(Look.MotionCrossfade), label = "middle")
    val bottom by animateColorAsState(picked[2], tween(Look.MotionCrossfade), label = "bottom")
    val drift by rememberInfiniteTransition(label = "drift").animateFloat(
        0f, 1f, infiniteRepeatable(tween(14000, easing = LinearEasing), RepeatMode.Reverse), label = "driftValue",
    )
    Canvas(Modifier.fillMaxSize().clearAndSetSemantics { }) {
        val reach = size.width * 1.05f
        fun glow(color: Color, strength: Float, x: Float, y: Float) = drawRect(
            Brush.radialGradient(listOf(color.copy(alpha = strength), Color.Transparent), Offset(size.width * x, size.height * y), reach),
        )
        glow(top, 0.5f, 0.85f - drift * 0.2f, 0.06f)
        glow(middle, 0.34f, 0.05f + drift * 0.15f, 0.45f)
        glow(bottom, 0.3f, 0.9f - drift * 0.25f, 0.95f)
    }
}

@Composable
private fun Header(hasInput: Boolean, enabled: Boolean, pickFromGallery: () -> Unit, pickFromFiles: () -> Unit, paste: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = Look.SpaceXl, end = Look.SpaceLg, top = Look.SpaceLg, bottom = Look.SpaceMd), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.app_name),
                style = TextStyle(brush = Brush.linearGradient(listOf(Look.Ink, Color(0xFFCFC6FF))), fontSize = Look.TypeMetric, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
            )
            Text(stringResource(R.string.header_formats), color = Look.Dim, fontSize = Look.TypeBody, letterSpacing = 1.2.sp)
        }
        if (hasInput) {
            Row(horizontalArrangement = Arrangement.spacedBy(Look.SpaceSm)) {
                HeaderButton(stringResource(R.string.action_gallery), enabled, pickFromGallery)
                HeaderButton(stringResource(R.string.action_files), enabled, pickFromFiles)
                HeaderButton(stringResource(R.string.action_paste), enabled, paste)
            }
        }
    }
}

@Composable
private fun HeaderButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(Modifier.glass(Look.RadiusControl, strong = true).pressable(enabled = enabled, onClickLabel = stringResource(R.string.cd_open_action, label), onClick = onClick).padding(horizontal = Look.SpaceLg, vertical = Look.SpaceSm)) {
        Text(label, color = Look.Ink, fontSize = Look.TypeBody, fontWeight = FontWeight.Normal)
    }
}

@Composable
private fun EmptyState(
    busy: Busy?,
    pickFromGallery: () -> Unit,
    pickFromFiles: () -> Unit,
    paste: () -> Unit,
    cancel: () -> Unit,
    modifier: Modifier,
) {
    val loading = busy != null
    Column(modifier.padding(horizontal = Look.SpaceLg), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Box(
            Modifier.size(148.dp).shadow(Look.ElevationCard, CircleShape, ambientColor = Look.Violet, spotColor = Look.Pink).glass(Look.RadiusPill, strong = true),
            contentAlignment = Alignment.Center,
        ) {
            LoopGlyph(fast = loading, modifier = Modifier.size(78.dp))
        }
        Spacer(Modifier.height(Look.Space2xl))
        Text(
            if (busy != null) busy.label + (busy.progress?.let { "  ${(it * 100).toInt()}%" } ?: "") else stringResource(R.string.empty_title),
            color = Look.Ink, fontSize = Look.TypeEmptyTitle, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(Look.SpaceSm))
        Text(
            stringResource(R.string.empty_privacy),
            textAlign = TextAlign.Center, color = Look.Dim, fontSize = Look.TypeBody, lineHeight = 20.sp,
        )
        Spacer(Modifier.height(Look.SpaceXs))
        Text(
            stringResource(R.string.empty_auto_save),
            textAlign = TextAlign.Center, color = Look.Dim, fontSize = Look.TypeCaption,
        )
        Spacer(Modifier.height(Look.Space2xl))
        Row(horizontalArrangement = Arrangement.spacedBy(Look.SpaceMd)) {
            PickTile(stringResource(R.string.action_gallery), stringResource(R.string.tile_gallery_caption), !loading, pickFromGallery, Modifier.weight(1f)) {
                // Two stacked photos.
                val radius = CornerRadius(size.width * 0.16f)
                drawRoundRect(Look.Pink.copy(alpha = 0.55f), Offset(size.width * 0.28f, 0f), Size(size.width * 0.72f, size.height * 0.72f), radius)
                drawRoundRect(Look.Accent, Offset(0f, size.height * 0.28f), Size(size.width * 0.72f, size.height * 0.72f), radius)
            }
            PickTile(stringResource(R.string.action_files), stringResource(R.string.tile_files_caption), !loading, pickFromFiles, Modifier.weight(1f)) {
                // A folder with its tab.
                val path = Path().apply {
                    moveTo(0f, size.height * 0.18f)
                    lineTo(size.width * 0.4f, size.height * 0.18f)
                    lineTo(size.width * 0.52f, size.height * 0.34f)
                    lineTo(size.width, size.height * 0.34f)
                    lineTo(size.width, size.height * 0.92f)
                    lineTo(0f, size.height * 0.92f)
                    close()
                }
                drawPath(path, Look.Accent)
            }
        }
        Spacer(Modifier.height(Look.SpaceMd))
        // A copied link or image: label stays fixed while loading; cancel sits as a separate 48dp button.
        Row(
            Modifier.fillMaxWidth().glass(Look.RadiusControl)
                .pressable(enabled = !loading, onClickLabel = stringResource(R.string.action_paste_clipboard), onClick = paste)
                .padding(horizontal = Look.SpaceLg, vertical = Look.SpaceMd),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Text(
                stringResource(R.string.action_paste_clipboard),
                color = if (loading) Look.Dim else Look.Ink, fontSize = Look.TypeEmphasis, fontWeight = FontWeight.SemiBold,
                modifier = if (busy?.cancellable == true) Modifier.weight(1f) else Modifier,
            )
            if (busy?.cancellable == true) {
                Spacer(Modifier.width(Look.SpaceSm))
                Box(
                    Modifier.height(48.dp).glass(Look.RadiusPill, strong = true)
                        .pressable(onClickLabel = stringResource(R.string.cd_cancel_work), onClick = cancel)
                        .padding(horizontal = Look.SpaceLg),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(stringResource(R.string.action_cancel), color = Look.Ink, fontSize = Look.TypeBody, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        Spacer(Modifier.height(Look.Space2xl))
    }
}

@Composable
private fun PickTile(title: String, caption: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier, glyph: DrawScope.() -> Unit) {
    Column(
        modifier.glass(Look.RadiusCard).pressable(enabled = enabled, onClickLabel = stringResource(R.string.cd_open_action, title), onClick = onClick).padding(vertical = Look.SpaceXl),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Look.SpaceXs),
    ) {
        Canvas(Modifier.size(34.dp).clearAndSetSemantics { }) { glyph() }
        Spacer(Modifier.height(Look.SpaceMd))
        Text(title, color = Look.Ink, fontSize = Look.TypeCta, fontWeight = FontWeight.Bold)
        Text(caption, color = Look.Dim, fontSize = Look.TypeBody)
    }
}

/** The app's mark: a loop arrow around a play triangle, always turning, faster while loading. */
@Composable
private fun LoopGlyph(fast: Boolean, modifier: Modifier = Modifier) {
    val loadingDesc = stringResource(R.string.cd_loading)
    val logoDesc = stringResource(R.string.cd_logo)
    val turn by rememberInfiniteTransition(label = "loop").animateFloat(
        0f, 360f, infiniteRepeatable(tween(if (fast) Look.MotionCrossfade else Look.MotionLoop, easing = LinearEasing), RepeatMode.Restart), label = "turn",
    )
    Canvas(modifier.semantics { contentDescription = if (fast) loadingDesc else logoDesc }) {
        val stroke = size.minDimension * 0.12f
        rotate(turn) {
            drawArc(Look.Accent, -90f, 270f, false, Offset(stroke / 2, stroke / 2), Size(size.width - stroke, size.height - stroke), style = Stroke(stroke, cap = StrokeCap.Round))
        }
        val c = center
        val r = size.minDimension * 0.18f
        drawPath(
            Path().apply {
                moveTo(c.x - r * 0.7f, c.y - r)
                lineTo(c.x - r * 0.7f, c.y + r)
                lineTo(c.x + r, c.y)
                close()
            },
            Look.Ink,
        )
    }
}

@Composable
private fun Editor(model: MainViewModel, input: MediaInfo, addFromGallery: () -> Unit, addFromFiles: () -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val result = model.result
    val enabled = model.busy == null
    var showOriginal by remember(result) { mutableStateOf(false) }
    var previewMuted by remember(input.uri, result) { mutableStateOf(true) }
    var previewAnimated by remember(input.uri, result, showOriginal) { mutableStateOf(false) }
    val glow = input.ambient.firstOrNull()?.let { Color(it) } ?: Look.Violet
    val canHearAudio = input.hasAudio && model.options.keepAudio && model.options.speed == 1f

    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Look.SpaceLg),
        verticalArrangement = Arrangement.spacedBy(Look.SpaceLg),
    ) {
        val showingResult = result != null && !showOriginal
        val shown = if (showingResult) {
            PreviewItem(Uri.fromFile(result!!.file), result.format == Format.MP4, result.width, result.height)
        } else {
            PreviewItem(input.uri, input.kind == Format.MP4, input.width, input.height)
        }
        Spacer(Modifier.height(Look.SpaceXs))
        Box(
            Modifier.fillMaxWidth().height(320.dp)
                .shadow(Look.ElevationCard, RoundedCornerShape(Look.RadiusCard), ambientColor = glow, spotColor = glow)
                .clip(RoundedCornerShape(Look.RadiusCard)).background(Color.Black)
                .border(BorderStroke(1.dp, Look.Edge), RoundedCornerShape(Look.RadiusCard)),
        ) {
            MediaPreview(
                shown,
                Modifier.fillMaxSize(),
                muted = if (canHearAudio && shown.video) previewMuted else true,
                onAnimatedDetected = { previewAnimated = it },
            )
            if (previewAnimated && !shown.video) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(Look.SpaceMd)
                        .clip(CircleShape).background(Look.Base.copy(alpha = 0.72f))
                        .padding(horizontal = Look.SpaceMd, vertical = Look.SpaceXs),
                ) {
                    Text(stringResource(R.string.badge_animated), color = Look.Ink, fontSize = Look.TypeCaption, fontWeight = FontWeight.SemiBold)
                }
            }
            if (shown.video && canHearAudio) {
                val muteDesc = stringResource(if (previewMuted) R.string.preview_unmute else R.string.preview_mute)
                Box(
                    Modifier.align(Alignment.BottomEnd).padding(Look.SpaceSm).size(48.dp)
                        .clip(CircleShape).background(Look.Base.copy(alpha = 0.72f))
                        .pressable(contentDescription = muteDesc, onClickLabel = muteDesc) { previewMuted = !previewMuted },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(if (previewMuted) "🔇" else "🔊", color = Look.Ink, fontSize = Look.TypeEmphasis)
                }
            }
        }

        // Facts sit under the picture, never on it.
        if (result != null) {
            Segmented(
                listOf(stringResource(R.string.segment_result) to false, stringResource(R.string.segment_original) to true),
                showOriginal, enabled = true, modifier = Modifier.fillMaxWidth(), height = 48.dp,
            ) {
                showOriginal = it
            }
        }
        if (showingResult) {
            InfoStrip(
                listOf(
                    stringResource(R.string.fact_format) to result!!.format.label,
                    stringResource(R.string.fact_size) to "${result.width}×${result.height}",
                    stringResource(R.string.fact_duration) to if (result.durationUs > 0) secondsLabel(result.durationUs) else "–",
                    stringResource(R.string.fact_bytes) to bytesLabel(result.bytes),
                ),
            )
        } else {
            InfoStrip(
                listOf(
                    stringResource(R.string.fact_format) to if (input.kind == Format.MP4) stringResource(R.string.kind_video) else input.kind.label,
                    stringResource(R.string.fact_size) to "${input.width}×${input.height}",
                    stringResource(R.string.fact_duration) to if (input.durationUs > 0) secondsLabel(input.durationUs) else "–",
                    stringResource(R.string.fact_bytes) to if (input.sizeBytes > 0) bytesLabel(input.sizeBytes) else "–",
                ),
            )
        }

        AnimatedVisibility(result != null, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            result?.let { ResultCard(it, input, model.savedTo, enabled, onSave = model::save) { model.shareIntent()?.let(context::startActivity) } }
        }
        val convertError = model.convertError
        AnimatedVisibility(convertError != null && result == null, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            convertError?.let { FailureCard(it, enabled, onRetry = model::convert) }
        }

        AddFiles(stringResource(R.string.add_files_single), enabled, addFromGallery, addFromFiles)

        Options(model, input, enabled)
        Spacer(Modifier.height(128.dp))
    }
}

/** One row of labelled facts about the picture being shown; switches to 2×2 at large font scales. */
@Composable
internal fun InfoStrip(facts: List<Pair<String, String>>) {
    val largeFont = LocalDensity.current.fontScale >= 1.3f
    if (largeFont) {
        Column(
            Modifier.fillMaxWidth().glass(Look.RadiusControl).padding(horizontal = Look.SpaceLg, vertical = Look.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(Look.SpaceMd),
        ) {
            facts.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Look.SpaceMd)) {
                    pair.forEach { (label, value) ->
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Look.SpaceXs)) {
                            Caption(label)
                            Text(value, color = Look.Ink, fontSize = Look.TypeBody, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        }
    } else {
        Row(Modifier.fillMaxWidth().glass(Look.RadiusControl).padding(vertical = Look.SpaceLg), verticalAlignment = Alignment.CenterVertically) {
            facts.forEachIndexed { index, (label, value) ->
                if (index > 0) Box(Modifier.width(1.dp).height(30.dp).background(Color.White.copy(alpha = 0.1f)))
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Look.SpaceXs)) {
                    Caption(label)
                    Text(value, color = Look.Ink, fontSize = Look.TypeBody, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
private fun FailureCard(detail: String, enabled: Boolean, onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().glass(Look.RadiusCard, strong = true).padding(Look.SpaceLg),
        verticalArrangement = Arrangement.spacedBy(Look.SpaceMd),
    ) {
        Text(stringResource(R.string.failure_title), color = Look.Ink, fontSize = Look.TypeEmphasis, fontWeight = FontWeight.SemiBold)
        Text(detail, color = Look.Faint, fontSize = Look.TypeCaption)
        Box(
            Modifier.fillMaxWidth().height(60.dp).clip(CircleShape).background(Look.Accent)
                .pressable(enabled = enabled, onClickLabel = stringResource(R.string.cd_retry_convert), onClick = onRetry),
            contentAlignment = Alignment.Center,
        ) {
            Text(stringResource(R.string.action_retry), color = Look.Base, fontSize = Look.TypeCta, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun ResultCard(result: ConvertResult, input: MediaInfo, savedTo: String?, enabled: Boolean, onSave: () -> Unit, onShare: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Look.RadiusCard))
            .background(Brush.linearGradient(listOf(Look.Violet.copy(alpha = 0.28f), Look.Pink.copy(alpha = 0.16f))))
            .border(BorderStroke(1.dp, Look.Edge), RoundedCornerShape(Look.RadiusCard)).padding(Look.SpaceLg),
        verticalArrangement = Arrangement.spacedBy(Look.SpaceMd),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Look.SpaceXs)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Look.SpaceSm)) {
                    Text(bytesLabel(result.bytes), color = Look.Ink, fontSize = Look.TypeMetric, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
                    if (input.sizeBytes > 0) {
                        val change = ((result.bytes - input.sizeBytes) * 100.0 / input.sizeBytes).roundToInt()
                        val tint = if (change <= 0) Look.Good else Look.Warn
                        Box(Modifier.clip(CircleShape).background(tint.copy(alpha = 0.18f)).padding(horizontal = Look.SpaceMd, vertical = Look.SpaceXs)) {
                            Text((if (change <= 0) "−" else "+") + "${abs(change)}%", color = tint, fontSize = Look.TypeCaption, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                val facts = listOfNotNull(
                    stringResource(R.string.result_elapsed, secondsLabel(result.elapsedMs * 1000)),
                    if (result.attempts > 1) stringResource(R.string.result_attempts, result.attempts) else null,
                    if (result.detail == "Gifski") "Gifski" else null,
                ).joinToString(" · ")
                Text(facts, color = Look.Dim, fontSize = Look.TypeCaption)
                Text(
                    if (savedTo != null) stringResource(R.string.result_saved_to, savedTo) else stringResource(R.string.result_not_saved),
                    color = if (savedTo != null) Look.Good else MaterialTheme.colorScheme.error, fontSize = Look.TypeCaption, fontWeight = FontWeight.Normal,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(Look.SpaceSm), horizontalAlignment = Alignment.End) {
                Box(Modifier.clip(CircleShape).background(Look.Ink).pressable(enabled = enabled, onClickLabel = stringResource(R.string.cd_share_result), onClick = onShare).padding(horizontal = Look.SpaceXl, vertical = Look.SpaceMd)) {
                    Text(stringResource(R.string.action_share), color = Look.Base, fontSize = Look.TypeBody, fontWeight = FontWeight.Bold)
                }
                if (savedTo == null) {
                    Box(Modifier.glass(Look.RadiusControl, strong = true).pressable(enabled = enabled, onClickLabel = stringResource(R.string.action_save_again), onClick = onSave).padding(horizontal = Look.SpaceLg, vertical = Look.SpaceMd)) {
                        Text(stringResource(R.string.action_save_again), color = Look.Ink, fontSize = Look.TypeBody)
                    }
                }
            }
        }
        if (result.overLimit) {
            Text(stringResource(R.string.result_over_limit), color = Look.Warn, fontSize = Look.TypeCaption)
        }
    }
}

@Composable
private fun Options(model: MainViewModel, input: MediaInfo, enabled: Boolean, batch: List<MediaInfo>? = null) {
    val options = model.options
    val all = batch ?: listOf(input)

    GlassCard(Modifier.fillMaxWidth()) {
        Caption(stringResource(R.string.option_format))
        Segmented(Format.entries.map { it.label to it }, options.target, enabled, Modifier.fillMaxWidth(), onSelect = model::setTarget)
        model.autoDecisionNote?.let { note ->
            Text(note, color = Look.Dim, fontSize = Look.TypeCaption)
        }
    }

    GlassCard(Modifier.fillMaxWidth().animateContentSize()) {
        if (batch == null) {
            // Each choice shows the picture size it produces; the number picked is the longer side.
            PillRow(
                stringResource(R.string.option_size),
                listOf("${stringResource(R.string.option_size_original)} ${input.width}×${input.height}" to 0) + listOf(1080, 720, 480, 360, 240)
                    .filter { it < max(input.width, input.height) }
                    .map { side -> Converter.outputSize(input.width, input.height, side, 1f).let { (w, h) -> "$w×$h" } to side },
                options.maxSide, enabled,
            ) { side -> model.update { it.copy(maxSide = side) } }
        } else {
            // Files of different shapes: the number is the longer side, and smaller files stay as they are.
            Column(verticalArrangement = Arrangement.spacedBy(Look.SpaceSm)) {
                PillRow(
                    stringResource(R.string.option_size),
                    listOf(stringResource(R.string.option_size_original) to 0) + listOf(1080, 720, 480, 360, 240).map { "${it}px" to it },
                    options.maxSide, enabled,
                ) { side -> model.update { it.copy(maxSide = side) } }
                Text(stringResource(R.string.option_size_batch_hint), color = Look.Faint, fontSize = Look.TypeCaption)
            }
        }

        PillRow(
            stringResource(R.string.option_fps),
            listOf(stringResource(R.string.option_size_original) to 0) + listOf(30, 24, 15, 10).filter { fps -> all.any { fps < it.frameRate + 0.5f } }.map { "$it" to it },
            options.fps, enabled,
        ) { fps -> model.update { it.copy(fps = fps) } }

        // Gifski is offered as a fourth quality level when it was built into the app.
        val qualities = Quality.entries.map { it.label to (it to false) } +
            if (options.target == Format.GIF && model.gifskiAvailable) listOf(stringResource(R.string.option_quality_gifski) to (Quality.HIGH to true)) else emptyList()
        PillRow(stringResource(R.string.option_quality), qualities, options.quality to (options.gifski && options.target == Format.GIF), enabled) { (quality, gifski) ->
            model.update { it.copy(quality = quality, gifski = gifski) }
        }

        PillRow(
            stringResource(R.string.option_speed),
            listOf("0.5×" to 0.5f, "0.75×" to 0.75f, "1×" to 1f, "1.25×" to 1.25f, "1.5×" to 1.5f, "2×" to 2f, "3×" to 3f),
            options.speed, enabled,
        ) { speed -> model.update { it.copy(speed = speed) } }
    }

    if (batch == null && input.durationUs >= 1_000_000) {
        val total = input.durationUs / 1e6f
        val start = options.startUs / 1e6f
        val end = min(options.endUs, input.durationUs) / 1e6f
        GlassCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Caption(stringResource(R.string.option_trim), Modifier.weight(1f))
                Text(
                    stringResource(R.string.fmt_trim_summary, tenths(start), tenths(end), tenths((end - start) / options.speed)),
                    color = Look.Pink, fontSize = Look.TypeBody, fontWeight = FontWeight.SemiBold,
                )
            }
            RangeSlider(
                value = start..end,
                onValueChange = { range ->
                    // Keep at least a tenth of a second selected.
                    val from = range.start.coerceIn(0f, total - 0.1f)
                    val to = range.endInclusive.coerceIn(from + 0.1f, total)
                    model.update { it.copy(startUs = (from * 1e6f).toLong(), endUs = if (to >= total) Long.MAX_VALUE else (to * 1e6f).toLong()) }
                },
                valueRange = 0f..total,
                enabled = enabled,
                colors = SliderDefaults.colors(
                    thumbColor = Look.Ink, activeTrackColor = Look.Violet, inactiveTrackColor = Color.White.copy(alpha = 0.12f),
                ),
            )
        }
    }

    GlassCard(Modifier.fillMaxWidth().animateContentSize()) {
        PillRow(
            stringResource(R.string.option_limit), listOf(stringResource(R.string.option_limit_none) to 0L, "8MB" to 8_000_000L, "10MB" to 10_000_000L, "25MB" to 25_000_000L), options.targetBytes, enabled,
        ) { bytes -> model.update { it.copy(targetBytes = bytes) } }

        if (options.target == Format.MP4 && all.any { it.kind != Format.MP4 }) {
            PillRow(stringResource(R.string.option_bg), listOf(stringResource(R.string.option_bg_white) to 0xFFFFFF, stringResource(R.string.option_bg_black) to 0x000000), options.background, enabled) { color ->
                model.update { it.copy(background = color) }
            }
        }

        if (options.target == Format.MP4 && all.any { it.hasAudio }) {
            val possible = options.speed == 1f
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Look.SpaceXs)) {
                    Caption(stringResource(R.string.option_audio))
                    if (!possible) Text(stringResource(R.string.option_audio_speed_hint), color = Look.Faint, fontSize = Look.TypeCaption)
                }
                Switch(
                    checked = options.keepAudio && possible,
                    onCheckedChange = { keep -> model.update { it.copy(keepAudio = keep) } },
                    enabled = enabled && possible,
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = Look.Violet, checkedThumbColor = Color.White,
                        uncheckedTrackColor = Color.White.copy(alpha = 0.1f), uncheckedThumbColor = Look.Dim, uncheckedBorderColor = Color.Transparent,
                    ),
                )
            }
        }
    }
}

/** A message that floats above the bottom bar and leaves by itself. */
@Composable
private fun Notice(model: MainViewModel, modifier: Modifier) {
    val text = model.message
    LaunchedEffect(text) {
        if (text != null) {
            // Long advice stays up long enough to read.
            delay(max(3500L, text.length * 90L))
            if (model.message == text) model.dismissNotice()
        }
    }
    AnimatedVisibility(
        text != null,
        enter = fadeIn() + slideInVertically { it / 2 },
        exit = fadeOut() + slideOutVertically { it / 2 },
        modifier = modifier,
    ) {
        var last by remember { mutableStateOf("") }
        if (text != null) last = text
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(Look.RadiusControl)).background(Look.Ink)
                .pressable(onClickLabel = stringResource(R.string.cd_dismiss_notice), onClick = model::dismissNotice).padding(horizontal = Look.SpaceLg, vertical = Look.SpaceMd),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Look.SpaceMd),
        ) {
            Text(last, color = Look.Base, fontSize = Look.TypeBody, lineHeight = 20.sp, fontWeight = FontWeight.Normal, modifier = Modifier.weight(1f))
            if (model.canUndoClear) {
                Box(
                    Modifier.height(48.dp).clip(CircleShape).background(Look.Base.copy(alpha = 0.12f))
                        .pressable(onClickLabel = stringResource(R.string.cd_undo_clear), onClick = model::undoClear)
                        .padding(horizontal = Look.SpaceLg),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(stringResource(R.string.action_undo), color = Look.Base, fontSize = Look.TypeBody, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

/** The floating bar: one glowing button that turns into the progress display while converting. */
@Composable
private fun ActionBar(model: MainViewModel, busy: Busy?) {
    val haptics = LocalHapticFeedback.current
    Box(
        Modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Look.Base.copy(alpha = 0.92f), Look.Base)))
            .navigationBarsPadding().padding(start = 18.dp, end = 18.dp, top = 26.dp, bottom = 14.dp),
    ) {
        AnimatedContent(busy != null, transitionSpec = { fadeIn(tween(Look.MotionEnter)) togetherWith fadeOut(tween(Look.MotionPress)) }, label = "action") { working ->
            if (!working || busy == null) {
                val count = model.batch?.size
                val ctaLabel = if (count != null) {
                    stringResource(R.string.cta_convert_batch, count, model.options.target.label)
                } else {
                    stringResource(R.string.cta_convert_single, model.options.target.label)
                }
                Box(
                    Modifier.fillMaxWidth().height(60.dp)
                        .clip(CircleShape).background(Look.Accent)
                        .pressable(onClickLabel = ctaLabel) {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            if (model.batch != null) model.convertAll() else model.convert()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        ctaLabel,
                        color = Look.Base, fontSize = Look.TypeCta, fontWeight = FontWeight.Bold,
                    )
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Look.SpaceMd)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Look.SpaceSm)) {
                        val known = busy.progress
                        val fraction by animateFloatAsState(known ?: 1f, tween(Look.MotionEnter, easing = LinearEasing), label = "progress")
                        val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
                            0.3f, 0.75f, infiniteRepeatable(tween(Look.MotionCrossfade), RepeatMode.Reverse), label = "pulseAlpha",
                        )
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(busy.label, color = Look.Ink, fontSize = Look.TypeBody, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            if (known != null) {
                                Text("${(known * 100).toInt()}%", color = Look.Dim, fontSize = Look.TypeBody, fontWeight = FontWeight.Bold)
                            }
                        }
                        Box(Modifier.fillMaxWidth().height(Look.SpaceMd).clip(CircleShape).background(Color.White.copy(alpha = 0.1f))) {
                            Box(
                                Modifier.align(Alignment.CenterStart).fillMaxHeight().fillMaxWidth(fraction.coerceIn(0.02f, 1f))
                                    .background(Look.Accent, alpha = if (known == null) pulse else 1f),
                            )
                        }
                    }
                    if (busy.cancellable) {
                        Box(Modifier.size(60.dp).glass(Look.RadiusPill, strong = true).pressable(onClickLabel = stringResource(R.string.cd_cancel_work), onClick = model::cancel), contentAlignment = Alignment.Center) {
                            Text(stringResource(R.string.action_cancel), color = Look.Ink, fontSize = Look.TypeBody, fontWeight = FontWeight.Normal)
                        }
                    }
                }
            }
        }
    }
}

/** A pair of buttons that add more files to what is open. */
@Composable
private fun AddFiles(title: String, enabled: Boolean, addFromGallery: () -> Unit, addFromFiles: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().glass(Look.RadiusControl).padding(start = Look.SpaceLg, end = Look.SpaceMd, top = Look.SpaceMd, bottom = Look.SpaceMd),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("＋  $title", color = Look.Ink, fontSize = Look.TypeBody, fontWeight = FontWeight.Normal, modifier = Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(Look.SpaceSm)) {
            for ((label, action) in listOf(stringResource(R.string.action_gallery) to addFromGallery, stringResource(R.string.action_files) to addFromFiles)) {
                Box(Modifier.glass(Look.RadiusControl, strong = true).pressable(enabled = enabled, onClickLabel = stringResource(R.string.cd_add_from, label), onClick = action).padding(horizontal = Look.SpaceMd, vertical = Look.SpaceSm)) {
                    Text(label, color = Look.Ink, fontSize = Look.TypeBody)
                }
            }
        }
    }
}

/** Several files converted with the same settings: the selected one on top, the list below. */
@Composable
private fun BatchEditor(model: MainViewModel, batch: List<BatchItem>, addFromGallery: () -> Unit, addFromFiles: () -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val enabled = model.busy == null
    val selected = batch.firstOrNull { it.id == model.selectedId } ?: batch.first()
    val info = selected.info
    val done = (selected.state as? ItemState.Done)?.result
    val glow = info.ambient.firstOrNull()?.let { Color(it) } ?: Look.Violet

    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(2.dp))
        val shown = if (done != null) {
            PreviewItem(Uri.fromFile(done.file), done.format == Format.MP4, done.width, done.height)
        } else {
            PreviewItem(info.uri, info.kind == Format.MP4, info.width, info.height)
        }
        Box(
            Modifier.fillMaxWidth().height(260.dp)
                .shadow(36.dp, RoundedCornerShape(34.dp), ambientColor = glow, spotColor = glow)
                .clip(RoundedCornerShape(34.dp)).background(Color.Black)
                .border(BorderStroke(1.dp, Look.Edge), RoundedCornerShape(34.dp)),
        ) {
            MediaPreview(shown, Modifier.fillMaxSize())
        }
        InfoStrip(
            if (done != null) {
                listOf(
                    stringResource(R.string.fact_format) to done.format.label,
                    stringResource(R.string.fact_size) to "${done.width}×${done.height}",
                    stringResource(R.string.fact_duration) to secondsLabel(done.durationUs),
                    stringResource(R.string.fact_bytes) to bytesLabel(done.bytes),
                )
            } else {
                listOf(
                    stringResource(R.string.fact_format) to if (info.kind == Format.MP4) stringResource(R.string.kind_video) else info.kind.label,
                    stringResource(R.string.fact_size) to "${info.width}×${info.height}",
                    stringResource(R.string.fact_duration) to if (info.durationUs > 0) secondsLabel(info.durationUs) else "–",
                    stringResource(R.string.fact_bytes) to if (info.sizeBytes > 0) bytesLabel(info.sizeBytes) else "–",
                )
            },
        )

        val finished = batch.mapNotNull { it.state as? ItemState.Done }
        AnimatedVisibility(finished.isNotEmpty() && enabled, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(Look.RadiusCard))
                    .background(Brush.linearGradient(listOf(Look.Violet.copy(alpha = 0.28f), Look.Pink.copy(alpha = 0.16f))))
                    .border(BorderStroke(1.dp, Look.Edge), RoundedCornerShape(Look.RadiusCard)).padding(Look.SpaceLg),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Look.SpaceXs)) {
                    Text(stringResource(R.string.batch_done_summary, finished.size, batch.size), color = Look.Ink, fontSize = Look.TypeEmptyTitle, fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.batch_total_bytes, bytesLabel(finished.sumOf { it.result.bytes })), color = Look.Dim, fontSize = Look.TypeBody)
                    val folders = finished.mapNotNull { it.savedTo }.distinct()
                    if (folders.isNotEmpty()) Text(stringResource(R.string.result_saved_to, folders.joinToString(", ")), color = Look.Good, fontSize = Look.TypeBody, fontWeight = FontWeight.Normal)
                }
                val shareAllLabel = stringResource(R.string.action_share_all)
                Box(
                    Modifier.clip(CircleShape).background(Look.Ink).pressable(onClickLabel = shareAllLabel) { model.shareAllIntent()?.let(context::startActivity) }
                        .padding(horizontal = Look.SpaceXl, vertical = Look.SpaceMd),
                ) {
                    Text(shareAllLabel, color = Look.Base, fontSize = Look.TypeBody, fontWeight = FontWeight.Bold)
                }
            }
        }

        Column(Modifier.fillMaxWidth().glass(Look.RadiusCard).padding(vertical = Look.SpaceSm)) {
            Row(Modifier.padding(start = Look.SpaceLg, end = Look.SpaceLg, top = Look.SpaceSm, bottom = Look.SpaceXs), verticalAlignment = Alignment.CenterVertically) {
                Caption(stringResource(R.string.batch_files_count, batch.size), Modifier.weight(1f))
                if (enabled) {
                    Text(
                        stringResource(R.string.action_clear_all), color = Look.Dim, fontSize = Look.TypeBody,
                        modifier = Modifier.clip(CircleShape).pressable(onClickLabel = stringResource(R.string.cd_clear_all), onClick = model::reset).padding(Look.SpaceSm),
                    )
                }
            }
            if (batch.size >= 10) {
                Text(
                    stringResource(R.string.batch_large_warn),
                    color = Look.Warn, fontSize = Look.TypeCaption,
                    modifier = Modifier.padding(horizontal = Look.SpaceLg, vertical = Look.SpaceXs),
                )
            }
            batch.forEachIndexed { index, item ->
                if (index > 0) Box(Modifier.padding(horizontal = Look.SpaceLg).fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.06f)))
                BatchRow(index, item, item.id == selected.id, enabled, onSelect = { model.selectedId = item.id }, onRemove = { model.remove(item.id) })
            }
        }

        AddFiles(stringResource(R.string.add_files_batch), enabled, addFromGallery, addFromFiles)

        Options(model, batch.first().info, enabled, batch.map { it.info })
        Spacer(Modifier.height(128.dp))
    }
}

@Composable
private fun BatchRow(index: Int, item: BatchItem, selected: Boolean, enabled: Boolean, onSelect: () -> Unit, onRemove: () -> Unit) {
    val info = item.info
    val state = item.state
    val itemName = info.displayName.ifEmpty { stringResource(R.string.batch_file_fallback, index + 1) }
    Column(
        Modifier.fillMaxWidth().background(if (selected) Color.White.copy(alpha = 0.06f) else Color.Transparent)
            .pressable(onClickLabel = stringResource(R.string.cd_preview_item, itemName), onClick = onSelect).padding(start = Look.SpaceLg, end = Look.SpaceMd, top = Look.SpaceMd, bottom = Look.SpaceMd),
        verticalArrangement = Arrangement.spacedBy(Look.SpaceSm),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(30.dp).clip(CircleShape).background(if (selected) Look.Ink else Color.White.copy(alpha = 0.08f)),
                contentAlignment = Alignment.Center,
            ) {
                Text("${index + 1}", color = if (selected) Look.Base else Look.Ink, fontSize = Look.TypeBody, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(Look.SpaceMd))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Look.SpaceXs)) {
                Text(itemName, color = Look.Ink, fontSize = Look.TypeBody, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val kind = if (info.kind == Format.MP4) stringResource(R.string.kind_video) else info.kind.label
                Text(
                    listOfNotNull(kind, "${info.width}×${info.height}", if (info.sizeBytes > 0) bytesLabel(info.sizeBytes) else null).joinToString(" · "),
                    color = Look.Dim, fontSize = Look.TypeCaption, maxLines = 1,
                )
            }
            Spacer(Modifier.width(Look.SpaceSm))
            when (state) {
                ItemState.Waiting -> Text(stringResource(R.string.batch_waiting), color = Look.Faint, fontSize = Look.TypeBody)
                is ItemState.Running -> Text("${(state.progress * 100).toInt()}%", color = Look.Pink, fontSize = Look.TypeBody, fontWeight = FontWeight.Bold)
                is ItemState.Done -> Text(
                    (if (state.savedTo != null) "✓ " else stringResource(R.string.batch_unsaved_prefix)) + bytesLabel(state.result.bytes),
                    color = if (state.savedTo != null) Look.Good else Look.Warn, fontSize = Look.TypeBody, fontWeight = FontWeight.SemiBold,
                )
                is ItemState.Failed -> Text(stringResource(R.string.batch_failed), color = Look.Warn, fontSize = Look.TypeBody, fontWeight = FontWeight.SemiBold)
            }
            if (enabled) {
                Box(
                    Modifier.size(48.dp).pressable(
                        contentDescription = stringResource(R.string.cd_remove_named_item, itemName),
                        onClickLabel = stringResource(R.string.cd_remove_item),
                        onClick = onRemove,
                    ),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(36.dp).clip(CircleShape), contentAlignment = Alignment.Center) {
                        Text("✕", color = Look.Faint, fontSize = Look.TypeBody)
                    }
                }
            } else {
                Spacer(Modifier.width(Look.SpaceMd))
            }
        }
        if (state is ItemState.Running) {
            Box(Modifier.padding(start = Look.Space2xl, end = Look.SpaceMd).fillMaxWidth().height(3.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(state.progress.coerceIn(0.02f, 1f)).background(Look.Accent))
            }
        }
        if (state is ItemState.Failed) {
            Text(state.message, color = Look.Warn, fontSize = Look.TypeCaption, modifier = Modifier.padding(start = Look.Space2xl, end = Look.SpaceMd))
        }
    }
}

private fun bytesLabel(bytes: Long): String = when {
    bytes >= 1_000_000 -> String.format(Locale.US, "%.1fMB", bytes / 1e6)
    else -> String.format(Locale.US, "%.0fKB", max(1.0, bytes / 1e3))
}

@Composable
private fun secondsLabel(us: Long): String = stringResource(R.string.fmt_seconds, us / 1e6)

private fun tenths(seconds: Float): String = String.format(Locale.US, "%.1f", seconds)
