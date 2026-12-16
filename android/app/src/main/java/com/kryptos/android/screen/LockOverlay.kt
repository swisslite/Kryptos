package com.kryptos.android.screen

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Region
import android.graphics.RegionIterator
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.PowerManager
import android.os.SystemClock
import android.text.TextUtils
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.kryptos.android.R
import com.kryptos.android.core.TaskQueue
import com.kryptos.android.keyboard.AutoContact
import com.kryptos.android.keyboard.KeyboardField
import com.kryptos.android.security.AppLock
import com.kryptos.android.security.ClipboardGuard
import com.kryptos.android.signal.AppSettingsStore
import com.kryptos.android.signal.NoSessionForContactException
import com.kryptos.android.signal.OwnCipherMarker
import com.kryptos.android.signal.SignalService
import com.kryptos.android.signal.StorageUnavailableException
import com.kryptos.android.store.SecureStore
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

internal class LockOverlay(
    private val service: AccessibilityService,
    private val handler: Handler,
    private val strings: () -> Context,
    private val onShown: (Boolean) -> Unit,
) {
    private class Screen(
        val display: LockBounds,
        val area: LockBounds,
        val keyboard: List<LockBounds>,
        val ime: LockBounds?,
        val blockers: List<LockBounds>,
    )

    private class Scene(val window: Int, val host: String, val screen: Screen)

    private class Probe(
        val window: Int,
        val host: String,
        val field: Long?,
        val typed: Boolean,
        val dim: Boolean,
        val send: Boolean,
        val screen: Screen,
        val spotRead: Boolean,
        val storedSpot: LockSpot?,
    ) {
        fun with(screen: Screen): Probe = Probe(window, host, field, typed, dim, send, screen, false, null)
    }

    private class Hold(val host: String, val node: AccessibilityNodeInfo, val text: String)

    private data class Seen(val window: Int?, val ime: LockBounds?, val target: Long?)

    private class Outcome(val message: Int, val error: Boolean, val arg: String? = null)

    private enum class Placed { DONE, CHANGED, TOO_LONG, COPIED }

    private val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val keyguard = service.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
    private val power = service.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val displays = service.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val probes = TaskQueue("kryptos-lock")
    private val crypto = TaskQueue("kryptos-lock-crypto")
    private val autoContact = AutoContact()
    private val refresh = Runnable {
        dueAt = 0L
        probeNow()
    }
    private val hideHint = Runnable { removeHint() }
    private val sealedLock = Any()
    private val hold = AtomicReference<Hold?>(null)
    private val hosts = HashMap<Int, String>()

    private var released = false
    private var probing = false
    private var stale = false
    private var dueAt = 0L
    private var pendingFull = false
    private var spot: LockSpot? = null
    private var spotLoaded = false
    private var latest: Probe? = null
    private var lastScreen: Screen? = null
    private var previousIme: LockBounds? = null
    private var movingSince = 0L
    private var settleUntil = 0L
    private var forceUntil = 0L
    private var lastSeen: Seen? = null
    private var fieldKey: Long? = null
    private var manualPick = false
    private var busy = false
    private var dragging = false
    private var dragLeft = 0
    private var dragTop = 0
    private var sealedText: String? = null
    private var sealedResult = false
    private var sendBadge = false

    private var button: LockButton? = null
    private var buttonParams: WindowManager.LayoutParams? = null
    private var attached = false
    private var hiding = false
    private var reportedShown = false
    private var mover: ValueAnimator? = null
    private var shownLeft = 0
    private var shownTop = 0
    private var hint: View? = null
    private var menu: View? = null

    private val density: Float get() = service.resources.displayMetrics.density
    private val size: Int get() = dp(BUTTON_DP)
    private val pad: Int get() = dp(SHADOW_DP)
    private val buttonVisible: Boolean get() = attached && !hiding
    private val dark: Boolean
        get() = (service.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    fun onEvent(event: AccessibilityEvent?) {
        if (released) return
        if (!AppSettingsStore.screenOverlay) {
            if (latest != null || attached) request(0)
            return
        }
        when (event?.eventType) {
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                settle(SETTLE_EVENT_MS)
                if (latest != null) request(0, full = false) else request(EVENT_DELAY_MS)
            }
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            -> {
                settle(SETTLE_EVENT_MS)
                request(EVENT_DELAY_MS)
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> request(EVENT_DELAY_MS)
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ->
                if ((previousIme != null || hold.get() != null) &&
                    event.contentChangeTypes and AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT != 0
                ) {
                    request(EVENT_DELAY_MS)
                }
            else -> Unit
        }
    }

    fun refreshSoon() {
        if (released) return
        settle(SETTLE_EVENT_MS)
        request(EVENT_DELAY_MS)
    }

    fun settingsChanged() {
        if (released) return
        if (!AppSettingsStore.screenOverlay) {
            hold.set(null)
            hideAll()
        }
        settle(SETTLE_EVENT_MS)
        request(0)
    }

    fun configurationChanged() {
        if (released) return
        hideAll()
        button = null
        buttonParams = null
        previousIme = null
        movingSince = 0L
        forceUntil = SystemClock.uptimeMillis() + FORCE_SETTLE_MS
        request(EVENT_DELAY_MS)
    }

    fun languageChanged() {
        if (released) return
        button?.contentDescription = strings().getString(R.string.encrypt)
        hideMenu()
        removeHint()
    }

    fun screenOff() {
        if (released) return
        hideAll()
        previousIme = null
        movingSince = 0L
    }

    fun panelsChanged(forget: Boolean) {
        if (released) return
        if (forget) autoContact.reset() else latest?.let(::autoPick)
    }

    fun hideAll() {
        hideButton(animate = false)
        hideMenu()
        removeHint()
    }

    fun release() {
        if (released) return
        released = true
        handler.removeCallbacks(refresh)
        handler.removeCallbacks(hideHint)
        hold.set(null)
        hideAll()
        probes.shutdownNow()
        crypto.shutdownNow()
    }

    private fun settle(duration: Long) {
        settleUntil = maxOf(settleUntil, SystemClock.uptimeMillis() + duration)
    }

    private fun request(delay: Long, full: Boolean = true) {
        if (released) return
        if (full) pendingFull = true
        val at = SystemClock.uptimeMillis() + delay
        if (dueAt != 0L && dueAt <= at) return
        dueAt = at
        handler.removeCallbacks(refresh)
        handler.postAtTime(refresh, at)
    }

    private fun probeNow() {
        if (released) return
        if (probing) {
            stale = true
            return
        }
        val base = latest
        val full = pendingFull || base == null
        pendingFull = false
        probing = true
        val needSpot = !spotLoaded
        probes.execute {
            val result = runCatching { probe(base, full, needSpot) }.getOrNull()
            handler.post {
                probing = false
                if (released) return@post
                apply(result, full)
                if (stale) {
                    stale = false
                    request(0, full = false)
                }
            }
        }
    }

    private fun probe(base: Probe?, full: Boolean, needSpot: Boolean): Probe? {
        if (!AppSettingsStore.settingsAvailable() || !AppSettingsStore.screenOverlay) return null
        if (!power.isInteractive || keyguard.isKeyguardLocked) return null
        val apps = AppSettingsStore.overlayApps()
        if (apps.isEmpty()) return null
        val scene = scene(apps) ?: return null
        if (!full && base != null && base.window == scene.window && base.host == scene.host) return base.with(scene.screen)
        refreshHold(scene.host)
        var field: Long? = null
        var typed = false
        if (AppSettingsStore.screenDecryptAutoContact) {
            runCatching { service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()?.let { node ->
                try {
                    if (node.packageName?.toString() == scene.host && node.isEditable && !node.isPassword) {
                        field = key(node)
                        typed = plainOf(node).isNotBlank()
                    }
                } finally {
                    recycle(node)
                }
            }
        }
        val stored = if (needSpot) LockSpot.decode(AppSettingsStore.screenOverlaySpot) else null
        val dim = AppLock.isCryptoSessionLocked(service)
        val send = AppSettingsStore.screenOverlaySendAfter
        return Probe(scene.window, scene.host, field, typed, dim, send, scene.screen, needSpot, stored)
    }

    private fun refreshHold(host: String) {
        val current = hold.get() ?: return
        if (current.host != host) return
        if (!runCatching { holds(current) }.getOrDefault(false)) hold.compareAndSet(current, null)
    }

    private fun holds(current: Hold): Boolean = focusHolds(current)
        ?: (current.node.refresh() && current.node.isVisibleToUser && plainOf(current.node).trim() == current.text)

    private fun focusHolds(current: Hold): Boolean? {
        val focus = runCatching { service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull() ?: return null
        return try {
            if (focus.isEditable && focus.packageName?.toString() == current.host) {
                plainOf(focus).trim() == current.text
            } else {
                null
            }
        } finally {
            recycle(focus)
        }
    }

    private fun usable(node: AccessibilityNodeInfo): Boolean {
        val reported = node.inputType
        val inputType = if (reported != 0) reported else node.packageName?.let { KeyboardField.inputType(it.toString()) } ?: 0
        return LockRules.suitable(inputType, node.maxTextLength) && writable(node)
    }

    private fun writable(node: AccessibilityNodeInfo): Boolean =
        supports(node, AccessibilityNodeInfo.ACTION_SET_TEXT) ||
            (supports(node, AccessibilityNodeInfo.ACTION_SET_SELECTION) && supports(node, AccessibilityNodeInfo.ACTION_PASTE))

    private fun plainOf(node: AccessibilityNodeInfo): String =
        LockRules.plain(node.text, node.hintText, node.isShowingHintText)

    private fun sealed(text: String): Boolean {
        synchronized(sealedLock) {
            if (text == sealedText) return sealedResult
        }
        val result = ScreenDecryptor.quickCheck(text) &&
            (OwnCipherMarker.matches(text) || runCatching { SignalService.cachedDecryptHit(text) }.getOrNull() != null)
        synchronized(sealedLock) {
            sealedText = text
            sealedResult = result
        }
        return result
    }

    private fun key(node: AccessibilityNodeInfo): Long =
        (node.windowId.toLong() shl 32) or (node.hashCode().toLong() and 0xFFFFFFFFL)

    private fun scene(apps: Set<String>): Scene? {
        val display = displayBounds() ?: return null
        val list = runCatching { service.windows }.getOrNull().orEmpty()
        try {
            hosts.keys.retainAll(list.mapTo(HashSet()) { it.id })
            val chosen = LockWindows.app(list.map { LockWindow(it.id, it.type, it.isFocused, it.isActive) }) ?: return null
            val app = list.first { it.id == chosen.id }
            val host = hostOf(app) ?: return null
            if (host !in apps || host == service.packageName) return null
            val screen = screen(display, list, app) ?: return null
            return Scene(app.id, host, screen)
        } finally {
            list.forEach(::recycle)
        }
    }

    private fun hostOf(window: AccessibilityWindowInfo): String? {
        hosts[window.id]?.let { return it }
        val root = runCatching { window.root }.getOrNull() ?: return null
        val host = try {
            root.packageName?.toString()
        } finally {
            recycle(root)
        }
        if (host != null) hosts[window.id] = host
        return host
    }

    private fun screen(display: LockBounds, list: List<AccessibilityWindowInfo>, app: AccessibilityWindowInfo): Screen? {
        val bars = ArrayList(cutoutBars(display))
        val keyboard = ArrayList<LockBounds>()
        val blockers = ArrayList<LockBounds>()
        var divider: LockBounds? = null
        for (window in list) {
            val rect = Rect()
            window.getBoundsInScreen(rect)
            if (rect.isEmpty || window.id == app.id) continue
            val type = window.type
            val bounds = LockBounds(rect.left, rect.top, rect.right, rect.bottom)
            when {
                type == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> divider = bounds
                ignored(type) -> Unit
                type == AccessibilityWindowInfo.TYPE_INPUT_METHOD -> keyboard.addAll(parts(window, rect))
                else -> {
                    if (window.layer > app.layer && !LockPlacement.bar(display, bounds)) blockers.add(bounds)
                    if (type == AccessibilityWindowInfo.TYPE_SYSTEM) bars.add(bounds)
                }
            }
        }
        val frame = Rect()
        app.getBoundsInScreen(frame)
        val window = LockBounds(frame.left, frame.top, frame.right, frame.bottom)
        val area = LockWindows.pane(LockPlacement.area(display, bars), divider, window) ?: return null
        return Screen(display, area, keyboard, LockPlacement.union(keyboard), blockers)
    }

    private fun ignored(type: Int): Boolean =
        type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY ||
            type == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER ||
            (Build.VERSION.SDK_INT >= 33 && type == AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY)

    private fun displayBounds(): LockBounds? {
        val window = if (Build.VERSION.SDK_INT >= 30) {
            runCatching { wm.maximumWindowMetrics.bounds }.getOrNull()
        } else {
            null
        }
        val bounds = if (window != null) {
            LockBounds(window.left, window.top, window.right, window.bottom)
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            displays.getDisplay(Display.DEFAULT_DISPLAY)?.getRealMetrics(metrics) ?: return null
            LockBounds(0, 0, metrics.widthPixels, metrics.heightPixels)
        }
        return if (bounds.width > 0 && bounds.height > 0) bounds else null
    }

    private fun cutoutBars(display: LockBounds): List<LockBounds> {
        if (Build.VERSION.SDK_INT < 29) return emptyList()
        val cutout = displays.getDisplay(Display.DEFAULT_DISPLAY)?.cutout ?: return emptyList()
        val out = ArrayList<LockBounds>(4)
        with(display) {
            if (cutout.safeInsetTop > 0) out.add(LockBounds(left, top, right, top + cutout.safeInsetTop))
            if (cutout.safeInsetBottom > 0) out.add(LockBounds(left, bottom - cutout.safeInsetBottom, right, bottom))
            if (cutout.safeInsetLeft > 0) out.add(LockBounds(left, top, left + cutout.safeInsetLeft, bottom))
            if (cutout.safeInsetRight > 0) out.add(LockBounds(right - cutout.safeInsetRight, top, right, bottom))
        }
        return out
    }

    private fun parts(window: AccessibilityWindowInfo, bounds: Rect): List<LockBounds> {
        val whole = listOf(LockBounds(bounds.left, bounds.top, bounds.right, bounds.bottom))
        if (Build.VERSION.SDK_INT < 30) return whole
        val region = Region()
        window.getRegionInScreen(region)
        val out = ArrayList<LockBounds>()
        val iterator = RegionIterator(region)
        val part = Rect()
        while (iterator.next(part)) out.add(LockBounds(part.left, part.top, part.right, part.bottom))
        return out.ifEmpty { whole }
    }

    private fun apply(probe: Probe?, full: Boolean) {
        val now = SystemClock.uptimeMillis()
        if (probe != null && !spotLoaded && probe.spotRead) {
            spot = probe.storedSpot
            spotLoaded = true
        }
        track(probe?.field)
        latest = probe
        if (probe != null && probe.send != sendBadge) {
            sendBadge = probe.send
            button?.invalidate()
        }
        val screen = probe?.screen
        val ime = screen?.ime
        val moving = screen != null && LockPlacement.moving(screen.display, ime, previousIme)
        previousIme = ime
        movingSince = if (!moving) 0L else if (movingSince == 0L) now else movingSince
        val settled = !moving || now - movingSince >= MAX_SETTLE_MS
        if (screen != null) lastScreen = screen
        probe?.let(::autoPick)
        val target = when {
            probe == null || held(probe) -> null
            settled -> target(probe)
            else -> target(probe)?.takeIf { buttonVisible && it[0] == shownLeft && it[1] == shownTop }
        }
        when {
            probe == null -> hideButton(animate = true)
            dragging -> Unit
            target == null -> hideButton(animate = true)
            else -> showButton(target[0], target[1])
        }
        val seen = Seen(probe?.window, ime, target?.let { (it[0].toLong() shl 32) or (it[1].toLong() and 0xFFFFFFFFL) })
        val changed = seen != lastSeen
        lastSeen = seen
        plan(now, settled, changed, full)
    }

    private fun track(key: Long?) {
        if (key == fieldKey) return
        fieldKey = key
        hideMenu()
        if (key != null) {
            autoContact.startSession()
            manualPick = false
        }
    }

    private fun held(probe: Probe): Boolean = hold.get()?.host == probe.host

    private fun target(probe: Probe): IntArray? {
        if (!spotLoaded) return null
        val area = probe.screen.area
        val current = spot ?: LockSpot.default(systemRtl())
        val left = LockPlacement.left(current, area, size, density)
        val floor = LockPlacement.floor(area, probe.screen.keyboard, left, size)
        if (!LockPlacement.fits(area, floor, size)) return null
        val top = LockPlacement.top(current, area, floor, size, density)
        if (LockPlacement.blocked(left, top, size, probe.screen.blockers)) return null
        return intArrayOf(left, top)
    }

    private fun plan(now: Long, settled: Boolean, changed: Boolean, full: Boolean) {
        when {
            !settled -> request(SETTLE_STEP_MS, full = false)
            !full -> request(0)
            now < forceUntil && !buttonVisible -> request(FORCE_STEP_MS)
            now < settleUntil && changed -> request(SETTLE_STEP_MS)
            latest?.let(::held) == true -> request(WATCH_MS)
            buttonVisible -> request(IDLE_WATCH_MS)
        }
    }

    private fun systemRtl(): Boolean {
        val locale = Resources.getSystem().configuration.locales[0] ?: return false
        return TextUtils.getLayoutDirectionFromLocale(locale) == View.LAYOUT_DIRECTION_RTL
    }

    private fun autoPick(probe: Probe) {
        if (probe.field == null || manualPick || probe.dim || !AppSettingsStore.screenDecryptAutoContact) return
        val known = SignalService.recipients()
        val targets = ScreenDecryptService.panelTargets(probe.host)
            .filterTo(HashSet()) { target -> known.any { it.chat == target } }
        val seen = autoContact.next(targets) { probe.typed } ?: return
        val profileId = SignalService.currentID.value
        crypto.execute {
            if (AppSettingsStore.keyboardContact(profileId) == seen) return@execute
            AppSettingsStore.setKeyboardContact(profileId, seen)
            ScreenDecryptService.onContactChosen?.invoke(profileId, seen)
        }
    }

    private fun showButton(left: Int, top: Int) {
        val view = button ?: LockButton(service).also { button = it }
        val params = buttonParams ?: windowParams(
            size + pad * 2, size + pad * 2, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        ).also { buttonParams = it }
        if (!attached) {
            stopMove()
            setPosition(params, left, top)
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            view.animate().cancel()
            view.alpha = 0f
            runCatching {
                wm.addView(view, params)
                attached = true
                hiding = false
                fade(view, targetAlpha(), FADE_IN_MS)
                reportShown(true)
            }
            return
        }
        if (hiding) {
            hiding = false
            stopMove()
            setPosition(params, left, top)
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            runCatching { wm.updateViewLayout(view, params) }
            fade(view, targetAlpha(), FADE_IN_MS)
            reportShown(true)
            return
        }
        if (left != shownLeft || top != shownTop) moveTo(left, top)
        restyle()
    }

    private fun hideButton(animate: Boolean) {
        dragging = false
        hideMenu()
        val view = button ?: return
        if (!attached) return
        view.cancelGesture()
        stopMove()
        if (!animate) {
            view.animate().cancel()
            runCatching { wm.removeView(view) }
            attached = false
            hiding = false
            reportShown(false)
            return
        }
        if (hiding) return
        hiding = true
        reportShown(false)
        buttonParams?.let { params ->
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            runCatching { wm.updateViewLayout(view, params) }
        }
        view.animate().cancel()
        view.animate().alpha(0f).setDuration(FADE_OUT_MS).withEndAction {
            if (hiding && attached && button === view) {
                runCatching { wm.removeView(view) }
                attached = false
                hiding = false
            }
        }.start()
    }

    private fun reportShown(shown: Boolean) {
        if (shown == reportedShown) return
        reportedShown = shown
        onShown(shown)
    }

    private fun setPosition(params: WindowManager.LayoutParams, left: Int, top: Int) {
        params.x = left - pad
        params.y = top - pad
        shownLeft = left
        shownTop = top
    }

    private fun moveTo(left: Int, top: Int) {
        val view = button ?: return
        val params = buttonParams ?: return
        stopMove()
        val fromX = params.x
        val fromY = params.y
        val toX = left - pad
        val toY = top - pad
        shownLeft = left
        shownTop = top
        mover = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = MOVE_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { animation ->
                val fraction = animation.animatedFraction
                params.x = fromX + ((toX - fromX) * fraction).roundToInt()
                params.y = fromY + ((toY - fromY) * fraction).roundToInt()
                if (attached) runCatching { wm.updateViewLayout(view, params) }
            }
            start()
        }
    }

    private fun stopMove() {
        mover?.cancel()
        mover = null
    }

    private fun fade(view: View, alpha: Float, duration: Long) {
        view.animate().cancel()
        view.animate().alpha(alpha).setDuration(duration).start()
    }

    private fun targetAlpha(): Float = when {
        latest?.dim == true -> DIM_ALPHA
        busy -> BUSY_ALPHA
        else -> 1f
    }

    private fun restyle() {
        val view = button ?: return
        if (!buttonVisible) return
        val target = targetAlpha()
        if (view.alpha != target) fade(view, target, FADE_IN_MS)
    }

    private fun tapped() {
        if (busy || dragging || !buttonVisible) return
        val probe = latest ?: return
        button?.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        hideMenu()
        if (probe.dim) {
            flash(Outcome(R.string.kb_locked, true))
            return
        }
        busy = true
        restyle()
        val host = probe.host
        val window = probe.window
        val send = sendBadge
        val keyboardTop = probe.screen.ime?.top ?: 0
        val before = hold.get()
        crypto.execute {
            val outcome = runCatching { encryptField(host, window, send) }.getOrElse { Outcome(R.string.encrypt_failed, true) }
            val queued = hold.get()?.takeIf { send && it !== before && it.host == host }
            handler.post {
                busy = false
                if (released) return@post
                restyle()
                if (hold.get()?.host == host) hideButton(animate = true)
                outcome?.let(::flash)
                queued?.let { sendSoon(it, keyboardTop, 0) }
                settle(SETTLE_EVENT_MS)
                request(0)
            }
        }
    }

    private fun sendSoon(target: Hold, keyboardTop: Int, attempt: Int) {
        handler.postDelayed({
            if (!released && hold.get() === target) {
                crypto.execute {
                    if (hold.get() !== target || focusHolds(target) == false) return@execute
                    val outcome = ScreenDecryptService.sendInFocusedApp(target.text, keyboardTop, target.host)
                    if ((outcome == SendOutcome.NOT_FOUND || outcome == SendOutcome.IDLE) && attempt + 1 < SEND_ATTEMPTS) {
                        handler.post { sendSoon(target, keyboardTop, attempt + 1) }
                    }
                }
            }
        }, SEND_STEP_MS)
    }

    private fun encryptField(host: String, window: Int, send: Boolean): Outcome? {
        if (AppLock.isCryptoSessionLocked(service)) return Outcome(R.string.kb_locked, true)
        val node = field(host, window) ?: return Outcome(R.string.overlay_no_field, true)
        var held = false
        try {
            if (node.isPassword || !usable(node)) return Outcome(R.string.overlay_no_field, true)
            val focused = node.isFocused
            val plain = plainOf(node)
            when (LockRules.check(plain, node.maxTextLength, ::sealed)) {
                LockRules.Field.EMPTY -> return Outcome(R.string.kb_nothing_to_encrypt, true)
                LockRules.Field.SEALED -> {
                    hold.set(Hold(host, node, plain.trim()))
                    held = true
                    return if (send) null else Outcome(R.string.overlay_already_encrypted, true)
                }
                LockRules.Field.TOO_LONG -> return Outcome(R.string.overlay_too_long, true)
                LockRules.Field.READY -> Unit
            }
            runCatching { SignalService.ensureInitialized() }
            val contact = recipient(SignalService.recipients(), SignalService.currentID.value)
                ?: return Outcome(R.string.kb_no_contacts, true)
            val stegoWanted = AppSettingsStore.resolvedStegoLanguage() != null
            val sealed = runCatching { SignalService.encryptTo(plain, contact.chat) }
                .getOrElse { return failure(it) }
            return when (place(node, plain, sealed.armored, focused)) {
                Placed.DONE -> {
                    hold.set(Hold(host, node, sealed.armored.trim()))
                    held = true
                    if (stegoWanted && !sealed.hidden) Outcome(R.string.kb_stego_unavailable, true)
                    else Outcome(R.string.overlay_encrypted_for, false, contact.name)
                }
                Placed.CHANGED -> Outcome(R.string.kb_field_changed, true)
                Placed.TOO_LONG -> Outcome(R.string.overlay_too_long_copied, true)
                Placed.COPIED -> Outcome(R.string.overlay_paste, true)
            }
        } finally {
            if (!held) recycle(node)
        }
    }

    private fun field(host: String, window: Int): AccessibilityNodeInfo? {
        val focus = runCatching { service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        if (focus != null) {
            if (focus.packageName?.toString() == host && focus.isEditable && focus.isVisibleToUser) return focus
            recycle(focus)
        }
        return soleField(host, window)
    }

    private fun soleField(host: String, window: Int): AccessibilityNodeInfo? {
        val list = runCatching { service.windows }.getOrNull().orEmpty()
        val root = try {
            list.firstOrNull { it.id == window }?.let { runCatching { it.root }.getOrNull() }
        } finally {
            list.forEach(::recycle)
        }
        if (root == null) return null
        if (root.packageName?.toString() != host) {
            recycle(root)
            return null
        }
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(root)
        var found: AccessibilityNodeInfo? = null
        var visited = 0
        var undecided = false
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (undecided || ++visited > MAX_FIELD_NODES) {
                undecided = true
                recycle(node)
                continue
            }
            if (node.isEditable && node.isVisibleToUser && !node.isPassword) {
                if (found == null) {
                    found = node
                } else {
                    undecided = true
                    recycle(node)
                }
                continue
            }
            for (i in 0 until node.childCount) runCatching { node.getChild(i) }.getOrNull()?.let(queue::addLast)
            recycle(node)
        }
        if (!undecided) return found
        found?.let(::recycle)
        return null
    }

    private fun failure(error: Throwable): Outcome = Outcome(
        when {
            error is NoSessionForContactException -> R.string.session_lost
            error is StorageUnavailableException || runCatching { SecureStore.keysLocked() }.getOrDefault(false) ->
                R.string.storage_unavailable
            else -> R.string.encrypt_failed
        },
        true,
    )

    private fun recipient(recipients: List<SignalService.Recipient>, profileId: String): SignalService.Recipient? {
        if (recipients.isEmpty()) return null
        val saved = AppSettingsStore.keyboardContact(profileId)
        return recipients.firstOrNull { it.chat == saved } ?: recipients.firstOrNull { !it.group } ?: recipients.first()
    }

    private fun place(node: AccessibilityNodeInfo, original: String, armored: String, focused: Boolean): Placed {
        if (!node.refresh() || (focused && !node.isFocused) || plainOf(node) != original) {
            ClipboardGuard.copy(service, armored)
            return Placed.CHANGED
        }
        if (node.maxTextLength in 1 until armored.length) {
            ClipboardGuard.copy(service, armored)
            return Placed.TOO_LONG
        }
        if (supports(node, AccessibilityNodeInfo.ACTION_SET_TEXT)) {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, armored)
            }
            if (perform(node, AccessibilityNodeInfo.ACTION_SET_TEXT, args) && settle(node, armored)) return Placed.DONE
        }
        val now = if (node.refresh()) plainOf(node) else null
        if (now != null && now.trim() == armored.trim()) return Placed.DONE
        ClipboardGuard.copy(service, armored)
        if (now != original) return Placed.CHANGED
        if (supports(node, AccessibilityNodeInfo.ACTION_SET_SELECTION) &&
            supports(node, AccessibilityNodeInfo.ACTION_PASTE)
        ) {
            if (!node.isFocused) perform(node, AccessibilityNodeInfo.ACTION_FOCUS, null)
            val selection = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, original.length)
            }
            if (perform(node, AccessibilityNodeInfo.ACTION_SET_SELECTION, selection) &&
                perform(node, AccessibilityNodeInfo.ACTION_PASTE, null)
            ) {
                if (settle(node, armored)) {
                    ClipboardGuard.clearIfOurs(service, armored)
                    return Placed.DONE
                }
                return Placed.CHANGED
            }
        }
        return Placed.COPIED
    }

    private fun supports(node: AccessibilityNodeInfo, action: Int): Boolean =
        node.actionList.any { it.id == action }

    private fun perform(node: AccessibilityNodeInfo, action: Int, args: Bundle?): Boolean =
        runCatching { node.performAction(action, args) }.getOrDefault(false)

    private fun settle(node: AccessibilityNodeInfo, expected: String): Boolean {
        val target = expected.trim()
        val deadline = SystemClock.uptimeMillis() + PLACE_SETTLE_MS
        while (true) {
            if (node.refresh() && plainOf(node).trim() == target) return true
            if (SystemClock.uptimeMillis() >= deadline) return false
            Thread.sleep(PLACE_POLL_MS)
        }
    }

    private fun longPressed() {
        if (busy || dragging || !buttonVisible) return
        val probe = latest ?: return
        removeHint()
        if (probe.dim) {
            flash(Outcome(R.string.kb_locked, true))
            return
        }
        crypto.execute {
            runCatching { SignalService.ensureInitialized() }
            val locked = AppLock.isCryptoSessionLocked(service)
            val contacts = if (locked) emptyList() else SignalService.recipients()
            val profileId = SignalService.currentID.value
            val chosen = if (locked) null else recipient(contacts, profileId)?.chat
            handler.post {
                if (released || !buttonVisible || dragging) return@post
                when {
                    locked -> flash(Outcome(R.string.kb_locked, true))
                    contacts.isEmpty() -> flash(Outcome(R.string.kb_no_contacts, true))
                    else -> showMenu(profileId, contacts, chosen)
                }
            }
        }
    }

    private fun choose(profileId: String, contact: SignalService.Recipient) {
        manualPick = true
        hideMenu()
        crypto.execute {
            AppSettingsStore.setKeyboardContact(profileId, contact.chat)
            ScreenDecryptService.onContactChosen?.invoke(profileId, contact.chat)
        }
    }

    private fun dragStarted() {
        val params = buttonParams ?: return
        stopMove()
        dragging = true
        dragLeft = params.x + pad
        dragTop = params.y + pad
        shownLeft = dragLeft
        shownTop = dragTop
        hideMenu()
        removeHint()
    }

    private fun dragged(dx: Int, dy: Int) {
        val screen = latest?.screen ?: return
        val view = button ?: return
        val params = buttonParams ?: return
        if (!dragging || !buttonVisible) return
        val left = LockPlacement.clampLeft(dragLeft + dx, screen.area, size)
        val floor = LockPlacement.floor(screen.area, screen.keyboard, left, size)
        val top = LockPlacement.clampTop(dragTop + dy, screen.area, floor, size)
        if (left == shownLeft && top == shownTop) return
        setPosition(params, left, top)
        runCatching { wm.updateViewLayout(view, params) }
    }

    private fun dragEnded() {
        if (!dragging) return
        dragging = false
        val screen = latest?.screen
        if (screen != null && buttonVisible) {
            val floor = LockPlacement.floor(screen.area, screen.keyboard, shownLeft, size)
            val placed = LockPlacement.spot(shownLeft, shownTop, screen.area, floor, size, density)
            spot = placed
            spotLoaded = true
            val encoded = placed.encode()
            crypto.execute { AppSettingsStore.screenOverlaySpot = encoded }
        }
        request(0)
    }

    private fun secureFlag(): Int =
        if (AppSettingsStore.privacyShield) WindowManager.LayoutParams.FLAG_SECURE else 0

    private fun flash(outcome: Outcome) {
        removeHint()
        val screen = lastScreen ?: return
        val area = screen.area
        val ctx = strings()
        val text = if (outcome.arg != null) ctx.getString(outcome.message, outcome.arg) else ctx.getString(outcome.message)
        val palette = Palette(dark)
        val view = TextView(service).apply {
            this.text = text
            setTextColor(if (outcome.error) palette.error else palette.ink)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(14), dp(9), dp(14), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(palette.panel)
                setStroke(dp(1), palette.stroke)
            }
            maxWidth = minOf(dp(HINT_MAX_DP), area.width - dp(MARGIN_DP) * 2).coerceAtLeast(dp(120))
        }
        guard(view)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(area.width, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val (x, y) = nearButton(view.measuredWidth, view.measuredHeight, screen)
        val params = windowParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                secureFlag(),
        ).apply {
            this.x = x
            this.y = y
        }
        runCatching {
            wm.addView(view, params)
            hint = view
            handler.postDelayed(hideHint, if (outcome.error) HINT_ERROR_MS else HINT_MS)
        }
    }

    private fun removeHint() {
        handler.removeCallbacks(hideHint)
        hint?.let { runCatching { wm.removeView(it) } }
        hint = null
    }

    private fun showMenu(profileId: String, contacts: List<SignalService.Recipient>, chosen: String?) {
        hideMenu()
        val screen = latest?.screen ?: return
        val palette = Palette(dark)
        val rowHeight = dp(MENU_ROW_DP)
        val list = LinearLayout(service).apply { orientation = LinearLayout.VERTICAL }
        for (contact in contacts) {
            val current = contact.chat == chosen
            val row = LinearLayout(service).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = rowHeight
                setPadding(dp(16), 0, dp(14), 0)
                background = StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_pressed), GradientDrawable().apply { setColor(palette.pressed) })
                    addState(intArrayOf(), GradientDrawable().apply { setColor(Color.TRANSPARENT) })
                }
                isClickable = true
                isFocusable = false
                filterTouchesWhenObscured = true
                setOnClickListener { choose(profileId, contact) }
            }
            row.addView(
                TextView(service).apply {
                    text = contact.name
                    setTextColor(if (current) palette.accent else palette.ink)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    if (current) setTypeface(typeface, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    if (contact.group) {
                        androidx.core.content.ContextCompat.getDrawable(service, R.drawable.ic_group)?.mutate()?.let { icon ->
                            icon.setTint(if (current) palette.accent else palette.ink)
                            icon.setBounds(0, 0, dp(16), dp(16))
                            setCompoundDrawablesRelative(icon, null, null, null)
                            compoundDrawablePadding = dp(8)
                        }
                    }
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            row.addView(
                TextView(service).apply {
                    text = if (current) "✓" else ""
                    setTextColor(palette.accent)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    setPadding(dp(12), 0, 0, 0)
                },
            )
            list.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, rowHeight))
        }
        val area = screen.area
        val floor = LockPlacement.floor(area, screen.keyboard, shownLeft, size)
        val roomAbove = shownTop - area.top - dp(MARGIN_DP) * 2
        val roomBelow = floor - (shownTop + size) - dp(MARGIN_DP) * 2
        val room = maxOf(roomAbove, roomBelow, rowHeight)
        val height = minOf(rowHeight * contacts.size, rowHeight * MENU_ROWS + rowHeight / 2, room)
        val width = minOf(dp(MENU_WIDTH_DP), area.width - dp(MARGIN_DP) * 2)
        val panel = ScrollView(service).apply {
            isVerticalScrollBarEnabled = contacts.size > MENU_ROWS
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(palette.panel)
                setStroke(dp(1), palette.stroke)
            }
            clipToOutline = true
            elevation = dp(6).toFloat()
            addView(list)
        }
        val root = object : FrameLayout(service) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    hideMenu()
                    return true
                }
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            setPadding(pad, pad, pad, pad)
            addView(panel, FrameLayout.LayoutParams(width, height))
        }
        guard(root)
        val (x, y) = nearButton(width, height, screen)
        val params = windowParams(
            width + pad * 2,
            height + pad * 2,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or secureFlag(),
        ).apply {
            this.x = x - pad
            this.y = y - pad
        }
        runCatching {
            wm.addView(root, params)
            menu = root
        }
    }

    private fun hideMenu() {
        menu?.let { runCatching { wm.removeView(it) } }
        menu = null
    }

    private fun nearButton(width: Int, height: Int, screen: Screen): Pair<Int, Int> {
        val area = screen.area
        val margin = dp(MARGIN_DP)
        val floor = LockPlacement.floor(area, screen.keyboard, shownLeft, size)
        val minX = area.left + margin
        val maxX = (area.right - margin - width).coerceAtLeast(minX)
        val x = (shownLeft + size / 2 - width / 2).coerceIn(minX, maxX)
        val above = shownTop - margin - height
        val below = shownTop + size + margin
        val y = when {
            above >= area.top + margin -> above
            below + height <= floor - margin -> below
            else -> area.top + margin
        }
        return x to y
    }

    private fun windowParams(width: Int, height: Int, flags: Int): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            if (Build.VERSION.SDK_INT >= 30) {
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }

    private fun guard(view: View) {
        if (Build.VERSION.SDK_INT >= 30) {
            view.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
        if (Build.VERSION.SDK_INT >= 34) {
            view.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
        } else {
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
    }

    private fun dp(value: Int): Int = (value * density).roundToInt()

    @Suppress("DEPRECATION")
    private fun recycle(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < 33) runCatching { node.recycle() }
    }

    @Suppress("DEPRECATION")
    private fun recycle(window: AccessibilityWindowInfo) {
        if (Build.VERSION.SDK_INT < 33) runCatching { window.recycle() }
    }

    private class Palette(dark: Boolean) {
        val accent = Color.parseColor(if (dark) "#6B85FA" else "#3749C2")
        val ink = Color.parseColor(if (dark) "#F2F5FA" else "#12141A")
        val panel = Color.parseColor(if (dark) "#1B2030" else "#FFFFFF")
        val stroke = Color.parseColor(if (dark) "#33FFFFFF" else "#1F12141A")
        val pressed = Color.parseColor(if (dark) "#1FFFFFFF" else "#1412141A")
        val error = Color.parseColor(if (dark) "#FF8A80" else "#C62828")
    }

    private inner class LockButton(context: Context) : View(context) {
        private val palette = Palette(dark)
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.accent }
        private val pressedFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.blendARGB(palette.accent, Color.BLACK, 0.18f)
        }
        private val icon = ContextCompat.getDrawable(context, R.drawable.ic_kb_lock)?.mutate()
        private val badgeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val badgeRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = BADGE_RING_DP * density
            color = palette.accent
        }
        private val plane = ContextCompat.getDrawable(context, R.drawable.ic_kb_send)?.mutate()?.apply {
            setTint(palette.accent)
        }
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private val longPress = Runnable { fireLongPress() }
        private var downX = 0f
        private var downY = 0f
        private var moved = false
        private var longFired = false
        private var aborted = false

        init {
            isClickable = true
            isLongClickable = true
            isFocusable = false
            filterTouchesWhenObscured = true
            contentDescription = strings().getString(R.string.encrypt)
            elevation = dp(ELEVATION_DP).toFloat()
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(pad, pad, pad + size, pad + size)
                }
            }
            if (Build.VERSION.SDK_INT >= 30) {
                importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            }
            if (Build.VERSION.SDK_INT >= 34) {
                setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
            } else {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(size + pad * 2, size + pad * 2)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (Build.VERSION.SDK_INT >= 29) systemGestureExclusionRects = listOf(Rect(0, 0, w, h))
        }

        override fun drawableStateChanged() {
            super.drawableStateChanged()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val radius = size / 2f
            canvas.drawCircle(pad + radius, pad + radius, radius, if (isPressed) pressedFill else fill)
            icon?.let {
                val glyph = (size * ICON_RATIO).roundToInt()
                val left = pad + (size - glyph) / 2
                val top = pad + (size - glyph) / 2
                it.setBounds(left, top, left + glyph, top + glyph)
                it.draw(canvas)
            }
            if (sendBadge) drawBadge(canvas)
        }

        private fun drawBadge(canvas: Canvas) {
            val half = dp(BADGE_DP) / 2f
            val x = if (layoutDirection == LAYOUT_DIRECTION_RTL) pad + half else pad + size - half
            val y = pad + size - half
            canvas.drawCircle(x, y, half, badgeFill)
            canvas.drawCircle(x, y, half - badgeRing.strokeWidth / 2f, badgeRing)
            plane?.let {
                it.setBounds((x - half).roundToInt(), (y - half).roundToInt(), (x + half).roundToInt(), (y + half).roundToInt())
                it.draw(canvas)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    moved = false
                    longFired = false
                    aborted = false
                    isPressed = true
                    postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_POINTER_DOWN -> abort()
                MotionEvent.ACTION_MOVE -> if (!aborted) {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!moved && dx * dx + dy * dy > slop.toFloat() * slop) {
                        moved = true
                        longFired = false
                        removeCallbacks(longPress)
                        isPressed = false
                        dragStarted()
                    }
                    if (moved) dragged(dx.roundToInt(), dy.roundToInt())
                }
                MotionEvent.ACTION_UP -> {
                    removeCallbacks(longPress)
                    isPressed = false
                    when {
                        moved -> {
                            dragged((event.rawX - downX).roundToInt(), (event.rawY - downY).roundToInt())
                            dragEnded()
                        }
                        !aborted && !longFired -> performClick()
                    }
                    moved = false
                }
                MotionEvent.ACTION_CANCEL -> abort()
            }
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            tapped()
            return true
        }

        override fun performLongClick(): Boolean {
            super.performLongClick()
            longPressed()
            return true
        }

        fun cancelGesture() {
            removeCallbacks(longPress)
            isPressed = false
            moved = false
            aborted = true
        }

        private fun fireLongPress() {
            if (moved || aborted) return
            longFired = true
            isPressed = false
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            performLongClick()
        }

        private fun abort() {
            removeCallbacks(longPress)
            isPressed = false
            if (moved) dragEnded()
            moved = false
            aborted = true
        }
    }

    private companion object {
        const val BUTTON_DP = 48
        const val SHADOW_DP = 6
        const val ELEVATION_DP = 4
        const val MARGIN_DP = 8
        const val ICON_RATIO = 0.46f
        const val BADGE_DP = 16
        const val BADGE_RING_DP = 1.5f
        const val HINT_MAX_DP = 300
        const val MENU_WIDTH_DP = 260
        const val MENU_ROW_DP = 48
        const val MENU_ROWS = 5
        const val EVENT_DELAY_MS = 30L
        const val SETTLE_STEP_MS = 50L
        const val SETTLE_EVENT_MS = 600L
        const val FORCE_STEP_MS = 100L
        const val FORCE_SETTLE_MS = 1_500L
        const val MAX_SETTLE_MS = 1_500L
        const val WATCH_MS = 400L
        const val IDLE_WATCH_MS = 1_000L
        const val SEND_STEP_MS = 250L
        const val SEND_ATTEMPTS = 7
        const val FADE_IN_MS = 70L
        const val FADE_OUT_MS = 50L
        const val MOVE_MS = 180L
        const val HINT_MS = 2_400L
        const val HINT_ERROR_MS = 3_600L
        const val PLACE_SETTLE_MS = 700L
        const val PLACE_POLL_MS = 35L
        const val MAX_FIELD_NODES = 600
        const val DIM_ALPHA = 0.45f
        const val BUSY_ALPHA = 0.6f
    }
}
