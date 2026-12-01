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
    val top by animateColorAsState(picked[0], tween(900), label = "top")
    val middle by animateColorAsState(picked[1], tween(900), label = "middle")
    val bottom by animateColorAsState(picked[2], tween(900), label = "bottom")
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
    Row(Modifier.fillMaxWidth().padding(start = 28.dp, end = 20.dp, top = 18.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                "Looplab",
                style = TextStyle(brush = Brush.linearGradient(listOf(Look.Ink, Color(0xFFCFC6FF))), fontSize = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
            )
            Text("GIF · WebP · MP4", color = Look.Dim, fontSize = 13.sp, letterSpacing = 1.2.sp)
        }
        if (hasInput) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HeaderButton("갤러리", enabled, pickFromGallery)
                HeaderButton("파일", enabled, pickFromFiles)
                HeaderButton("붙여넣기", enabled, paste)
            }
        }
    }
}

@Composable
private fun HeaderButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(Modifier.glass(20.dp, strong = true).pressable(enabled = enabled, onClickLabel = "$label 열기", onClick = onClick).padding(horizontal = 16.dp, vertical = 9.dp)) {
        Text(label, color = Look.Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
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
    Column(modifier.padding(horizontal = 22.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Box(
            Modifier.size(148.dp).shadow(48.dp, CircleShape, ambientColor = Look.Violet, spotColor = Look.Pink).glass(74.dp, strong = true),
            contentAlignment = Alignment.Center,
        ) {
            LoopGlyph(fast = loading, modifier = Modifier.size(78.dp))
        }
        Spacer(Modifier.height(34.dp))
        Text(
            if (busy != null) busy.label + (busy.progress?.let { "  ${(it * 100).toInt()}%" } ?: "") else "움짤을 원하는 형식으로",
            color = Look.Ink, fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            "변환은 전부 이 기기 안에서 이루어지고\n파일은 어디에도 전송되지 않습니다",
            textAlign = TextAlign.Center, color = Look.Dim, fontSize = 15.sp, lineHeight = 22.sp,
        )
        Spacer(Modifier.height(38.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PickTile("갤러리", "사진 · 동영상", !loading, pickFromGallery, Modifier.weight(1f)) {
                // Two stacked photos.
                val radius = CornerRadius(size.width * 0.16f)
                drawRoundRect(Look.Pink.copy(alpha = 0.55f), Offset(size.width * 0.28f, 0f), Size(size.width * 0.72f, size.height * 0.72f), radius)
                drawRoundRect(Look.Accent, Offset(0f, size.height * 0.28f), Size(size.width * 0.72f, size.height * 0.72f), radius)
            }
            PickTile("파일", "다운로드한 파일", !loading, pickFromFiles, Modifier.weight(1f)) {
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
        Spacer(Modifier.height(12.dp))
        // A copied link or image: the quickest way in from a browser.
        Box(
            Modifier.fillMaxWidth().glass(30.dp)
                .pressable(
                    enabled = busy == null || busy.cancellable,
                    onClickLabel = if (busy?.cancellable == true) "취소" else "클립보드에서 붙여넣기",
                ) { if (busy == null) paste() else cancel() }
                .padding(vertical = 18.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (busy?.cancellable == true) "취소" else "클립보드에서 붙여넣기",
                color = Look.Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(Modifier.height(44.dp))
    }
}

@Composable
private fun PickTile(title: String, caption: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier, glyph: DrawScope.() -> Unit) {
    Column(
        modifier.glass(30.dp).pressable(enabled = enabled, onClickLabel = "$title 열기", onClick = onClick).padding(vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Canvas(Modifier.size(34.dp).clearAndSetSemantics { }) { glyph() }
        Spacer(Modifier.height(12.dp))
        Text(title, color = Look.Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Text(caption, color = Look.Dim, fontSize = 13.sp)
    }
}

/** The app's mark: a loop arrow around a play triangle, always turning, faster while loading. */
@Composable
private fun LoopGlyph(fast: Boolean, modifier: Modifier = Modifier) {
    val turn by rememberInfiniteTransition(label = "loop").animateFloat(
        0f, 360f, infiniteRepeatable(tween(if (fast) 1100 else 8000, easing = LinearEasing), RepeatMode.Restart), label = "turn",
    )
    Canvas(modifier.semantics { contentDescription = if (fast) "불러오는 중" else "Looplab 로고" }) {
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
    val glow = input.ambient.firstOrNull()?.let { Color(it) } ?: Look.Violet

    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        val showingResult = result != null && !showOriginal
        val shown = if (showingResult) {
            PreviewItem(Uri.fromFile(result!!.file), result.format == Format.MP4, result.width, result.height)
        } else {
            PreviewItem(input.uri, input.kind == Format.MP4, input.width, input.height)
        }
        Spacer(Modifier.height(2.dp))
        Box(
            Modifier.fillMaxWidth().height(320.dp)
                .shadow(36.dp, RoundedCornerShape(34.dp), ambientColor = glow, spotColor = glow)
                .clip(RoundedCornerShape(34.dp)).background(Color.Black)
                .border(BorderStroke(1.dp, Look.Edge), RoundedCornerShape(34.dp)),
        ) {
            MediaPreview(shown, Modifier.fillMaxSize())
        }

        // Facts sit under the picture, never on it.
        if (result != null) {
            Segmented(listOf("결과" to false, "원본" to true), showOriginal, enabled = true, modifier = Modifier.fillMaxWidth(), height = 48.dp) {
                showOriginal = it
            }
        }
        if (showingResult) {
            InfoStrip(
                listOf(
                    "형식" to result!!.format.label,
                    "크기" to "${result.width}×${result.height}",
                    "길이" to if (result.durationUs > 0) secondsLabel(result.durationUs) else "–",
                    "용량" to bytesLabel(result.bytes),
                ),
            )
        } else {
            InfoStrip(
                listOf(
                    "형식" to if (input.kind == Format.MP4) "동영상" else input.kind.label,
                    "크기" to "${input.width}×${input.height}",
                    "길이" to if (input.durationUs > 0) secondsLabel(input.durationUs) else "–",
                    "용량" to if (input.sizeBytes > 0) bytesLabel(input.sizeBytes) else "–",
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

        AddFiles("파일을 더 추가해 한꺼번에 변환", enabled, addFromGallery, addFromFiles)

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
            Modifier.fillMaxWidth().glass(24.dp).padding(horizontal = 18.dp, vertical = 15.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            facts.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    pair.forEach { (label, value) ->
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Caption(label)
                            Text(value, color = Look.Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        }
    } else {
        Row(Modifier.fillMaxWidth().glass(24.dp).padding(vertical = 15.dp), verticalAlignment = Alignment.CenterVertically) {
            facts.forEachIndexed { index, (label, value) ->
                if (index > 0) Box(Modifier.width(1.dp).height(30.dp).background(Color.White.copy(alpha = 0.1f)))
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Caption(label)
                    Text(value, color = Look.Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
private fun FailureCard(detail: String, enabled: Boolean, onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().glass(28.dp, strong = true).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("변환하지 못했어요", color = Look.Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Text(detail, color = Look.Faint, fontSize = 12.sp)
        Box(
            Modifier.fillMaxWidth().height(60.dp).clip(CircleShape).background(Look.Accent)
                .pressable(enabled = enabled, onClickLabel = "변환 다시 시도", onClick = onRetry),
            contentAlignment = Alignment.Center,
        ) {
            Text("다시 시도", color = Look.Base, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun ResultCard(result: ConvertResult, input: MediaInfo, savedTo: String?, enabled: Boolean, onSave: () -> Unit, onShare: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp))
            .background(Brush.linearGradient(listOf(Look.Violet.copy(alpha = 0.28f), Look.Pink.copy(alpha = 0.16f))))
            .border(BorderStroke(1.dp, Look.Edge), RoundedCornerShape(28.dp)).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(bytesLabel(result.bytes), color = Look.Ink, fontSize = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
                    if (input.sizeBytes > 0) {
                        val change = ((result.bytes - input.sizeBytes) * 100.0 / input.sizeBytes).roundToInt()
                        val tint = if (change <= 0) Look.Good else Look.Warn
                        Box(Modifier.clip(CircleShape).background(tint.copy(alpha = 0.18f)).padding(horizontal = 10.dp, vertical = 4.dp)) {
                            Text((if (change <= 0) "−" else "+") + "${abs(change)}%", color = tint, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                val facts = listOfNotNull(
                    "${secondsLabel(result.elapsedMs * 1000)} 걸림",
                    if (result.attempts > 1) "${result.attempts}번 시도" else null,
                    if (result.detail == "Gifski") "Gifski" else null,
                ).joinToString(" · ")
                Text(facts, color = Look.Dim, fontSize = 13.sp)
                Text(
                    if (savedTo != null) "✓ $savedTo 에 저장됨" else "저장되지 않음",
                    color = if (savedTo != null) Look.Good else MaterialTheme.colorScheme.error, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.End) {
                Box(Modifier.clip(CircleShape).background(Look.Ink).pressable(enabled = enabled, onClickLabel = "결과 공유", onClick = onShare).padding(horizontal = 22.dp, vertical = 12.dp)) {
                    Text("공유", color = Look.Base, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
                if (savedTo == null) {
                    Box(Modifier.glass(22.dp, strong = true).pressable(enabled = enabled, onClickLabel = "다시 저장", onClick = onSave).padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Text("다시 저장", color = Look.Ink, fontSize = 14.sp)
                    }
                }
            }
        }
        if (result.overLimit) {
            Text("용량 제한 안으로 줄이지 못했습니다. 구간을 줄이거나 FPS를 낮춰 보세요.", color = Look.Warn, fontSize = 13.sp)
        }
    }
}

@Composable
private fun Options(model: MainViewModel, input: MediaInfo, enabled: Boolean, batch: List<MediaInfo>? = null) {
    val options = model.options
    val all = batch ?: listOf(input)

    GlassCard(Modifier.fillMaxWidth()) {
        Caption("변환할 형식")
        Segmented(Format.entries.map { it.label to it }, options.target, enabled, Modifier.fillMaxWidth(), onSelect = model::setTarget)
        model.autoDecisionNote?.let { note ->
            Text(note, color = Look.Dim, fontSize = 12.sp)
        }
    }

    GlassCard(Modifier.fillMaxWidth().animateContentSize()) {
        if (batch == null) {
            // Each choice shows the picture size it produces; the number picked is the longer side.
            PillRow(
                "크기",
                listOf("원본 ${input.width}×${input.height}" to 0) + listOf(1080, 720, 480, 360, 240)
                    .filter { it < max(input.width, input.height) }
                    .map { side -> Converter.outputSize(input.width, input.height, side, 1f).let { (w, h) -> "$w×$h" } to side },
                options.maxSide, enabled,
            ) { side -> model.update { it.copy(maxSide = side) } }
        } else {
            // Files of different shapes: the number is the longer side, and smaller files stay as they are.
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                PillRow(
                    "크기",
                    listOf("원본" to 0) + listOf(1080, 720, 480, 360, 240).map { "${it}px" to it },
                    options.maxSide, enabled,
                ) { side -> model.update { it.copy(maxSide = side) } }
                Text("가로세로 중 긴 쪽을 이 크기로 줄입니다. 더 작은 파일은 그대로 둡니다", color = Look.Faint, fontSize = 12.sp)
            }
        }

        PillRow(
            "초당 프레임",
            listOf("원본" to 0) + listOf(30, 24, 15, 10).filter { fps -> all.any { fps < it.frameRate + 0.5f } }.map { "$it" to it },
            options.fps, enabled,
        ) { fps -> model.update { it.copy(fps = fps) } }

        // Gifski is offered as a fourth quality level when it was built into the app.
        val qualities = Quality.entries.map { it.label to (it to false) } +
            if (options.target == Format.GIF && model.gifskiAvailable) listOf("최고 (느림)" to (Quality.HIGH to true)) else emptyList()
        PillRow("화질", qualities, options.quality to (options.gifski && options.target == Format.GIF), enabled) { (quality, gifski) ->
            model.update { it.copy(quality = quality, gifski = gifski) }
        }

        PillRow(
            "속도",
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
                Caption("구간", Modifier.weight(1f))
                Text(
                    "${tenths(start)} – ${tenths(end)}초  ·  ${tenths((end - start) / options.speed)}초 분량",
                    color = Look.Pink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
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
            "용량 제한", listOf("없음" to 0L, "8MB" to 8_000_000L, "10MB" to 10_000_000L, "25MB" to 25_000_000L), options.targetBytes, enabled,
        ) { bytes -> model.update { it.copy(targetBytes = bytes) } }

        if (options.target == Format.MP4 && all.any { it.kind != Format.MP4 }) {
            PillRow("투명한 부분의 배경", listOf("흰색" to 0xFFFFFF, "검정" to 0x000000), options.background, enabled) { color ->
                model.update { it.copy(background = color) }
            }
        }

        if (options.target == Format.MP4 && all.any { it.hasAudio }) {
            val possible = options.speed == 1f
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Caption("소리 유지")
                    if (!possible) Text("속도를 바꾸면 소리는 빠집니다", color = Look.Faint, fontSize = 12.sp)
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
            Modifier.fillMaxWidth().shadow(18.dp, RoundedCornerShape(24.dp)).clip(RoundedCornerShape(24.dp)).background(Look.Ink)
                .pressable(onClickLabel = "알림 닫기", onClick = model::dismissNotice).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(last, color = Look.Base, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            if (model.canUndoClear) {
                Box(
                    Modifier.height(48.dp).clip(CircleShape).background(Look.Base.copy(alpha = 0.12f))
                        .pressable(onClickLabel = "지우기 되돌리기", onClick = model::undoClear)
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("되돌리기", color = Look.Base, fontSize = 14.sp, fontWeight = FontWeight.Bold)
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
        AnimatedContent(busy != null, transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) }, label = "action") { working ->
            if (!working || busy == null) {
                val count = model.batch?.size
                val ctaLabel = (if (count != null) "${count}개 " else "") + "${model.options.target.label}로 변환"
                Box(
                    Modifier.fillMaxWidth().height(60.dp)
                        .shadow(28.dp, CircleShape, ambientColor = Look.Pink, spotColor = Look.Violet)
                        .clip(CircleShape).background(Look.Accent)
                        .pressable(onClickLabel = ctaLabel) {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            if (model.batch != null) model.convertAll() else model.convert()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        ctaLabel,
                        color = Look.Base, fontSize = 17.sp, fontWeight = FontWeight.Bold,
                    )
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val known = busy.progress
                        val fraction by animateFloatAsState(known ?: 1f, tween(160, easing = LinearEasing), label = "progress")
                        val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
                            0.3f, 0.75f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "pulseAlpha",
                        )
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(busy.label, color = Look.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            if (known != null) {
                                Text("${(known * 100).toInt()}%", color = Look.Dim, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Box(Modifier.fillMaxWidth().height(12.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.1f))) {
                            Box(
                                Modifier.align(Alignment.CenterStart).fillMaxHeight().fillMaxWidth(fraction.coerceIn(0.02f, 1f))
                                    .background(Look.Accent, alpha = if (known == null) pulse else 1f),
                            )
                        }
                    }
                    if (busy.cancellable) {
                        Box(Modifier.size(60.dp).glass(30.dp, strong = true).pressable(onClickLabel = "작업 취소", onClick = model::cancel), contentAlignment = Alignment.Center) {
                            Text("취소", color = Look.Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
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
        Modifier.fillMaxWidth().glass(24.dp).padding(start = 18.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("＋  $title", color = Look.Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((label, action) in listOf("갤러리" to addFromGallery, "파일" to addFromFiles)) {
                Box(Modifier.glass(18.dp, strong = true).pressable(enabled = enabled, onClickLabel = "$label 에서 추가", onClick = action).padding(horizontal = 13.dp, vertical = 8.dp)) {
                    Text(label, color = Look.Ink, fontSize = 13.sp)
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
                listOf("형식" to done.format.label, "크기" to "${done.width}×${done.height}", "길이" to secondsLabel(done.durationUs), "용량" to bytesLabel(done.bytes))
            } else {
                listOf(
                    "형식" to if (info.kind == Format.MP4) "동영상" else info.kind.label,
                    "크기" to "${info.width}×${info.height}",
                    "길이" to if (info.durationUs > 0) secondsLabel(info.durationUs) else "–",
                    "용량" to if (info.sizeBytes > 0) bytesLabel(info.sizeBytes) else "–",
                )
            },
        )

        val finished = batch.mapNotNull { it.state as? ItemState.Done }
        AnimatedVisibility(finished.isNotEmpty() && enabled, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp))
                    .background(Brush.linearGradient(listOf(Look.Violet.copy(alpha = 0.28f), Look.Pink.copy(alpha = 0.16f))))
                    .border(BorderStroke(1.dp, Look.Edge), RoundedCornerShape(28.dp)).padding(18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${finished.size}/${batch.size}개 완료", color = Look.Ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text("모두 합쳐 ${bytesLabel(finished.sumOf { it.result.bytes })}", color = Look.Dim, fontSize = 13.sp)
                    val folders = finished.mapNotNull { it.savedTo }.distinct()
                    if (folders.isNotEmpty()) Text("✓ ${folders.joinToString(", ")} 에 저장됨", color = Look.Good, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
                Box(
                    Modifier.clip(CircleShape).background(Look.Ink).pressable(onClickLabel = "모두 공유") { model.shareAllIntent()?.let(context::startActivity) }
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                ) {
                    Text("모두 공유", color = Look.Base, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        Column(Modifier.fillMaxWidth().glass(28.dp).padding(vertical = 8.dp)) {
            Row(Modifier.padding(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Caption("파일 ${batch.size}개", Modifier.weight(1f))
                if (enabled) Text("모두 지우기", color = Look.Dim, fontSize = 13.sp, modifier = Modifier.clip(CircleShape).pressable(onClickLabel = "목록 모두 지우기", onClick = model::reset).padding(6.dp))
            }
            batch.forEachIndexed { index, item ->
                if (index > 0) Box(Modifier.padding(horizontal = 18.dp).fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.06f)))
                BatchRow(index, item, item.id == selected.id, enabled, onSelect = { model.selectedId = item.id }, onRemove = { model.remove(item.id) })
            }
        }

        AddFiles("파일 추가", enabled, addFromGallery, addFromFiles)

        Options(model, batch.first().info, enabled, batch.map { it.info })
        Spacer(Modifier.height(128.dp))
    }
}

@Composable
private fun BatchRow(index: Int, item: BatchItem, selected: Boolean, enabled: Boolean, onSelect: () -> Unit, onRemove: () -> Unit) {
    val info = item.info
    val state = item.state
    Column(
        Modifier.fillMaxWidth().background(if (selected) Color.White.copy(alpha = 0.06f) else Color.Transparent)
            .pressable(onClickLabel = "${info.displayName.ifEmpty { "파일 ${index + 1}" }} 미리보기", onClick = onSelect).padding(start = 18.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(30.dp).clip(CircleShape).background(if (selected) Look.Ink else Color.White.copy(alpha = 0.08f)),
                contentAlignment = Alignment.Center,
            ) {
                Text("${index + 1}", color = if (selected) Look.Base else Look.Ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(info.displayName.ifEmpty { "파일 ${index + 1}" }, color = Look.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val kind = if (info.kind == Format.MP4) "동영상" else info.kind.label
                Text(
                    listOfNotNull(kind, "${info.width}×${info.height}", if (info.sizeBytes > 0) bytesLabel(info.sizeBytes) else null).joinToString(" · "),
                    color = Look.Dim, fontSize = 12.sp, maxLines = 1,
                )
            }
            Spacer(Modifier.width(8.dp))
            when (state) {
                ItemState.Waiting -> Text("대기", color = Look.Faint, fontSize = 13.sp)
                is ItemState.Running -> Text("${(state.progress * 100).toInt()}%", color = Look.Pink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                is ItemState.Done -> Text(
                    (if (state.savedTo != null) "✓ " else "저장 안 됨 · ") + bytesLabel(state.result.bytes),
                    color = if (state.savedTo != null) Look.Good else Look.Warn, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                )
                is ItemState.Failed -> Text("실패", color = Look.Warn, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            if (enabled) {
                val itemName = info.displayName.ifEmpty { "파일 ${index + 1}" }
                Box(
                    Modifier.size(48.dp).pressable(contentDescription = "$itemName 삭제", onClickLabel = "항목 삭제", onClick = onRemove),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(36.dp).clip(CircleShape), contentAlignment = Alignment.Center) {
                        Text("✕", color = Look.Faint, fontSize = 14.sp)
                    }
                }
            } else {
                Spacer(Modifier.width(10.dp))
            }
        }
        if (state is ItemState.Running) {
            Box(Modifier.padding(start = 42.dp, end = 10.dp).fillMaxWidth().height(3.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(state.progress.coerceIn(0.02f, 1f)).background(Look.Accent))
            }
        }
        if (state is ItemState.Failed) {
            Text(state.message, color = Look.Warn, fontSize = 12.sp, modifier = Modifier.padding(start = 42.dp, end = 10.dp))
        }
    }
}

private fun bytesLabel(bytes: Long): String = when {
    bytes >= 1_000_000 -> String.format(Locale.US, "%.1fMB", bytes / 1e6)
    else -> String.format(Locale.US, "%.0fKB", max(1.0, bytes / 1e3))
}

private fun secondsLabel(us: Long): String = String.format(Locale.US, "%.1f초", us / 1e6)

private fun tenths(seconds: Float): String = String.format(Locale.US, "%.1f", seconds)
