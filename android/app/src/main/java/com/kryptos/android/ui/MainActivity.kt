package com.kryptos.android.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import com.kryptos.android.R
import com.kryptos.android.AppLanguage
import com.kryptos.android.KryptosApp
import com.kryptos.android.core.CachePurge
import com.kryptos.android.keyboard.kryptosKeyboardSelected
import com.kryptos.android.pgp.PgpService
import com.kryptos.android.security.AppLock
import com.kryptos.android.security.ClipboardGuard
import com.kryptos.android.core.sha256Hex
import com.kryptos.android.signal.AppSettingsStore
import com.kryptos.android.signal.OwnCipherMarker
import com.kryptos.android.signal.SignalService
import com.kryptos.android.signal.SignalWire
import com.kryptos.android.store.SecureStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.withContext
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.CoroutineScope
import kotlin.math.abs

class MainActivity : FragmentActivity() {

    override fun attachBaseContext(newBase: Context) {
        SecureStore.init(newBase)
        AppSettingsStore.loadUiState()
        super.attachBaseContext(runCatching { AppLanguage.wrap(newBase) }.getOrDefault(newBase))
    }

    private var appliedLanguage: String? = null

    private val boot = mutableStateOf(BootState.Loading)

    private val storageLocked = mutableStateOf(false)

    @Volatile private var booting = false

    private var awaitingWipe = false

    private companion object {
        @Volatile var wipe: Job? = null
    }

    private fun startBoot() {
        wipe?.takeIf { it.isActive }?.let {
            awaitWipe(it)
            return
        }
        if (SignalService.isReady) {
            boot.value = BootState.Ready
            return
        }
        if (booting) return
        booting = true
        boot.value = BootState.Loading
        KryptosApp.scope.launch {
            val ok = runCatching { SignalService.ensureInitialized() }.isSuccess
            val keysLocked = !ok && SecureStore.keysLocked()
            withContext(Dispatchers.Main) {
                booting = false
                if (keysLocked) storageLocked.value = true
                boot.value = when {
                    ok -> BootState.Ready
                    keysLocked -> BootState.Loading
                    else -> BootState.Broken
                }
            }
        }
    }

    private fun wipeEverything() {
        if (wipe?.isActive == true) return
        val job = KryptosApp.scope.launch { runCatching { com.kryptos.android.security.DataWipe.wipe(applicationContext) } }
        wipe = job
        awaitWipe(job)
    }

    private fun awaitWipe(job: Job) {
        boot.value = BootState.Loading
        if (awaitingWipe) return
        awaitingWipe = true
        KryptosApp.scope.launch {
            job.join()
            withContext(Dispatchers.Main) { if (!isDestroyed) recreate() }
        }
    }

    private fun checkStorage() {
        KryptosApp.scope.launch {
            val keysLocked = SecureStore.keysLocked()
            withContext(Dispatchers.Main) {
                storageLocked.value = keysLocked
                if (keysLocked) return@withContext
                AppLock.settleBlindLock(this@MainActivity)
                if (boot.value != BootState.Ready) startBoot()
            }
            if (!keysLocked) runCatching { SecureStore.migrateKeyPolicyIfNeeded() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appliedLanguage = AppSettingsStore.storedLanguage()
        ClipScanMemory.hook()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT,
            ),
            navigationBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT,
            ),
        )
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
        }
        applyShield()
        hardenWindow()
        if (savedInstanceState == null || !AppLock.hasLaunched) AppLock.onLaunch(this)
        if (!AppSettingsStore.settingsAvailable()) storageLocked.value = SecureStore.keysLocked()
        startBoot()
        KryptosApp.scope.launch { runCatching { PgpService.ensureInitialized() } }

        setContent {
            KryptosTheme {
                NoKeyboardLearning {
                    if (storageLocked.value) StorageLockedScreen() else LockGate(activity = this) {
                    when (boot.value) {
                        BootState.Loading -> BootScreen()
                        BootState.Broken -> StorageRecoveryScreen {
                            runCatching { com.kryptos.android.security.DataWipe.wipe(applicationContext) }
                            boot.value = if (SignalService.isReady) BootState.Ready else BootState.Broken
                        }
                        BootState.Ready -> {
                        val ui by AppSettingsStore.ui.collectAsState()
                        val visible = ui.visibleTabs
                        var tabKey by rememberSaveable { mutableStateOf(AppSettingsStore.AppTab.CHATS.key) }
                        var chatOpen by remember { mutableStateOf(false) }
                        var howTo by remember { mutableStateOf<HowToPage?>(null) }
                        var homeSignal by remember { mutableIntStateOf(0) }
                        val shots = remember { ShotPreview() }
                        val tab = AppSettingsStore.AppTab.of(tabKey)
                            ?.takeIf { it in visible }
                            ?: visible.first()
                        if (tab.key != tabKey) tabKey = tab.key
                        Box {
                            ScreenBackground()
                            Scaffold(
                                containerColor = Color.Transparent,
                                bottomBar = {
                                    if (!chatOpen && howTo == null) BottomDock(visible, tab) { entry ->
                                        if (entry == tab) homeSignal++ else tabKey = entry.key
                                    }
                                },
                            ) { padding ->
                                val top = padding.calculateTopPadding()
                                val mod = Modifier
                                    .padding(top = top)
                                    .consumeWindowInsets(PaddingValues(top = top))
                                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                                CompositionLocalProvider(
                                    LocalTabBarInset provides padding.calculateBottomPadding(),
                                    LocalShotPreview provides shots,
                                ) {
                                    BackHandler(enabled = howTo != null) {
                                        howTo = if (howTo == HowToPage.Root) null else HowToPage.Root
                                    }
                                    AnimatedContent(
                                        targetState = howTo,
                                        transitionSpec = {
                                            pageTransition(howToDepth(targetState) > howToDepth(initialState))
                                        },
                                        label = "howToNav",
                                    ) { howToPage ->
                                        when (howToPage) {
                                            HowToPage.Root -> HowToSettings(
                                                mod,
                                                backLabel = stringResource(R.string.tab_chats),
                                                onBack = { howTo = null },
                                                openKeys = { howTo = HowToPage.Keys },
                                                openSetup = { howTo = HowToPage.Setup },
                                            )
                                            HowToPage.Keys -> HowToKeysSettings(mod) { howTo = HowToPage.Root }
                                            HowToPage.Setup -> HowToSetupSettings(mod) { howTo = HowToPage.Root }
                                            null -> AnimatedContent(
                                                targetState = tab,
                                                transitionSpec = {
                                                    fadeIn(tween(130)) togetherWith fadeOut(tween(90))
                                                },
                                                label = "tabContent",
                                            ) { t ->
                                                when (t) {
                                                    AppSettingsStore.AppTab.CHATS ->
                                                        SessionsScreen(
                                                            mod, homeSignal,
                                                            onChatOpenChanged = { chatOpen = it },
                                                            onHowTo = { howTo = HowToPage.Root },
                                                        )
                                                    AppSettingsStore.AppTab.PGP -> PgpScreen(mod)
                                                    AppSettingsStore.AppTab.QUICK -> QuickScreen(mod)
                                                    AppSettingsStore.AppTab.STEGO -> StegoScreen(mod)
                                                    AppSettingsStore.AppTab.SETTINGS ->
                                                        SettingsScreen(
                                                            mod, homeSignal,
                                                            onShieldChanged = { applyShield() },
                                                            onWipe = { wipeEverything() },
                                                        )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            ShotPreviewLayer(shots)
                        }
                        }
                    }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (appliedLanguage != null && appliedLanguage != AppSettingsStore.storedLanguage()) {
            recreate()
            return
        }
        if (boot.value != BootState.Ready) startBoot()
        checkStorage()
        AppLock.onForeground(this)
        ClipboardGuard.flushPending(this)
        KryptosApp.scope.launch { runCatching { SignalService.purgeExpiredMessages() } }
    }

    override fun onPause() {
        super.onPause()
        if (!isChangingConfigurations) AppLock.onBackground(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        if (storageLocked.value) checkStorage()
        ClipboardGuard.flushPending(this)
        if (AppLock.locked.value || !AppSettingsStore.clipboardAutoDecrypt) return
        if (!SignalService.isReady) return
        val clip = clipboardText(this)
        if (clip.isBlank() || !ClipScanMemory.markSeen(clip)) return
        val appContext = applicationContext
        KryptosApp.scope.launch {
            if (!SignalWire.mightHoldMessage(clip)) return@launch
            if (OwnCipherMarker.matches(clip)) return@launch
            if (AppLock.locked.value) return@launch
            try {
                SignalService.open(clip)
                if (AppSettingsStore.clearClipboardOnDecrypt) {
                    ClipboardGuard.clearIfOurs(appContext, clip)
                }
            } catch (_: Exception) {}
        }
    }

}

internal fun Activity.applyShield() {
    if (AppSettingsStore.privacyShield) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    } else {
        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}

internal fun Activity.hardenWindow() {
    window.decorView.filterTouchesWhenObscured = true
    if (android.os.Build.VERSION.SDK_INT >= 31) window.setHideOverlayWindows(true)
    if (android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
    if (android.os.Build.VERSION.SDK_INT >= 29) {
        runCatching {
            @Suppress("DEPRECATION")
            getSystemService(android.view.contentcapture.ContentCaptureManager::class.java)
                ?.setContentCaptureEnabled(false)
        }
    }
    if (android.os.Build.VERSION.SDK_INT >= 30) {
        runCatching {
            window.decorView.importantForContentCapture =
                android.view.View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun NoKeyboardLearning(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val interceptor = remember(context) {
        PlatformTextInputInterceptor { request, nextHandler ->
            val guarded = PlatformTextInputMethodRequest { outAttrs ->
                val connection = request.createInputConnection(outAttrs)
                outAttrs.imeOptions = outAttrs.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                if (isPasswordEditor(outAttrs.inputType) || !kryptosKeyboardSelected(context)) {
                    outAttrs.inputType = withoutSuggestions(outAttrs.inputType)
                }
                connection
            }
            nextHandler.startInputMethod(guarded)
        }
    }
    InterceptPlatformTextInput(interceptor, content)
}

private fun isPasswordEditor(inputType: Int): Boolean {
    val variation = inputType and InputType.TYPE_MASK_VARIATION
    return when (inputType and InputType.TYPE_MASK_CLASS) {
        InputType.TYPE_CLASS_TEXT ->
            variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        else -> false
    }
}

private fun withoutSuggestions(inputType: Int): Int {
    if (inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return inputType
    return (inputType or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) and
        InputType.TYPE_TEXT_FLAG_AUTO_CORRECT.inv()
}

object ClipScanMemory {
    @Volatile private var lastSeen: String? = null
    @Volatile private var hooked = false

    @Synchronized fun hook() {
        if (hooked) return
        hooked = true
        CachePurge.register { lastSeen = null }
    }

    fun markSeen(clip: String): Boolean {
        val key = sha256Hex(clip.toByteArray(Charsets.UTF_8))
        if (key == lastSeen) return false
        lastSeen = key
        return true
    }
}

private data class TabSpec(val outlined: ImageVector, val filled: ImageVector, val label: Int)

fun tabSpecOf(tab: AppSettingsStore.AppTab): Int = when (tab) {
    AppSettingsStore.AppTab.CHATS -> R.string.tab_chats
    AppSettingsStore.AppTab.PGP -> R.string.tab_pgp
    AppSettingsStore.AppTab.QUICK -> R.string.tab_quick
    AppSettingsStore.AppTab.STEGO -> R.string.tab_stego
    AppSettingsStore.AppTab.SETTINGS -> R.string.tab_settings
}

private val tabSpecs: Map<AppSettingsStore.AppTab, TabSpec> by lazy {
    mapOf(
        AppSettingsStore.AppTab.CHATS to
            TabSpec(Icons.AutoMirrored.Outlined.Chat, Icons.AutoMirrored.Filled.Chat, R.string.tab_chats),
        AppSettingsStore.AppTab.PGP to
            TabSpec(Icons.Outlined.Email, Icons.Filled.Email, R.string.tab_pgp),
        AppSettingsStore.AppTab.QUICK to
            TabSpec(Icons.Outlined.Lock, Icons.Filled.Lock, R.string.tab_quick),
        AppSettingsStore.AppTab.STEGO to
            TabSpec(Icons.Outlined.Image, Icons.Filled.Image, R.string.tab_stego),
        AppSettingsStore.AppTab.SETTINGS to
            TabSpec(Icons.Outlined.Settings, Icons.Filled.Settings, R.string.tab_settings),
    )
}

private fun specFor(tab: AppSettingsStore.AppTab): TabSpec = tabSpecs.getValue(tab)

private class TabAnimSpecs(
    val labelSize: FiniteAnimationSpec<IntSize>,
    val labelFade: FiniteAnimationSpec<Float>,
    val tint: FiniteAnimationSpec<Color>,
)

private val dockFadeHeight = 28.dp
private val tabGapMax = 16.dp
private const val TAB_LABEL_MIN_SP = 9f

@Composable
private fun BottomDock(
    visible: List<AppSettingsStore.AppTab>,
    selected: AppSettingsStore.AppTab,
    onSelect: (AppSettingsStore.AppTab) -> Unit,
) {
    val bg = K.bg
    val fade = remember(bg) { Brush.verticalGradient(listOf(bg.copy(alpha = 0f), bg)) }
    Column(Modifier.fillMaxWidth()) {
        Spacer(
            Modifier
                .fillMaxWidth()
                .height(dockFadeHeight)
                .background(fade),
        )
        Box(Modifier.fillMaxWidth().background(bg)) {
            KTabBar(visible, selected, onSelect)
        }
    }
}

@Composable
private fun KTabBar(
    visible: List<AppSettingsStore.AppTab>,
    selected: AppSettingsStore.AppTab,
    onSelect: (AppSettingsStore.AppTab) -> Unit,
) {
    val dock = CircleShape
    val specs = remember {
        TabAnimSpecs(
            labelSize = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 900f),
            labelFade = tween(140),
            tint = tween(150),
        )
    }
    val glassTop = K.glassTop
    val glassBottom = K.glassBottom
    val rimTop = K.glassRimTop
    val rimBottom = K.glassRimBottom
    val glass = remember(glassTop, glassBottom) {
        Brush.verticalGradient(listOf(glassTop, glassBottom))
    }
    val rim = remember(rimTop, rimBottom) {
        Brush.verticalGradient(listOf(rimTop, rimBottom))
    }
    val scope = rememberCoroutineScope()
    val lens = remember(scope) { TabLens(scope) }
    val currentSelected by rememberUpdatedState(selected)
    val currentVisible by rememberUpdatedState(visible)
    val currentOnSelect by rememberUpdatedState(onSelect)
    val accent = K.accent
    val grow = with(LocalDensity.current) { lensGrow.toPx() }
    val tapSelect: (AppSettingsStore.AppTab) -> Unit = remember(lens) {
        { entry ->
            lens.resettle(currentSelected)
            currentOnSelect(entry)
        }
    }

    Box(
        Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        TabStrip(
            Modifier
                .shadow(6.dp, dock, ambientColor = K.glassShadow, spotColor = K.glassShadow)
                .clip(dock)
                .background(glass)
                .border(1.dp, rim, dock)
                .padding(horizontal = 6.dp, vertical = 7.dp)
                .onSizeChanged { lens.extent = it.width.toFloat() }
                .drawBehind {
                    val rect = lens.rect(currentSelected) ?: return@drawBehind
                    val lift = lens.lift.value
                    val shape = rect.inflate(grow * lift)
                    drawRoundRect(
                        color = accent.copy(alpha = LENS_ALPHA + LENS_LIFT_ALPHA * lift.coerceAtLeast(0f)),
                        topLeft = shape.topLeft,
                        size = shape.size,
                        cornerRadius = CornerRadius(shape.height / 2f),
                    )
                }
                .tabDrag(lens, { currentVisible }, { currentSelected }, { currentOnSelect(it) }),
            gapMax = tabGapMax,
            active = visible.indexOf(selected),
        ) {
            visible.forEach { entry ->
                key(entry) {
                    TabItem(
                        entry = entry,
                        active = entry == selected,
                        highlighted = if (lens.phase == LensPhase.Dragging) entry == lens.hover else entry == selected,
                        magnified = lens.phase == LensPhase.Dragging && entry == lens.hover,
                        lensShown = lens.phase != LensPhase.Idle,
                        shape = dock,
                        specs = specs,
                        onPlaced = { bounds -> if (lens.bounds[entry] != bounds) lens.bounds[entry] = bounds },
                        onSelect = tapSelect,
                    )
                }
            }
        }
    }
}

private enum class LensPhase { Idle, Dragging, Settling }

private const val LENS_ALPHA = 0.16f
private const val LENS_LIFT_ALPHA = 0.06f
private const val LENS_MAGNIFY = 1.1f
private val lensGrow = 3.dp
private val lensCatchUp = spring<Float>(dampingRatio = 0.82f, stiffness = 600f)
private val lensMorph = spring<Float>(dampingRatio = 0.85f, stiffness = 800f)
private val lensSettle = spring<Float>(dampingRatio = 0.86f, stiffness = 420f)
private val lensRaise = spring<Float>(dampingRatio = 0.62f, stiffness = 500f)
private val lensLower = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 600f)

private class TabLens(private val scope: CoroutineScope) {
    val bounds = mutableStateMapOf<AppSettingsStore.AppTab, Rect>()
    val lift = Animatable(0f)
    var extent by mutableFloatStateOf(0f)
    var phase by mutableStateOf(LensPhase.Idle)
        private set
    var hover by mutableStateOf<AppSettingsStore.AppTab?>(null)
        private set
    private var fingerX by mutableFloatStateOf(0f)
    private var from by mutableStateOf(Rect.Zero)
    private var catchUp by mutableStateOf(Animatable(1f))
    private var width by mutableStateOf(Animatable(0f))
    private var settle by mutableStateOf(Animatable(1f))

    fun rect(selected: AppSettingsStore.AppTab): Rect? = when (phase) {
        LensPhase.Idle -> null
        LensPhase.Dragging -> {
            val w = width.value
            val target = TabTargets.clampCenter(fingerX, w / 2f, extent)
            val center = from.center.x + (target - from.center.x) * catchUp.value
            Rect(center - w / 2f, from.top, center + w / 2f, from.bottom)
        }
        LensPhase.Settling -> bounds[selected]?.let { lerp(from, it, settle.value) }
    }

    fun begin(x: Float, tabs: List<AppSettingsStore.AppTab>, selected: AppSettingsStore.AppTab): Boolean {
        val start = rect(selected) ?: bounds[selected] ?: return false
        val target = tabAt(x, tabs) ?: return false
        from = start
        fingerX = x
        hover = target
        catchUp = Animatable(0f).also { scope.launch { it.animateTo(1f, lensCatchUp) } }
        width = Animatable(start.width).also { morph(it, target) }
        phase = LensPhase.Dragging
        scope.launch { lift.animateTo(1f, lensRaise) }
        return true
    }

    fun move(x: Float, tabs: List<AppSettingsStore.AppTab>) {
        fingerX = x
        val target = tabAt(x, tabs) ?: return
        if (target == hover) return
        hover = target
        morph(width, target)
    }

    fun release(selected: AppSettingsStore.AppTab): AppSettingsStore.AppTab? {
        val chosen = hover
        startSettle(selected)
        return chosen
    }

    fun resettle(selected: AppSettingsStore.AppTab) {
        if (phase == LensPhase.Settling) startSettle(selected)
    }

    private fun startSettle(selected: AppSettingsStore.AppTab) {
        from = rect(selected) ?: bounds[selected] ?: Rect.Zero
        val run = Animatable(0f)
        settle = run
        phase = LensPhase.Settling
        scope.launch { lift.animateTo(0f, lensLower) }
        scope.launch {
            run.animateTo(1f, lensSettle)
            if (settle === run && phase == LensPhase.Settling) phase = LensPhase.Idle
        }
    }

    private fun morph(anim: Animatable<Float, AnimationVector1D>, target: AppSettingsStore.AppTab) {
        val goal = bounds[target]?.width ?: return
        scope.launch { anim.animateTo(goal, lensMorph) }
    }

    private fun tabAt(x: Float, tabs: List<AppSettingsStore.AppTab>): AppSettingsStore.AppTab? {
        val placed = tabs.filter { it in bounds }
        val index = TabTargets.indexAt(
            x,
            FloatArray(placed.size) { bounds.getValue(placed[it]).left },
            FloatArray(placed.size) { bounds.getValue(placed[it]).right },
        )
        return placed.getOrNull(index)
    }
}

private fun Modifier.tabDrag(
    lens: TabLens,
    tabs: () -> List<AppSettingsStore.AppTab>,
    selected: () -> AppSettingsStore.AppTab,
    onSelect: (AppSettingsStore.AppTab) -> Unit,
): Modifier = pointerInput(lens) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var x = down.position.x
        val moved = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            awaitHorizontalSlop(down.id, down.position.x, viewConfiguration.touchSlop) { x = it }
        }
        if (moved == false || !lens.begin(x, tabs(), selected())) return@awaitEachGesture
        var released = false
        try {
            while (!released) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id }
                val cancelled = change == null || (!change.pressed && change.isConsumed)
                event.changes.forEach { it.consume() }
                if (change == null || !change.pressed) {
                    released = true
                    val chosen = lens.release(selected())
                    if (!cancelled && chosen != null && chosen != selected()) onSelect(chosen)
                } else {
                    lens.move(change.position.x, tabs())
                }
            }
        } finally {
            if (!released) lens.release(selected())
        }
    }
}

private suspend fun AwaitPointerEventScope.awaitHorizontalSlop(
    id: PointerId,
    startX: Float,
    slop: Float,
    onMove: (Float) -> Unit,
): Boolean {
    while (true) {
        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == id }
        if (change == null || !change.pressed || change.isConsumed) return false
        onMove(change.position.x)
        if (abs(change.position.x - startX) > slop) return true
    }
}

@Composable
private fun TabStrip(
    modifier: Modifier,
    gapMax: Dp,
    active: Int,
    content: @Composable () -> Unit,
) {
    Layout(content, modifier) { measurables, constraints ->
        var free = constraints.maxWidth
        val measured = arrayOfNulls<Placeable>(measurables.size)
        for (index in measurables.indices.sortedBy { it == active }) {
            val placeable = measurables[index].measure(constraints.copy(minWidth = 0, maxWidth = free))
            free = (free - placeable.width).coerceAtLeast(0)
            measured[index] = placeable
        }
        val placeables = measured.requireNoNulls()
        val gaps = (placeables.size - 1).coerceAtLeast(0)
        val gap = if (gaps == 0) 0 else (free / gaps).coerceAtMost(gapMax.roundToPx())
        val used = placeables.sumOf { it.width } + gap * gaps
        val width = used.coerceIn(constraints.minWidth, constraints.maxWidth)
        val height = placeables.maxOfOrNull { it.height } ?: constraints.minHeight
        layout(width, height) {
            var x = 0
            placeables.forEach { placeable ->
                placeable.placeRelative(x, (height - placeable.height) / 2)
                x += placeable.width + gap
            }
        }
    }
}

@Composable
private fun TabItem(
    entry: AppSettingsStore.AppTab,
    active: Boolean,
    highlighted: Boolean,
    magnified: Boolean,
    lensShown: Boolean,
    shape: Shape,
    specs: TabAnimSpecs,
    onPlaced: (Rect) -> Unit,
    onSelect: (AppSettingsStore.AppTab) -> Unit,
) {
    val tab = specFor(entry)
    val label = stringResource(tab.label)
    val accent = K.accent
    val tint by animateColorAsState(
        if (highlighted) accent else K.textSecondary,
        specs.tint, label = "tabTint",
    )
    val pillBg by animateColorAsState(
        if (active) accent.copy(alpha = LENS_ALPHA) else Color.Transparent,
        specs.tint, label = "tabPill",
    )
    val iconScale by animateFloatAsState(
        if (magnified) LENS_MAGNIFY else 1f,
        lensRaise, label = "tabMagnify",
    )
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier
            .onPlaced { onPlaced(it.boundsInParent()) }
            .clip(shape)
            .background(if (lensShown) Color.Transparent else pillBg)
            .selectable(
                selected = active,
                interactionSource = interaction,
                indication = null,
                role = Role.Tab,
                onClick = { onSelect(entry) },
            )
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (highlighted) tab.filled else tab.outlined,
            null,
            Modifier
                .size(22.dp)
                .graphicsLayer { scaleX = iconScale; scaleY = iconScale },
            tint = tint,
        )
        AnimatedVisibility(
            visible = active,
            enter = expandHorizontally(specs.labelSize) + fadeIn(specs.labelFade),
            exit = shrinkHorizontally(specs.labelSize) + fadeOut(specs.labelFade),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(6.dp))
                Text(
                    label,
                    fontWeight = FontWeight.SemiBold,
                    color = tint,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    autoSize = shrinkToFit(13.sp, TAB_LABEL_MIN_SP),
                )
            }
        }
    }
}

fun copySensitive(context: Context, text: String, toast: String? = null) {
    ClipboardGuard.copy(context, text, toast)
}

fun copyCipher(context: Context, text: String, toast: String? = null) {
    OwnCipherMarker.mark(text)
    ClipboardGuard.copy(context, text, toast)
}

private enum class BootState { Loading, Ready, Broken }

@Composable
private fun BootScreen() {
    Box(Modifier.fillMaxSize()) {
        ScreenBackground()
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(28.dp), color = K.accent, strokeWidth = 2.dp)
        }
    }
}

fun clipboardText(context: Context): String {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = cm.primaryClip?.takeIf { it.itemCount > 0 } ?: return ""
    if (clip.description?.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) != true &&
        clip.description?.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML) != true
    ) {
        return ""
    }
    return clip.getItemAt(0)?.text?.toString() ?: ""
}

fun shareText(context: Context, text: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
        clipData = ClipData.newPlainText("", text).apply {
            description.extras = android.os.PersistableBundle().apply {
                putBoolean(
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                        ClipDescription.EXTRA_IS_SENSITIVE
                    } else {
                        "android.content.extra.IS_SENSITIVE"
                    },
                    true,
                )
            }
        }
    }
    context.startActivity(Intent.createChooser(intent, null))
}

fun openSystemSettings(context: Context, intent: Intent) {
    val opened = runCatching { context.startActivity(intent) }.isSuccess ||
        runCatching {
            context.startActivity(Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(intent.flags))
        }.isSuccess
    if (opened) AppLock.onOwnScreen()
}

@Composable
internal fun StorageLockedScreen() {
    Box(Modifier.fillMaxSize()) {
        ScreenBackground()
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(Icons.Default.Lock, null, Modifier.size(52.dp), tint = K.accent)
            Spacer(Modifier.height(18.dp))
            Text(
                stringResource(R.string.storage_unavailable),
                fontSize = 16.sp, lineHeight = 22.sp, color = K.textPrimary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun StorageRecoveryScreen(onReset: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        ScreenBackground()
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(Icons.Default.Warning, null, Modifier.size(52.dp), tint = K.danger)
            Spacer(Modifier.height(18.dp))
            Text(
                stringResource(R.string.storage_broken_title),
                fontSize = 20.sp, fontWeight = FontWeight.Bold, color = K.textPrimary,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(26.dp))
            SecondaryButton(
                stringResource(R.string.storage_broken_reset),
                Modifier.fillMaxWidth(),
                danger = true,
                enabled = !busy,
            ) { confirming = !confirming }
            if (confirming) {
                Spacer(Modifier.height(14.dp))
                Banner(stringResource(R.string.wipe_all_warning), BannerKind.Error)
                Spacer(Modifier.height(10.dp))
                SecondaryButton(
                    stringResource(R.string.settings_wipe_all),
                    Modifier.fillMaxWidth(),
                    danger = true,
                    enabled = !busy,
                ) {
                    busy = true
                    scope.launch(Dispatchers.Default + NonCancellable) {
                        onReset()
                        withContext(Dispatchers.Main) {
                            busy = false
                            confirming = false
                        }
                    }
                }
            }
        }
    }
}

private enum class HowToPage { Root, Keys, Setup }

private fun howToDepth(page: HowToPage?): Int = when (page) {
    null -> 0
    HowToPage.Root -> 1
    HowToPage.Keys, HowToPage.Setup -> 2
}
