package com.kryptos.android.screen

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Region
import android.graphics.RegionIterator
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.text.method.LinkMovementMethod
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.kryptos.android.R
import com.kryptos.android.core.StegoChain
import com.kryptos.android.core.TaskQueue
import com.kryptos.android.security.AppLock
import com.kryptos.android.security.ClipboardGuard
import com.kryptos.android.signal.AppSettingsStore
import com.kryptos.android.signal.SignalService
import com.kryptos.android.ui.MessageLinks

class ScreenDecryptService : AccessibilityService() {

    override fun attachBaseContext(newBase: Context) {
        com.kryptos.android.store.SecureStore.init(newBase)
        super.attachBaseContext(
            runCatching { com.kryptos.android.AppLanguage.wrapLtr(newBase) }.getOrDefault(newBase),
        )
    }

    private val handler = Handler(Looper.getMainLooper())
    private val worker = TaskQueue("kryptos-screen")
    private val scan = Runnable { doScan() }
    private val verify = Runnable { doScan() }
    private val readerWatch: Runnable = object : Runnable {
        override fun run() {
            if (reader == null) return
            worker.execute { purgeExpired() }
            handler.postDelayed(this, PURGE_INTERVAL_MS)
        }
    }
    private var verifyDelay = VERIFY_MIN_MS
    private var emptyTicks = 0
    @Volatile private var generation = 0

    private var windowManager: WindowManager? = null
    private var overlay: OverlayView? = null
    private val expandButtons = ArrayList<View>()
    private var expandTargets: List<Int> = emptyList()
    private var reader: View? = null
    private var lastItems: List<OverlayItem> = emptyList()
    private var tracker: PanelTracker? = null
    private var lock: LockOverlay? = null
    private var overlayEvents = false
    private var lockShown = false
    private var jobs = 0
    private var pendingJob = 0
    private var pendingItems: List<OverlayItem> = emptyList()
    private var shownJob = 0
    private var moving = false
    private var idleTimeout = 0L
    private var fastEvents = false

    private val dark: Boolean
        get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    override fun onServiceConnected() {
        super.onServiceConnected()
        worker.execute {
            runCatching { SignalService.ensureInitialized() }
            runCatching { AppLock.isCryptoSessionLocked(this) }
            runCatching { StegoChain.first("warm") }
        }
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        idleTimeout = serviceInfo?.notificationTimeout ?: 0L
        fastEvents = false
        if (tracker == null) tracker = PanelTracker(handler, ::tracked) { settled() }
        overlayNight = dark
        overlayLang = runCatching { AppSettingsStore.storedLanguage() }.getOrDefault("auto")
        addOverlay()
        watchScreenOff()
        lock?.release()
        lockShown = false
        lock = LockOverlay(this, handler, ::localized) { shown ->
            lockShown = shown
            useFastEvents(shown || lastItems.isNotEmpty())
        }.also { it.refreshSoon() }
        overlayEvents = false
        syncOverlayEvents()
        live = this
        ScreenDecryptor.onPurge = { full ->
            live?.let { service -> service.handler.post { service.refreshAfterPurge(full) } }
        }
        handler.removeCallbacks(scan)
        handler.postDelayed(scan, SWITCH_SETTLE_MS)
    }

    private fun refreshAfterPurge(full: Boolean) {
        generation++
        pendingJob = 0
        pendingItems = emptyList()
        handler.removeCallbacks(scan)
        handler.removeCallbacks(verify)
        if (full) clearOverlay()
        if (reader == null) handler.postDelayed(scan, FAST_DEBOUNCE_MS) else recheckShown()
    }

    private fun recheckShown() {
        val myGen = generation
        val shown = lastItems
        val open = readerItem
        worker.execute {
            val kept = shown.mapNotNull(::recheck)
            val stillOpen = open?.let(::recheck) != null
            handler.post {
                if (generation != myGen || !active()) return@post
                showItems(kept)
                if (!stillOpen && reader != null && readerItem === open) {
                    dismissReader()
                    handler.postDelayed(scan, SWITCH_SETTLE_MS)
                }
            }
        }
    }

    private fun recheck(item: OverlayItem): OverlayItem? {
        val result = ScreenDecryptor.decryptIfPresent(item.source) ?: return null
        if (result.text != item.text || result.mine != item.mine || result.target != item.target) return null
        return if (result.name == item.name) item else item.copy(name = result.name)
    }

    private var lastPackages: Set<String> = emptySet()

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        syncOverlayEvents()
        lock?.onEvent(event)
        when (event?.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            -> return
            else -> Unit
        }
        val pkg = event?.packageName?.toString()
        if (pkg == packageName) return
        syncOverlaySecure()
        syncOverlayLanguage()
        if (!active()) {
            handler.removeCallbacks(scan)
            generation++
            forgetScreen()
            return
        }
        val stateChanged = event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        val readerOpen = reader != null
        if (readerOpen) {
            if (pkg == null || pkg == readerHost || pkg in lastPackages || !stateChanged) return
            dismissReader()
        }
        val refocused = stateChanged && pkg != null && pkg == refocusHost &&
            SystemClock.uptimeMillis() < refocusUntil
        if (refocused) refocusHost = null
        val switched = readerOpen || (stateChanged && !refocused && takesFocus(event))
        if (switched) {
            generation++
            clearOverlay()
        } else if (lastItems.isNotEmpty()) {
            tracker?.wake()
        }
        handler.removeCallbacks(scan)
        val delay = when {
            switched -> SWITCH_SETTLE_MS
            lastItems.isNotEmpty() -> FAST_DEBOUNCE_MS
            else -> DEBOUNCE_MS
        }
        handler.postDelayed(scan, delay)
    }

    private fun syncOverlayEvents() {
        val wanted = AppSettingsStore.screenOverlay
        if (wanted == overlayEvents) return
        val info = serviceInfo ?: return
        info.eventTypes = if (wanted) info.eventTypes or OVERLAY_EVENTS else info.eventTypes and OVERLAY_EVENTS.inv()
        runCatching { serviceInfo = info }.onSuccess { overlayEvents = wanted }
    }

    private fun takesFocus(event: AccessibilityEvent?): Boolean {
        val id = event?.windowId ?: return true
        if (id < 0) return true
        val list = runCatching { windows }.getOrNull() ?: return true
        var found = false
        var focus = false
        for (window in list) {
            if (window.id == id) {
                found = true
                focus = window.isActive || window.isFocused
            }
            recycle(window)
        }
        return !found || focus
    }

    override fun onInterrupt() {}

    private var overlayNight = false
    private var overlayLang: String? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        lock?.configurationChanged()
        val night = (newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        if (night == overlayNight) return
        overlayNight = night
        generation++
        removeOverlay()
        addOverlay()
        handler.removeCallbacks(scan)
        handler.postDelayed(scan, SWITCH_SETTLE_MS)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (live === this) live = null
        lock?.release()
        lock = null
        tracker?.clear()
        handler.removeCallbacks(scan)
        handler.removeCallbacks(verify)
        stopWatchingScreenOff()
        removeOverlay()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        lock?.release()
        lock = null
        handler.removeCallbacks(scan)
        handler.removeCallbacks(verify)
        stopWatchingScreenOff()
        removeOverlay()
        tracker?.quit()
        tracker = null
        worker.shutdownNow()
        if (live === this) live = null
        super.onDestroy()
    }

    private fun active(): Boolean =
        AppSettingsStore.screenDecrypt && !AppLock.isCryptoSessionLocked(this)

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            handler.removeCallbacks(scan)
            generation++
            forgetScreen()
            lock?.screenOff()
        }
    }

    private fun forgetScreen() {
        clearOverlay()
        ScreenDecryptor.forget()
        onPanelsChanged?.invoke(true)
        lock?.panelsChanged(true)
    }

    private var watchingScreenOff = false

    private fun watchScreenOff() {
        if (watchingScreenOff) return
        watchingScreenOff = runCatching {
            ContextCompat.registerReceiver(
                this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }.isSuccess
    }

    private fun stopWatchingScreenOff() {
        if (!watchingScreenOff) return
        watchingScreenOff = false
        runCatching { unregisterReceiver(screenOff) }
    }

    private var overlaySecure = false

    private fun secureFlag(): Int =
        if (AppSettingsStore.screenDecryptSecure) WindowManager.LayoutParams.FLAG_SECURE else 0

    private fun WindowManager.LayoutParams.spanFullScreen(): WindowManager.LayoutParams = apply {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            fitInsetsTypes = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
    }

    private fun syncOverlaySecure() {
        val secure = AppSettingsStore.screenDecryptSecure
        if (secure == overlaySecure) return
        overlaySecure = secure
        val windows = ArrayList<View>()
        overlay?.let { windows.add(it) }
        windows.addAll(expandButtons)
        reader?.let { windows.add(it) }
        for (view in windows) {
            val params = view.layoutParams as? WindowManager.LayoutParams ?: continue
            params.flags = if (secure) {
                params.flags or WindowManager.LayoutParams.FLAG_SECURE
            } else {
                params.flags and WindowManager.LayoutParams.FLAG_SECURE.inv()
            }
            runCatching { windowManager?.updateViewLayout(view, params) }
        }
    }

    private var stringsLang: String? = null
    private var stringsContext: Context? = null

    private fun localized(): Context {
        val lang = runCatching { AppSettingsStore.storedLanguage() }.getOrDefault("auto")
        stringsContext?.let { if (stringsLang == lang) return it }
        val ctx = runCatching { com.kryptos.android.AppLanguage.wrap(this) }.getOrDefault(this)
        stringsLang = lang
        stringsContext = ctx
        return ctx
    }

    private fun str(id: Int, vararg args: Any): String =
        if (args.isEmpty()) localized().getString(id) else localized().getString(id, *args)

    private fun syncOverlayLanguage() {
        val lang = runCatching { AppSettingsStore.storedLanguage() }.getOrDefault("auto")
        if (lang == overlayLang) return
        overlayLang = lang
        stringsLang = null
        stringsContext = null
        lock?.languageChanged()
        generation++
        removeOverlay()
        addOverlay()
    }

    private fun doScan() {
        handler.removeCallbacks(verify)
        if (!active()) { forgetScreen(); return }
        if (reader != null) return
        if (overlay == null) addOverlay()
        val myGen = ++generation
        val minPanel = dp(MIN_PANEL_DP)
        worker.execute {
            if (generation != myGen) return@execute
            val roots = scanRoots()
            val packages = roots.mapTo(HashSet()) { it.pkg }
            if (roots.isEmpty()) {
                handler.post {
                    if (generation != myGen) return@post
                    lastPackages = packages
                    generation++
                    clearOverlay()
                }
                return@execute
            }
            val visibleCandidates = ArrayList<Candidate>()
            for (root in roots) {
                val candidates = ArrayList<Candidate>()
                val bars = ArrayList<Rect>()
                val inputs = ArrayList<Rect>()
                collect(
                    root.node, candidates, 0, intArrayOf(MAX_NODES), root.area, root.area, bars, inputs, false, null,
                )
                recycle(root.node)
                for (candidate in candidates) {
                    val clip = Rect(candidate.clip)
                    if (!clip.intersect(contentArea(candidate, bars, inputs, root.area))) continue
                    val visible = Rect(candidate.bounds)
                    if (!visible.intersect(clip) || visible.height() < minPanel) continue
                    if (root.above.any { it.contains(visible) }) continue
                    if (!stepAside(root.keyboards, clip, visible)) continue
                    visibleCandidates.add(Candidate(candidate.bounds, clip, candidate.text, candidate.node, root.pkg))
                }
            }

            purgeExpired()
            val found = ArrayList<OverlayItem>()
            for (candidate in visibleCandidates) {
                if (generation != myGen) return@execute
                val r = ScreenDecryptor.decryptIfPresent(candidate.text) ?: continue
                found.add(
                    OverlayItem(
                        candidate.bounds, candidate.clip, r.name, r.text, r.mine, candidate.text, candidate.host,
                        r.target, candidate.node,
                    ),
                )
            }
            val items = ArrayList<OverlayItem>()
            for (item in found.sortedBy { it.bounds.width().toLong() * it.bounds.height() }) {
                if (items.size >= MAX_CHIPS) break
                if (items.none { it.text == item.text && Rect.intersects(it.bounds, item.bounds) }) {
                    items.add(item)
                }
            }
            handler.post {
                if (generation != myGen || !active()) return@post
                lastPackages = packages
                val unchanged = items == lastItems
                val hadItems = lastItems.isNotEmpty()
                readerItem?.let { open -> if (items.none { it.text == open.text }) dismissReader() }
                present(items)
                handler.removeCallbacks(verify)
                if (items.isNotEmpty()) {
                    emptyTicks = 0
                    verifyDelay = if (unchanged) minOf(verifyDelay * 2, VERIFY_MAX_MS) else VERIFY_MIN_MS
                    handler.postDelayed(verify, verifyDelay)
                    return@post
                }
                verifyDelay = VERIFY_MIN_MS
                if (hadItems) emptyTicks = 0
                if (emptyTicks < EMPTY_RECHECKS) {
                    emptyTicks++
                    handler.postDelayed(verify, VERIFY_MIN_MS)
                }
            }
        }
    }

    private class ScanRoot(
        val node: AccessibilityNodeInfo,
        val pkg: String,
        val area: Rect,
        val above: List<Rect>,
        val keyboards: List<Rect>,
    )

    private fun scanRoots(): List<ScanRoot> {
        val list = runCatching { windows }.getOrNull().orEmpty()
        if (list.isEmpty()) return listOfNotNull(activeRoot())
        val roots = ArrayList<ScanRoot>()
        val above = ArrayList<Rect>()
        val edges = ArrayList<Rect>()
        val keyboards = ArrayList<Rect>()
        for (window in list.sortedByDescending { it.layer }) {
            val type = window.type
            val bounds = Rect()
            window.getBoundsInScreen(bounds)
            if (!bounds.isEmpty) {
                if (type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                    val parts = parts(window, bounds)
                    edges.addAll(parts)
                    keyboards.addAll(parts)
                } else if (type == AccessibilityWindowInfo.TYPE_APPLICATION ||
                    type == AccessibilityWindowInfo.TYPE_SYSTEM
                ) {
                    if (window.isActive || type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                        window.root?.let { node ->
                            val pkg = node.packageName?.toString()
                            val area = visibleArea(bounds, edges)
                            if (pkg != null && pkg != packageName && !area.isEmpty) {
                                val floating = keyboards.filter {
                                    Rect.intersects(it, area) && dock(bounds, it) == ScreenChrome.Edge.NONE
                                }
                                roots.add(ScanRoot(node, pkg, area, ArrayList(above), floating))
                            } else {
                                recycle(node)
                            }
                        }
                    }
                    above.add(bounds)
                    edges.addAll(parts(window, bounds))
                }
            }
            recycle(window)
        }
        return roots
    }

    private fun stepAside(keyboards: List<Rect>, clip: Rect, visible: Rect): Boolean {
        for (keyboard in keyboards) {
            if (!Rect.intersects(keyboard, visible)) continue
            if (keyboard.contains(visible)) return false
            val (left, right) = ScreenChrome.beside(clip.left, clip.right, keyboard.left, keyboard.right)
            clip.left = left
            clip.right = right
            if (clip.width() < dp(MIN_PANEL_WIDTH_DP) || !visible.intersect(clip)) return false
        }
        return true
    }

    private fun parts(window: AccessibilityWindowInfo, bounds: Rect): List<Rect> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return listOf(bounds)
        val region = Region()
        window.getRegionInScreen(region)
        val out = ArrayList<Rect>()
        val iterator = RegionIterator(region)
        val part = Rect()
        while (iterator.next(part)) out.add(Rect(part))
        return out.ifEmpty { listOf(bounds) }
    }

    private fun visibleArea(window: Rect, edges: List<Rect>): Rect {
        val area = Rect(window)
        for (edge in edges) {
            when (dock(window, edge)) {
                ScreenChrome.Edge.BOTTOM -> area.bottom = minOf(area.bottom, edge.top)
                ScreenChrome.Edge.TOP -> area.top = maxOf(area.top, edge.bottom)
                ScreenChrome.Edge.NONE -> {}
            }
        }
        return area
    }

    private fun dock(window: Rect, edge: Rect): ScreenChrome.Edge = ScreenChrome.dock(
        window.left, window.top, window.right, window.bottom, edge.left, edge.top, edge.right, edge.bottom,
    )

    private fun activeRoot(): ScanRoot? {
        val node = rootInActiveWindow ?: return null
        val pkg = node.packageName?.toString()
        if (pkg == null || pkg == packageName) {
            recycle(node)
            return null
        }
        val screen = Rect(0, 0, resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        return ScanRoot(node, pkg, screen, emptyList(), emptyList())
    }

    private class SendCandidate(
        val node: AccessibilityNodeInfo,
        val score: Int,
        val bounds: Rect,
    )

    private fun clickSendButton(expected: String, keyboardTop: Int, host: String): SendOutcome {
        val root = rootInActiveWindow ?: return SendOutcome.NOT_FOUND
        val pkg = root.packageName?.toString()
        if (pkg != host || pkg == packageName) {
            recycle(root)
            return SendOutcome.NOT_FOUND
        }
        val composer = Rect()
        val silentComposer = Rect()
        val strong = ArrayList<SendCandidate>(MAX_STRONG_CANDIDATES)
        val icons = ArrayList<SendCandidate>(MAX_ICON_CANDIDATES)
        val hazards = ArrayList<Rect>()
        scanForSend(root, expected.trim(), composer, silentComposer, strong, icons, hazards, intArrayOf(MAX_SEND_NODES), 0)
        val field = when {
            !composer.isEmpty -> composer
            plausibleComposer(silentComposer) -> silentComposer
            else -> Rect()
        }
        val safeIcons = icons.filter { icon -> hazards.none { icon.bounds.contains(it) || it.contains(icon.bounds) } }
        val clicked = (!field.isEmpty && clickBest(field, strong, safeIcons)) ||
            clickAboveKeyboard(keyboardTop, strong, safeIcons)
        for (candidate in strong) recycle(candidate.node)
        for (candidate in icons) recycle(candidate.node)
        recycle(root)
        return when {
            clicked -> SendOutcome.CLICKED
            field.isEmpty && keyboardTop <= 0 -> SendOutcome.IDLE
            else -> SendOutcome.NOT_FOUND
        }
    }

    private fun plausibleComposer(field: Rect): Boolean =
        !field.isEmpty && field.height() <= resources.displayMetrics.heightPixels / 2

    private fun clickAboveKeyboard(
        keyboardTop: Int,
        strong: List<SendCandidate>,
        icons: List<SendCandidate>,
    ): Boolean {
        if (keyboardTop <= 0) return false
        val band = keyboardTop - dp(SEND_BAND_DP)
        val floor = keyboardTop + dp(SEND_BAND_SLACK_DP)
        fun inBand(c: SendCandidate) = c.bounds.bottom <= floor && c.bounds.centerY() >= band
        strong.filter(::inBand).maxByOrNull { it.score }?.let {
            if (clickSelfOrParent(it.node)) return true
        }
        val nearby = icons.filter(::inBand)
        val innermost = nearby.filter { c -> nearby.none { it !== c && c.bounds.contains(it.bounds) } }
        return innermost.size == 1 && clickSelfOrParent(innermost[0].node)
    }

    private fun scanForSend(
        node: AccessibilityNodeInfo,
        wanted: String,
        composer: Rect,
        silentComposer: Rect,
        strong: MutableList<SendCandidate>,
        icons: MutableList<SendCandidate>,
        hazards: MutableList<Rect>,
        budget: IntArray,
        depth: Int,
    ) {
        if (depth > MAX_SEND_DEPTH || budget[0] <= 0) return
        budget[0]--
        if (node.isEditable) {
            val text = node.text?.toString()?.trim()
            if (!text.isNullOrEmpty()) {
                if (composer.isEmpty && (text == wanted || text.contains(wanted))) {
                    node.getBoundsInScreen(composer)
                }
            } else if (silentComposer.isEmpty || node.isFocused) {
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                if (!bounds.isEmpty) silentComposer.set(bounds)
            }
        }
        if (node.isEnabled && node.isVisibleToUser) {
            val label = node.contentDescription?.toString() ?: node.text?.toString()
            val id = node.viewIdResourceName
            val score = SendButton.score(id, label)
            if (score > 0) {
                if (strong.size < MAX_STRONG_CANDIDATES) {
                    val bounds = Rect()
                    node.getBoundsInScreen(bounds)
                    if (!bounds.isEmpty) strong.add(SendCandidate(node, score, bounds))
                }
            } else if (!SendButton.harmless(id, label)) {
                if (!node.isEditable) {
                    val bounds = Rect()
                    node.getBoundsInScreen(bounds)
                    val limit = dp(SEND_ICON_MAX_DP)
                    if (!bounds.isEmpty && bounds.width() <= limit && bounds.height() <= limit) hazards.add(bounds)
                }
            } else if (icons.size < MAX_ICON_CANDIDATES && node.isClickable && !node.isEditable) {
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                if (iconSized(bounds)) icons.add(SendCandidate(node, 0, bounds))
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            scanForSend(child, wanted, composer, silentComposer, strong, icons, hazards, budget, depth + 1)
            if (strong.none { it.node === child } && icons.none { it.node === child }) recycle(child)
        }
    }

    private fun clickBest(
        field: Rect,
        strong: List<SendCandidate>,
        icons: List<SendCandidate>,
    ): Boolean {
        val slack = field.height() * 3 / 2
        fun inRow(c: SendCandidate) = kotlin.math.abs(c.bounds.centerY() - field.centerY()) <= slack
        strong.filter(::inRow).maxByOrNull { it.score }?.let {
            if (clickSelfOrParent(it.node)) return true
        }
        val nearby = icons.filter { inRow(it) && it.bounds.left >= field.right }
        val innermost = nearby.filter { c -> nearby.none { it !== c && c.bounds.contains(it.bounds) } }
        return innermost.size == 1 && clickSelfOrParent(innermost[0].node)
    }

    private fun iconSized(bounds: Rect): Boolean {
        val w = bounds.width()
        val h = bounds.height()
        if (w <= 0 || h <= 0) return false
        val ratio = w.toFloat() / h
        return ratio in 0.6f..1.7f && h >= dp(SEND_ICON_MIN_DP) && h <= dp(SEND_ICON_MAX_DP)
    }

    private fun clickSelfOrParent(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var hops = 0
        while (current != null && hops <= SEND_CLICK_HOPS) {
            if (current.isClickable && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                if (current !== node) recycle(current)
                return true
            }
            val parent = current.parent
            if (current !== node) recycle(current)
            current = parent
            hops++
        }
        if (current != null && current !== node) recycle(current)
        return false
    }

    private var lastPurge = 0L

    private fun purgeExpired() {
        val now = System.currentTimeMillis()
        if (now - lastPurge < PURGE_INTERVAL_MS) return
        lastPurge = now
        runCatching { SignalService.purgeExpiredMessages() }
    }

    private fun contentArea(candidate: Candidate, bars: List<Rect>, inputs: List<Rect>, screen: Rect): Rect {
        val clip = candidate.clip
        var top = screen.top
        var bottom = screen.bottom
        for (bar in bars) {
            if (!ScreenChrome.covers(bar.left, bar.right, clip.left, clip.right)) continue
            if (bar.top <= screen.top + 2) top = maxOf(top, bar.bottom)
            if (bar.bottom >= screen.bottom - 2) bottom = minOf(bottom, bar.top)
        }
        for (input in inputs) {
            if (input.contains(candidate.bounds) || input.right <= clip.left || input.left >= clip.right) continue
            if (ScreenChrome.side(screen.top, screen.bottom, input.top, input.bottom) == ScreenChrome.Edge.BOTTOM) {
                bottom = minOf(bottom, input.top)
            } else {
                top = maxOf(top, input.bottom)
            }
        }
        return Rect(screen.left, top, screen.right, bottom)
    }

    private fun collect(
        node: AccessibilityNodeInfo?,
        out: MutableList<Candidate>,
        depth: Int,
        budget: IntArray,
        screen: Rect,
        clip: Rect,
        bars: MutableList<Rect>,
        inputs: MutableList<Rect>,
        inList: Boolean,
        band: Rect?,
    ) {
        if (node == null || depth > 60 || out.size >= 60 || budget[0] <= 0) return
        budget[0]--
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        val listLike = isListContainer(node)
        var inner = clip
        if (listLike && bounds.width() > 0 && bounds.height() > 0) {
            val narrowed = Rect(clip)
            if (narrowed.intersect(bounds)) inner = narrowed
        }
        val own = node.text?.toString()?.takeIf { it.isNotBlank() }
        val text = own ?: node.contentDescription?.toString()
        if (!listLike && text.isNullOrBlank() && bounds.height() in 1 until screen.height() / 4 &&
            (bounds.top <= screen.top + 2 || bounds.bottom >= screen.bottom - 2)
        ) {
            bars.add(bounds)
        }
        val nested = inList || listLike
        val outer = when {
            nested -> null
            band != null -> band
            text.isNullOrBlank() && bounds.height() in 1..screen.height() / 2 -> bounds
            else -> null
        }
        if (!nested && node.isEditable && node.isVisibleToUser && bounds.height() in 1..screen.height() / 2) {
            inputs.add(Rect(outer ?: bounds))
        }
        if (!text.isNullOrBlank() && text.length >= 8 && text.length <= ScreenDecryptor.MAX_SCAN_CHARS) {
            val visible = Rect(bounds)
            val inter = visible.intersect(clip)
            if (inter && visible.height() >= dp(MIN_PANEL_DP) &&
                rendersEnough(text, bounds, screen, own != null) && ScreenDecryptor.quickCheck(text)
            ) {
                out.add(Candidate(bounds, Rect(clip), text, keep(node)))
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collect(child, out, depth + 1, budget, screen, inner, bars, inputs, nested, outer)
            recycle(child)
        }
    }

    private fun isListContainer(node: AccessibilityNodeInfo): Boolean {
        if (node.isScrollable) return true
        val cls = node.className?.toString() ?: return false
        return cls.endsWith("RecyclerView") || cls.endsWith("ListView") ||
            cls.endsWith("ScrollView") || cls.endsWith("GridView")
    }

    private fun rendersEnough(text: String, r: Rect, screen: Rect, ownText: Boolean): Boolean {
        if (ownText && (r.top <= screen.top || r.bottom >= screen.bottom)) return true
        val need = if (ownText) MIN_DP_PER_CHAR else MIN_DP_PER_CHAR_LABEL
        return r.height() / resources.displayMetrics.density >= text.length * need
    }

    @Suppress("DEPRECATION")
    private fun keep(node: AccessibilityNodeInfo): AccessibilityNodeInfo = AccessibilityNodeInfo.obtain(node)

    @Suppress("DEPRECATION")
    private fun recycle(node: AccessibilityNodeInfo) {
        if (android.os.Build.VERSION.SDK_INT < 33) runCatching { node.recycle() }
    }

    @Suppress("DEPRECATION")
    private fun recycle(window: AccessibilityWindowInfo) {
        if (android.os.Build.VERSION.SDK_INT < 33) runCatching { window.recycle() }
    }

    private fun addOverlay() {
        if (overlay != null) return
        val view = OverlayView(localized(), dp(MIN_PANEL_DP))
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            view.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            view.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
        }
        view.onPanelsLaidOut = {
            handler.post { if (!moving) rebuildExpandButtons() }
        }
        overlaySecure = AppSettingsStore.screenDecryptSecure
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                secureFlag(),
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.LEFT }.spanFullScreen()
        runCatching { windowManager?.addView(view, params); overlay = view }
    }

    private fun present(items: List<OverlayItem>) {
        val track = tracker
        if (items.isEmpty() || track == null) {
            pendingJob = 0
            showItems(items)
            return
        }
        val job = ++jobs
        pendingJob = job
        pendingItems = items
        track.submit(job, items.map { PanelTracker.Anchor(it.window, it.node, it.source, it.bounds.left, it.bounds.top) })
    }

    private fun tracked(job: Int, shifts: Map<Int, PanelShift?>) {
        if (job == pendingJob) {
            val items = pendingItems
            pendingJob = 0
            pendingItems = emptyList()
            if (reader != null || !active()) return
            shownJob = job
            showItems(items)
            overlay?.shift(shifts)
        } else if (job == shownJob && lastItems.isNotEmpty()) {
            if (!moving) {
                moving = true
                removeExpandButtons()
            }
            overlay?.shift(shifts)
        } else {
            return
        }
        if (shifts.containsValue(null)) {
            handler.removeCallbacks(scan)
            handler.postDelayed(scan, FAST_DEBOUNCE_MS)
        }
    }

    private fun settled() {
        if (!moving || lastItems.isEmpty()) return
        moving = false
        rebuildExpandButtons()
        handler.removeCallbacks(scan)
        handler.postDelayed(scan, FAST_DEBOUNCE_MS)
    }

    private fun showItems(items: List<OverlayItem>) {
        if (items.isEmpty()) stopTracking()
        if (items == lastItems) return
        lastItems = items
        overlay?.setItems(items, animate = true)
        useFastEvents(items.isNotEmpty() || lockShown)
        if (items.isNotEmpty()) {
            onPanelsChanged?.invoke(false)
            lock?.panelsChanged(false)
        }
    }

    private fun stopTracking() {
        tracker?.clear()
        pendingJob = 0
        pendingItems = emptyList()
        shownJob = 0
        moving = false
    }

    private fun useFastEvents(fast: Boolean) {
        if (fast == fastEvents) return
        val info = serviceInfo ?: return
        info.notificationTimeout = if (fast) 0L else idleTimeout
        runCatching { serviceInfo = info }.onSuccess { fastEvents = fast }
    }

    private fun clearOverlay() {
        handler.removeCallbacks(verify)
        verifyDelay = VERIFY_MIN_MS
        emptyTicks = 0
        stopTracking()
        if (lastItems.isNotEmpty()) {
            lastItems = emptyList()
            overlay?.setItems(emptyList(), animate = false)
        }
        useFastEvents(lockShown)
        removeExpandButtons()
        dismissReader()
    }

    private fun removeOverlay() {
        clearOverlay()
        overlay?.let { runCatching { windowManager?.removeView(it) } }
        overlay = null
    }

    private fun removeExpandButtons() {
        for (b in expandButtons) runCatching { windowManager?.removeView(b) }
        expandButtons.clear()
        expandTargets = emptyList()
    }

    private fun rebuildExpandButtons() {
        val wm = windowManager ?: return
        val spots = overlay?.expandSpots().orEmpty()
        val items = lastItems
        val targets = spots.map { it.index }

        if (targets == expandTargets && expandButtons.size == targets.size) {
            spots.forEachIndexed { slot, spot ->
                val view = expandButtons[slot]
                val lp = view.layoutParams as? WindowManager.LayoutParams ?: return@forEachIndexed
                if (lp.x != spot.x || lp.y != spot.y) {
                    lp.x = spot.x
                    lp.y = spot.y
                    runCatching { wm.updateViewLayout(view, lp) }
                }
            }
            return
        }

        removeExpandButtons()
        expandTargets = targets
        for (spot in spots) {
            val item = items.getOrNull(spot.index) ?: continue
            val index = spot.index
            val button = object : View(this) {
                override fun drawableStateChanged() {
                    super.drawableStateChanged()
                    this@ScreenDecryptService.overlay?.pressExpand(index, isPressed)
                }
            }.apply {
                contentDescription = str(R.string.screen_show_full)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                filterTouchesWhenObscured = true
                setOnClickListener { showReader(item) }
            }
            val params = WindowManager.LayoutParams(
                spot.size, spot.size,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    secureFlag(),
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.LEFT
                x = spot.x
                y = spot.y
            }.spanFullScreen()
            runCatching { wm.addView(button, params); expandButtons.add(button) }
        }
    }

    private var readerItem: OverlayItem? = null
    private var readerHost: String? = null
    private var refocusHost: String? = null
    private var refocusUntil = 0L

    private fun showReader(item: OverlayItem) {
        dismissReader()
        val wm = windowManager ?: return
        readerItem = item
        readerHost = item.host

        val ink = Color.parseColor(if (dark) "#F2F5FA" else "#12141A")
        val sub = Color.parseColor(if (dark) "#94FFFFFF" else "#8712141A")
        val accent = Color.parseColor(if (dark) "#6B85FA" else "#3749C2")
        val panelBg = Color.parseColor(if (dark) "#1B2030" else "#FFFFFF")
        val link = Color.parseColor(if (dark) "#BAA6FF" else "#6B4FE6")

        val title = TextView(this).apply {
            text = if (item.mine) str(R.string.screen_you_to, item.name) else item.name
            setTextColor(accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val close = TextView(this).apply {
            text = "✕"
            setTextColor(sub)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(dp(12), 0, 0, dp(4))
            filterTouchesWhenObscured = true
            setOnClickListener { dismissReader() }
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(close)
        }

        val body = TextView(this).apply {
            text = MessageLinks.spanned(item.text, link) { url ->
                if (MessageLinks.open(this@ScreenDecryptService, url)) dismissReader()
            }
            setTextColor(ink)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setLineSpacing(0f, 1.1f)
            movementMethod = LinkMovementMethod.getInstance()
            highlightColor = Color.TRANSPARENT
            filterTouchesWhenObscured = true
        }
        val scroll = ScrollView(this).apply { addView(body) }

        val copy = TextView(this).apply {
            text = str(R.string.copy)
            setTextColor(accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(if (dark) 0x336B85FA else 0x243749C2)
            }
            filterTouchesWhenObscured = true
            setOnClickListener { ClipboardGuard.copy(this@ScreenDecryptService, item.text, str(R.string.copied)) }
        }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            addView(copy)
        }

        val panel = object : LinearLayout(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val cap = dp(READER_MAX_WIDTH_DP)
                val width = if (View.MeasureSpec.getSize(widthMeasureSpec) > cap) {
                    View.MeasureSpec.makeMeasureSpec(cap, View.MeasureSpec.EXACTLY)
                } else {
                    widthMeasureSpec
                }
                super.onMeasure(width, heightMeasureSpec)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(panelBg)
            }
            elevation = dp(10).toFloat()
            setPadding(dp(18), dp(14), dp(18), dp(14))
            isClickable = true
            addView(header)
            addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f).apply { topMargin = dp(8); bottomMargin = dp(10) })
            addView(actions)
        }

        val dim = object : FrameLayout(this) {
            override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
                if (event.keyCode == android.view.KeyEvent.KEYCODE_BACK) {
                    if (event.action == android.view.KeyEvent.ACTION_UP) dismissReader()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            setBackgroundColor(Color.parseColor("#66000000"))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            }
            isFocusable = true
            isFocusableInTouchMode = true
            filterTouchesWhenObscured = true
            setOnClickListener { dismissReader() }
            addView(
                panel,
                FrameLayout.LayoutParams(MATCH, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
                    leftMargin = dp(18); rightMargin = dp(18); topMargin = dp(60); bottomMargin = dp(60)
                },
            )
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                secureFlag(),
            PixelFormat.TRANSLUCENT,
        ).spanFullScreen()
        runCatching {
            wm.addView(dim, params)
            reader = dim
            dim.requestFocus()
            handler.postDelayed(readerWatch, PURGE_INTERVAL_MS)
        }
    }

    private fun dismissReader() {
        handler.removeCallbacks(readerWatch)
        if (reader != null) {
            refocusHost = readerHost
            refocusUntil = SystemClock.uptimeMillis() + REFOCUS_MS
        }
        readerItem = null
        readerHost = null
        reader?.let { runCatching { windowManager?.removeView(it) } }
        reader = null
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val MAX_CHIPS = 12
        private const val OVERLAY_EVENTS = AccessibilityEvent.TYPE_VIEW_FOCUSED or
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED or AccessibilityEvent.TYPE_WINDOWS_CHANGED
        private const val READER_MAX_WIDTH_DP = 560
        private const val MAX_NODES = 1200
        private const val PURGE_INTERVAL_MS = 5_000L
        private const val MIN_DP_PER_CHAR = 0.30f
        private const val MIN_DP_PER_CHAR_LABEL = 0.50f
        private const val MIN_PANEL_DP = 28
        private const val MIN_PANEL_WIDTH_DP = 112
        private const val DEBOUNCE_MS = 220L
        private const val FAST_DEBOUNCE_MS = 70L
        private const val SWITCH_SETTLE_MS = 300L
        private const val REFOCUS_MS = 1_000L
        private const val VERIFY_MIN_MS = 400L
        private const val VERIFY_MAX_MS = 1600L
        private const val EMPTY_RECHECKS = 3
        private const val MAX_SEND_NODES = 1200
        private const val MAX_SEND_DEPTH = 60
        private const val MAX_STRONG_CANDIDATES = 8
        private const val MAX_ICON_CANDIDATES = 32
        private const val SEND_ICON_MIN_DP = 24
        private const val SEND_ICON_MAX_DP = 76
        private const val SEND_CLICK_HOPS = 2
        private const val SEND_BAND_DP = 120
        private const val SEND_BAND_SLACK_DP = 8

        @Volatile private var live: ScreenDecryptService? = null
        private const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT

        @Volatile var onPanelsChanged: ((forget: Boolean) -> Unit)? = null

        @Volatile var onContactChosen: ((profileId: String, fingerprint: String) -> Unit)? = null

        fun isBound(): Boolean = live != null

        fun panelTargets(host: CharSequence): Set<String> {
            val pkg = host.toString()
            return live?.lastItems.orEmpty().filter { it.host == pkg }.mapTo(HashSet()) { it.target }
        }

        fun keyboardChanged() {
            live?.let { service ->
                service.handler.post {
                    service.handler.removeCallbacks(service.scan)
                    service.handler.postDelayed(service.scan, FAST_DEBOUNCE_MS)
                    service.lock?.refreshSoon()
                }
            }
        }

        fun turnOff() {
            live?.let { service ->
                service.handler.post {
                    service.generation++
                    service.clearOverlay()
                    ScreenDecryptor.forget()
                    service.lock?.hideAll()
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                        runCatching { service.disableSelf() }
                    }
                }
            }
        }

        fun featuresChanged() {
            live?.let { service ->
                service.handler.post {
                    val decrypt = AppSettingsStore.screenDecrypt
                    if (!decrypt) {
                        service.generation++
                        service.clearOverlay()
                        ScreenDecryptor.forget()
                    }
                    service.syncOverlayEvents()
                    service.lock?.settingsChanged()
                    if (!decrypt && !AppSettingsStore.screenOverlay) runCatching { service.disableSelf() }
                }
            }
        }

        fun sendInFocusedApp(expected: String, keyboardTop: Int, host: CharSequence): SendOutcome =
            live?.let { service ->
                if (AppLock.isCryptoSessionLocked(service)) return SendOutcome.IDLE
                runCatching { service.clickSendButton(expected, keyboardTop, host.toString()) }
                    .getOrDefault(SendOutcome.NOT_FOUND)
            } ?: SendOutcome.NO_SERVICE

        fun isSystemEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(
                context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: return false
            val target = ComponentName(context, ScreenDecryptService::class.java)
            return enabled.split(':').any {
                ComponentName.unflattenFromString(it) == target
            }
        }
    }
}

private class Candidate(
    val bounds: Rect,
    val clip: Rect,
    val text: String,
    val node: AccessibilityNodeInfo,
    val host: String = "",
)

data class OverlayItem(
    val bounds: Rect,
    val clip: Rect,
    val name: String,
    val text: String,
    val mine: Boolean,
    val source: String,
    val host: String,
    val target: String,
    val node: AccessibilityNodeInfo,
) {
    val window: Int get() = node.windowId
}

class ExpandSpot(val index: Int, val x: Int, val y: Int, val size: Int)

private class OverlayView(context: Context, private val minPanel: Int) : ViewGroup(context) {
    private val density = resources.displayMetrics.density
    private val dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES

    private val fill = if (dark) Color.parseColor("#FF1B2030") else Color.parseColor("#FFEDF0FF")
    private val stroke = if (dark) Color.parseColor("#6B85FA") else Color.parseColor("#3749C2")
    private val ink = if (dark) Color.parseColor("#F2F5FA") else Color.parseColor("#12141A")
    private val accent = stroke
    private val fade = resources.getInteger(android.R.integer.config_shortAnimTime).toLong()
    private val expandSize = dp(EXPAND_DP)
    private val shadow = dp(SHADOW_DP)

    private class Panel(
        var item: OverlayItem,
        val card: View,
        val chip: FrameLayout,
        val disc: ImageView,
        val expand: FrameLayout,
    ) {
        val frame = Rect()
        var shown = false
        var clipped = false
    }

    private var active: List<Panel> = emptyList()
    private val leaving = ArrayList<Panel>()
    private var shifts: Map<Int, PanelShift?> = emptyMap()
    private val screen = Rect()
    private val origin = IntArray(2)
    private val moved = Rect()
    private val seen = Rect()
    private val target = Rect()
    private val spot = Rect()
    private val box = Rect()

    var onPanelsLaidOut: (() -> Unit)? = null

    init {
        clipChildren = false
        clipToPadding = false
    }

    fun setItems(items: List<OverlayItem>, animate: Boolean) {
        if (!animate) {
            for (panel in active + leaving) {
                panel.chip.animate().cancel()
                panel.expand.animate().cancel()
            }
            removeAllViews()
            active = emptyList()
            leaving.clear()
        }
        val free = active.toMutableList()
        active = items.map { item ->
            val match = free.filter { it.matches(item) }
                .minByOrNull { kotlin.math.abs(it.item.bounds.centerY() - item.bounds.centerY()) }
            if (match != null) {
                free.remove(match)
                match.item = item
                match
            } else {
                newPanel(item)
            }
        }
        for (panel in free) leave(panel)
        requestLayout()
    }

    fun shift(next: Map<Int, PanelShift?>) {
        shifts = next
        applyShifts()
    }

    fun expandSpots(): List<ExpandSpot> = active.mapIndexedNotNull { index, panel ->
        if (!panel.clipped || !panel.shown || panel.frame.isEmpty) return@mapIndexedNotNull null
        ExpandSpot(
            index,
            expandX(panel.frame) + panel.expand.translationX.toInt(),
            expandY(panel.frame) + panel.expand.translationY.toInt(),
            expandSize,
        )
    }

    fun pressExpand(index: Int, pressed: Boolean) {
        active.getOrNull(index)?.disc?.isPressed = pressed
    }

    private fun Panel.matches(other: OverlayItem): Boolean =
        item.source == other.source && item.text == other.text && item.name == other.name &&
            item.mine == other.mine && item.host == other.host

    private fun newPanel(item: OverlayItem): Panel {
        val card = chip(item)
        val disc = expandView()
        val panel = Panel(item, card, layered(card), disc, layered(disc))
        panel.chip.alpha = 0f
        panel.expand.alpha = 0f
        addView(panel.chip)
        addView(panel.expand)
        return panel
    }

    private fun leave(panel: Panel) {
        leaving.add(panel)
        fadeTo(panel, 0f) {
            removeView(panel.chip)
            removeView(panel.expand)
            leaving.remove(panel)
        }
    }

    private fun show(panel: Panel, visible: Boolean) {
        if (panel.shown == visible) return
        panel.shown = visible
        fadeTo(panel, if (visible) 1f else 0f, null)
    }

    private fun fadeTo(panel: Panel, alpha: Float, end: (() -> Unit)?) {
        panel.chip.animate().alpha(alpha).setDuration(fade).withEndAction(end?.let { Runnable(it) }).start()
        panel.expand.animate().alpha(alpha).setDuration(fade).start()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val parentW = MeasureSpec.getSize(widthMeasureSpec)
        val parentH = MeasureSpec.getSize(heightMeasureSpec)
        getLocationOnScreen(origin)
        screen.set(origin[0], origin[1], origin[0] + parentW, origin[1] + parentH)
        for (panel in active) {
            val item = panel.item
            val area = area(item)
            val visible = Rect(item.bounds)
            if (!visible.intersect(area)) visible.set(area)
            val edge = dp(8)
            val maxW = minOf(area.width() - edge * 2, visible.width() - edge * 2, dp(272))
                .coerceAtLeast(dp(96))
            val child = panel.card
            child.measure(
                MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            )
            val width = child.measuredWidth.coerceIn(minOf(dp(150), maxW), maxW)
            child.measure(
                MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            )
            val height = child.measuredHeight
                .coerceAtMost((area.height() - dp(MARGIN_DP) * 2).coerceAtLeast(dp(48)))
            panel.chip.measure(
                MeasureSpec.makeMeasureSpec(width + shadow * 2, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height + shadow * 2, MeasureSpec.EXACTLY),
            )
            place(item, item.bounds, visible, width, height, area, panel.frame)
            panel.expand.measure(
                MeasureSpec.makeMeasureSpec(expandSize + shadow * 2, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(expandSize + shadow * 2, MeasureSpec.EXACTLY),
            )
        }
        setMeasuredDimension(parentW, parentH)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        getLocationOnScreen(origin)
        for (panel in active) {
            val frame = panel.frame
            panel.chip.layout(
                frame.left - shadow - origin[0], frame.top - shadow - origin[1],
                frame.right + shadow - origin[0], frame.bottom + shadow - origin[1],
            )
            val x = expandX(frame) - shadow - origin[0]
            val y = expandY(frame) - shadow - origin[1]
            panel.expand.layout(x, y, x + expandSize + shadow * 2, y + expandSize + shadow * 2)
            panel.clipped = isClipped(panel.card)
            panel.expand.visibility = if (panel.clipped) View.VISIBLE else View.GONE
        }
        applyShifts()
        onPanelsLaidOut?.invoke()
    }

    private fun applyShifts() {
        for (panel in active) {
            if (panel.frame.isEmpty) continue
            val item = panel.item
            val window = item.window
            val shift = shifts[window]
            val lost = shift == null && shifts.containsKey(window)
            moved.set(item.bounds)
            if (shift != null) moved.offset(shift.dx, shift.dy)
            val area = area(item)
            seen.set(moved)
            val visible = !lost && seen.intersect(area) && seen.height() >= minPanel
            if (!lost) {
                place(item, moved, seen, panel.frame.width(), panel.frame.height(), area, target)
                panel.chip.translationX = (target.left - panel.frame.left).toFloat()
                panel.chip.translationY = (target.top - panel.frame.top).toFloat()
                box.set(target)
                box.inset(-shadow, -shadow)
                clipTo(panel.chip, box, area)
                val x = expandX(target)
                val y = expandY(target)
                panel.expand.translationX = (x - expandX(panel.frame)).toFloat()
                panel.expand.translationY = (y - expandY(panel.frame)).toFloat()
                spot.set(x - shadow, y - shadow, x + expandSize + shadow, y + expandSize + shadow)
                clipTo(panel.expand, spot, area)
            }
            show(panel, visible)
        }
    }

    private fun clipTo(view: View, frame: Rect, area: Rect) {
        if (area.contains(frame)) {
            if (view.clipBounds != null) view.clipBounds = null
            return
        }
        val clip = Rect(area.left - frame.left, area.top - frame.top, area.right - frame.left, area.bottom - frame.top)
        if (!clip.intersect(0, 0, frame.width(), frame.height())) clip.setEmpty()
        if (clip != view.clipBounds) view.clipBounds = clip
    }

    private fun area(item: OverlayItem): Rect {
        val area = Rect(item.clip)
        if (!area.intersect(screen)) area.set(screen)
        return area
    }

    private fun place(item: OverlayItem, text: Rect, visible: Rect, width: Int, height: Int, area: Rect, out: Rect) {
        val margin = dp(MARGIN_DP)
        val left = PanelPlacement.left(
            visible.left, visible.right, width, area.left, area.right, margin, dp(SIDE_DP), item.mine,
        )
        val top = PanelPlacement.follow(text.top, text.bottom, height, area.top, area.bottom, margin)
        out.set(left, top, left + width, top + height)
    }

    private fun expandX(frame: Rect): Int =
        (frame.right - expandSize / 2).coerceIn(screen.left, (screen.right - expandSize).coerceAtLeast(screen.left))

    private fun expandY(frame: Rect): Int = (frame.top - expandSize / 2).coerceAtLeast(screen.top)

    private fun isClipped(chip: View): Boolean {
        val body = (chip as? ViewGroup)?.getChildAt(1) as? TextView ?: return false
        val layout = body.layout ?: return false
        val last = layout.lineCount - 1
        return last >= 0 && layout.getEllipsisCount(last) > 0
    }

    private fun layered(content: View): FrameLayout = FrameLayout(context).apply {
        setPadding(shadow, shadow, shadow, shadow)
        addView(content)
        setLayerType(View.LAYER_TYPE_HARDWARE, null)
    }

    private fun expandView(): ImageView = ImageView(context).apply {
        fun disc(color: Int) = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }
        setImageResource(R.drawable.ic_screen_expand)
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(dp(9), dp(9), dp(9), dp(9))
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), disc(ColorUtils.blendARGB(accent, Color.BLACK, 0.18f)))
            addState(intArrayOf(), disc(accent))
        }
        elevation = dp(5).toFloat()
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun chip(item: OverlayItem): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(10), dp(14), dp(11))
        background = GradientDrawable().apply {
            cornerRadius = dp(15).toFloat()
            setColor(fill)
            setStroke(dp(1), stroke)
        }
        elevation = dp(4).toFloat()
        addView(TextView(context).apply {
            text = if (item.mine) context.getString(R.string.screen_you_to, item.name) else item.name
            setTextColor(accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        addView(
            TextView(context).apply {
                text = item.text
                setTextColor(ink)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                setLineSpacing(0f, 1.12f)
                maxLines = 4
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(3) },
        )
    }

    private fun dp(v: Int): Int = (v * density).toInt()

    private companion object {
        const val EXPAND_DP = 34
        const val MARGIN_DP = 4
        const val SIDE_DP = 14
        const val SHADOW_DP = 12
    }
}
