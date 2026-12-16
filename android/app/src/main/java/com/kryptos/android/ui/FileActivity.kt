package com.kryptos.android.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import com.kryptos.android.KryptosApp
import com.kryptos.android.R
import com.kryptos.android.files.FileJobs
import com.kryptos.android.signal.SignalService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class FileInbox : ViewModel() {
    sealed class State {
        object Working : State()
        class Received(val files: List<SignalService.OpenedFile>, val error: Int?) : State()
        class Choose(val sources: List<Uri>, val error: Int? = null) : State()
        class Sealed(val files: List<SignalService.OpenedFile>) : State()
        object Cancelled : State()
    }

    val state = MutableStateFlow<State>(State.Working)
    private var task: Job? = null
    private var turn = 0

    fun start(context: Context, sources: List<Uri>, viewing: Boolean) {
        if (turn == 0) restart(context, sources, viewing)
    }

    fun restart(context: Context, sources: List<Uri>, viewing: Boolean) {
        val app = context.applicationContext
        launch { mine ->
            val ready = withContext(Dispatchers.IO) { runCatching { SignalService.ensureInitialized() } }
            if (ready.isFailure) {
                mine(State.Received(emptyList(), R.string.storage_unavailable))
                return@launch
            }
            val known = if (viewing) sources else sources.filter { FileJobs.isOurs(app, it) }
            if (known.isEmpty()) {
                mine(State.Choose(sources))
                return@launch
            }
            val files = ArrayList<SignalService.OpenedFile>()
            var error: Int? = null
            for (source in known) {
                try {
                    files += FileJobs.receive(app, source)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = withContext(Dispatchers.IO) { fileError(e, sending = false) }
                }
            }
            mine(State.Received(files, error))
        }
    }

    fun seal(context: Context, sources: List<Uri>, chat: String) {
        if (state.value !is State.Choose) return
        val app = context.applicationContext
        launch { mine ->
            val (files, error) = sealAll(app, sources, SignalService.currentID.value, chat)
            mine(if (files.isEmpty()) State.Choose(sources, error) else State.Sealed(files))
        }
    }

    private fun launch(body: suspend (mine: (State) -> Unit) -> Unit) {
        task?.cancel()
        val current = ++turn
        val mine = { next: State -> if (turn == current) state.value = next }
        state.value = State.Working
        task = KryptosApp.scope.launch(Dispatchers.Main) {
            try {
                body(mine)
            } catch (e: CancellationException) {
                mine(State.Cancelled)
                throw e
            }
        }
    }
}

internal suspend fun sealAll(
    context: Context,
    sources: List<Uri>,
    profile: String,
    contact: String,
): Pair<List<SignalService.OpenedFile>, Int?> {
    val files = ArrayList<SignalService.OpenedFile>()
    var error: Int? = null
    for (source in sources) {
        try {
            files += FileJobs.encrypt(context, source, profile, contact)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = withContext(Dispatchers.IO) { fileError(e, sending = true) }
        }
    }
    return files to error
}

class FileActivity : GuestActivity() {
    private val inbox: FileInbox by viewModels()
    private lateinit var sources: List<Uri>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sources = FileIntents.sources(intent)
        if (sources.isEmpty()) finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val next = FileIntents.sources(intent)
        if (next.isEmpty()) return
        setIntent(intent)
        sources = next
        inbox.restart(this, next, intent.action == Intent.ACTION_VIEW)
    }

    @Composable
    override fun Content() {
        val context = LocalContext.current
        LaunchedEffect(Unit) {
            if (sources.isNotEmpty()) inbox.start(context, sources, intent.action == Intent.ACTION_VIEW)
        }
        val state by inbox.state.collectAsState()
        Box(Modifier.fillMaxSize()) {
            ScreenBackground()
            when (val current = state) {
                FileInbox.State.Working -> Working()
                is FileInbox.State.Received -> Received(current)
                is FileInbox.State.Choose -> Choose(current) { inbox.seal(context, current.sources, it) }
                is FileInbox.State.Sealed -> LaunchedEffect(current) {
                    FileIntents.share(context, current.files)
                    finish()
                }
                FileInbox.State.Cancelled -> LaunchedEffect(Unit) { finish() }
            }
        }
    }

    @Composable
    private fun Working() {
        val jobs by FileJobs.active.collectAsState()
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), contentAlignment = Alignment.Center) {
            jobs.lastOrNull()?.let { FileJobCard(it) }
        }
    }

    @Composable
    private fun Received(state: FileInbox.State.Received) {
        var chosen by remember(state) { mutableStateOf(state.files.singleOrNull().takeIf { state.error == null }) }
        val shown = chosen
        if (shown != null) {
            val alone = state.files.size == 1
            BackHandler { if (alone) finish() else chosen = null }
            FileViewer(shown, ownScreen = false) { if (alone) finish() else chosen = null }
            return
        }
        Page(onClose = { finish() }) {
            state.error?.let { Banner(stringResource(it), BannerKind.Error) }
            state.files.forEach { file -> FileRow(file) { chosen = file } }
        }
    }

    @Composable
    private fun Choose(state: FileInbox.State.Choose, onPick: (String) -> Unit) {
        val contacts by SignalService.contacts.collectAsState()
        val groups by SignalService.groups.collectAsState()
        val pinned by SignalService.pinned.collectAsState()
        val recipients = remember(contacts, groups) { SignalService.recipients() }
        Page(stringResource(R.string.kb_select_contact), onClose = { finish() }) {
            state.error?.let { Banner(stringResource(it), BannerKind.Error) }
            if (recipients.isEmpty()) Banner(stringResource(R.string.kb_no_contacts), BannerKind.Warning)
            val ordered = recipients.partition { it.chat in pinned }.let { it.first + it.second }
            ordered.forEach { recipient ->
                GlassCard(padding = 14.dp, onClick = { onPick(recipient.chat) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (recipient.group) GroupAvatar() else Avatar(recipient.name)
                        Spacer(Modifier.width(14.dp))
                        Text(
                            recipient.name,
                            fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = K.textPrimary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun Page(title: String = "", onClose: () -> Unit, content: @Composable () -> Unit) {
        Column(
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    fontSize = 24.sp, fontWeight = FontWeight.Bold, color = K.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                GlassIconButton(Icons.Default.Close, stringResource(R.string.cancel), onClick = onClose)
            }
            content()
            Spacer(Modifier.height(8.dp))
        }
    }
}
