package app.looplab

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import app.looplab.codec.Cancelled
import app.looplab.codec.ConvertResult
import app.looplab.codec.Converter
import app.looplab.codec.Format
import app.looplab.codec.MediaInfo
import app.looplab.codec.Native
import app.looplab.codec.Options
import app.looplab.codec.StillImage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min

/** What the app is busy with; [progress] is null while there is nothing to measure. */
data class Busy(val label: String, val progress: Float?, val cancellable: Boolean)

/** Where one file of a batch conversion stands. */
sealed interface ItemState {
    data object Waiting : ItemState
    data class Running(val progress: Float) : ItemState
    data class Done(val result: ConvertResult, val savedTo: String?) : ItemState
    data class Failed(val message: String) : ItemState
}

data class BatchItem(val id: Int, val info: MediaInfo, val state: ItemState = ItemState.Waiting)

/** The first web address in a piece of shared or copied text. */
fun firstLink(text: String): String? = Regex("""https?://[^\s<>"']+""").find(text)?.value

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val converter = Converter(app)
    private val main = Handler(Looper.getMainLooper())

    // Single-file work and batch coordination run on one thread; batch items run in parallel on up
    // to 4 pool threads, each with its own independent GL context.
    private val worker = Executors.newSingleThreadExecutor()
    private val cancelRequested = AtomicBoolean(false)
    private val saveLock = Any()

    var input by mutableStateOf<MediaInfo?>(null)
        private set
    var options by mutableStateOf(Options(Format.GIF))
        private set
    var busy by mutableStateOf<Busy?>(null)
        private set
    var result by mutableStateOf<ConvertResult?>(null)
        private set
    var convertError by mutableStateOf<String?>(null)
        private set
    var autoDecisionNote by mutableStateOf<String?>(null)
        private set
    var message by mutableStateOf<String?>(null)
    var canUndoClear by mutableStateOf(false)
        private set

    private data class BatchUndo(val batch: List<BatchItem>?, val input: MediaInfo?, val selectedId: Int, val result: ConvertResult?)
    private var undoSnapshot: BatchUndo? = null

    /** Files picked together for one batch conversion; null when a single file is open. */
    var batch by mutableStateOf<List<BatchItem>?>(null)
        private set

    /** Batch item shown in the preview. */
    var selectedId by mutableStateOf(-1)

    // Every input gets its own private copy, so files opened together do not overwrite each other.
    private var nextSlot = 0

    /** Gallery folder the current result was saved to, or null if saving failed. */
    var savedTo by mutableStateOf<String?>(null)
        private set

    val gifskiAvailable: Boolean = Native.hasGifski()

    private fun str(@StringRes id: Int, vararg args: Any): String =
        getApplication<Application>().getString(id, *args)

    /**
     * Opens a picked or shared file. When it turns out to be a still picture and the sender
     * also gave the page it came from, the animation is looked up on that page instead.
     */
    fun load(uri: Uri, pageLink: String? = null) {
        if (busy != null) return
        busy = Busy(str(R.string.vm_checking_file), null, true)
        result = null
        convertError = null
        clearUndo()
        cancelRequested.set(false)
        val slot = "s${nextSlot++}"
        val fileLabel = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        worker.execute {
            if (cancelRequested.get()) {
                main.post { busy = null }
                return@execute
            }
            converter.clearInputs()
            val outcome = runCatching { converter.probe(uri, slot) }.recoverCatching { error ->
                if (cancelRequested.get()) throw Cancelled()
                if (error !is StillImage || pageLink == null) throw error
                val hint = if (error.width > 0) error.width to error.height else null
                converter.probeLink(pageLink, hint, slot, ::reportFetch, cancelRequested::get)
            }
            if (cancelRequested.get()) {
                main.post { busy = null }
                return@execute
            }
            main.post { opened(outcome, fileLabel) }
        }
    }

    /**
     * Opens several files for one batch conversion, or adds them to what is already open when
     * [append] is set. A single new file with nothing else open is opened on its own.
     */
    fun loadMany(uris: List<Uri>, append: Boolean = false) {
        if (busy != null || uris.isEmpty()) return
        val current = input
        val existing = when {
            !append -> emptyList()
            batch != null -> batch!!.map { it.copy(state = ItemState.Waiting) }
            current != null -> listOf(BatchItem(nextSlot++, current))
            else -> emptyList()
        }
        if (existing.isEmpty() && uris.size == 1) {
            load(uris[0])
            return
        }
        busy = Busy(str(R.string.vm_checking_file), 0f, true)
        cancelRequested.set(false)
        val slots = uris.map { nextSlot++ }
        worker.execute {
            if (!append) converter.clearInputs()
            val added = mutableListOf<BatchItem>()
            val failed = mutableListOf<String>()
            for ((index, uri) in uris.withIndex()) {
                if (cancelRequested.get()) break
                main.post { busy = Busy(str(R.string.vm_checking_file_progress, index + 1, uris.size), index.toFloat() / uris.size, true) }
                runCatching { converter.probe(uri, "s${slots[index]}") }
                    .onSuccess { added += BatchItem(slots[index], it) }
                    .onFailure { failed += it.message ?: str(R.string.vm_cannot_open_short) }
            }
            main.post {
                busy = null
                val all = existing + added
                when {
                    all.isEmpty() -> message = failed.firstOrNull() ?: str(R.string.vm_cannot_open)
                    all.size == 1 -> opened(Result.success(all[0].info))
                    else -> {
                        val wasOpen = input != null
                        batch = all
                        input = all[0].info
                        result = null
                        if (selectedId !in all.map { it.id }) selectedId = all[0].id
                        if (!append || !wasOpen) {
                            val target = if (all[0].info.kind == Format.MP4) Format.GIF else Format.MP4
                            options = defaultsFor(all[0].info, target)
                            autoDecisionNote = autoReason(all[0].info, target)
                        }
                        if (failed.isNotEmpty()) message = str(R.string.vm_skipped_unopenable, failed.size, failed.first())
                    }
                }
            }
        }
    }

    /** Takes one file out of the batch; with one left, it is shown as a single file. */
    fun remove(id: Int) {
        val items = batch ?: return
        if (busy != null) return
        undoSnapshot = BatchUndo(items, input, selectedId, result)
        val left = items.filter { it.id != id }
        when (left.size) {
            0 -> {
                batch = null
                input = null
                result = null
            }
            1 -> {
                batch = null
                input = left[0].info
                result = null
            }
            else -> {
                batch = left
                input = left[0].info
                if (selectedId == id) selectedId = left[0].id
            }
        }
        canUndoClear = true
        message = str(R.string.vm_removed_item)
    }

    /** Closes everything that is open. */
    fun reset() {
        if (busy != null) return
        val hadBatch = batch != null
        if (hadBatch) {
            undoSnapshot = BatchUndo(batch, input, selectedId, result)
            canUndoClear = true
            message = str(R.string.vm_cleared_all)
        }
        batch = null
        input = null
        result = null
        convertError = null
        autoDecisionNote = null
    }

    fun undoClear() {
        val snap = undoSnapshot ?: return
        batch = snap.batch
        input = snap.input
        selectedId = snap.selectedId
        result = snap.result
        clearUndo()
        message = null
    }

    fun dismissNotice() {
        message = null
        clearUndo()
    }

    private fun clearUndo() {
        undoSnapshot = null
        canUndoClear = false
    }

    /** Converts every file of the batch with the same settings in parallel, saving each. */
    fun convertAll() {
        val items = batch ?: return
        if (busy != null) return
        // Trimming is per file, so a batch always takes whole files.
        val chosen = options.copy(startUs = 0, endUs = Long.MAX_VALUE)
        cancelRequested.set(false)
        batch = items.map { it.copy(state = ItemState.Waiting) }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val total = items.size
        busy = Busy(str(R.string.vm_batch_done_only, 0, total), 0f, true)
        worker.execute {
            converter.clearOutputs()
            val done = AtomicInteger(0)
            val failures = AtomicInteger(0)
            val cancelledCount = AtomicInteger(0)
            val completed = AtomicInteger(0)
            val activeCount = AtomicInteger(0)
            val progressLock = Any()
            val fractions = FloatArray(total)
            var lastBusyPostNs = 0L

            fun postBusy(force: Boolean) {
                val now = System.nanoTime()
                val label: String
                val progress: Float
                synchronized(progressLock) {
                    if (!force && now - lastBusyPostNs < 100_000_000L) return
                    lastBusyPostNs = now
                    var sum = 0f
                    for (f in fractions) sum += f
                    val doneNow = completed.get()
                    val runningNow = activeCount.get()
                    label = if (runningNow > 0) {
                        str(R.string.vm_batch_progress, doneNow, total, runningNow)
                    } else {
                        str(R.string.vm_batch_done_only, doneNow, total)
                    }
                    progress = (sum / total).coerceIn(0f, 1f)
                }
                main.post { if (busy != null) busy = Busy(label, progress, true) }
            }

            val poolSize = min(Runtime.getRuntime().availableProcessors(), 4).coerceAtLeast(1)
            val pool = Executors.newFixedThreadPool(poolSize)
            try {
                val futures = items.mapIndexed { index, item ->
                    pool.submit {
                        if (cancelRequested.get()) {
                            cancelledCount.incrementAndGet()
                            return@submit
                        }
                        activeCount.incrementAndGet()
                        try {
                            setState(item.id, ItemState.Running(0f))
                            postBusy(force = true)
                            var lastItemPostNs = 0L
                            val name = "Looplab_${stamp}_" + (index + 1).toString().padStart(2, '0')
                            val outcome = runCatching {
                                converter.convert(item.info, chosen, name, { fraction, _ ->
                                    val clamped = fraction.coerceIn(0f, 1f)
                                    val now = System.nanoTime()
                                    if (now - lastItemPostNs >= 100_000_000L) {
                                        lastItemPostNs = now
                                        setState(item.id, ItemState.Running(clamped))
                                    }
                                    synchronized(progressLock) { fractions[index] = clamped }
                                    postBusy(force = false)
                                }, cancelRequested::get)
                            }
                            val error = outcome.exceptionOrNull()
                            if (error is Cancelled) {
                                setState(item.id, ItemState.Waiting)
                                cancelledCount.incrementAndGet()
                                return@submit
                            }
                            if (error != null) {
                                failures.incrementAndGet()
                                synchronized(progressLock) { fractions[index] = 1f }
                                completed.incrementAndGet()
                                setState(item.id, ItemState.Failed(error.message ?: str(R.string.vm_convert_failed)))
                                return@submit
                            }
                            val converted = outcome.getOrThrow()
                            val saved = runCatching { synchronized(saveLock) { saveToGallery(converted) } }.getOrNull()
                            if (saved == null) failures.incrementAndGet() else done.incrementAndGet()
                            synchronized(progressLock) { fractions[index] = 1f }
                            completed.incrementAndGet()
                            setState(item.id, ItemState.Done(converted, saved))
                        } finally {
                            activeCount.decrementAndGet()
                            postBusy(force = true)
                        }
                    }
                }
                for (future in futures) {
                    runCatching { future.get() }
                }
            } finally {
                pool.shutdown()
            }
            val savedCount = done.get()
            val failedCount = failures.get()
            val abortedCount = cancelledCount.get()
            main.post {
                busy = null
                message = buildString {
                    append(str(R.string.vm_batch_saved_summary, total, savedCount))
                    if (failedCount > 0) append(str(R.string.vm_batch_failed_suffix, failedCount))
                    if (abortedCount > 0) append(str(R.string.vm_batch_cancelled_suffix, abortedCount))
                }
            }
        }
    }

    private fun setState(id: Int, state: ItemState) {
        main.post { batch = batch?.map { if (it.id == id) it.copy(state = state) else it } }
    }

    /** Shares every converted file of the batch at once. */
    fun shareAllIntent(): Intent? {
        val results = batch.orEmpty().mapNotNull { (it.state as? ItemState.Done)?.result }
        if (results.isEmpty()) return null
        val app = getApplication<Application>()
        val uris = ArrayList(results.map { FileProvider.getUriForFile(app, "${app.packageName}.files", it.file) })
        val types = results.map { it.format.mime }.distinct()
        val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = types.singleOrNull() ?: "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            clipData = ClipData.newRawUri(null, uris[0]).also { clip -> uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) } }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, null)
    }

    /** Opens the animation or video behind a link, which may be a file or a web page. */
    fun loadLink(link: String) {
        if (busy != null) return
        busy = Busy(str(R.string.vm_fetching_link), null, true)
        result = null
        cancelRequested.set(false)
        val slot = "s${nextSlot++}"
        worker.execute {
            converter.clearInputs()
            val outcome = runCatching { converter.probeLink(link, null, slot, ::reportFetch, cancelRequested::get) }
            main.post { opened(outcome) }
        }
    }

    /** Opens whatever is on the clipboard: a copied image or a copied link. */
    fun paste() {
        val clipboard = getApplication<Application>().getSystemService(ClipboardManager::class.java)
        val clip = clipboard.primaryClip
        val items = (0 until (clip?.itemCount ?: 0)).map { clip!!.getItemAt(it) }
        // A copied image may carry its address as plain text or inside an HTML fragment.
        val link = items.firstNotNullOfOrNull { item ->
            item.text?.let { firstLink(it.toString()) } ?: item.htmlText?.let(::firstLink)
        }
        val image = items.firstNotNullOfOrNull { it.uri }
        when {
            image != null -> load(image, link)
            link != null -> loadLink(link)
            else -> message = str(R.string.vm_clipboard_empty)
        }
    }

    private fun reportFetch(fraction: Float?) {
        main.post { if (busy != null) busy = Busy(str(R.string.vm_fetching_link), fraction, true) }
    }

    private fun opened(outcome: Result<MediaInfo>, fileLabel: String? = null) {
        busy = null
        outcome.onSuccess {
            batch = null
            input = it
            convertError = null
            val target = if (it.kind == Format.MP4) Format.GIF else Format.MP4
            options = defaultsFor(it, target)
            autoDecisionNote = autoReason(it, target)
        }.onFailure {
            if (it !is Cancelled) {
                val base = it.message ?: str(R.string.vm_cannot_open)
                message = if (fileLabel != null) "$fileLabel: $base" else base
            }
        }
    }

    fun setTarget(target: Format) {
        val info = input ?: return
        convertError = null
        options = defaultsFor(info, target).copy(startUs = options.startUs, endUs = options.endUs)
        autoDecisionNote = if (info.kind == Format.MP4 && target != Format.MP4) {
            str(R.string.vm_auto_reason_target_video, target.label)
        } else {
            null
        }
    }

    fun update(change: (Options) -> Options) {
        val prev = options
        val next = change(prev)
        options = next
        convertError = null
        if (next.maxSide != prev.maxSide || next.fps != prev.fps) autoDecisionNote = null
    }

    private fun autoReason(info: MediaInfo, target: Format): String =
        if (info.kind == Format.MP4 && target != Format.MP4) {
            str(R.string.vm_auto_reason_video, target.label)
        } else {
            str(R.string.vm_auto_reason_other, info.kind.label, target.label)
        }

    /** Video shrinks to GIF-friendly settings by default; everything else keeps its own. */
    private fun defaultsFor(info: MediaInfo, target: Format): Options {
        val fromVideoToAnimation = info.kind == Format.MP4 && target != Format.MP4
        return Options(
            target = target,
            maxSide = if (fromVideoToAnimation) 480 else 0,
            fps = if (fromVideoToAnimation) 15 else 0,
        )
    }

    fun convert() {
        val info = input ?: return
        if (busy != null) return
        val chosen = options
        cancelRequested.set(false)
        convertError = null
        clearUndo()
        busy = Busy(str(R.string.vm_converting), 0f, true)
        val name = "Looplab_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        worker.execute {
            converter.clearOutputs()
            val outcome = runCatching {
                converter.convert(info, chosen, name, { fraction, attempt ->
                    val label = if (attempt > 1) str(R.string.vm_fitting_size, attempt) else str(R.string.vm_converting)
                    main.post { if (busy != null) busy = Busy(label, fraction, true) }
                }, cancelRequested::get)
            }
            // A finished conversion goes straight to the gallery.
            val saved = outcome.mapCatching { saveToGallery(it) }
            main.post {
                busy = null
                outcome.onSuccess {
                    result = it
                    convertError = null
                    savedTo = saved.getOrNull()
                    message = saved.fold({ folder -> str(R.string.vm_saved_folder, folder) }, { e -> str(R.string.vm_save_failed, e.message ?: "") })
                }.onFailure {
                    if (it !is Cancelled) {
                        result = null
                        convertError = it.message ?: str(R.string.vm_unknown_error)
                    }
                }
            }
        }
    }

    fun cancel() = cancelRequested.set(true)

    /** Retries saving after the automatic save failed. */
    fun save() {
        val done = result ?: return
        if (busy != null) return
        busy = Busy(str(R.string.vm_saving), null, false)
        worker.execute {
            val outcome = runCatching { saveToGallery(done) }
            main.post {
                busy = null
                savedTo = outcome.getOrNull()
                message = outcome.fold({ str(R.string.vm_saved_folder, it) }, { str(R.string.vm_save_failed, it.message ?: "") })
            }
        }
    }

    private fun saveToGallery(done: ConvertResult): String {
        val app = getApplication<Application>()
        val video = done.format == Format.MP4
        val folder = (if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/Looplab"
        val collection = if (video) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, done.file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, done.format.mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = app.contentResolver
        val uri = resolver.insert(collection, values) ?: error(str(R.string.vm_save_location_error))
        try {
            resolver.openOutputStream(uri)!!.use { out -> done.file.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return folder
    }

    fun shareIntent(): Intent? {
        val done = result ?: return null
        val app = getApplication<Application>()
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", done.file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = done.format.mime
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, null)
    }

    override fun onCleared() {
        cancelRequested.set(true)
        worker.shutdown()
    }
}
