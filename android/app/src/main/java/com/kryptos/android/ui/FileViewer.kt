package com.kryptos.android.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.provider.DocumentsContract
import android.text.format.DateUtils
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kryptos.android.KryptosApp
import com.kryptos.android.R
import com.kryptos.android.files.FileJobs
import com.kryptos.android.files.FileKind
import com.kryptos.android.files.FilePreviews
import com.kryptos.android.files.FileVault
import com.kryptos.android.files.VaultMediaSource
import com.kryptos.android.security.AppLock
import com.kryptos.android.signal.SignalService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val IMAGE_SIDE = 4096
private const val MAX_ZOOM = 6f
private const val TAP_ZOOM = 2.5f
private const val TICK_MS = 250L
private const val SAVED_MARK_MS = 2_000L

@Composable
internal fun FileViewerDialog(opened: SignalService.OpenedFile, onClose: () -> Unit) {
    val shielded by AppLock.shielded.collectAsState()
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        ObscuredTouchGuard()
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        val light = K.bg.luminance() > 0.5f
        SideEffect {
            if (window != null) {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = light
                    isAppearanceLightNavigationBars = light
                }
            }
        }
        Box(Modifier.fillMaxSize().background(K.bg)) {
            FileViewer(opened, ownScreen = true, onClose)
            if (shielded) Box(Modifier.fillMaxSize().background(K.bg))
        }
    }
}

@Composable
internal fun FileViewer(opened: SignalService.OpenedFile, ownScreen: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val file = opened.file
    val present = rememberFilePresent(opened.profileId, file)
    val jobs by FileJobs.active.collectAsState()
    var error by remember { mutableStateOf<Int?>(null) }
    var saved by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(file.mime)) { target ->
        if (target == null) return@rememberLauncherForActivityResult
        error = null
        val app = context.applicationContext
        KryptosApp.scope.launch(Dispatchers.Main) {
            try {
                FileJobs.save(app, opened.profileId, file, target)
                saved = true
                delay(SAVED_MARK_MS)
                saved = false
            } catch (e: CancellationException) {
                discard(app, target)
                throw e
            } catch (e: Exception) {
                discard(app, target)
                error = R.string.save_failed
            }
        }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassIconButton(Icons.Default.Close, stringResource(R.string.cancel), size = 40.dp, tint = K.textPrimary, onClick = onClose)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    file.name,
                    fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = K.textPrimary,
                    maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                    style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
                )
                val who = if (opened.message.mine) stringResource(R.string.screen_you_to, opened.title) else opened.title
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        who,
                        fontSize = 12.sp, color = K.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    FileSizeText(file, K.textSecondary)
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds(), contentAlignment = Alignment.Center) {
            if (present) {
                when (FileKind.of(file)) {
                    FileKind.IMAGE -> ImagePane(opened)
                    FileKind.VIDEO, FileKind.AUDIO -> MediaPane(opened)
                    FileKind.OTHER -> PlainPane(opened)
                }
            } else {
                Text(
                    stringResource(R.string.file_missing),
                    fontSize = 15.sp, color = K.textSecondary, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(28.dp),
                )
            }
        }
        jobs.lastOrNull { it.file == file.id && it.profile == opened.profileId }?.let {
            FileJobCard(it, Modifier.align(Alignment.CenterHorizontally).padding(horizontal = 16.dp))
        }
        error?.let { Banner(stringResource(it), BannerKind.Error, Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) }
        if (present) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
            ) {
                GlassIconButton(Icons.AutoMirrored.Filled.OpenInNew, stringResource(R.string.open), size = 52.dp) {
                    error = null
                    runCatching { FileIntents.view(context, opened.profileId, file) }
                    if (ownScreen) AppLock.onOwnScreen()
                }
                GlassIconButton(
                    if (saved) Icons.Default.Check else Icons.Default.Download, stringResource(R.string.save),
                    size = 52.dp, tint = if (saved) K.success else K.accent,
                ) {
                    val launched = runCatching { save.launch(file.name) }.isSuccess
                    if (launched && ownScreen) AppLock.onOwnScreen()
                    if (!launched) error = R.string.save_failed
                }
                if (opened.message.mine) {
                    GlassIconButton(Icons.Default.Share, stringResource(R.string.share), size = 52.dp, enabled = !sharing) {
                        sharing = true
                        error = null
                        scope.launch {
                            try {
                                FileJobs.renew(opened.profileId, opened.chat, file)
                                FileIntents.share(context, listOf(opened))
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = withContext(Dispatchers.IO) { fileError(e, sending = true) }
                            } finally {
                                sharing = false
                            }
                        }
                    }
                }
            }
        }
    }
}

private suspend fun discard(context: Context, target: Uri) {
    withContext(NonCancellable + Dispatchers.IO) {
        runCatching { DocumentsContract.deleteDocument(context.contentResolver, target) }
    }
}

@Composable
private fun PlainPane(opened: SignalService.OpenedFile) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(28.dp)) {
        Icon(fileIcon(opened.file), null, Modifier.size(72.dp), tint = K.accent)
        Spacer(Modifier.height(16.dp))
        Text(
            opened.file.name,
            fontSize = 17.sp, fontWeight = FontWeight.Medium, color = K.textPrimary, textAlign = TextAlign.Center,
            style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
        )
    }
}

private sealed class Loaded {
    object Waiting : Loaded()
    object Failed : Loaded()
    class Ready(val bitmap: Bitmap) : Loaded()
}

@Composable
private fun ImagePane(opened: SignalService.OpenedFile) {
    var state by remember(opened.file.id) { mutableStateOf<Loaded>(Loaded.Waiting) }
    LaunchedEffect(opened.file.id) {
        val bitmap = FilePreviews.image(opened.profileId, opened.file, IMAGE_SIDE, opened = true)
        state = if (bitmap != null) Loaded.Ready(bitmap) else Loaded.Failed
    }
    when (val current = state) {
        Loaded.Waiting -> CircularProgressIndicator(Modifier.size(28.dp), color = K.accent, strokeWidth = 2.dp)
        Loaded.Failed -> PlainPane(opened)
        is Loaded.Ready -> ZoomableImage(current.bitmap, opened.file.name)
    }
}

@Composable
private fun ZoomableImage(bitmap: Bitmap, label: String) {
    var zoom by remember(bitmap) { mutableFloatStateOf(1f) }
    var shift by remember(bitmap) { mutableStateOf(Offset.Zero) }
    var area by remember { mutableStateOf(IntSize.Zero) }

    fun bounded(next: Offset, scale: Float): Offset {
        val x = area.width * (scale - 1f) / 2f
        val y = area.height * (scale - 1f) / 2f
        return Offset(next.x.coerceIn(-x, x), next.y.coerceIn(-y, y))
    }

    Image(
        remember(bitmap) { bitmap.asImageBitmap() },
        label,
        Modifier
            .fillMaxSize()
            .onSizeChanged { area = it }
            .pointerInput(bitmap) {
                detectTapGestures(onDoubleTap = { at ->
                    if (zoom > 1f) {
                        zoom = 1f
                        shift = Offset.Zero
                    } else {
                        val center = Offset(area.width / 2f, area.height / 2f)
                        zoom = TAP_ZOOM
                        shift = bounded((center - at) * (TAP_ZOOM - 1f), TAP_ZOOM)
                    }
                })
            }
            .pointerInput(bitmap) {
                detectTransformGestures { centroid, pan, factor, _ ->
                    val next = (zoom * factor).coerceIn(1f, MAX_ZOOM)
                    val center = Offset(area.width / 2f, area.height / 2f)
                    val anchor = centroid - center - shift
                    shift = bounded(shift + pan + anchor * (1f - next / zoom), next)
                    zoom = next
                }
            }
            .graphicsLayer {
                scaleX = zoom
                scaleY = zoom
                translationX = shift.x
                translationY = shift.y
            },
        contentScale = ContentScale.Fit,
    )
}

@Stable
private class Playback(private val audio: AudioManager) {
    private val player = MediaPlayer()
    var ready by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var playing by mutableStateOf(false)
        private set
    var position by mutableIntStateOf(0)
        private set
    var duration by mutableIntStateOf(0)
        private set
    var video by mutableStateOf<IntSize?>(null)
        private set
    private var surface: Surface? = null
    private var released = false

    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(ATTRIBUTES)
        .setOnAudioFocusChangeListener { change -> if (change < 0) pause() }
        .build()

    fun prepare(source: VaultMediaSource) {
        if (released) {
            source.close()
            return
        }
        player.setAudioAttributes(ATTRIBUTES)
        player.setOnPreparedListener {
            duration = it.duration.coerceAtLeast(0)
            ready = true
            seek(0)
        }
        player.setOnVideoSizeChangedListener { _, width, height ->
            video = if (width > 0 && height > 0) IntSize(width, height) else null
        }
        player.setOnCompletionListener {
            stopped()
            position = duration
        }
        player.setOnErrorListener { _, _, _ ->
            failed = true
            stopped()
            true
        }
        try {
            player.setDataSource(source)
            player.prepareAsync()
        } catch (e: Exception) {
            failed = true
        }
    }

    fun show(next: Surface?) {
        surface?.takeIf { it !== next }?.release()
        surface = next
        if (released) return
        runCatching { player.setSurface(next) }
        if (next != null && !playing) seek(position)
    }

    fun toggle() = if (playing) pause() else play()

    private fun play() {
        if (!ready || failed) return
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        if (position >= duration) seek(0)
        player.start()
        playing = true
    }

    fun pause() {
        if (released || !playing) return
        runCatching { player.pause() }
        stopped()
    }

    private fun stopped() {
        playing = false
        audio.abandonAudioFocusRequest(focus)
    }

    fun seek(target: Int) {
        if (!ready || released) return
        position = target.coerceIn(0, duration)
        player.seekTo(position.toLong(), MediaPlayer.SEEK_CLOSEST)
    }

    fun tick() {
        if (playing && !released) position = player.currentPosition.coerceIn(0, duration)
    }

    fun release() {
        released = true
        stopped()
        ready = false
        runCatching { player.release() }
        surface?.release()
        surface = null
    }

    private companion object {
        val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
            .build()
    }
}

@Composable
private fun MediaPane(opened: SignalService.OpenedFile) {
    val context = LocalContext.current
    val view = LocalView.current
    val owner = LocalLifecycleOwner.current
    val file = opened.file
    val playback = remember(file.id) { Playback(context.getSystemService(AudioManager::class.java)) }
    var failed by remember(file.id) { mutableStateOf(false) }

    LaunchedEffect(playback) {
        val source = file.pointer()?.let { pointer -> runCatching { VaultMediaSource(FileVault.open(opened.profileId, pointer)) }.getOrNull() }
        if (source == null) failed = true else playback.prepare(source)
    }
    DisposableEffect(playback, owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) playback.pause() }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            playback.release()
            view.keepScreenOn = false
        }
    }
    LaunchedEffect(playback.playing) {
        view.keepScreenOn = playback.playing
        while (playback.playing) {
            playback.tick()
            delay(TICK_MS)
        }
    }
    if (failed || playback.failed) {
        PlainPane(opened)
        return
    }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (FileKind.of(file) == FileKind.VIDEO) VideoSurface(playback) else PlainPane(opened)
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassIconButton(
                if (playback.playing) Icons.Default.Pause else Icons.Default.PlayArrow, null,
                size = 46.dp, enabled = playback.ready,
            ) { playback.toggle() }
            Spacer(Modifier.width(10.dp))
            Slider(
                value = playback.position.toFloat(),
                onValueChange = { playback.seek(it.toInt()) },
                valueRange = 0f..playback.duration.coerceAtLeast(1).toFloat(),
                enabled = playback.ready,
                colors = SliderDefaults.colors(thumbColor = K.accent, activeTrackColor = K.accent, inactiveTrackColor = K.fieldFill),
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                DateUtils.formatElapsedTime((playback.duration - playback.position).coerceAtLeast(0) / 1000L),
                fontSize = 13.sp, color = K.textSecondary,
            )
        }
    }
}

@Composable
private fun VideoSurface(playback: Playback) {
    val size = playback.video
    AndroidView(
        factory = { context ->
            TextureView(context).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                        playback.show(Surface(texture))
                    }

                    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit

                    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                        playback.show(null)
                        return true
                    }

                    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                }
            }
        },
        modifier = if (size == null) Modifier.size(1.dp) else Modifier.aspectRatio(size.width.toFloat() / size.height),
    )
}
