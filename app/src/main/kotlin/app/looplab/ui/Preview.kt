package app.looplab.ui

import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.widget.ImageView
import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max

/** What to show: a picked file or a finished conversion. */
data class PreviewItem(val uri: Uri, val video: Boolean, val width: Int, val height: Int)

@Composable
fun MediaPreview(
    item: PreviewItem,
    modifier: Modifier = Modifier,
    muted: Boolean = true,
    onAnimatedDetected: (Boolean) -> Unit = {},
) {
    val ratio = item.width.toFloat() / max(1, item.height)
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val fitted = if (ratio > maxWidth / maxHeight) {
            Modifier.fillMaxWidth().aspectRatio(ratio)
        } else {
            Modifier.fillMaxHeight().aspectRatio(ratio)
        }
        if (item.video) {
            LaunchedEffect(item.uri) { onAnimatedDetected(false) }
            VideoPreview(item.uri, muted, fitted)
        } else {
            ImagePreview(item.uri, onAnimatedDetected, fitted)
        }
    }
}

@Composable
private fun ImagePreview(uri: Uri, onAnimatedDetected: (Boolean) -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    var drawable by remember(uri) { mutableStateOf<Drawable?>(null) }
    LaunchedEffect(uri) {
        val decoded = withContext(Dispatchers.IO) {
            runCatching {
                ImageDecoder.decodeDrawable(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                    // Previews never need more than about a thousand pixels a side.
                    val longest = max(info.size.width, info.size.height)
                    if (longest > 1024) decoder.setTargetSampleSize(longest / 1024 + 1)
                }
            }.getOrNull()
        }
        drawable = decoded
        onAnimatedDetected(decoded is AnimatedImageDrawable)
    }
    AndroidView(
        factory = { ImageView(it).apply { scaleType = ImageView.ScaleType.FIT_CENTER } },
        update = { view ->
            if (view.drawable !== drawable) {
                view.setImageDrawable(drawable)
                (drawable as? AnimatedImageDrawable)?.apply {
                    repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                    start()
                }
            }
        },
        modifier = modifier,
    )
}

/** Loops a video on a TextureView, which, unlike VideoView, respects rounded corners. */
private class LoopPlayer(private val context: Context) {
    var uri: Uri? = null
    var surface: Surface? = null
    var muted: Boolean = true
        set(value) {
            field = value
            val vol = if (value) 0f else 1f
            runCatching { player?.setVolume(vol, vol) }
        }
    private var player: MediaPlayer? = null

    fun restart() {
        release()
        val target = surface ?: return
        val source = uri ?: return
        runCatching {
            player = MediaPlayer().apply {
                setDataSource(context, source)
                setSurface(target)
                isLooping = true
                val vol = if (muted) 0f else 1f
                setVolume(vol, vol)
                setOnPreparedListener { it.start() }
                setOnErrorListener { _, _, _ -> true }
                prepareAsync()
            }
        }
    }

    fun release() {
        runCatching { player?.release() }
        player = null
    }
}

@Composable
private fun VideoPreview(uri: Uri, muted: Boolean, modifier: Modifier) {
    AndroidView(
        factory = { context ->
            val loop = LoopPlayer(context)
            loop.muted = muted
            TextureView(context).apply {
                tag = loop
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                        loop.surface = Surface(texture)
                        loop.restart()
                    }

                    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                        loop.release()
                        loop.surface = null
                        return true
                    }

                    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit

                    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                }
            }
        },
        update = { view ->
            val loop = view.tag as LoopPlayer
            if (loop.muted != muted) {
                loop.muted = muted
            }
            if (loop.uri != uri) {
                loop.uri = uri
                loop.restart()
            }
        },
        onRelease = { (it.tag as LoopPlayer).release() },
        modifier = modifier,
    )
}
