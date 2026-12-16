package com.kryptos.android.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.kryptos.android.KryptosApp
import com.kryptos.android.R
import com.kryptos.android.files.FileJobs
import com.kryptos.android.signal.SignalService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class FileOutbox : ViewModel() {
    sealed class State {
        object Picking : State()
        object Working : State()
        class Done(val files: List<SignalService.OpenedFile>, val error: Int?) : State()
        object Closed : State()
    }

    val state = MutableStateFlow<State>(State.Picking)
    var asked = false

    fun seal(context: Context, sources: List<Uri>, profile: String, contact: String) {
        if (state.value != State.Picking) return
        if (sources.isEmpty()) {
            state.value = State.Closed
            return
        }
        state.value = State.Working
        val app = context.applicationContext
        KryptosApp.scope.launch(Dispatchers.Main) {
            try {
                val ready = withContext(Dispatchers.IO) { runCatching { SignalService.ensureInitialized() } }
                state.value = if (ready.isFailure) {
                    State.Done(emptyList(), R.string.storage_unavailable)
                } else {
                    sealAll(app, sources, profile, contact).let { (files, error) -> State.Done(files, error) }
                }
            } catch (e: CancellationException) {
                state.value = State.Closed
                throw e
            }
        }
    }
}

class FileSendActivity : GuestActivity() {
    override val overlay: Boolean get() = true

    private val outbox: FileOutbox by viewModels()

    private val gallery = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { picked(it) }
    private val documents = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { picked(it) }

    private var restored = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        restored = savedInstanceState != null && !outbox.asked
        if (restored) outbox.asked = true
    }

    private fun picked(sources: List<Uri>) {
        val profile = intent.getStringExtra(EXTRA_PROFILE)
        val contact = intent.getStringExtra(EXTRA_CONTACT)
        if (profile == null || contact == null || !isLatest(intent.getStringExtra(EXTRA_REQUEST))) {
            finish()
            return
        }
        outbox.seal(this, sources.take(FileIntents.MAX_SOURCES), profile, contact)
    }

    private fun ask() {
        if (outbox.asked) return
        outbox.asked = true
        val opened = runCatching {
            if (intent.getBooleanExtra(EXTRA_GALLERY, false)) {
                gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            } else {
                documents.launch(arrayOf("*/*"))
            }
        }
        if (opened.isFailure) finish()
    }

    @Composable
    override fun Content() {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val state by outbox.state.collectAsState()
        val jobs by FileJobs.active.collectAsState()
        LaunchedEffect(Unit) { lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { ask() } }
        LaunchedEffect(state) { lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { settle(state) } }
        if (state == FileOutbox.State.Working) {
            Box(Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp), contentAlignment = Alignment.BottomCenter) {
                jobs.lastOrNull()?.let { FileJobCard(it) }
            }
        }
    }

    private fun settle(state: FileOutbox.State) {
        when (state) {
            FileOutbox.State.Picking -> if (restored) finish()
            FileOutbox.State.Working -> Unit
            FileOutbox.State.Closed -> finish()
            is FileOutbox.State.Done -> {
                state.error?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
                FileIntents.share(this, state.files, intent.getStringExtra(EXTRA_HOST))
                finish()
            }
        }
    }

    companion object {
        private const val EXTRA_PROFILE = "profile"
        private const val EXTRA_CONTACT = "contact"
        private const val EXTRA_HOST = "host"
        private const val EXTRA_GALLERY = "gallery"
        private const val EXTRA_REQUEST = "request"

        @Volatile private var latest: String? = null

        private fun isLatest(request: String?): Boolean {
            val current = latest
            return request != null && (current == null || current == request)
        }

        fun intent(context: Context, gallery: Boolean, profile: String, contact: String, host: String?): Intent {
            val request = UUID.randomUUID().toString()
            latest = request
            return Intent(context, FileSendActivity::class.java)
                .putExtra(EXTRA_GALLERY, gallery)
                .putExtra(EXTRA_PROFILE, profile)
                .putExtra(EXTRA_CONTACT, contact)
                .putExtra(EXTRA_HOST, host)
                .putExtra(EXTRA_REQUEST, request)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
    }
}
