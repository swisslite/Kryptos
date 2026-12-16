package com.kryptos.android.keyboard

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.inputmethodservice.InputMethodService
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.text.method.LinkMovementMethod
import android.text.method.ScrollingMovementMethod
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.Window
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import com.kryptos.android.R
import com.kryptos.android.core.CachePurge
import com.kryptos.android.core.ExpiringCache
import com.kryptos.android.core.TaskQueue
import com.kryptos.android.core.sha256Hex
import com.kryptos.android.signal.AppSettingsStore
import com.kryptos.android.signal.DecryptCacheKey
import com.kryptos.android.signal.OwnCipherMarker
import com.kryptos.android.screen.ScreenDecryptService
import com.kryptos.android.screen.SendOutcome
import com.kryptos.android.signal.SignalService
import com.kryptos.android.signal.SignalWire
import com.kryptos.android.store.SecureStore
import com.kryptos.android.ui.FileSendActivity
import com.kryptos.android.ui.MessageLinks
import com.kryptos.android.ui.clipboardText
import com.kryptos.android.ui.copyCipher
import kotlin.math.abs

class KryptosImeService : InputMethodService() {

    override fun attachBaseContext(newBase: Context) {
        com.kryptos.android.store.SecureStore.init(newBase)
        super.attachBaseContext(newBase)
        localizeResources()
    }

    private var resourcesLanguage: String? = null
    private var localizedResources: Resources? = null

    override fun getResources(): Resources = localizedResources ?: super.getResources()

    private fun localizeResources(): Boolean {
        val language = runCatching { AppSettingsStore.storedLanguage() }.getOrDefault("auto")
        if (language == resourcesLanguage) return false
        resourcesLanguage = language
        localizedResources = runCatching { com.kryptos.android.AppLanguage.wrapLtr(baseContext).resources }.getOrNull()
        return true
    }

    private val serviceInflater: LayoutInflater by lazy {
        LayoutInflater.from(baseContext).cloneInContext(this)
    }

    override fun getSystemService(name: String): Any? =
        if (name == LAYOUT_INFLATER_SERVICE) serviceInflater else super.getSystemService(name)

    private var selectedFingerprint: String? = null
    private var selectedProfileId: String? = null
    private val autoContact = AutoContact()
    private var shiftState = 1
    private var autoShifted = false
    private var lastShiftTap = 0L
    private var lastSpaceTap = 0L
    private var lastPunctTap = 0L
    private var langCode = "en"
    private var enabledLangs = listOf("en")
    private val langOrder = listOf("de", "en", "es", "pt", "ru", "fa", "zh")
    private var otherKeyboards: List<OtherKeyboard> = emptyList()
    private var keyboardIds: List<String> = emptyList()
    private var symbols = false
    private var symPage = 0

    private var pinyin = ""
    private var candidates: List<PinyinCandidate> = emptyList()
    private var composeOn = false
    private var composeForced = false
    private var fieldSize = AppSettingsStore.FieldSize.SMALL
    private var splitKeys = false
    private lateinit var panelColumn: LinearLayout
    private var draft = ""
    private var caret = 0

    private var haptics = true
    private var vibration = AppSettingsStore.Vibration.LIGHT
    private var sounds = true
    private var secureKb = false
    private var autoDecrypt = true
    private var suggestionsOn = true
    private var autocorrectOn = true
    private var autoCapsOn = true
    private var emojiOn = true
    private var punctOn = true
    private var punctDoubleOn = false
    private var keySize = AppSettingsStore.KeySize.MEDIUM
    private var keyDimensions = AppSettingsStore.KeyDimensions.MEDIUM
    private var keyPreview = true
    private var sendAfterEncrypt = false
    private var voiceOn = false
    private var filesOn = false

    private data class AutoFix(val original: String, val corrected: String, val separator: String, val at: Long)
    private var lastAutoFix: AutoFix? = null

    private var pendingFixTyped: String? = null
    private var committedCipherTail: String? = null

    private var suggestionsStamp: List<Any?>? = null

    private var emojiOpen = false
    private var emojiCategory = 0
    private var passwordField = false
    private var noLearningField = false
    private var noSuggestionsField = false
    private val noLearning: Boolean get() = composeOn || passwordField || noLearningField || noSuggestionsField
    private val typingAidsAllowed: Boolean get() = !passwordField && !noSuggestionsField
    private var returnAction: Int? = null

    private val handler = Handler(Looper.getMainLooper())
    private val crypto = TaskQueue("kryptos-ime-crypto")
    private val suggest = TaskQueue("kryptos-ime-suggest")
    private var encryptInFlight = false
    private var hostEdited = false
    private var inputSession = 0
    private val recipients: List<SignalService.Recipient> get() = SignalService.recipients()

    private lateinit var rootFrame: FrameLayout
    private lateinit var status: TextView
    private lateinit var composeRow: LinearLayout
    private lateinit var composeCard: LinearLayout
    private lateinit var composeGap: LinearLayout
    private var composeToggle: FrameLayout? = null
    private lateinit var draftView: DraftTextView
    private var clearAction: TextView? = null
    private lateinit var profileChip: LinearLayout
    private lateinit var profileChipText: TextView
    private lateinit var contactChip: LinearLayout
    private lateinit var contactChipText: TextView
    private lateinit var clipDot: View
    private var sendBadge: ImageView? = null
    private var voiceButton: View? = null
    private var fileButton: View? = null
    private var decryptButton: View? = null
    private var encryptButton: View? = null
    private var barFit = BarFit.ROOMY
    private var voiceTarget: FieldToken? = null
    private var voiceActive = false
    private var voiceSupported = false
    private var voiceStyled: Boolean? = null
    private var micIdleBackground: StateListDrawable? = null
    private var micActiveBackground: StateListDrawable? = null
    private var voiceLead = ""
    private var voiceDraftAt = 0
    private var voiceDraftLen = 0
    private var voice: VoiceInput? = null
    private val voiceModelAsked = mutableSetOf<String>()
    private lateinit var keyGrid: KeyGridView
    private lateinit var keyArea: FrameLayout
    private var keyAreaInsets = Rect()
    private lateinit var suggestionBar: LinearLayout
    private lateinit var barMiddle: FrameLayout
    private lateinit var pinyinBar: LinearLayout
    private lateinit var pinyinPreedit: TextView
    private lateinit var pinyinRow: LinearLayout
    private val suggestionSlots = arrayOfNulls<TextView>(3)
    private val suggestionDividers = arrayOfNulls<View>(2)
    private var emojiPanel: LinearLayout? = null
    private var emojiGrid: LinearLayout? = null
    private var emojiEmpty: TextView? = null
    private var emojiTabs: LinearLayout? = null
    private var emojiAbc: TextView? = null
    private lateinit var revealOverlay: FrameLayout
    private lateinit var menuOverlay: FrameLayout
    private lateinit var menuList: LinearLayout
    private lateinit var revealCard: LinearLayout
    private lateinit var revealTitle: TextView
    private lateinit var revealText: TextView
    private var keyPopup: PopupWindow? = null
    private var keyPopupText: TextView? = null
    private var commaPopup: PopupWindow? = null
    private var commaRow: LinearLayout? = null
    private var commaItem: CommaMenuItem? = null
    private var commaPointer = -1
    private var commaLeft = 0f
    private var commaRight = 0f
    private var altPopup: PopupWindow? = null
    private var altRow: LinearLayout? = null
    private var altItems: List<TextView> = emptyList()
    private var altChars: List<String> = emptyList()
    private var altPointer = -1
    private var altIndex = -1
    private var altLeft = 0f
    private var altStep = 0f

    private val clipboardManager get() = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        updateClipDot()
        if (autoDecrypt) autoDecryptClipboard(freshCopy = true)
    }

    private class Palette(val dark: Boolean) {
        val bg = Color.parseColor(if (dark) "#14161C" else "#E8EAF1")
        val key = Color.parseColor(if (dark) "#3B4050" else "#FFFFFF")
        val keyFn = Color.parseColor(if (dark) "#262B37" else "#CBD0DB")
        val keyShadow = Color.parseColor(if (dark) "#66000000" else "#33000000")
        val text = Color.parseColor(if (dark) "#F2F5FA" else "#12141A")
        val textSecondary = Color.parseColor(if (dark) "#94FFFFFF" else "#8712141A")
        val accent = Color.parseColor(if (dark) "#6B85FA" else "#3749C2")
        val accentSoft = Color.parseColor(if (dark) "#336B85FA" else "#243749C2")
        val panel = Color.parseColor(if (dark) "#262B37" else "#FFFFFF")
        val fieldFill = Color.parseColor(if (dark) "#1AFFFFFF" else "#0F000000")
        val ok = Color.parseColor(if (dark) "#33B873" else "#2BA467")
        val err = Color.parseColor(if (dark) "#FF6B75" else "#C72E38")
        val hairline = Color.parseColor(if (dark) "#1FFFFFFF" else "#14000000")
        val scrim = Color.parseColor(if (dark) "#6B000000" else "#33000000")
        val link = Color.parseColor(if (dark) "#BAA6FF" else "#6B4FE6")
    }

    private lateinit var palette: Palette

    private fun enabledLanguages(): List<String> =
        langOrder
            .filter { AppSettingsStore.keyboardLangEnabled(it) }
            .ifEmpty { listOf("en") }

    private fun warmSuggestions() {
        val enabled = enabledLanguages()
        SuggestionEngine.warmUp(
            this,
            languages = enabled.filter { it in SuggestionEngine.SUPPORTED_LANGUAGES }.toSet(),
            typingAids = AppSettingsStore.keyboardSuggestions || AppSettingsStore.keyboardAutocorrect,
        )
        if ("zh" in enabled) {
            PinyinEngine.warmUp(this) { handler.post { if (isChinese) refreshCandidates() } }
        } else {
            PinyinEngine.release()
        }
    }

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).toInt()
    private fun sp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    private fun rounded(color: Int, radiusDp: Float): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusDp * resources.displayMetrics.density
    }

    private fun keyFace(color: Int): LayerDrawable {
        val face = LayerDrawable(arrayOf(rounded(palette.keyShadow, 9f), rounded(color, 9f)))
        face.setLayerInset(1, 0, 0, 0, dp(1.5f))
        return face
    }

    private class Revealed(val name: String, val text: String, val mine: Boolean)

    private object DecryptCache {
        private const val LIMIT = 40
        private const val TTL_MS = 5 * 60 * 1000L

        private val cache =
            ExpiringCache<Revealed>(LIMIT, TTL_MS, TTL_MS) { android.os.SystemClock.elapsedRealtime() }

        init {
            CachePurge.register { clear() }
            CachePurge.registerDecrypted { clear() }
        }

        private fun key(cipher: String) = sha256Hex(cipher.toByteArray(Charsets.UTF_8))

        fun get(cipher: String): Revealed? = cache.lookup(key(cipher))?.value

        fun put(cipher: String, revealed: Revealed) {
            cache.remember(key(cipher), revealed)
        }

        fun clear() = cache.clear()
    }

    override fun onCreate() {
        super.onCreate()
        crypto.execute {
            runCatching { AppSettingsStore.composeAutoApps() }
            runCatching { cryptoLocked() }
            val supported = runCatching { VoiceInput.isSupported(this) }.getOrDefault(false)
            handler.post { voiceSupported = supported }
        }
    }

    override fun onCreateInputView(): View {
        crypto.execute {
            runCatching { SignalService.ensureInitialized() }
            handler.post { updateChips() }
        }
        live = this
        if (!purgeHooked) {
            purgeHooked = true
            CachePurge.register { live?.let { service -> service.handler.post { service.dropSensitiveState() } } }
            CachePurge.registerDecrypted { live?.let { service -> service.handler.post { service.hideReveal() } } }
            ScreenDecryptService.onPanelsChanged = { forget ->
                live?.let { service -> service.handler.post { service.panelsChanged(forget) } }
            }
            ScreenDecryptService.onContactChosen = { profileId, fingerprint ->
                live?.let { service -> service.handler.post { service.adoptContact(profileId, fingerprint) } }
            }
        }
        warmSuggestions()
        if (AppSettingsStore.keyboardEmoji) EmojiData.prefetch()
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        palette = Palette(dark = night == Configuration.UI_MODE_NIGHT_YES)
        applyNavigationBar()
        hideAlternates()
        hideCommaMenu()
        commaPopup = null
        commaRow = null
        commaItem = null
        altPopup = null
        altRow = null
        altItems = emptyList()
        cancelVoice()
        emojiPanel = null
        emojiGrid = null
        emojiEmpty = null
        emojiTabs = null
        emojiAbc = null
        sendBadge = null

        val columnEdge = dp(2f)
        val columnVertical = dp(if (compactKeys) 2f else 8f)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(columnEdge, columnVertical, columnEdge, columnVertical)
        }

        status = TextView(this).apply {
            setTextColor(palette.text)
            textSize = 12.5f
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10f), 0, dp(10f), dp(6f))
            visibility = View.GONE
        }
        column.addView(status)
        column.addView(buildComposeRow())
        column.addView(buildCryptoBar())
        val suggestions = buildSuggestionBar()
        val candidates = buildPinyinBar()
        if (compactKeys) {
            barMiddle.addView(suggestions, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER_VERTICAL))
            barMiddle.addView(candidates, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER_VERTICAL))
        } else {
            column.addView(suggestions)
            column.addView(candidates)
        }

        keySize = AppSettingsStore.keyboardKeySize
        keyDimensions = AppSettingsStore.keyboardKeyDimensions
        splitKeys = wideKeyboard()
        keyAreaInsets = Rect(columnEdge, dp(if (compactKeys) 4f else 6f), columnEdge, columnVertical)
        keyGrid = KeyGridView(this)
        keyGrid.insets.set(keyAreaInsets)
        keyGrid.keys = buildKeys()
        composeGap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            addView(View(this@KryptosImeService), LinearLayout.LayoutParams(0, MATCH, SplitKeys.HALF))
            addView(View(this@KryptosImeService), LinearLayout.LayoutParams(0, MATCH, SplitKeys.HALF))
        }
        keyArea = FrameLayout(this).apply {
            addView(keyGrid, FrameLayout.LayoutParams(MATCH, FrameLayout.LayoutParams.MATCH_PARENT))
            addView(composeGap, insetParams())
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitComposeField() }
        }
        column.addView(
            keyArea,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                keyRowsHeight + dp(if (compactKeys) 2f else 6f) + keyAreaInsets.top + keyAreaInsets.bottom,
            ).apply {
                setMargins(-keyAreaInsets.left, -keyAreaInsets.top, -keyAreaInsets.right, -keyAreaInsets.bottom)
            },
        )
        panelColumn = column

        rootFrame = FrameLayout(this).apply {
            setBackgroundColor(palette.bg)
            filterTouchesWhenObscured = true
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            }
            addView(column)
            addView(buildRevealOverlay())
            addView(buildMenuOverlay())
        }
        return rootFrame
    }

    private fun composeAction(labelRes: Int, iconRes: Int, color: Int, bold: Boolean, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = getString(labelRes)
            textSize = 12f
            setTypeface(typeface, if (bold) Typeface.BOLD else Typeface.NORMAL)
            setTextColor(color)
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(if (compactKeys) COMPOSE_ACTION_COMPACT_DP else COMPOSE_ACTION_HEIGHT_DP)
            val vertical = dp(if (compactKeys) 4f else 7f)
            setPadding(dp(6f), vertical, dp(6f), vertical)
            compoundDrawablePadding = dp(5f)
            val icon = ContextCompat.getDrawable(this@KryptosImeService, iconRes)?.mutate()?.apply {
                setTint(color)
                setBounds(0, 0, dp(15f), dp(15f))
            }
            setCompoundDrawables(icon, null, null, null)
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), rounded(palette.accentSoft, 8f))
                addState(intArrayOf(), rounded(Color.TRANSPARENT, 8f))
            }
            isClickable = true
            setOnClickListener { onClick() }
        }

    private fun insetParams(): FrameLayout.LayoutParams =
        FrameLayout.LayoutParams(MATCH, FrameLayout.LayoutParams.MATCH_PARENT).apply {
            setMargins(keyAreaInsets.left, keyAreaInsets.top, keyAreaInsets.right, keyAreaInsets.bottom)
        }

    private fun applyFieldSize() {
        val size = AppSettingsStore.keyboardFieldSize
        fieldSize = size
        if (composeOn && splitKeys) return
        val height = dp(size.heightDp)
        val params = draftView.layoutParams as LinearLayout.LayoutParams
        if (params.height != height || params.weight != 0f) {
            draftView.layoutParams = params.apply {
                this.height = height
                weight = 0f
            }
        }
    }

    private fun wideKeyboard(): Boolean {
        val config = Resources.getSystem().configuration
        return config.smallestScreenWidthDp >= LARGE_SCREEN_DP && config.screenWidthDp >= LARGE_SCREEN_DP
    }

    private fun applyComposePlacement() {
        if (!::composeCard.isInitialized || !::composeGap.isInitialized) return
        val inGap = composeOn && splitKeys
        val host: ViewGroup = if (inGap) composeGap else composeRow
        if (composeCard.parent !== host) {
            (composeCard.parent as? ViewGroup)?.removeView(composeCard)
            if (inGap) {
                host.addView(
                    composeCard,
                    1,
                    LinearLayout.LayoutParams(0, MATCH, 1f - 2 * SplitKeys.HALF).apply {
                        leftMargin = dp(GAP_CARD_INSET_DP)
                        rightMargin = dp(GAP_CARD_INSET_DP)
                        bottomMargin = dp(6f)
                    },
                )
            } else {
                host.addView(composeCard, LinearLayout.LayoutParams(MATCH, WRAP))
            }
        }
        if (inGap) {
            draftView.layoutParams = (draftView.layoutParams as LinearLayout.LayoutParams).apply {
                height = 0
                weight = 1f
            }
        } else {
            applyFieldSize()
        }
        composeRow.visibility = if (composeOn && !inGap) View.VISIBLE else View.GONE
        composeGap.visibility = if (inGap) View.VISIBLE else View.GONE
    }

    private fun fitComposeField() {
        if (!::panelColumn.isInitialized || !::keyArea.isInitialized) return
        if (composeRow.visibility != View.VISIBLE || panelColumn.height <= 0) return
        val overflow = keyArea.bottom - keyAreaInsets.bottom + panelColumn.paddingBottom - panelColumn.height
        if (overflow <= 0) return
        val height = (draftView.height - overflow).coerceAtLeast(dp(FIELD_MIN_DP))
        if (height >= draftView.height) return
        draftView.layoutParams = draftView.layoutParams.apply { this.height = height }
    }

    private fun buildComposeRow(): LinearLayout {
        fieldSize = AppSettingsStore.keyboardFieldSize
        draftView = DraftTextView(this).apply {
            textSize = 15f
            setTextColor(palette.text)
            setPadding(dp(6f), 0, dp(6f), 0)
            movementMethod = ScrollingMovementMethod()
            isVerticalScrollBarEnabled = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        val paste = composeAction(R.string.paste, R.drawable.ic_kb_paste, palette.accent, bold = true) {
            settleVoice()
            val clip = clipboardText(this)
            if (clip.isEmpty()) flash(getString(R.string.clipboard_empty), error = true) else insertDraft(clip)
        }

        val clear = composeAction(R.string.kb_clear, R.drawable.ic_kb_clear, palette.textSecondary, bold = false) {
            cancelVoice()
            draft = ""
            caret = 0
            renderDraft()
            updateAutoShift()
            refreshKeys()
            updateSuggestions()
        }
        clearAction = clear

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(paste)
            addView(View(this@KryptosImeService), LinearLayout.LayoutParams(0, 1, 1f))
            addView(clear)
        }

        composeCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(palette.fieldFill, 10f)
            setPadding(dp(5f), dp(if (compactKeys) 5f else 9f), dp(5f), dp(2f))
            addView(draftView, LinearLayout.LayoutParams(MATCH, dp(fieldSize.heightDp)))
            addView(actions, LinearLayout.LayoutParams(MATCH, WRAP))
        }

        composeRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(4f), 0, dp(4f), dp(if (compactKeys) 4f else 8f))
            addView(composeCard, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        return composeRow
    }

    private fun renderDraft() {
        if (!::draftView.isInitialized) return
        caret = caret.coerceIn(0, draft.length)
        if (draft.isEmpty()) {
            draftView.setTextColor(palette.textSecondary)
            draftView.caretOffset = -1
            draftView.text = getString(R.string.message)
        } else {
            draftView.setTextColor(palette.text)
            draftView.caretColor = palette.text
            draftView.text = draft
            draftView.caretOffset = caret
            val pos = caret
            draftView.post { runCatching { draftView.bringPointIntoView(pos) } }
        }
        clearAction?.visibility = if (draft.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun buildCryptoBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4f), 0, dp(4f), dp(if (compactKeys) 4f else 8f))
        }

        profileChipText = chipLabel(13f, palette.accent)
        profileChip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(palette.accentSoft, CHIP_HEIGHT_DP / 2f)
            setPadding(dp(9f), 0, dp(9f), 0)
            isClickable = true
            addView(
                ImageView(this@KryptosImeService).apply {
                    setImageResource(R.drawable.ic_kb_people)
                    setColorFilter(palette.accent)
                },
                LinearLayout.LayoutParams(dp(13f), dp(13f)).apply { rightMargin = dp(4f) },
            )
            addView(profileChipText, LinearLayout.LayoutParams(WRAP, WRAP))
            addView(
                ImageView(this@KryptosImeService).apply {
                    setImageResource(R.drawable.ic_kb_chevron)
                    setColorFilter(palette.accent)
                },
                LinearLayout.LayoutParams(dp(9f), dp(9f)).apply { leftMargin = dp(4f) },
            )
            setOnClickListener { showProfileMenu() }
        }

        contactChipText = chipLabel(14f, palette.text)
        contactChip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6f), 0, dp(6f), 0)
            isClickable = true
            addView(contactChipText, LinearLayout.LayoutParams(WRAP, WRAP))
            addView(
                ImageView(this@KryptosImeService).apply {
                    setImageResource(R.drawable.ic_kb_chevron)
                    setColorFilter(palette.textSecondary)
                },
                LinearLayout.LayoutParams(dp(9f), dp(9f)).apply { leftMargin = dp(4f) },
            )
            setOnClickListener { showContactMenu() }
        }

        val mic = barIconButton(
            R.drawable.ic_kb_mic,
            bg = palette.accentSoft,
            tint = palette.accent,
            iconDp = BAR_MIC_ICON_DP,
            radiusDp = BAR_MIC_RADIUS_DP,
            iconId = VOICE_ICON_ID,
        ) { haptic(); voiceTapped() }
        mic.contentDescription = getString(R.string.kb_voice_section)
        voiceButton = mic
        micIdleBackground = micBackground(palette.accentSoft)
        micActiveBackground = micBackground(palette.accent)
        voiceStyled = null

        val attach = barIconButton(
            R.drawable.ic_kb_attach,
            bg = palette.accentSoft,
            tint = palette.accent,
            iconDp = BAR_MIC_ICON_DP,
            radiusDp = BAR_MIC_RADIUS_DP,
        ) { haptic(); filesTapped() }
        attach.contentDescription = getString(R.string.files_files)
        fileButton = attach

        val decrypt = barIconButton(R.drawable.ic_kb_lock_open, bg = palette.accentSoft, tint = palette.accent) {
            haptic(); manualDecrypt()
        }
        clipDot = View(this).apply {
            background = rounded(palette.ok, 5f)
            visibility = View.GONE
        }
        (decrypt as FrameLayout).addView(
            clipDot,
            FrameLayout.LayoutParams(dp(9f), dp(9f), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(5f); rightMargin = dp(6f)
            },
        )

        val encrypt = barIconButton(R.drawable.ic_kb_lock, bg = palette.accent, tint = Color.WHITE) {
            haptic(); encryptTapped()
        }
        val badge = ImageView(this).apply {
            setImageResource(R.drawable.ic_kb_send)
            setColorFilter(palette.accent)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = View.GONE
        }
        sendBadge = badge
        (encrypt as FrameLayout).addView(
            badge,
            FrameLayout.LayoutParams(
                dp(BAR_SEND_BADGE_DP),
                dp(BAR_SEND_BADGE_DP),
                Gravity.BOTTOM or Gravity.END,
            ).apply { bottomMargin = dp(2.5f); rightMargin = dp(2.5f) },
        )
        styleSendBadge()

        val toggle = FrameLayout(this).apply {
            isClickable = true
            setOnClickListener { haptic(); toggleComposeMode() }
        }
        toggle.addView(
            ImageView(this).apply {
                setImageResource(R.drawable.ic_kb_compose)
                id = COMPOSE_ICON_ID
            },
            FrameLayout.LayoutParams(dp(16f), dp(16f), Gravity.CENTER),
        )
        composeToggle = toggle
        styleComposeToggle()
        bar.addView(toggle, LinearLayout.LayoutParams(dp(34f), dp(26f)).apply { rightMargin = dp(8f) })
        bar.addView(profileChip, LinearLayout.LayoutParams(WRAP, dp(CHIP_HEIGHT_DP)))
        bar.addView(contactChip, LinearLayout.LayoutParams(WRAP, dp(CHIP_HEIGHT_DP)).apply { leftMargin = dp(2f) })
        barMiddle = FrameLayout(this)
        bar.addView(barMiddle, LinearLayout.LayoutParams(0, WRAP, 1f))
        bar.addView(
            mic,
            LinearLayout.LayoutParams(dp(BAR_MIC_DP), dp(BAR_MIC_HEIGHT_DP)).apply { rightMargin = dp(8f) },
        )
        bar.addView(
            attach,
            LinearLayout.LayoutParams(dp(BAR_MIC_DP), dp(BAR_MIC_HEIGHT_DP)).apply { rightMargin = dp(8f) },
        )
        val buttonHeight = dp(if (compactKeys) BAR_BUTTON_COMPACT_DP else 40f)
        bar.addView(decrypt, LinearLayout.LayoutParams(dp(BAR_BUTTON_DP), buttonHeight).apply { rightMargin = dp(8f) })
        bar.addView(encrypt, LinearLayout.LayoutParams(dp(BAR_BUTTON_DP), buttonHeight))
        decryptButton = decrypt
        encryptButton = encrypt
        barFit = BarFit.ROOMY
        styleVoiceButton()
        styleFileButton()
        updateChips()
        return bar
    }


    private fun chipLabel(size: Float, color: Int): TextView = TextView(this).apply {
        textSize = size
        setTypeface(Typeface.DEFAULT, Typeface.NORMAL)
        setTextColor(color)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }

    private enum class BarFit { ROOMY, TIGHT }

    private fun barFixedWidth(fit: BarFit): Int {
        val tight = fit != BarFit.ROOMY
        val gap = dp(if (tight) BAR_TIGHT_GAP_DP else 8f)
        val small = dp(if (tight) BAR_TIGHT_SMALL_DP else BAR_MIC_DP) + gap
        val button = dp(if (tight) BAR_TIGHT_BUTTON_DP else BAR_BUTTON_DP)
        var fixed = dp(6f) * 2 + dp(4f) * 2
        if (AppSettingsStore.keyboardComposeToggle) fixed += dp(34f) + dp(8f)
        if (voiceButtonVisible()) fixed += small
        if (fileButtonVisible()) fixed += small
        fixed += button + gap + button
        fixed += dp(2f)
        fixed += dp(9f) * 2 + dp(13f) + dp(4f) + dp(9f) + dp(4f)
        fixed += dp(6f) * 2 + dp(9f) + dp(4f)
        if (compactKeys) fixed += dp(BAR_SUGGESTIONS_DP)
        return fixed
    }

    private fun applyBarFit(fit: BarFit) {
        if (fit == barFit) return
        barFit = fit
        val tight = fit != BarFit.ROOMY
        val gap = dp(if (tight) BAR_TIGHT_GAP_DP else 8f)
        val small = dp(if (tight) BAR_TIGHT_SMALL_DP else BAR_MIC_DP)
        val button = dp(if (tight) BAR_TIGHT_BUTTON_DP else BAR_BUTTON_DP)
        for ((view, width) in listOf(voiceButton to small, fileButton to small, decryptButton to button, encryptButton to button)) {
            val params = view?.layoutParams as? LinearLayout.LayoutParams ?: continue
            params.width = width
            if (view !== encryptButton) params.rightMargin = gap
            view.layoutParams = params
        }
    }

    private fun applyChipBudget(profileName: String, contactName: String) {
        if (!::profileChipText.isInitialized) return
        val width = resources.displayMetrics.widthPixels
        val roomy = !fileButtonVisible() || width - barFixedWidth(BarFit.ROOMY) >= dp(BAR_CHIPS_ROOMY_DP)
        val fit = if (roomy) BarFit.ROOMY else BarFit.TIGHT
        applyBarFit(fit)
        val least = if (roomy) BAR_CHIPS_MIN_DP else BAR_CHIPS_TIGHT_DP
        val available = (width - barFixedWidth(fit)).coerceAtLeast(dp(least))
        val wantProfile = profileChipText.paint.measureText(profileName).toInt() + 1
        val wantContact = contactChipText.paint.measureText(contactName).toInt() + 1
        val split = ChipBudget.split(available, wantProfile, wantContact, dp(PROFILE_TEXT_MIN_DP))
        profileChipText.visibility = if (split.profileIconOnly) View.GONE else View.VISIBLE
        profileChip.contentDescription = if (split.profileIconOnly) profileName else null
        profileChipText.maxWidth = split.profile
        contactChipText.maxWidth = split.contact
    }

    private fun applyNavigationBar() {
        val w = window?.window ?: return
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            w.isNavigationBarContrastEnforced = false
        }
        @Suppress("DEPRECATION")
        w.navigationBarColor = palette.bg
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val light = android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            w.insetsController?.setSystemBarsAppearance(if (palette.dark) 0 else light, light)
        } else {
            val decor = w.decorView
            @Suppress("DEPRECATION")
            decor.systemUiVisibility =
                if (palette.dark) {
                    decor.systemUiVisibility and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
                } else {
                    decor.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                }
        }
    }

    private fun styleComposeToggle() {
        val toggle = composeToggle ?: return
        toggle.visibility = if (AppSettingsStore.keyboardComposeToggle) View.VISIBLE else View.GONE
        val bg = if (composeOn) palette.accent else palette.accentSoft
        toggle.background = StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_pressed),
                rounded(ColorUtils.blendARGB(bg, Color.BLACK, 0.12f), 13f),
            )
            addState(intArrayOf(), rounded(bg, 13f))
        }
        (toggle.findViewById<ImageView>(COMPOSE_ICON_ID))
            ?.setColorFilter(if (composeOn) Color.WHITE else palette.accent)
    }

    private fun styleSendBadge() {
        val on = AppSettingsStore.keyboardSendAfterEncrypt
        sendAfterEncrypt = on
        sendBadge?.visibility = if (on) View.VISIBLE else View.GONE
    }

    private fun voiceButtonVisible(): Boolean = voiceOn && !passwordField

    private fun fileButtonVisible(): Boolean = filesOn && !passwordField

    private fun styleFileButton() {
        filesOn = AppSettingsStore.keyboardFiles
        fileButton?.visibility = if (fileButtonVisible()) View.VISIBLE else View.GONE
    }

    private fun micBackground(bg: Int): StateListDrawable = StateListDrawable().apply {
        addState(
            intArrayOf(android.R.attr.state_pressed),
            rounded(ColorUtils.blendARGB(bg, Color.BLACK, 0.12f), BAR_MIC_RADIUS_DP),
        )
        addState(intArrayOf(), rounded(bg, BAR_MIC_RADIUS_DP))
    }

    private fun styleVoiceButton() {
        voiceOn = AppSettingsStore.keyboardVoice
        val button = voiceButton ?: return
        button.visibility = if (voiceButtonVisible()) View.VISIBLE else View.GONE
        if (voiceStyled == voiceActive) return
        voiceStyled = voiceActive
        button.background = if (voiceActive) micActiveBackground else micIdleBackground
        button.findViewById<ImageView>(VOICE_ICON_ID)
            ?.setColorFilter(if (voiceActive) Color.WHITE else palette.accent)
    }

    private fun toggleComposeMode() {
        composeOn = !composeOn
        if (!composeForced) AppSettingsStore.keyboardCompose = composeOn
        applyFieldSize()
        applyComposePlacement()
        styleComposeToggle()
        renderDraft()
        updateAutoShift()
        refreshKeys()
        updateSuggestions()
    }

    private fun barIconButton(
        iconRes: Int,
        bg: Int,
        tint: Int,
        iconDp: Float = BAR_ICON_DP,
        radiusDp: Float = BAR_BUTTON_RADIUS_DP,
        iconId: Int = View.NO_ID,
        onClick: () -> Unit,
    ): View {
        val wrap = FrameLayout(this).apply {
            background = StateListDrawable().apply {
                addState(
                    intArrayOf(android.R.attr.state_pressed),
                    rounded(ColorUtils.blendARGB(bg, Color.BLACK, 0.12f), radiusDp),
                )
                addState(intArrayOf(), rounded(bg, radiusDp))
            }
            isClickable = true
            setOnClickListener { onClick() }
        }
        val icon = ImageView(this).apply {
            setImageResource(iconRes)
            setColorFilter(tint)
            id = iconId
        }
        wrap.addView(icon, FrameLayout.LayoutParams(dp(iconDp), dp(iconDp), Gravity.CENTER))
        return wrap
    }

    private fun buildMenuOverlay(): FrameLayout {
        menuList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(14f).toFloat()
                setColor(palette.panel)
                setStroke(dp(0.5f).coerceAtLeast(1), palette.hairline)
            }
            elevation = dp(10f).toFloat()
            setPadding(0, dp(6f), 0, dp(6f))
            isClickable = true
        }
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(menuList, FrameLayout.LayoutParams(MATCH, WRAP))
        }
        menuOverlay = FrameLayout(this).apply {
            setBackgroundColor(palette.scrim)
            visibility = View.GONE
            isClickable = true
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            setOnClickListener { hideChipMenu() }
            addView(scroll, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER))
        }
        return menuOverlay
    }

    private fun showChipMenu(labels: List<String>, checked: Int, divider: Int = 0, grouped: Int = 0, onPick: (Int) -> Unit) {
        if (!::menuOverlay.isInitialized || labels.isEmpty()) return
        keyGrid.cancelTouches()
        hideKeyPopup()
        menuList.removeAllViews()
        labels.forEachIndexed { i, label ->
            if (i == divider && i > 0) {
                menuList.addView(
                    View(this).apply {
                        setBackgroundColor(ColorUtils.setAlphaComponent(palette.text, 0x4A))
                    },
                    LinearLayout.LayoutParams(MATCH, dp(0.5f).coerceAtLeast(1)),
                )
            }
            menuList.addView(
                TextView(this).apply {
                    text = if (i == checked) "✓  $label" else "     $label"
                    textSize = 15f
                    setTextColor(if (i == checked) palette.accent else palette.text)
                    if (i < grouped) groupIcon(if (i == checked) palette.accent else palette.text)?.let {
                        setCompoundDrawablesRelative(null, null, it, null)
                        compoundDrawablePadding = dp(8f)
                    }
                    setPadding(dp(16f), dp(12f), dp(20f), dp(12f))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    background = StateListDrawable().apply {
                        addState(intArrayOf(android.R.attr.state_pressed), rounded(palette.accentSoft, 0f))
                        addState(intArrayOf(), rounded(Color.TRANSPARENT, 0f))
                    }
                    isClickable = true
                    setOnClickListener { haptic(); hideChipMenu(); onPick(i) }
                },
                LinearLayout.LayoutParams(MATCH, WRAP),
            )
        }
        menuOverlay.visibility = View.VISIBLE
    }

    private fun hideChipMenu() {
        if (::menuOverlay.isInitialized) menuOverlay.visibility = View.GONE
        if (::menuList.isInitialized) menuList.removeAllViews()
    }

    private fun refuseWhileLocked(): Boolean {
        if (!cryptoLocked()) return false
        updateChips()
        crypto.execute {
            val keysLocked = SecureStore.keysLocked()
            handler.post {
                flash(getString(if (keysLocked) R.string.storage_unavailable else R.string.kb_locked), error = true)
            }
        }
        return true
    }

    private fun showProfileMenu() {
        if (refuseWhileLocked()) return
        val profiles = SignalService.profiles.value
        if (profiles.isEmpty()) return
        val currentID = SignalService.currentID.value
        showChipMenu(profiles.map { it.name }, profiles.indexOfFirst { it.id == currentID }) { index ->
            val target = profiles.getOrNull(index)?.id ?: return@showChipMenu
            crypto.execute {
                val ok = runCatching { SignalService.switchTo(target) }.getOrDefault(false)
                handler.post {
                    restoreContactSelection()
                    updateChips()
                    if (!ok) flash(getString(R.string.storage_unavailable), error = true)
                }
            }
        }
    }

    private fun showContactMenu() {
        if (refuseWhileLocked()) return
        val list = recipients
        if (list.isEmpty()) { flash(getString(R.string.kb_no_contacts), error = true); return }
        val current = currentRecipient()
        val groups = list.count { it.group }
        showChipMenu(list.map { it.name }, list.indexOfFirst { it.chat == current?.chat }, divider = groups, grouped = groups) { index ->
            val chosen = list.getOrNull(index) ?: return@showChipMenu
            selectContact(chosen.chat)
        }
    }

    private fun groupIcon(tint: Int): android.graphics.drawable.Drawable? =
        androidx.core.content.ContextCompat.getDrawable(this, R.drawable.ic_group)?.mutate()?.apply {
            setTint(tint)
            setBounds(0, 0, dp(15f), dp(15f))
        }

    private fun filesTapped() {
        if (voiceActive) return
        if (refuseWhileLocked()) return
        val contact = currentRecipient() ?: run { flash(getString(R.string.kb_no_contacts), error = true); return }
        val profile = SignalService.currentID.value
        val host = currentInputEditorInfo?.packageName
        showChipMenu(listOf(getString(R.string.files_gallery), getString(R.string.files_files)), -1) { index ->
            val intent = FileSendActivity.intent(this, index == 0, profile, contact.chat, host)
            runCatching { startActivity(intent) }
        }
    }

    private fun selectContact(fingerprint: String) {
        val profileId = SignalService.currentID.value
        selectedFingerprint = fingerprint
        selectedProfileId = profileId
        crypto.execute { runCatching { AppSettingsStore.setKeyboardContact(profileId, fingerprint) } }
        updateChips()
    }

    private fun adoptContact(profileId: String, fingerprint: String) {
        if (selectedProfileId != profileId || selectedFingerprint == fingerprint) return
        selectedFingerprint = fingerprint
        updateChips()
    }

    private fun panelsChanged(forget: Boolean) {
        if (forget) autoContact.reset() else if (windowVisible) applyAutoContact()
    }

    private fun applyAutoContact() {
        if (!AppSettingsStore.screenDecryptAutoContact || cryptoLocked()) return
        val host = currentInputEditorInfo?.packageName ?: return
        val ic = currentInputConnection ?: return
        val known = recipients
        val targets = ScreenDecryptService.panelTargets(host)
            .filterTo(HashSet()) { target -> known.any { it.chat == target } }
        val seen = autoContact.next(targets) { if (composeOn) draft.isNotEmpty() else !fieldIsEmpty(ic) } ?: return
        if (seen != selectedFingerprint) selectContact(seen)
    }

    private fun updateChips() {
        if (!::profileChip.isInitialized) return
        val locked = cryptoLocked()
        val currentID = SignalService.currentID.value
        val profile = SignalService.profiles.value.firstOrNull { it.id == currentID }
        val profileName = if (locked) "Kryptos" else profile?.name ?: "Kryptos"
        val recipient = if (locked) null else currentRecipient()
        val contactName = if (locked) "" else recipient?.name ?: getString(R.string.kb_select_contact)
        contactChip.visibility = if (locked) View.GONE else View.VISIBLE
        fileButton?.visibility = if (fileButtonVisible()) View.VISIBLE else View.GONE
        contactChipText.setCompoundDrawablesRelative(
            if (recipient?.group == true) groupIcon(palette.text) else null, null, null, null,
        )
        contactChipText.compoundDrawablePadding = dp(4f)
        applyChipBudget(profileName, contactName)
        profileChipText.text = profileName
        contactChipText.text = contactName
    }

    private fun updateClipDot() {
        if (!::clipDot.isInitialized) return
        val has = clipboardManager.hasPrimaryClip() &&
            clipboardManager.primaryClipDescription?.hasMimeType("text/*") == true
        clipDot.visibility = if (has) View.VISIBLE else View.GONE
    }

    private fun buildSuggestionBar(): LinearLayout {
        suggestionBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(2f), 0, dp(2f), dp(if (compactKeys) 0f else 6f))
        }
        for (i in 0 until 3) {
            if (i > 0) {
                val divider = View(this).apply {
                    setBackgroundColor(ColorUtils.setAlphaComponent(palette.textSecondary, 0x2E))
                    visibility = View.INVISIBLE
                }
                suggestionDividers[i - 1] = divider
                suggestionBar.addView(divider, LinearLayout.LayoutParams(dp(1f), dp(16f)))
            }
            val slot = TextView(this).apply {
                textSize = 15f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setTextColor(palette.text)
                setPadding(dp(6f), dp(7f), dp(6f), dp(7f))
                background = StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_pressed), rounded(palette.accentSoft, 8f))
                    addState(intArrayOf(), rounded(Color.TRANSPARENT, 8f))
                }
                isClickable = true
                setOnClickListener { (tag as? String)?.let { w -> haptic(); applySuggestion(w) } }
            }
            suggestionSlots[i] = slot
            suggestionBar.addView(slot, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
        return suggestionBar
    }

    private val isChinese: Boolean get() = langCode == "zh"

    private val isPersian: Boolean get() = langCode == "fa"

    private fun buildPinyinBar(): LinearLayout {
        pinyinPreedit = TextView(this).apply {
            textSize = 14f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.START
            setTextColor(palette.accent)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f), 0, dp(8f), 0)
            visibility = View.GONE
        }
        pinyinRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(pinyinRow, LinearLayout.LayoutParams(WRAP, MATCH))
        }
        pinyinBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(2f), 0, dp(2f), dp(if (compactKeys) 0f else 6f))
            addView(pinyinPreedit, LinearLayout.LayoutParams(WRAP, dp(30f)))
            addView(scroll, LinearLayout.LayoutParams(0, dp(30f), 1f))
        }
        return pinyinBar
    }

    private fun refreshCandidates() {
        if (!::pinyinBar.isInitialized) return
        candidates = if (isChinese && pinyin.isNotEmpty()) {
            PinyinEngine.candidates(pinyin, 24)
        } else {
            emptyList()
        }
        renderCandidates()
    }

    private fun renderCandidates() {
        if (!::pinyinBar.isInitialized) return
        pinyinBar.visibility = if (isChinese && !emojiOpen) View.VISIBLE else View.GONE
        pinyinPreedit.text = pinyin
        pinyinPreedit.visibility = if (pinyin.isEmpty()) View.GONE else View.VISIBLE
        pinyinRow.removeAllViews()
        candidates.forEachIndexed { index, candidate ->
            val view = TextView(this).apply {
                text = candidate.text
                textSize = 18f
                maxLines = 1
                gravity = Gravity.CENTER
                setTextColor(palette.text)
                setTypeface(null, if (index == 0) Typeface.BOLD else Typeface.NORMAL)
                setPadding(dp(11f), dp(2f), dp(11f), dp(2f))
                background = StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_pressed), rounded(palette.accentSoft, 8f))
                    addState(intArrayOf(), rounded(Color.TRANSPARENT, 8f))
                }
                isClickable = true
                setOnClickListener { haptic(); commitCandidate(candidate) }
            }
            pinyinRow.addView(view, LinearLayout.LayoutParams(WRAP, MATCH))
        }
    }

    private fun commitCandidate(candidate: PinyinCandidate) {
        noteHostEdit()
        settleVoice()
        if (composeOn) insertDraft(candidate.text)
        else currentInputConnection?.commitText(candidate.text, 1)
        if (!noLearning) PinyinEngine.note(candidate.text)
        pinyin = if (candidate.consumed >= pinyin.length) "" else pinyin.substring(candidate.consumed)
        refreshCandidates()
        updateAutoShift()
        refreshKeys()
    }

    private fun clearPinyin() {
        if (pinyin.isEmpty() && candidates.isEmpty()) return
        pinyin = ""
        candidates = emptyList()
        renderCandidates()
    }

    private class SuggestionSet(val words: List<String>, val typed: String, val corrected: String?)

    private var suggestionsJob = 0

    private fun cancelSuggestions() {
        suggestionsJob++
        suggestionsStamp = null
        pendingFixTyped = null
        suggestionSlots.forEach { it?.text = ""; it?.tag = null }
        suggestionDividers.forEach { it?.visibility = View.INVISIBLE }
    }

    private fun updateSuggestions() {
        if (!::suggestionBar.isInitialized) return
        if (isChinese) {
            suggestionBar.visibility = View.GONE
            cancelSuggestions()
            renderCandidates()
            return
        }
        if (::pinyinBar.isInitialized) pinyinBar.visibility = View.GONE
        val show = suggestionsOn && typingAidsAllowed && !emojiOpen
        suggestionBar.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) { cancelSuggestions(); return }
        val before = textBeforeCaret(64)
        if (afterCommittedCipher(before)) { cancelSuggestions(); return }
        val (prefix, previous) = wordContext(before)
        val stamp = listOf(prefix, previous, langCode, autocorrectOn, autoCapsOn)
        if (stamp == suggestionsStamp) return
        suggestionsStamp = stamp
        val job = ++suggestionsJob
        val lang = langCode
        val correct = autocorrectOn
        val caps = autoCapsOn
        suggest.execute {
            val set = runCatching { computeSuggestions(prefix, previous, lang, correct, caps) }.getOrNull()
                ?: return@execute
            handler.post { if (job == suggestionsJob) renderSuggestions(set) }
        }
    }

    private fun computeSuggestions(
        prefix: String,
        previous: String?,
        lang: String,
        correct: Boolean,
        capitalizeAtStart: Boolean,
    ): SuggestionSet {
        var list = SuggestionEngine.suggest(
            prefix, previous, language = lang, capitalizeAtStart = capitalizeAtStart,
        ).toMutableList()
        var pending: String? = null
        if (correct && prefix.length >= 3) {
            pending = SuggestionEngine.autocorrect(prefix, previous, lang, deep = false)
            if (pending != null) {
                val alt = list.firstOrNull { it != pending && it != prefix }
                list = mutableListOf(pending, prefix)
                if (alt != null) list.add(alt)
            }
        }
        return SuggestionSet(list, prefix, pending)
    }

    private fun renderSuggestions(set: SuggestionSet) {
        if (!::suggestionBar.isInitialized) return
        val list = set.words
        val pending = set.corrected
        val prefix = set.typed
        pendingFixTyped = if (pending != null) prefix else null
        val order = intArrayOf(1, 0, 2)
        for (i in 0 until 3) {
            val slot = suggestionSlots[i] ?: continue
            val word = list.getOrNull(order[i])?.takeIf { it.isNotEmpty() }
            slot.text = when {
                word == null -> ""
                pending != null && i == 0 && word == prefix -> "«$word»"
                else -> word
            }
            slot.tag = word
            slot.setTypeface(null, if (i == 1) Typeface.BOLD else Typeface.NORMAL)
            slot.setTextColor(if (i == 1 && pending != null) palette.accent else palette.text)
        }
        suggestionDividers[0]?.visibility =
            if (list.getOrNull(1) != null) View.VISIBLE else View.INVISIBLE
        suggestionDividers[1]?.visibility =
            if (list.getOrNull(2) != null) View.VISIBLE else View.INVISIBLE
    }

    private fun isWordChar(c: Char) = c.isLetter() || c == '\'' || c == '’' || c == '-'

    private fun afterCommittedCipher(before: String): Boolean =
        committedCipherTail?.let { before.endsWith(it) } == true

    private fun wordContext(before: String = textBeforeCaret(64)): Pair<String, String?> {
        if (afterCommittedCipher(before)) return "" to null
        var i = before.length
        while (i > 0 && isWordChar(before[i - 1])) i--
        val prefix = before.substring(i)
        if (prefix.length > 24) return "" to null
        var j = i
        while (j > 0 && !isWordChar(before[j - 1])) {
            if (before[j - 1] == '\n' || before[j - 1] in ".!?…") return prefix to null
            j--
        }
        var k = j
        while (k > 0 && isWordChar(before[k - 1])) k--
        val previous = before.substring(k, j)
        return prefix to previous.ifEmpty { null }
    }

    private fun applySuggestion(word: String) {
        noteHostEdit()
        settleVoice()
        lastAutoFix = null
        val (prefix, previous) = wordContext()
        if (!noLearning && word == prefix && word == pendingFixTyped) {
            SuggestionEngine.noteRejectedCorrection(word)
        }
        if (composeOn) {
            if (prefix.isNotEmpty()) {
                draft = draft.removeRange(caret - prefix.length, caret)
                caret -= prefix.length
            }
            insertDraft("$word ")
        } else {
            val ic = currentInputConnection ?: return
            ic.beginBatchEdit()
            if (prefix.isNotEmpty()) ic.deleteSurroundingText(prefix.length, 0)
            ic.commitText("$word ", 1)
            ic.endBatchEdit()
        }
        if (!noLearning) SuggestionEngine.learn(word, previous)
        if (shiftState == 1) { shiftState = 0; autoShifted = false }
        updateAutoShift()
        refreshKeys()
        updateSuggestions()
    }

    private fun learnFinishedWord() {
        if ((!suggestionsOn && !autocorrectOn) || noLearning) return
        val (word, previous) = wordContext()
        if (word.isNotEmpty()) SuggestionEngine.learn(word, previous)
    }

    private fun commitWordBeforeSeparator(separator: String) {
        lastAutoFix = null
        if (passwordField) return
        if (autocorrectOn && typingAidsAllowed) {
            val (word, previous) = wordContext()
            if (word.isNotEmpty()) {
                val fixed = SuggestionEngine.autocorrect(word, previous, langCode)
                if (fixed != null && fixed != word) {
                    replaceCurrentWord(word, fixed)
                    lastAutoFix = AutoFix(word, fixed, separator, System.currentTimeMillis())
                }
            }
        }
        learnFinishedWord()
    }

    private fun replaceCurrentWord(old: String, new: String) {
        if (composeOn) {
            if (caret < old.length) return
            draft = draft.substring(0, caret - old.length) + new + draft.substring(caret)
            caret += new.length - old.length
            renderDraft()
        } else {
            val ic = currentInputConnection ?: return
            ic.beginBatchEdit()
            ic.deleteSurroundingText(old.length, 0)
            ic.commitText(new, 1)
            ic.endBatchEdit()
        }
    }

    private fun undoAutoFix(fix: AutoFix): Boolean {
        val tail = fix.corrected + fix.separator
        val restored = fix.original + fix.separator
        if (composeOn) {
            if (!draft.substring(0, caret).endsWith(tail)) return false
            draft = draft.substring(0, caret - tail.length) + restored + draft.substring(caret)
            caret += restored.length - tail.length
            renderDraft()
        } else {
            val ic = currentInputConnection ?: return false
            if (!textBeforeCaret(tail.length + 2).endsWith(tail)) return false
            ic.beginBatchEdit()
            ic.deleteSurroundingText(tail.length, 0)
            ic.commitText(restored, 1)
            ic.endBatchEdit()
        }
        if (!noLearning) SuggestionEngine.noteUndoneCorrection(fix.original)
        return true
    }

    private fun isPasswordField(info: EditorInfo?): Boolean {
        val inputType = info?.inputType ?: return false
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

    private fun buildRevealOverlay(): FrameLayout {
        revealTitle = TextView(this).apply {
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.accent)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val close = TextView(this).apply {
            text = "✕"
            textSize = 15f
            setTextColor(palette.textSecondary)
            gravity = Gravity.CENTER
            setPadding(dp(10f), dp(2f), dp(2f), dp(2f))
            setOnClickListener { hideReveal() }
        }
        revealText = TextView(this).apply {
            textSize = 16f
            setTextColor(palette.text)
            setLineSpacing(0f, 1.15f)
            maxHeight = dp(120f)
            movementMethod = LinkMovementMethod.getInstance()
            highlightColor = Color.TRANSPARENT
            isVerticalScrollBarEnabled = true
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(18f))
            setTextIsSelectable(false)
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(revealTitle, LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(close, LinearLayout.LayoutParams(WRAP, WRAP))
        }

        revealCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            background = GradientDrawable().apply {
                cornerRadius = dp(18f).toFloat()
                setColor(palette.panel)
                setStroke(dp(0.5f).coerceAtLeast(1), palette.hairline)
            }
            elevation = dp(10f).toFloat()
            setPadding(dp(16f), dp(16f), dp(16f), dp(16f))
            addView(header)
            addView(revealText, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10f) })
        }

        revealOverlay = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    palette.scrim and 0x00FFFFFF, palette.scrim, palette.scrim,
                    palette.scrim, palette.scrim, palette.scrim,
                ),
            )
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            isClickable = true
            setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
            setOnClickListener { hideReveal() }
            addView(revealCard, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER))
        }
        return revealOverlay
    }

    private val compactKeys: Boolean get() = resources.configuration.screenHeightDp < 500
    private val keyHeightDp: Float get() = KeyMetrics.keyHeightDp(keyDimensions, compactKeys)
    private val keyGapDp: Float get() = KeyMetrics.rowGapDp(keyDimensions, compactKeys)
    private val keyRowsHeight: Int get() = dp(KeyMetrics.rowsHeightDp(keyDimensions, compactKeys))

    private fun showReveal(revealed: Revealed) {
        val who = if (revealed.mine) getString(R.string.screen_you_to, revealed.name) else revealed.name
        revealTitle.text = getString(R.string.decrypted) + " · " + who
        revealText.text = MessageLinks.spanned(revealed.text, palette.link) { url ->
            if (MessageLinks.open(this, url)) hideReveal()
        }
        revealText.scrollTo(0, 0)
        revealOverlay.visibility = View.VISIBLE
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        resourcesLanguage = null
        localizeResources()
        super.onConfigurationChanged(newConfig)
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        if (localizeResources() || AppSettingsStore.keyboardKeyDimensions != keyDimensions) {
            setInputView(onCreateInputView())
        }
        crypto.execute {
            runCatching { SignalService.ensureInitialized() }
            runCatching { SignalService.purgeExpiredMessages() }
            handler.post { restoreContactSelection(); updateChips() }
        }
        restoreContactSelection()
        if (!restarting) autoContact.startSession()
        applyAutoContact()
        com.kryptos.android.security.ClipboardGuard.flushPending(this)
        secureKb = AppSettingsStore.secureKeyboard
        window?.window?.let { w ->
            if (secureKb) {
                w.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            } else {
                w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
        haptics = AppSettingsStore.keyboardHaptics
        vibration = AppSettingsStore.keyboardVibration
        sounds = AppSettingsStore.keyboardSounds
        autoDecrypt = AppSettingsStore.keyboardAutoDecrypt
        composeOn = AppSettingsStore.keyboardCompose
        composeForced = AppSettingsStore.keyboardComposeAuto &&
            info?.packageName?.let { it in AppSettingsStore.composeAutoApps() } == true
        if (composeForced) composeOn = true
        suggestionsOn = AppSettingsStore.keyboardSuggestions
        autocorrectOn = AppSettingsStore.keyboardAutocorrect
        autoCapsOn = AppSettingsStore.keyboardAutoCaps
        emojiOn = AppSettingsStore.keyboardEmoji
        punctOn = AppSettingsStore.keyboardPunctKey
        punctDoubleOn = AppSettingsStore.keyboardPunctDouble
        val nextKeySize = AppSettingsStore.keyboardKeySize
        if (nextKeySize != keySize) {
            keySize = nextKeySize
            if (::keyGrid.isInitialized) keyGrid.invalidate()
        }
        keyPreview = AppSettingsStore.keyboardKeyPreview
        enabledLangs = enabledLanguages()
        refreshOtherKeyboards()
        langCode = (AppSettingsStore.keyboardLastLang ?: AppSettingsStore.systemKeyboardLang)
            .takeIf { it in enabledLangs } ?: enabledLangs[0]
        lastAutoFix = null
        lastPunctTap = 0L
        cancelSuggestions()
        clearPinyin()
        cancelVoice()
        passwordField = isPasswordField(info)
        noLearningField =
            ((info?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        noSuggestionsField =
            ((info?.inputType ?: 0) and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0
        returnAction = info?.let { ReturnAction.of(it.inputType, it.imeOptions) }
        holdDraftWhileLocked()
        beginTypingSessionForField()
        warmSuggestions()
        TouchCalibration.prefetch()

        status.text = ""
        status.visibility = View.GONE
        hideReveal()
        applyFieldSize()
        applyComposePlacement()
        applyNavigationBar()
        styleComposeToggle()
        styleSendBadge()
        styleVoiceButton()
        styleFileButton()
        renderDraft()
        hideChipMenu()
        closeEmojiPanel()
        hideKeyPopup()
        if (emojiOn) EmojiData.prefetch()

        if (!restarting) {
            shiftState = 0
            autoShifted = false
            val cls = (info?.inputType ?: 0) and InputType.TYPE_MASK_CLASS
            symbols = cls == InputType.TYPE_CLASS_NUMBER ||
                cls == InputType.TYPE_CLASS_PHONE ||
                cls == InputType.TYPE_CLASS_DATETIME
            symPage = 0
        }
        updateAutoShift()
        refreshKeys()
        updateChips()
        watchCryptoSession()
        updateClipDot()
        updateSuggestions()
        clipboardManager.removePrimaryClipChangedListener(clipListener)
        clipboardManager.addPrimaryClipChangedListener(clipListener)
        if (autoDecrypt) autoDecryptClipboard()
    }

    private var windowVisible = false

    override fun onWindowShown() {
        super.onWindowShown()
        windowVisible = true
        ScreenDecryptService.keyboardChanged()
        updateChips()
        watchCryptoSession()
        updateSuggestions()
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        windowVisible = false
        ScreenDecryptService.keyboardChanged()
    }

    override fun onConfigureWindow(win: Window, isFullscreen: Boolean, isCandidatesOnly: Boolean) {
        super.onConfigureWindow(win, isFullscreen, isCandidatesOnly)
        ScreenDecryptService.keyboardChanged()
    }

    override fun onEvaluateFullscreenMode(): Boolean =
        Resources.getSystem().configuration.smallestScreenWidthDp < LARGE_SCREEN_DP && super.onEvaluateFullscreenMode()

    private val sessionWatch = Runnable { cryptoSessionChanged() }

    private fun watchCryptoSession() {
        handler.removeCallbacks(sessionWatch)
        com.kryptos.android.security.AppLock.cryptoSessionEndsIn()?.let { handler.postDelayed(sessionWatch, it) }
    }

    private fun cryptoSessionChanged() {
        if (cryptoLocked()) {
            hideReveal()
            hideChipMenu()
            if (emojiOpen && emojiCategory < 0) showEmojiCategory(-1)
            updateChips()
        }
        watchCryptoSession()
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        if (!restarting) inputSession++
        KeyboardField.started(attribute?.packageName, attribute?.inputType ?: 0)
    }

    override fun onFinishInput() {
        cancelVoice()
        cancelAssistedSend()
        KeyboardField.finished()
        super.onFinishInput()
    }

    private var heldDraft = ""

    private fun holdDraftWhileLocked() {
        if (cryptoLocked()) {
            if (draft.isEmpty()) return
            heldDraft += draft
            draft = ""
            caret = 0
        } else if (heldDraft.isNotEmpty()) {
            draft = heldDraft + draft
            caret += heldDraft.length
            heldDraft = ""
        }
    }

    private var typingField: FieldToken? = null

    private fun beginTypingSessionForField() {
        val field = fieldToken()
        val empty = currentInputConnection?.let { fieldIsEmpty(it) } ?: true
        if (field != null && field == typingField && !empty) return
        typingField = field
        TypingMemory.beginSession()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        handler.removeCallbacks(sessionWatch)
        clipboardManager.removePrimaryClipChangedListener(clipListener)
        cancelVoice()
        voice?.release()
        hideKeyPopup()
        keyGrid.cancelTouches()
        TouchCalibration.save()
        SuggestionEngine.persistAsync()
        crypto.execute { runCatching { PinyinEngine.persist() } }
    }


    override fun onCurrentInputMethodSubtypeChanged(subtype: android.view.inputmethod.InputMethodSubtype?) {
        super.onCurrentInputMethodSubtypeChanged(subtype)
        val tag = subtype?.languageTag?.takeIf { it.isNotEmpty() } ?: return
        val code = tag.substringBefore('-').lowercase()
        if (code !in enabledLangs || code == langCode) return
        langCode = code
        AppSettingsStore.keyboardLastLang = code
        symbols = false
        updateAutoShift()
        refreshKeys()
        updateSuggestions()
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (!composeOn) {
            updateAutoShift()
            refreshKeys()
            updateSuggestions()
        }
    }

    override fun onDestroy() {
        clipboardManager.removePrimaryClipChangedListener(clipListener)
        cancelAssistedSend()
        voice?.release()
        voice = null
        handler.removeCallbacksAndMessages(null)
        hideKeyPopup()
        if (live === this) live = null
        windowVisible = false
        ScreenDecryptService.keyboardChanged()
        super.onDestroy()
        crypto.shutdown()
        suggest.shutdown()
    }

    private fun hideReveal() {
        if (::revealOverlay.isInitialized) revealOverlay.visibility = View.GONE
        if (::revealText.isInitialized) revealText.text = ""
        if (::revealTitle.isInitialized) revealTitle.text = ""
    }

    private fun dropSensitiveState() {
        cancelAssistedSend()
        cancelVoice()
        clearPinyin()
        draft = ""
        heldDraft = ""
        caret = 0
        lastAutoFix = null
        selectedFingerprint = null
        selectedProfileId = null
        autoContact.reset()
        cancelSuggestions()
        hideChipMenu()
        hideReveal()
        if (::status.isInitialized) {
            status.text = ""
            status.visibility = View.GONE
        }
        renderDraft()
        updateChips()
        updateSuggestions()
    }

    private fun restoreContactSelection() {
        val pid = SignalService.currentID.value
        if (selectedProfileId == pid) return
        selectedProfileId = pid
        selectedFingerprint = null
        crypto.execute {
            val saved = runCatching { AppSettingsStore.storedKeyboardContact(pid) }
            handler.post {
                if (selectedProfileId != pid || selectedFingerprint != null) return@post
                if (saved.isFailure) {
                    selectedProfileId = null
                    return@post
                }
                selectedFingerprint = saved.getOrNull()
                updateChips()
            }
        }
    }

    private fun currentRecipient(): SignalService.Recipient? {
        val list = recipients
        return list.firstOrNull { it.chat == selectedFingerprint } ?: list.firstOrNull { !it.group } ?: list.firstOrNull()
    }

    private class FieldRead(val text: String, val complete: Boolean)

    private fun readField(): FieldRead {
        val ic = currentInputConnection ?: return FieldRead("", true)
        val extracted = ic.getExtractedText(ExtractedTextRequest(), 0)?.text?.toString() ?: ""
        val before = ic.getTextBeforeCursor(FIELD_READ_MAX, 0)?.toString() ?: ""
        val after = ic.getTextAfterCursor(FIELD_READ_MAX, 0)?.toString() ?: ""
        val around = before + after
        if (around.length <= extracted.length) return FieldRead(extracted, true)
        val windowed = before.length >= FIELD_READ_MAX || after.length >= FIELD_READ_MAX
        return FieldRead(around, !windowed)
    }

    private fun fieldText(): String = readField().text

    private fun fieldIsEmpty(ic: InputConnection): Boolean {
        val before = ic.getTextBeforeCursor(1, 0)
        val after = ic.getTextAfterCursor(1, 0)
        if (before == null && after == null) {
            return (ic.getExtractedText(ExtractedTextRequest(), 0)?.text?.length ?: 0) == 0
        }
        return (before?.length ?: 0) == 0 && (after?.length ?: 0) == 0
    }

    private fun clearField(ic: InputConnection) {
        if (ic.getSelectedText(0)?.isNotEmpty() == true) ic.commitText("", 1)
        var rounds = 0
        while (rounds < FIELD_CLEAR_ROUNDS) {
            val before = ic.getTextBeforeCursor(FIELD_CLEAR_CHUNK, 0)?.length ?: 0
            val after = ic.getTextAfterCursor(FIELD_CLEAR_CHUNK, 0)?.length ?: 0
            if (before == 0 && after == 0) break
            ic.deleteSurroundingText(before, after)
            if ((ic.getTextBeforeCursor(FIELD_CLEAR_CHUNK, 0)?.length ?: 0) == before &&
                (ic.getTextAfterCursor(FIELD_CLEAR_CHUNK, 0)?.length ?: 0) == after
            ) {
                break
            }
            rounds++
        }
        if (!fieldIsEmpty(ic)) {
            val length = ic.getExtractedText(ExtractedTextRequest(), 0)?.text?.length ?: 0
            if (length > 0) ic.deleteSurroundingText(length, length)
        }
    }

    private fun harvestHostField(): String? {
        val ic = currentInputConnection ?: return null
        val read = readField()
        if (read.text.isBlank()) return read.text
        if (!read.complete) return null
        ic.beginBatchEdit()
        clearField(ic)
        ic.endBatchEdit()
        return read.text
    }

    private fun awaitFieldCleared(
        original: String,
        target: FieldToken?,
        session: Int,
        startedAt: Long,
        onCleared: () -> Unit,
    ) {
        val ic = currentInputConnection
        val outcome = FieldClear.outcome(
            sameField = ic != null && sameInput(target, session),
            empty = ic != null && fieldIsEmpty(ic),
            waitedMs = SystemClock.uptimeMillis() - startedAt,
            original = original,
            current = { readField().text },
        )
        when (outcome) {
            FieldClear.Outcome.CLEARED -> onCleared()
            FieldClear.Outcome.PENDING -> handler.postDelayed(
                { awaitFieldCleared(original, target, session, startedAt, onCleared) },
                FieldClear.POLL_MS,
            )
            FieldClear.Outcome.FIELD_CHANGED -> {
                encryptInFlight = false
                keepInDraft(original)
            }
            FieldClear.Outcome.REFUSED -> {
                encryptInFlight = false
                flash(getString(R.string.kb_field_locked), error = true)
            }
            FieldClear.Outcome.PARTIAL -> {
                encryptInFlight = false
                keepInDraft(original)
                flash(getString(R.string.kb_field_locked), error = true)
            }
        }
    }

    private fun cryptoLocked(): Boolean =
        com.kryptos.android.security.AppLock.isCryptoSessionLocked(this)

    private data class FieldToken(val pkg: String?, val fieldId: Int)

    private fun fieldToken(): FieldToken? =
        currentInputEditorInfo?.let { FieldToken(it.packageName, it.fieldId) }

    private fun sameField(token: FieldToken?): Boolean = token != null && token == fieldToken()

    private fun sameInput(token: FieldToken?, session: Int): Boolean = session == inputSession && sameField(token)

    private fun keepInDraft(text: String) {
        draft = text
        caret = text.length
        if (!composeOn) {
            composeOn = true
            applyFieldSize()
            applyComposePlacement()
            styleComposeToggle()
        }
        renderDraft()
        updateAutoShift()
        refreshKeys()
        updateSuggestions()
    }

    private fun noteHostEdit() {
        if (composeOn) return
        hostEdited = true
        cancelAssistedSend()
    }

    private fun cryptoFailureMessage(e: Throwable): String = when (e) {
        is com.kryptos.android.signal.NoSessionForContactException -> getString(R.string.session_lost)
        is com.kryptos.android.signal.GroupMemberException -> getString(R.string.group_not_member)
        is com.kryptos.android.signal.StorageUnavailableException -> getString(R.string.storage_unavailable)
        else -> getString(R.string.encrypt_failed)
    }

    private fun encryptTapped() {
        if (voiceActive) return
        if (refuseWhileLocked()) return
        if (passwordField) { flash(getString(R.string.kb_password_field), error = true); return }
        val contact = currentRecipient() ?: run { flash(getString(R.string.kb_no_contacts), error = true); return }
        if (encryptInFlight) return
        val intoDraft = composeOn
        val plain: String
        if (intoDraft) {
            plain = draft
            if (plain.isBlank()) { flash(getString(R.string.kb_nothing_to_encrypt), error = true); return }
        } else {
            val harvested = harvestHostField()
            if (harvested == null) { flash(getString(R.string.kb_field_locked), error = true); return }
            if (harvested.isBlank()) { flash(getString(R.string.kb_nothing_to_encrypt), error = true); return }
            plain = harvested
        }
        val target = fieldToken()
        val session = inputSession
        val stegoWanted = AppSettingsStore.resolvedStegoLanguage() != null
        encryptInFlight = true
        hostEdited = false
        if (intoDraft) {
            encryptAndPlace(plain, contact, target, session, intoDraft, stegoWanted)
        } else {
            awaitFieldCleared(plain, target, session, SystemClock.uptimeMillis()) {
                encryptAndPlace(plain, contact, target, session, intoDraft, stegoWanted)
            }
        }
    }

    private fun encryptAndPlace(
        plain: String,
        contact: SignalService.Recipient,
        target: FieldToken?,
        session: Int,
        intoDraft: Boolean,
        stegoWanted: Boolean,
    ) {
        crypto.execute {
            val outcome = runCatching { SignalService.encryptTo(plain, contact.chat) }
            val plainToken = stegoWanted && outcome.getOrNull()?.hidden == false
            val keysLocked = outcome.isFailure && SecureStore.keysLocked()
            handler.post {
                encryptInFlight = false
                outcome.onSuccess { sealed ->
                    val armored = sealed.armored
                    TypingMemory.forgetSession()
                    SuggestionEngine.persistAsync()
                    crypto.execute { runCatching { PinyinEngine.persist() } }
                    if (intoDraft) {
                        draft = ""
                        caret = 0
                        renderDraft()
                    }
                    val ic = currentInputConnection
                    if (ic != null && sameInput(target, session) && (intoDraft || (!hostEdited && fieldIsEmpty(ic)))) {
                        ic.commitText(armored, 1)
                        committedCipherTail = armored.takeLast(CIPHER_TAIL_CHARS)
                        sendEncrypted(armored)
                        flash(
                            getString(if (plainToken) R.string.kb_stego_unavailable else R.string.kb_encrypted),
                            error = plainToken,
                        )
                    } else {
                        copyCipher(this, armored)
                        flash(getString(R.string.kb_field_changed), error = true)
                    }
                }.onFailure { e ->
                    if (!intoDraft) {
                        if (sameInput(target, session)) currentInputConnection?.commitText(plain, 1)
                        else keepInDraft(plain)
                    }
                    flash(if (keysLocked) getString(R.string.storage_unavailable) else cryptoFailureMessage(e), error = true)
                }
            }
        }
    }

    private fun sendEncrypted(sent: String) {
        if (!sendAfterEncrypt) return
        updateAutoShift()
        refreshKeys()
        updateSuggestions()
        val host = currentInputEditorInfo?.packageName
        if (ScreenDecryptService.isBound() && !host.isNullOrEmpty()) {
            scheduleAssistedSend(sent, host, 0)
            return
        }
        if (!performSendAction()) notifySendNeedsService()
    }

    private fun hostDeclaresSend(): Boolean =
        (currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION == EditorInfo.IME_ACTION_SEND

    private fun performSendAction(): Boolean {
        if (!hostDeclaresSend()) return false
        return runCatching {
            currentInputConnection?.performEditorAction(EditorInfo.IME_ACTION_SEND)
        }.getOrNull() == true
    }

    private fun keyboardTopOnScreen(): Int {
        if (!::rootFrame.isInitialized || rootFrame.height <= 0) return 0
        val loc = IntArray(2)
        rootFrame.getLocationOnScreen(loc)
        return loc[1].coerceAtLeast(0)
    }

    private var assistedSend: Runnable? = null

    private fun notifySendNeedsService() {
        flash(getString(R.string.kb_send_needs_service), error = true)
    }

    private fun cancelAssistedSend() {
        assistedSend?.let { handler.removeCallbacks(it) }
        assistedSend = null
    }

    private fun stillOnHost(host: String): Boolean =
        currentInputEditorInfo?.packageName == host

    private fun scheduleAssistedSend(sent: String, host: String, attempt: Int) {
        cancelAssistedSend()
        if (attempt >= SEND_ASSIST_ATTEMPTS) {
            if (stillOnHost(host) && performSendAction()) return
            notifySendNeedsService()
            return
        }
        val top = keyboardTopOnScreen()
        val task = Runnable {
            assistedSend = null
            if (!sendAfterEncrypt || !stillOnHost(host)) return@Runnable
            when (ScreenDecryptService.sendInFocusedApp(sent, top, host)) {
                SendOutcome.CLICKED -> Unit
                SendOutcome.IDLE, SendOutcome.NOT_FOUND -> scheduleAssistedSend(sent, host, attempt + 1)
                SendOutcome.NO_SERVICE -> if (!performSendAction()) notifySendNeedsService()
            }
        }
        assistedSend = task
        handler.postDelayed(task, if (attempt == 0) SEND_ASSIST_FIRST_MS else SEND_ASSIST_RETRY_MS)
    }

    private fun revealFrom(candidates: List<String>, onMiss: (() -> Unit)?) {
        val wanted = candidates.filter { it.isNotBlank() }
        if (wanted.isEmpty()) { onMiss?.invoke(); return }
        for (candidate in wanted) {
            DecryptCache.get(candidate)?.let { showReveal(it); return }
        }
        crypto.execute {
            for (candidate in wanted) {
                when (val opened = runCatching { SignalService.open(candidate) }.getOrNull() ?: continue) {
                    is SignalService.Opened.Text -> {
                        val revealed = Revealed(opened.title, opened.text, opened.mine)
                        DecryptCache.put(candidate, revealed)
                        handler.post { showReveal(revealed) }
                    }
                    is SignalService.Opened.Event -> handler.post { flash(getString(R.string.group_updated), error = false) }
                }
                return@execute
            }
            if (onMiss == null) return@execute
            val keysLocked = SecureStore.keysLocked()
            handler.post {
                if (keysLocked) flash(getString(R.string.storage_unavailable), error = true) else onMiss()
            }
        }
    }

    private fun manualDecrypt() {
        if (voiceActive) return
        if (refuseWhileLocked()) return
        if (passwordField) { flash(getString(R.string.kb_password_field), error = true); return }
        val clip = clipboardText(this)
        for (candidate in listOf(clip, if (composeOn) draft else "")) {
            if (candidate.isBlank()) continue
            DecryptCache.get(candidate)?.let { showReveal(it); return }
        }
        val candidates = buildList {
            add(clip)
            add(fieldText())
            if (composeOn) add(draft)
        }
        revealFrom(candidates) { flash(getString(R.string.decrypt_failed), error = true) }
    }

    private fun autoDecryptClipboard(freshCopy: Boolean = false) {
        if (passwordField) return
        if (revealOverlay.visibility == View.VISIBLE) return
        if (cryptoLocked()) { DecryptCache.clear(); return }
        val clip = clipboardText(this)
        if (clip.isBlank()) return
        crypto.execute {
            if (!SignalWire.mightHoldMessage(clip)) return@execute
            if (OwnCipherMarker.matches(clip)) return@execute
            val key = DecryptCacheKey.of(clip)
            if (!freshCopy && key == AppSettingsStore.keyboardHandledClip) return@execute
            if (SecureStore.keysLocked()) return@execute
            handler.post {
                if (revealOverlay.visibility != View.VISIBLE && !cryptoLocked()) {
                    AppSettingsStore.keyboardHandledClip = key
                    revealFrom(listOf(clip), null)
                }
            }
        }
    }

    private var statusGen = 0

    private fun flash(message: String, error: Boolean) {
        if (!::status.isInitialized) return
        status.text = message
        status.setTextColor(if (error) palette.err else palette.ok)
        status.visibility = View.VISIBLE
        val gen = ++statusGen
        handler.postDelayed({
            if (gen == statusGen && ::status.isInitialized) status.visibility = View.GONE
        }, flashMillis(message))
    }

    private fun flashMillis(message: String): Long {
        var units = 0L
        message.codePoints().forEach { units += if (Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN) 3 else 1 }
        return maxOf(3_000L, units * 55L)
    }

    private enum class KeyIcon { SHIFT, SHIFT_FILL, CAPS, BACKSPACE, RETURN, SEARCH, SEND, GO, DONE, NEXT, PREV, EMOJI, GLOBE }

    private class Key(val id: String, val label: String, val weight: Float, val icon: KeyIcon? = null) {
        val visual = RectF()
        val cell = RectF()
    }

    private fun rows(): List<String> = when {
        symbols && symPage == 1 && isPersian -> listOf("1234567890", "#%*+=_\\|«»", ".،؟!'")
        symbols && symPage == 1 -> listOf("[]{}#%^*+=", "_\\|~<>€£₽•", ".,?!'")
        isPersian && symbols -> listOf("۱۲۳۴۵۶۷۸۹۰", "-/:؛()﷼&@\"", ".،؟!'ءئؤ")
        symbols -> listOf("1234567890", "-/:;()$&@\"", ".,?!'")
        langCode == "ru" -> listOf("йцукенгшщзх", "фывапролджэ", "ячсмитьбю")
        langCode == "de" -> listOf("qwertzuiopü", "asdfghjklöä", "yxcvbnmß")
        langCode == "fa" -> listOf("ضصثقفغعهخحجچ", "شسیبلاتنمکگ", "ظطژزرذدپوآ")
        langCode == "es" -> listOf("qwertyuiop", "asdfghjklñ", "zxcvbnm")
        else -> listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
    }

    private fun buildKeys(): List<List<Key>> {
        val rowStrings = rows()
        val out = mutableListOf<List<Key>>()
        rowStrings.forEachIndexed { i, row ->
            val line = mutableListOf<Key>()
            val sidePad = if (i == 1 && !splitKeys) (rowStrings[0].length - row.length) / 2f else 0f
            val leftChars = (row.length + 1) / 2
            if (sidePad > 0) line.add(Key("pad", "", sidePad))
            if (i == 2) {
                if (symbols) {
                    line.add(Key("symtoggle", if (symPage == 0) "#+=" else numbersLabel(), 1.4f))
                } else if (isPersian) {
                    line.add(Key("zwnj", ZWNJ_LABEL, 1.4f))
                } else {
                    val icon = when (shiftState) {
                        2 -> KeyIcon.CAPS
                        1 -> KeyIcon.SHIFT_FILL
                        else -> KeyIcon.SHIFT
                    }
                    line.add(Key("shift", "", 1.4f, icon))
                }
            }
            row.forEachIndexed { j, ch ->
                if (splitKeys && j == leftChars) line.add(Key("gap", "", 0f))
                val label =
                    if (shiftState > 0 && !symbols && !isPersian) ch.uppercaseChar().toString() else ch.toString()
                line.add(Key("char", label, 1f))
            }
            if (i == 2) line.add(Key("bs", "", 1.4f, KeyIcon.BACKSPACE))
            if (sidePad > 0) line.add(Key("pad", "", sidePad))
            out.add(line)
        }
        val returnIcon = when (if (composeOn) null else returnAction) {
            EditorInfo.IME_ACTION_SEARCH -> KeyIcon.SEARCH
            EditorInfo.IME_ACTION_SEND -> KeyIcon.SEND
            EditorInfo.IME_ACTION_GO -> KeyIcon.GO
            EditorInfo.IME_ACTION_DONE -> KeyIcon.DONE
            EditorInfo.IME_ACTION_NEXT -> KeyIcon.NEXT
            EditorInfo.IME_ACTION_PREVIOUS -> KeyIcon.PREV
            else -> KeyIcon.RETURN
        }
        val switchKey = enabledLangs.size > 1 || otherKeyboards.isNotEmpty()
        out.add(
            buildList {
                add(Key("sym", if (symbols) modeLabel() else numbersLabel(), 1.15f))
                if (switchKey) add(Key("lang", "", 0.85f, KeyIcon.GLOBE))
                if (emojiOn) add(Key("comma", punctHint(), 0.85f))
                var spaceWeight = 3.35f
                if (!switchKey) spaceWeight += 0.85f
                if (!emojiOn) spaceWeight += 0.85f
                if (!punctOn) spaceWeight += 0.85f
                if (splitKeys) {
                    add(Key("space", languageName(langCode), spaceWeight / 2))
                    add(Key("gap", "", 0f))
                    add(Key("space", "", spaceWeight / 2))
                } else {
                    add(Key("space", languageName(langCode), spaceWeight))
                }
                if (punctOn) add(Key("punct", if (isChinese) "\u3002" else ".", 0.85f))
                add(Key("ret", "", 1.25f, returnIcon))
            }
        )
        return out
    }

    private var keysStamp: List<Any?> = emptyList()

    private fun refreshKeys() {
        if (!::keyGrid.isInitialized) return
        val stamp = listOf(
            shiftState, langCode, symbols, symPage, returnAction, composeOn, emojiOn, punctOn, enabledLangs,
            otherKeyboards.isNotEmpty(), splitKeys,
        )
        if (stamp == keysStamp) return
        keysStamp = stamp
        keyGrid.keys = buildKeys()
        keyGrid.relayout()
    }

    private fun textBeforeCaret(n: Int): String =
        if (composeOn) draft.substring(0, caret).takeLast(n)
        else currentInputConnection?.getTextBeforeCursor(n, 0)?.toString() ?: ""

    private fun typeChar(s: String) {
        noteHostEdit()
        if (isChinese) {
            val c = s.singleOrNull()
            if (c != null && c in 'a'..'z' || c != null && c in 'A'..'Z') {
                pinyin += c.lowercaseChar()
                refreshCandidates()
                if (shiftState == 1) { shiftState = 0; autoShifted = false }
                refreshKeys()
                return
            }
            if (s == "'" && pinyin.isNotEmpty()) {
                pinyin += s
                refreshCandidates()
                if (symbols) symbols = false
                refreshKeys()
                return
            }
            candidates.firstOrNull()?.let { commitCandidate(it) }
            val mapped = FULL_WIDTH[s] ?: s
            if (composeOn) insertDraft(mapped) else currentInputConnection?.commitText(mapped, 1)
            if (shiftState == 1) { shiftState = 0; autoShifted = false }
            updateAutoShift()
            refreshKeys()
            return
        }
        val first = s.firstOrNull()
        if (first != null && !first.isLetterOrDigit() && !isWordChar(first)) commitWordBeforeSeparator(s)
        else lastAutoFix = null
        if (composeOn) insertDraft(s) else currentInputConnection?.commitText(s, 1)
        if (shiftState == 1) { shiftState = 0; autoShifted = false }
        updateAutoShift()
        refreshKeys()
        updateSuggestions()
    }

    private fun backspace() {
        noteHostEdit()
        if (isChinese && pinyin.isNotEmpty()) {
            pinyin = pinyin.dropLast(1)
            refreshCandidates()
            return
        }
        lastAutoFix?.let { fix ->
            lastAutoFix = null
            if (System.currentTimeMillis() - fix.at < 15_000 && undoAutoFix(fix)) {
                updateAutoShift()
                refreshKeys()
                updateSuggestions()
                return
            }
        }
        if (composeOn) {
            if (caret > 0) {
                val n = graphemeBack(draft, caret)
                draft = draft.removeRange(caret - n, caret)
                caret -= n
                renderDraft()
            }
        } else {
            val ic = currentInputConnection ?: return
            if (ic.getSelectedText(0)?.isNotEmpty() == true) {
                ic.commitText("", 1)
            } else {
                val before = ic.getTextBeforeCursor(16, 0)?.toString() ?: ""
                ic.deleteSurroundingText(if (before.isEmpty()) 1 else graphemeBack(before, before.length), 0)
            }
        }
        updateAutoShift()
        refreshKeys()
        updateSuggestions()
    }

    private fun replaceTypedChar(s: String) {
        lastAutoFix = null
        backspace()
        typeChar(s)
    }

    private fun graphemeBack(text: String, at: Int): Int {
        if (at <= 0) return 0
        var i = at
        fun prevCodePoint(): Int {
            if (i >= 2 && Character.isLowSurrogate(text[i - 1]) && Character.isHighSurrogate(text[i - 2])) {
                i -= 2
                return Character.toCodePoint(text[i], text[i + 1])
            }
            i -= 1
            return text[i].code
        }
        var cp = prevCodePoint()
        while (i > 0 && (cp == 0xFE0F || cp == 0x20E3 || cp in 0x1F3FB..0x1F3FF)) cp = prevCodePoint()
        if (cp in 0x1F1E6..0x1F1FF && i > 0) {
            val save = i
            if (prevCodePoint() !in 0x1F1E6..0x1F1FF) i = save
        }
        while (i > 0 && text[i - 1].code == 0x200D) {
            i--
            if (i == 0) break
            cp = prevCodePoint()
            while (i > 0 && (cp == 0xFE0F || cp in 0x1F3FB..0x1F3FF)) cp = prevCodePoint()
        }
        return at - i
    }

    private fun spaceTapped() {
        noteHostEdit()
        if (isChinese) {
            val best = candidates.firstOrNull()
            if (best != null) {
                commitCandidate(best)
            } else {
                if (composeOn) insertDraft(" ") else currentInputConnection?.commitText(" ", 1)
                updateAutoShift()
                refreshKeys()
            }
            if (symbols) { symbols = false; refreshKeys() }
            return
        }
        commitWordBeforeSeparator(" ")
        val now = System.currentTimeMillis()
        val before = textBeforeCaret(2)
        if (now - lastSpaceTap < 600 && before.length == 2 &&
            before[1] == ' ' && before[0].isLetterOrDigit()
        ) {
            if (composeOn) {
                draft = draft.removeRange(caret - 1, caret); caret--
                insertDraft(". ")
            } else {
                currentInputConnection?.deleteSurroundingText(1, 0)
                currentInputConnection?.commitText(". ", 1)
            }
            lastSpaceTap = 0
        } else {
            if (composeOn) insertDraft(" ") else currentInputConnection?.commitText(" ", 1)
            lastSpaceTap = now
        }
        if (symbols) symbols = false
        updateAutoShift()
        refreshKeys()
        updateSuggestions()
    }

    private fun punctTapped(label: String) {
        val now = System.currentTimeMillis()
        if (PunctDoubleTap.replacesPeriod(
                punctDoubleOn,
                passwordField,
                now - lastPunctTap,
                textBeforeCaret(1),
                label,
            )
        ) {
            lastPunctTap = 0L
            replaceTypedChar(punctAlternates().first())
            return
        }
        lastPunctTap = now
        typeChar(label)
    }

    private fun returnTapped() {
        noteHostEdit()
        if (isChinese && pinyin.isNotEmpty()) {
            val raw = pinyin
            clearPinyin()
            if (composeOn) insertDraft(raw) else currentInputConnection?.commitText(raw, 1)
            refreshKeys()
            return
        }
        commitWordBeforeSeparator(if (!composeOn && returnAction != null) "" else "\n")
        if (composeOn) {
            insertDraft("\n")
        } else {
            val action = returnAction
            if (action != null) currentInputConnection?.performEditorAction(action)
            else currentInputConnection?.commitText("\n", 1)
        }
        if (symbols) symbols = false
        updateAutoShift()
        refreshKeys()
        updateSuggestions()
    }

    private fun shiftTapped() {
        val now = System.currentTimeMillis()
        shiftState = when {
            shiftState == 0 -> 1
            shiftState == 1 && now - lastShiftTap < 350 -> 2
            else -> 0
        }
        lastShiftTap = now
        autoShifted = false
        refreshKeys()
    }

    private fun symbolsTapped() {
        symbols = !symbols
        if (symbols) symPage = 0
        refreshKeys()
    }

    private fun symPageTapped() { symPage = if (symPage == 0) 1 else 0; refreshKeys() }

    private fun nextLang(): String {
        val i = enabledLangs.indexOf(langCode).coerceAtLeast(0)
        return enabledLangs[(i + 1) % enabledLangs.size]
    }

    private fun modeLabel() = when (langCode) {
        "ru" -> "АБВ"
        "fa" -> "ابپ"
        else -> "ABC"
    }

    private fun numbersLabel() = if (isPersian) "۱۲۳؟" else "?123"

    private fun languageName(code: String) = when (code) {
        "ru" -> "Русский"
        "de" -> "Deutsch"
        "zh" -> "中文"
        "fa" -> "فارسی"
        "pt" -> "Português"
        "es" -> "Español"
        else -> "English"
    }

    private fun langTapped() {
        if (enabledLangs.size > 1) selectLanguage(nextLang()) else showKeyboardMenu()
    }

    private fun selectLanguage(code: String) {
        if (code == langCode || code !in enabledLangs) return
        clearPinyin()
        langCode = code
        AppSettingsStore.keyboardLastLang = code
        symbols = false
        updateAutoShift()
        refreshKeys()
        updateSuggestions()
    }

    private class OtherKeyboard(val id: String, val label: String)

    private val inputMethods: InputMethodManager? by lazy {
        getSystemService(InputMethodManager::class.java)
    }

    private fun refreshOtherKeyboards() {
        val list = runCatching {
            inputMethods?.enabledInputMethodList.orEmpty()
                .filter { it.packageName != packageName }
        }.getOrDefault(emptyList())
        val ids = list.map { it.id }
        if (ids == keyboardIds) return
        keyboardIds = ids
        otherKeyboards = list
            .map { OtherKeyboard(it.id, it.loadLabel(packageManager).toString()) }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
    }

    private fun showKeyboardMenu() {
        refreshOtherKeyboards()
        val langs = if (enabledLangs.size > 1) enabledLangs else emptyList()
        val labels = langs.map { languageName(it) } + otherKeyboards.map { it.label }
        if (labels.isNotEmpty()) {
            showChipMenu(labels, langs.indexOf(langCode), langs.size) { index ->
                val lang = langs.getOrNull(index)
                if (lang != null) selectLanguage(lang)
                else otherKeyboards.getOrNull(index - langs.size)?.let { switchKeyboard(it.id) }
            }
        }
        refreshKeys()
    }

    private fun switchKeyboard(id: String) {
        if (runCatching { switchInputMethod(id) }.isSuccess) return
        runCatching { inputMethods?.showInputMethodPicker() }
    }

    private fun insertDraft(s: String) {
        if (s.isEmpty()) return
        caret = caret.coerceIn(0, draft.length)
        draft = draft.substring(0, caret) + s + draft.substring(caret)
        caret += s.length
        renderDraft()
        updateAutoShift()
        refreshKeys()
        updateSuggestions()
    }

    private fun updateAutoShift() {
        if (symbols || shiftState == 2) return
        val caps = autoCapsOn && (if (composeOn) draftWantsCaps() else hostWantsCaps())
        if (caps && shiftState == 0) { shiftState = 1; autoShifted = true }
        else if (!caps && shiftState == 1 && autoShifted) { shiftState = 0; autoShifted = false }
    }

    private fun hostWantsCaps(): Boolean {
        val ei = currentInputEditorInfo ?: return false
        if (ei.inputType == 0) return false
        val ic = currentInputConnection ?: return false
        if (ic.getCursorCapsMode(ei.inputType) != 0) return true
        if (langCode != "es") return false
        val before = InvertedMarks.stripTrailing(textBeforeCaret(64)) ?: return false
        return TextUtils.getCapsMode(before, before.length, ei.inputType) != 0
    }

    private fun draftWantsCaps(): Boolean {
        val typed = draft.substring(0, caret.coerceIn(0, draft.length))
        val before = InvertedMarks.stripTrailing(typed) ?: typed
        if (before.isEmpty()) return true
        if (before.last() == '\n') return true
        val t = before.trimEnd(' ')
        return before.last() == ' ' && t.isNotEmpty() && t.last() in ".!?…"
    }

    private fun caretRequest(): ExtractedTextRequest = ExtractedTextRequest().apply {
        hintMaxChars = CARET_WINDOW_CHARS
        hintMaxLines = CARET_WINDOW_LINES
    }

    private fun draftCaretTouchStart(feedback: Boolean) {
        settleVoice()
        lastAutoFix = null
        if (feedback) haptic()
    }

    private fun setDraftCaret(pos: Int) {
        if (!::draftView.isInitialized) return
        val next = pos.coerceIn(0, draft.length)
        if (next == caret) return
        caret = next
        draftView.caretOffset = next
    }

    private fun draftCaretTouchEnd() {
        updateAutoShift()
        refreshKeys()
        updateSuggestions()
        if (!::draftView.isInitialized) return
        val pos = caret
        draftView.post { runCatching { draftView.bringPointIntoView(pos) } }
    }

    private fun moveCaretH(chars: Int) {
        if (chars == 0) return
        settleVoice()
        lastAutoFix = null
        if (composeOn) {
            caret = (caret + chars).coerceIn(0, draft.length)
            renderDraft()
        } else {
            val ic = currentInputConnection ?: return
            val et = ic.getExtractedText(caretRequest(), 0) ?: return
            val len = et.text?.length ?: return
            val pos = (et.selectionStart + chars).coerceIn(0, len)
            ic.setSelection(et.startOffset + pos, et.startOffset + pos)
        }
    }

    private fun caretTrackEnded() {
        updateAutoShift()
        refreshKeys()
        updateSuggestions()
    }

    private fun moveCaretV(lines: Int) {
        if (lines == 0) return
        settleVoice()
        lastAutoFix = null
        if (composeOn) {
            var pos = caret.coerceIn(0, draft.length)
            repeat(abs(lines)) { pos = lineStep(draft, pos, down = lines > 0) }
            caret = pos
            renderDraft()
        } else {
            val ic = currentInputConnection ?: return
            val et = ic.getExtractedText(caretRequest(), 0) ?: return
            val text = et.text?.toString() ?: return
            var pos = et.selectionStart.coerceIn(0, text.length)
            repeat(abs(lines)) { pos = lineStep(text, pos, down = lines > 0) }
            ic.setSelection(et.startOffset + pos, et.startOffset + pos)
        }
    }

    private fun lineStep(text: String, pos: Int, down: Boolean): Int {
        val lineStart = text.lastIndexOf('\n', (pos - 1).coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }
        val column = pos - lineStart
        return if (down) {
            val lineEnd = text.indexOf('\n', pos).let { if (it < 0) return pos else it }
            val nextStart = lineEnd + 1
            val nextEnd = text.indexOf('\n', nextStart).let { if (it < 0) text.length else it }
            (nextStart + column).coerceAtMost(nextEnd)
        } else {
            if (lineStart == 0) return pos
            val prevStart = text.lastIndexOf('\n', lineStart - 2).let { if (it < 0) 0 else it + 1 }
            (prevStart + column).coerceAtMost(lineStart - 1)
        }
    }

    private val iconStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val iconFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val iconPath = Path()

    private val glyphBounds = Rect()

    private fun drawGlyph(canvas: Canvas, text: String, cx: Float, cy: Float, paint: Paint) {
        paint.getTextBounds(text, 0, text.length, glyphBounds)
        val dx = (glyphBounds.left + glyphBounds.right) / 2f - paint.measureText(text) / 2f
        val dy = (glyphBounds.top + glyphBounds.bottom) / 2f
        canvas.drawText(text, cx - dx, cy - dy, paint)
    }

    private fun drawHoldMark(canvas: Canvas, key: RectF, color: Int) {
        val cx = key.right - dp(9f)
        val cy = key.top + dp(9f)
        val w = dp(3f).toFloat()
        val h = dp(1.8f).toFloat()
        iconPath.reset()
        iconPath.moveTo(cx - w, cy - h)
        iconPath.lineTo(cx, cy + h)
        iconPath.lineTo(cx + w, cy - h)
        iconStroke.color = color
        iconStroke.strokeWidth = dp(1.4f).toFloat()
        canvas.drawPath(iconPath, iconStroke)
    }

    private fun drawKeyIcon(canvas: Canvas, icon: KeyIcon, cx: Float, cy: Float, size: Float, color: Int) {
        fun x(u: Float) = cx + (u - 0.5f) * size
        fun y(v: Float) = cy + (v - 0.5f) * size
        iconStroke.color = color
        iconStroke.strokeWidth = size * 0.09f
        iconFill.color = color
        val p = iconPath
        p.reset()
        when (icon) {
            KeyIcon.SHIFT, KeyIcon.SHIFT_FILL, KeyIcon.CAPS -> {
                val stemBottom = if (icon == KeyIcon.CAPS) 0.60f else 0.82f
                p.moveTo(x(0.50f), y(0.08f))
                p.lineTo(x(0.92f), y(0.48f))
                p.lineTo(x(0.67f), y(0.48f))
                p.lineTo(x(0.67f), y(stemBottom))
                p.lineTo(x(0.33f), y(stemBottom))
                p.lineTo(x(0.33f), y(0.48f))
                p.lineTo(x(0.08f), y(0.48f))
                p.close()
                if (icon != KeyIcon.SHIFT) canvas.drawPath(p, iconFill)
                canvas.drawPath(p, iconStroke)
                if (icon == KeyIcon.CAPS) canvas.drawLine(x(0.33f), y(0.82f), x(0.67f), y(0.82f), iconStroke)
            }
            KeyIcon.BACKSPACE -> {
                p.moveTo(x(0.04f), y(0.50f))
                p.lineTo(x(0.32f), y(0.16f))
                p.lineTo(x(0.88f), y(0.16f))
                p.quadTo(x(0.96f), y(0.16f), x(0.96f), y(0.26f))
                p.lineTo(x(0.96f), y(0.74f))
                p.quadTo(x(0.96f), y(0.84f), x(0.88f), y(0.84f))
                p.lineTo(x(0.32f), y(0.84f))
                p.close()
                canvas.drawPath(p, iconStroke)
                canvas.drawLine(x(0.48f), y(0.38f), x(0.72f), y(0.62f), iconStroke)
                canvas.drawLine(x(0.48f), y(0.62f), x(0.72f), y(0.38f), iconStroke)
            }
            KeyIcon.RETURN -> {
                p.moveTo(x(0.84f), y(0.18f))
                p.lineTo(x(0.84f), y(0.60f))
                p.lineTo(x(0.20f), y(0.60f))
                canvas.drawPath(p, iconStroke)
                canvas.drawLine(x(0.20f), y(0.60f), x(0.38f), y(0.42f), iconStroke)
                canvas.drawLine(x(0.20f), y(0.60f), x(0.38f), y(0.78f), iconStroke)
            }
            KeyIcon.SEARCH -> {
                canvas.drawCircle(x(0.44f), y(0.44f), size * 0.26f, iconStroke)
                canvas.drawLine(x(0.64f), y(0.64f), x(0.88f), y(0.88f), iconStroke)
            }
            KeyIcon.SEND -> {
                canvas.drawLine(x(0.50f), y(0.86f), x(0.50f), y(0.16f), iconStroke)
                canvas.drawLine(x(0.50f), y(0.16f), x(0.24f), y(0.42f), iconStroke)
                canvas.drawLine(x(0.50f), y(0.16f), x(0.76f), y(0.42f), iconStroke)
            }
            KeyIcon.GO -> {
                canvas.drawLine(x(0.14f), y(0.50f), x(0.86f), y(0.50f), iconStroke)
                canvas.drawLine(x(0.86f), y(0.50f), x(0.60f), y(0.24f), iconStroke)
                canvas.drawLine(x(0.86f), y(0.50f), x(0.60f), y(0.76f), iconStroke)
            }
            KeyIcon.DONE -> {
                p.moveTo(x(0.14f), y(0.56f))
                p.lineTo(x(0.40f), y(0.80f))
                p.lineTo(x(0.86f), y(0.24f))
                canvas.drawPath(p, iconStroke)
            }
            KeyIcon.NEXT, KeyIcon.PREV -> {
                val m = if (icon == KeyIcon.NEXT) 1f else -1f
                fun mx(u: Float) = cx + m * (u - 0.5f) * size
                canvas.drawLine(mx(0.10f), y(0.50f), mx(0.72f), y(0.50f), iconStroke)
                canvas.drawLine(mx(0.72f), y(0.50f), mx(0.48f), y(0.26f), iconStroke)
                canvas.drawLine(mx(0.72f), y(0.50f), mx(0.48f), y(0.74f), iconStroke)
                canvas.drawLine(mx(0.88f), y(0.24f), mx(0.88f), y(0.76f), iconStroke)
            }
            KeyIcon.GLOBE -> {
                iconStroke.strokeWidth = size * 0.065f
                canvas.drawCircle(x(0.5f), y(0.5f), size * 0.40f, iconStroke)
                canvas.drawOval(RectF(x(0.30f), y(0.10f), x(0.70f), y(0.90f)), iconStroke)
                canvas.drawLine(x(0.10f), y(0.50f), x(0.90f), y(0.50f), iconStroke)
                canvas.drawLine(x(0.16f), y(0.29f), x(0.84f), y(0.29f), iconStroke)
                canvas.drawLine(x(0.16f), y(0.71f), x(0.84f), y(0.71f), iconStroke)
            }
            KeyIcon.EMOJI -> {
                canvas.drawCircle(x(0.5f), y(0.5f), size * 0.40f, iconStroke)
                iconFill.color = color
                canvas.drawCircle(x(0.37f), y(0.40f), size * 0.05f, iconFill)
                canvas.drawCircle(x(0.63f), y(0.40f), size * 0.05f, iconFill)
                canvas.drawArc(
                    RectF(x(0.30f), y(0.28f), x(0.70f), y(0.68f)),
                    25f, 130f, false, iconStroke,
                )
            }
        }
    }

    private val vibrator: android.os.Vibrator? by lazy {
        val v = if (android.os.Build.VERSION.SDK_INT >= 31) {
            (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? android.os.VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(VIBRATOR_SERVICE) as? android.os.Vibrator
        }
        v?.takeIf { it.hasVibrator() }
    }

    private val keyEffects: Map<AppSettingsStore.Vibration, android.os.VibrationEffect?> by lazy {
        val v = vibrator
        val playback = KeyHaptics.playback(
            sdk = android.os.Build.VERSION.SDK_INT,
            primitives = android.os.Build.VERSION.SDK_INT >= 31 && v != null && v.areAllPrimitivesSupported(
                android.os.VibrationEffect.Composition.PRIMITIVE_TICK,
                android.os.VibrationEffect.Composition.PRIMITIVE_CLICK,
            ),
            tunedEffects = android.os.Build.VERSION.SDK_INT >= 30 && v != null && v.areAllEffectsSupported(
                android.os.VibrationEffect.EFFECT_TICK,
                android.os.VibrationEffect.EFFECT_CLICK,
                android.os.VibrationEffect.EFFECT_HEAVY_CLICK,
            ) == android.os.Vibrator.VIBRATION_EFFECT_SUPPORT_YES,
            amplitude = v?.hasAmplitudeControl() == true,
        )
        AppSettingsStore.Vibration.entries.associateWith { keyEffect(playback, it) }
    }

    private fun keyEffect(
        playback: KeyHaptics.Playback,
        level: AppSettingsStore.Vibration,
    ): android.os.VibrationEffect? = when {
        playback == KeyHaptics.Playback.PRIMITIVE && android.os.Build.VERSION.SDK_INT >= 31 -> {
            val primitive = KeyHaptics.primitive(level)
            android.os.VibrationEffect.startComposition().addPrimitive(primitive.id, primitive.scale).compose()
        }
        playback == KeyHaptics.Playback.EFFECT && android.os.Build.VERSION.SDK_INT >= 29 ->
            android.os.VibrationEffect.createPredefined(KeyHaptics.effect(level))
        playback == KeyHaptics.Playback.PULSE -> {
            val pulse = KeyHaptics.pulse(level)
            android.os.VibrationEffect.createOneShot(pulse.millis, pulse.amplitude)
        }
        else -> null
    }

    private fun haptic() {
        if (!haptics) return
        val v = vibrator ?: return
        val effect = keyEffects[vibration]
        if (effect != null) {
            runCatching { v.vibrate(effect) }
        } else {
            window?.window?.decorView?.performHapticFeedback(KeyHaptics.feedback(vibration))
        }
    }

    private val audioManager: AudioManager? by lazy {
        getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    private fun sound(keyId: String) {
        if (!sounds) return
        val am = audioManager ?: return
        am.playSoundEffect(
            when (keyId) {
                "bs" -> AudioManager.FX_KEYPRESS_DELETE
                "space" -> AudioManager.FX_KEYPRESS_SPACEBAR
                "ret" -> AudioManager.FX_KEYPRESS_RETURN
                else -> AudioManager.FX_KEYPRESS_STANDARD
            }
        )
    }

    private fun showKeyPopup(label: String, rectInWindow: RectF) {
        if (passwordField || !keyPreview) return
        val text = keyPopupText ?: TextView(this).apply {
            textSize = 26f
            gravity = Gravity.CENTER
            setTextColor(palette.text)
            background = keyFace(palette.key)
            elevation = dp(4f).toFloat()
        }.also { keyPopupText = it }
        text.text = label
        text.alpha = 1f
        text.animate().cancel()

        val w = rectInWindow.width().toInt() + dp(18f)
        val h = dp(56f)
        val x = rectInWindow.left.toInt() - dp(9f)
        val y = rectInWindow.top.toInt() - h - dp(6f)

        val popup = keyPopup ?: PopupWindow(text, w, h).apply {
            isClippingEnabled = false
            isTouchable = false
            isFocusable = false
        }.also { keyPopup = it }
        popup.contentView = text
        if (popup.isShowing) {
            popup.update(x, y, w, h)
        } else {
            popup.width = w
            popup.height = h
            popup.showAtLocation(rootFrame, Gravity.NO_GRAVITY, x, y)
            applyPopupSecure(popup)
        }
    }

    private fun applyPopupSecure(popup: PopupWindow) {
        runCatching {
            val root = popup.contentView?.rootView ?: return
            val params = root.layoutParams as? android.view.WindowManager.LayoutParams ?: return
            val flag = android.view.WindowManager.LayoutParams.FLAG_SECURE
            val next = if (secureKb) params.flags or flag else params.flags and flag.inv()
            if (next == params.flags) return
            params.flags = next
            (getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager)
                .updateViewLayout(root, params)
        }
    }

    private fun fadeOutKeyPopup() {
        val text = keyPopupText ?: return dismissKeyPopup()
        text.animate().alpha(0f).setDuration(100).withEndAction { dismissKeyPopup() }.start()
    }

    private fun dismissKeyPopup() {
        keyPopupText?.animate()?.cancel()
        keyPopup?.dismiss()
    }

    private fun hideKeyPopup() {
        dismissKeyPopup()
        hideAlternates()
        hideCommaMenu()
    }

    private fun punctHint(): String = when {
        isChinese -> "\uFF0C"
        isPersian -> "\u060C"
        else -> ","
    }

    private fun punctAlternates(): List<String> =
        if (langCode == "es") SPANISH_PUNCT_ALTERNATES
        else PUNCT_ALTERNATES.map {
            when {
                isChinese -> FULL_WIDTH[it] ?: it
                isPersian -> PERSIAN_PUNCT[it] ?: it
                else -> it
            }
        }

    private fun letterAlternates(label: String): List<String> {
        if (passwordField || isChinese) return emptyList()
        return LetterAlternates.forLabel(label, langCode)
    }

    private fun alternatesOpen(): Boolean = altIndex >= 0

    private fun showAlternates(
        anchor: RectF,
        viewOffsetX: Float,
        chars: List<String>,
        pointerId: Int,
    ) {
        if (passwordField || chars.size < 2) return
        val itemW = dp(46f)
        val itemH = dp(52f)
        val pad = dp(6f)
        val row = altRow ?: LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, pad, pad, pad)
            background = rounded(palette.panel, 14f)
            elevation = dp(6f).toFloat()
        }.also { altRow = it }
        if (altItems.size != chars.size) {
            row.removeAllViews()
            altItems = chars.map {
                TextView(this).apply {
                    textSize = 22f
                    gravity = Gravity.CENTER
                    setTextColor(palette.text)
                    row.addView(this, LinearLayout.LayoutParams(itemW, itemH))
                }
            }
        }
        val width = chars.size * itemW + pad * 2
        val height = itemH + pad * 2
        val edge = dp(4f)
        val screen = resources.displayMetrics.widthPixels
        val rightward = anchor.centerX() + itemW / 2f + (chars.size - 1) * itemW + pad <= screen - edge
        val ordered = if (rightward) chars else chars.reversed()
        altItems.forEachIndexed { i, view -> view.text = ordered[i] }

        val anchored = if (rightward) {
            anchor.centerX() - itemW / 2f - pad
        } else {
            anchor.centerX() + itemW / 2f + pad - width
        }
        val x = anchored.toInt().coerceIn(edge, (screen - width - edge).coerceAtLeast(edge))
        val y = anchor.top.toInt() - height - dp(6f)

        val popup = altPopup ?: PopupWindow(row, width, height).apply {
            isClippingEnabled = false
            isTouchable = false
            isFocusable = false
        }.also { altPopup = it }
        popup.contentView = row
        if (popup.isShowing) {
            popup.update(x, y, width, height)
        } else {
            popup.width = width
            popup.height = height
            popup.showAtLocation(rootFrame, Gravity.NO_GRAVITY, x, y)
            applyPopupSecure(popup)
        }
        altLeft = x - viewOffsetX + pad
        altStep = itemW.toFloat()
        altChars = ordered
        altPointer = pointerId
        altIndex = -1
        selectAlternate(if (rightward) 0 else altChars.lastIndex)
        haptic()
    }

    private fun selectAlternate(index: Int) {
        if (index == altIndex) return
        altIndex = index
        altItems.forEachIndexed { i, view ->
            view.background = if (i == index) rounded(palette.accentSoft, 10f) else null
            view.setTextColor(if (i == index) palette.accent else palette.text)
        }
    }

    private fun moveAlternates(x: Float) {
        if (!alternatesOpen() || altStep <= 0f) return
        val index = ((x - altLeft) / altStep).toInt().coerceIn(0, altChars.lastIndex)
        if (index != altIndex) {
            selectAlternate(index)
            haptic()
        }
    }

    private fun commitAlternate(): Boolean {
        val index = altIndex
        if (index < 0) return false
        val char = altChars.getOrNull(index)
        hideAlternates()
        if (char.isNullOrEmpty()) return false
        typeChar(char)
        return true
    }

    private fun hideAlternates() {
        if (altIndex < 0 && altPopup?.isShowing != true) return
        altIndex = -1
        altChars = emptyList()
        altPointer = -1
        altPopup?.dismiss()
    }

    private fun commaMenuOpen(): Boolean = commaPopup?.isShowing == true

    private inner class CommaMenuItem(context: Context) : View(context) {
        var highlighted = false
            set(value) {
                if (field == value) return
                field = value
                background = if (value) rounded(palette.accentSoft, 10f) else null
                invalidate()
            }

        override fun onDraw(canvas: Canvas) {
            drawKeyIcon(
                canvas, KeyIcon.EMOJI, width / 2f, height / 2f, dp(21f).toFloat(),
                if (highlighted) palette.accent else palette.text,
            )
        }
    }

    private fun showCommaMenu(anchor: RectF, viewOffsetX: Float, pointerId: Int) {
        val itemW = dp(46f)
        val itemH = dp(52f)
        val pad = dp(6f)
        val item = commaItem ?: CommaMenuItem(this).also { commaItem = it }
        val row = commaRow ?: LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
            background = rounded(palette.panel, 14f)
            elevation = dp(6f).toFloat()
            addView(item, LinearLayout.LayoutParams(itemW, itemH))
        }.also { commaRow = it }

        val width = itemW + pad * 2
        val height = itemH + pad * 2
        val edge = dp(4f)
        val screen = resources.displayMetrics.widthPixels
        val x = (anchor.centerX() - width / 2f).toInt()
            .coerceIn(edge, (screen - width - edge).coerceAtLeast(edge))
        val y = anchor.top.toInt() - height - dp(6f)

        val popup = commaPopup ?: PopupWindow(row, width, height).apply {
            isClippingEnabled = false
            isTouchable = false
            isFocusable = false
        }.also { commaPopup = it }
        popup.contentView = row
        if (popup.isShowing) {
            popup.update(x, y, width, height)
        } else {
            popup.width = width
            popup.height = height
            popup.showAtLocation(rootFrame, Gravity.NO_GRAVITY, x, y)
            applyPopupSecure(popup)
        }
        commaPointer = pointerId
        commaLeft = x - viewOffsetX + pad
        commaRight = commaLeft + itemW
        item.highlighted = true
        haptic()
    }

    private fun moveCommaMenu(x: Float) {
        val item = commaItem ?: return
        val tolerance = (commaRight - commaLeft) / 2f
        val inside = x >= commaLeft - tolerance && x <= commaRight + tolerance
        if (inside != item.highlighted) {
            item.highlighted = inside
            if (inside) haptic()
        }
    }

    private fun commitCommaMenu(pointerId: Int): Boolean {
        if (commaPointer != pointerId || !commaMenuOpen()) return false
        val open = commaItem?.highlighted == true
        hideCommaMenu()
        if (open) openEmojiPanel()
        return true
    }

    private fun hideCommaMenu() {
        commaPointer = -1
        commaItem?.highlighted = false
        if (commaPopup?.isShowing == true) commaPopup?.dismiss()
    }

    private fun openEmojiPanel() {
        if (emojiOpen) return
        val panel = emojiPanel ?: buildEmojiPanel().also {
            emojiPanel = it
            keyArea.addView(it, insetParams())
        }
        keyGrid.cancelTouches()
        hideKeyPopup()
        emojiOpen = true
        emojiAbc?.text = modeLabel()
        showEmojiCategory(if (recentEmoji().isEmpty()) 0 else -1)
        keyGrid.visibility = View.GONE
        panel.visibility = View.VISIBLE
        updateSuggestions()
    }

    private fun closeEmojiPanel() {
        if (!emojiOpen && emojiPanel?.visibility != View.VISIBLE) { emojiOpen = false; return }
        emojiOpen = false
        emojiPanel?.visibility = View.GONE
        if (::keyGrid.isInitialized) keyGrid.visibility = View.VISIBLE
        updateSuggestions()
    }

    private fun voiceTapped() {
        if (voiceActive) { voice?.stop(); return }
        if (encryptInFlight) return
        if (passwordField) { flash(getString(R.string.kb_password_field), error = true); return }
        if (!voiceSupported) {
            voiceSupported = VoiceInput.isSupported(this)
            if (!voiceSupported) { flash(getString(R.string.kb_voice_unavailable), error = true); return }
        }
        if (!VoiceInput.hasPermission(this)) { flash(getString(R.string.kb_voice_permission), error = true); return }
        beginVoice()
        val engine = voice ?: VoiceInput(this, voiceListener).also { voice = it }
        engine.start(VoiceInput.languageTag(langCode))
    }

    private fun beginVoice() {
        noteHostEdit()
        keyGrid.cancelTouches()
        hideKeyPopup()
        hideAlternates()
        hideChipMenu()
        voiceActive = true
        voiceTarget = fieldToken()
        voiceDraftAt = caret.coerceIn(0, draft.length)
        voiceDraftLen = 0
        val before = if (composeOn) draft.getOrNull(voiceDraftAt - 1)?.toString().orEmpty() else textBeforeCaret(1)
        voiceLead = if (VoiceInput.needsLeadingSpace(before, isChinese)) " " else ""
        styleVoiceButton()
        pulseVoice(up = true)
        handler.removeCallbacks(voiceTimeout)
        handler.removeCallbacks(voiceCutoff)
        handler.postDelayed(voiceTimeout, VOICE_MAX_MS)
        handler.postDelayed(voiceCutoff, VOICE_MAX_MS + VOICE_FINISH_MS)
    }

    private fun endVoice() {
        if (!voiceActive) return
        voiceActive = false
        voiceTarget = null
        voiceDraftLen = 0
        voiceLead = ""
        handler.removeCallbacks(voiceTimeout)
        handler.removeCallbacks(voiceCutoff)
        voiceButton?.let { button ->
            button.animate().cancel()
            button.scaleX = 1f
            button.scaleY = 1f
        }
        styleVoiceButton()
        updateAutoShift()
        refreshKeys()
        updateSuggestions()
    }

    private fun discardVoiceText() {
        if (composeOn) {
            val at = voiceDraftAt.coerceIn(0, draft.length)
            val end = (at + voiceDraftLen).coerceIn(at, draft.length)
            if (end > at) {
                draft = draft.removeRange(at, end)
                caret = at
                renderDraft()
            }
            return
        }
        if (!sameField(voiceTarget)) return
        val ic = currentInputConnection ?: return
        ic.setComposingText("", 1)
        ic.finishComposingText()
    }

    private fun cancelVoice() {
        voice?.cancel()
        if (!voiceActive) return
        discardVoiceText()
        endVoice()
    }

    private fun settleVoice() {
        if (!voiceActive) return
        voice?.cancel()
        if (!composeOn) currentInputConnection?.finishComposingText()
        endVoice()
    }

    private fun pulseVoice(up: Boolean) {
        val button = voiceButton ?: return
        val scale = if (up) VOICE_PULSE_SCALE else 1f
        button.animate()
            .scaleX(scale)
            .scaleY(scale)
            .setDuration(VOICE_PULSE_MS)
            .withEndAction { if (voiceActive) pulseVoice(!up) }
            .start()
    }

    private fun voiceFieldLost(): Boolean = !composeOn && !sameField(voiceTarget)

    private fun showVoiceText(text: String, done: Boolean) {
        val shown = if (text.isEmpty()) "" else voiceLead + text
        if (composeOn) {
            val at = voiceDraftAt.coerceIn(0, draft.length)
            val end = (at + voiceDraftLen).coerceIn(at, draft.length)
            draft = draft.substring(0, at) + shown + draft.substring(end)
            voiceDraftLen = shown.length
            caret = at + shown.length
            renderDraft()
            updateAutoShift()
            refreshKeys()
            return
        }
        val ic = currentInputConnection ?: return
        if (!done) {
            ic.setComposingText(shown, 1)
            return
        }
        if (shown.isEmpty()) ic.finishComposingText() else ic.commitText(shown, 1)
    }

    private val voiceListener = object : VoiceInput.Listener {
        override fun onVoicePartial(text: String) {
            if (!voiceActive) return
            if (voiceFieldLost()) { cancelVoice(); return }
            showVoiceText(text, done = false)
        }

        override fun onVoiceResult(text: String) {
            if (!voiceActive) return
            val spoken = text.trim()
            if (voiceFieldLost()) {
                cancelVoice()
                if (spoken.isNotEmpty()) {
                    keepInDraft(spoken)
                    flash(getString(R.string.kb_voice_field_changed), error = true)
                }
                return
            }
            showVoiceText(spoken, done = true)
            val empty = spoken.isEmpty()
            endVoice()
            if (empty) flash(getString(R.string.kb_voice_empty), error = true)
        }

        override fun onVoiceFailure(failure: VoiceInput.Failure) {
            if (voiceActive && !composeOn) currentInputConnection?.finishComposingText()
            endVoice()
            if (failure == VoiceInput.Failure.LANGUAGE) requestVoiceModel()
            flash(voiceFailureMessage(failure), error = true)
        }
    }

    private fun requestVoiceModel() {
        val tag = VoiceInput.languageTag(langCode)
        if (!voiceModelAsked.add(tag)) return
        VoiceInput.requestModel(this, tag)
    }

    private fun voiceFailureMessage(failure: VoiceInput.Failure): String = getString(
        when (failure) {
            VoiceInput.Failure.PERMISSION -> R.string.kb_voice_permission
            VoiceInput.Failure.LANGUAGE -> R.string.kb_voice_language
            VoiceInput.Failure.NO_SPEECH -> R.string.kb_voice_empty
            VoiceInput.Failure.BUSY -> R.string.kb_voice_busy
            VoiceInput.Failure.UNAVAILABLE -> R.string.kb_voice_unavailable
            VoiceInput.Failure.OTHER -> R.string.kb_voice_failed
        },
    )

    private val voiceTimeout = Runnable { if (voiceActive) voice?.stop() }

    private val voiceCutoff = Runnable { settleVoice() }

    private fun buildEmojiPanel(): LinearLayout {
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2f), dp(2f), dp(2f), dp(6f))
        }
        emojiGrid = grid
        emojiEmpty = TextView(this).apply {
            text = getString(R.string.kb_no_recents)
            textSize = 13f
            setTextColor(palette.textSecondary)
            gravity = Gravity.CENTER
            setPadding(0, dp(24f), 0, 0)
            visibility = View.GONE
        }
        grid.addView(emojiEmpty, LinearLayout.LayoutParams(MATCH, WRAP))
        val gridScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(grid, FrameLayout.LayoutParams(MATCH, FrameLayout.LayoutParams.WRAP_CONTENT))
        }

        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        emojiTabs = tabs
        val tabIcons = listOf("🕘") + EmojiData.categories.map { it.icon }
        tabIcons.forEachIndexed { i, icon ->
            tabs.addView(
                TextView(this).apply {
                    text = icon
                    textSize = 16f
                    gravity = Gravity.CENTER
                    setOnClickListener { haptic(); showEmojiCategory(i - 1) }
                },
                LinearLayout.LayoutParams(dp(34f), dp(30f)).apply { rightMargin = dp(2f) },
            )
        }
        val tabsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(tabs)
        }

        val abc = TextView(this).apply {
            text = "ABC"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.text)
            gravity = Gravity.CENTER
            background = keyFace(palette.keyFn)
            setOnClickListener { haptic(); closeEmojiPanel() }
        }
        emojiAbc = abc
        val del = IconKeyView(this, KeyIcon.BACKSPACE, repeatOnHold = true) { backspace() }

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(abc, LinearLayout.LayoutParams(dp(52f), dp(34f)))
            addView(
                tabsScroll,
                LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(8f); rightMargin = dp(8f) },
            )
            addView(del, LinearLayout.LayoutParams(dp(52f), dp(34f)))
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(gridScroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
            addView(bottom, LinearLayout.LayoutParams(MATCH, dp(42f)).apply { topMargin = dp(4f) })
        }
    }

    private fun emojiCell(): TextView = TextView(this).apply {
        textSize = 24f
        gravity = Gravity.CENTER
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), rounded(palette.accentSoft, 8f))
            addState(intArrayOf(), rounded(Color.TRANSPARENT, 8f))
        }
        isClickable = true
        setOnClickListener {
            val emoji = text.toString()
            if (emoji.isEmpty()) return@setOnClickListener
            settleVoice()
            haptic(); sound("char")
            typeChar(emoji)
            if (!noLearning) EmojiData.addRecent(emoji)
        }
    }

    private fun recentEmoji(): List<String> = if (cryptoLocked()) emptyList() else EmojiData.cachedRecents()

    private fun showEmojiCategory(index: Int) {
        val grid = emojiGrid ?: return
        emojiCategory = index
        val list = if (index < 0) recentEmoji() else EmojiData.categories[index].emoji
        emojiEmpty?.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE

        val perRow = 8
        val rowsNeeded = (list.size + perRow - 1) / perRow
        val offset = if (emojiEmpty != null) 1 else 0
        while (grid.childCount - offset < rowsNeeded) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            repeat(perRow) {
                row.addView(emojiCell(), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
            }
            grid.addView(row, LinearLayout.LayoutParams(MATCH, dp(42f)))
        }
        for (r in 0 until grid.childCount - offset) {
            val row = grid.getChildAt(offset + r) as? LinearLayout ?: continue
            if (r >= rowsNeeded) {
                row.visibility = View.GONE
                continue
            }
            row.visibility = View.VISIBLE
            for (c in 0 until perRow) {
                val cell = row.getChildAt(c) as? TextView ?: continue
                val i = r * perRow + c
                if (i < list.size) {
                    cell.text = list[i]
                    cell.visibility = View.VISIBLE
                } else {
                    cell.text = ""
                    cell.visibility = View.INVISIBLE
                }
            }
        }

        emojiTabs?.let { bar ->
            for (i in 0 until bar.childCount) {
                bar.getChildAt(i).background =
                    if (i == index + 1) rounded(palette.accentSoft, 8f) else null
            }
        }
        (grid.parent as? ScrollView)?.scrollTo(0, 0)
    }

    @SuppressLint("ViewConstructor", "ClickableViewAccessibility")
    private inner class IconKeyView(
        context: Context,
        private val icon: KeyIcon,
        private val repeatOnHold: Boolean = false,
        private val onTap: () -> Unit,
    ) : View(context) {
        private var repeat: Runnable? = null

        init {
            background = keyFace(palette.keyFn)
            isClickable = true
            isFocusable = true
            contentDescription = getString(
                if (icon == KeyIcon.BACKSPACE) R.string.kb_a11y_backspace else R.string.kb_a11y_enter,
            )
        }

        override fun performClick(): Boolean {
            super.performClick()
            onTap()
            return true
        }

        override fun onDraw(canvas: Canvas) {
            drawKeyIcon(canvas, icon, width / 2f, height / 2f - dp(1f) / 2f, dp(17f).toFloat(), palette.text)
        }

        override fun onDetachedFromWindow() {
            repeat?.let { this@KryptosImeService.handler.removeCallbacks(it) }
            repeat = null
            super.onDetachedFromWindow()
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    haptic(); sound("bs")
                    onTap()
                    if (repeatOnHold) {
                        val r = object : Runnable {
                            override fun run() {
                                onTap()
                                this@KryptosImeService.handler.postDelayed(this, 70)
                            }
                        }
                        repeat = r
                        this@KryptosImeService.handler.postDelayed(r, 380)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    repeat?.let { this@KryptosImeService.handler.removeCallbacks(it) }
                    repeat = null
                }
            }
            return true
        }
    }

    @SuppressLint("ViewConstructor")
    private inner class DraftTextView(context: Context) : TextView(context) {
        private val caretPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val caretThickness = dp(1.5f).toFloat()
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private var downX = 0f
        private var downY = 0f
        private var touchDecided = false
        private var caretDrag = false

        var caretOffset = -1
            set(value) {
                if (field != value) {
                    field = value
                    invalidate()
                }
            }

        var caretColor = 0
            set(value) {
                if (field != value) {
                    field = value
                    caretPaint.color = value
                    invalidate()
                }
            }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val offset = caretOffset
            if (offset < 0 || offset > text.length) return
            val l = layout ?: return
            val line = l.getLineForOffset(offset)
            val x = l.getPrimaryHorizontal(offset) + totalPaddingLeft - scrollX
            val top = (l.getLineTop(line) + totalPaddingTop - scrollY).toFloat()
            val bottom = (l.getLineBottom(line) + totalPaddingTop - scrollY).toFloat()
            canvas.drawRect(x, top, x + caretThickness, bottom, caretPaint)
        }

        private fun offsetAt(x: Float, y: Float): Int {
            val l = layout ?: return caret
            val bottom = (l.height - 1).coerceAtLeast(0)
            val vertical = (y - totalPaddingTop + scrollY).toInt().coerceIn(0, bottom)
            return l.getOffsetForHorizontal(l.getLineForVertical(vertical), x - totalPaddingLeft + scrollX)
        }

        private fun cancelScroll(event: MotionEvent) {
            val cancel = MotionEvent.obtain(event)
            cancel.action = MotionEvent.ACTION_CANCEL
            super.onTouchEvent(cancel)
            cancel.recycle()
        }

        private fun finishCaretDrag() {
            caretDrag = false
            touchDecided = false
            draftCaretTouchEnd()
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (caretOffset < 0) return super.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    touchDecided = false
                    caretDrag = false
                }
                MotionEvent.ACTION_MOVE -> if (!touchDecided) {
                    val dx = abs(event.x - downX)
                    val dy = abs(event.y - downY)
                    if (dx > touchSlop || dy > touchSlop) {
                        touchDecided = true
                        caretDrag = dx > dy
                        if (caretDrag) {
                            parent?.requestDisallowInterceptTouchEvent(true)
                            cancelScroll(event)
                            draftCaretTouchStart(feedback = true)
                        }
                    }
                }
            }
            if (caretDrag) {
                setDraftCaret(offsetAt(event.x, event.y))
                if (event.actionMasked == MotionEvent.ACTION_UP ||
                    event.actionMasked == MotionEvent.ACTION_CANCEL
                ) {
                    finishCaretDrag()
                }
                return true
            }
            val handled = super.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP && !touchDecided) {
                draftCaretTouchStart(feedback = false)
                setDraftCaret(offsetAt(event.x, event.y))
                draftCaretTouchEnd()
            }
            return handled
        }
    }

    @SuppressLint("ViewConstructor")
    private inner class KeyGridView(context: Context) : View(context) {
        var keys: List<List<Key>> = emptyList()

        private val keyH = dp(keyHeightDp).toFloat()
        private val rowGap = dp(keyGapDp).toFloat()
        private val labelH = dp(KeyMetrics.labelHeightDp(compactKeys)).toFloat()
        private val labelScale = labelH / dp(KeyMetrics.labelHeightDp(compact = false)).toFloat()
        private var hGap = 0f
        private val radius = dp(9f).toFloat()
        private val edge = dp(1.5f).toFloat()
        private val hysteresis = KeyZones.HYSTERESIS_DP * resources.displayMetrics.density
        val insets = Rect()
        private var faceTops = FloatArray(0)
        private val rowShifts = FloatArray(3)
        private val stepX = dp(8f).toFloat()
        private val stepY = dp(22f).toFloat()
        private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

        private val facePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.keyShadow }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        private val faceRect = RectF()

        private inner class Touch(var key: Key, var row: Int, var col: Int, val downX: Float, val downY: Float) {
            var stepsX = 0
            var stepsY = 0
            var moved = false
            var committed = false
            var holdRunnable: Runnable? = null
            var anchorX = downX
            var anchorY = downY
            var slid = false
        }

        private val active = mutableMapOf<Int, Touch>()
        private val pressed = mutableSetOf<Key>()
        private var repeatRunnable: Runnable? = null

        private var trackpadActive = false
        private var labelAlpha = 1f
        private var labelAnimator: android.animation.ValueAnimator? = null

        private fun setTrackpad(on: Boolean) {
            if (trackpadActive == on) return
            trackpadActive = on
            if (!on) caretTrackEnded()
            labelAnimator?.cancel()
            labelAnimator = android.animation.ValueAnimator.ofFloat(labelAlpha, if (on) 0f else 1f).apply {
                duration = 160
                interpolator = android.view.animation.DecelerateInterpolator()
                addUpdateListener { labelAlpha = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        private fun engageTrackpad(t: Touch) {
            if (t.moved) return
            t.moved = true
            t.holdRunnable?.let { handler.removeCallbacks(it) }
            t.holdRunnable = null
            haptic()
            setTrackpad(true)
        }

        init { isClickable = true }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            ViewCompat.setAccessibilityDelegate(this, a11y)
        }

        override fun onDetachedFromWindow() {
            labelAnimator?.cancel()
            super.onDetachedFromWindow()
        }

        fun relayout() {
            remapTouches()
            if (width > 0) layoutKeys()
            a11y.invalidateRoot()
            invalidate()
        }

        private fun remapTouches() {
            if (active.isEmpty()) { pressed.clear(); return }
            pressed.clear()
            for (t in active.values) {
                val fresh = keys.getOrNull(t.row)?.getOrNull(t.col) ?: continue
                if (fresh.id != t.key.id) continue
                t.key = fresh
                pressed.add(fresh)
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { layoutKeys() }

        private fun updateKeyGap(cell: Float) {
            hGap = dp(KeyMetrics.keyGapDp(keyDimensions, cell / resources.displayMetrics.density)).toFloat()
        }

        private fun updateFaceTops() {
            faceTops = FloatArray(keys.size) { insets.top + it * (keyH + rowGap) }
        }

        private fun cellTop(row: Int): Float = if (row == 0) 0f else faceTops[row]

        private fun cellBottom(row: Int): Float = if (row == keys.lastIndex) height.toFloat() else faceTops[row + 1]

        private fun layoutKeys() {
            val w = (width - insets.left - insets.right).toFloat()
            if (keys.any { row -> row.any { it.id == "gap" } }) {
                layoutSplit(w)
                return
            }
            val columns = keys.firstOrNull()?.sumOf { it.weight.toDouble() }?.toFloat() ?: return
            updateKeyGap(w / columns)
            updateFaceTops()
            keys.forEachIndexed { i, row ->
                val top = faceTops[i]
                val total = row.sumOf { it.weight.toDouble() }.toFloat()
                val first = row.indexOfFirst { it.id != "pad" }
                val last = row.indexOfLast { it.id != "pad" }
                var x = insets.left.toFloat()
                row.forEachIndexed { j, key ->
                    val kw = w * key.weight / total
                    key.visual.set(x + hGap / 2, top, x + kw - hGap / 2, top + keyH)
                    if (key.id == "pad") {
                        key.cell.setEmpty()
                    } else {
                        key.cell.set(
                            if (j == first) 0f else x,
                            cellTop(i),
                            if (j == last) width.toFloat() else x + kw,
                            cellBottom(i),
                        )
                    }
                    x += kw
                }
            }
        }

        private fun layoutSplit(w: Float) {
            val x0 = insets.left.toFloat()
            val halfWidth = w * SplitKeys.HALF
            val gapRight = w - halfWidth
            val sides = keys.map { row ->
                val gap = row.indexOfFirst { it.id == "gap" }
                if (gap < 0) row to emptyList() else row.subList(0, gap) to row.subList(gap + 1, row.size)
            }
            val weights = sides.map { (left, right) -> left.map { it.weight } to right.map { it.weight } }
            val unit = SplitKeys.unit(weights, w)
            updateKeyGap(unit)
            updateFaceTops()
            keys.forEachIndexed { i, row ->
                val top = faceTops[i]
                val cellTop = cellTop(i)
                val cellBottom = cellBottom(i)
                val (left, right) = sides[i]
                val leftWidths = sideWidths(left, unit, w)
                placeSide(left, leftWidths, x0 + halfWidth - leftWidths.sum(), 0f, x0 + halfWidth, top, cellTop, cellBottom)
                placeSide(
                    right, sideWidths(right, unit, w), x0 + gapRight, x0 + gapRight, width.toFloat(),
                    top, cellTop, cellBottom,
                )
                row.firstOrNull { it.id == "gap" }?.let { gap ->
                    gap.visual.set(x0 + halfWidth, top, x0 + halfWidth, top)
                    gap.cell.set(x0 + halfWidth, cellTop, x0 + gapRight, cellBottom)
                }
            }
        }

        private fun sideWidths(side: List<Key>, unit: Float, w: Float): List<Float> =
            SplitKeys.widths(side.map { it.weight }, side.indexOfFirst { it.id == "space" }, unit, w)

        private fun placeSide(
            side: List<Key>,
            widths: List<Float>,
            start: Float,
            cellStart: Float,
            cellEnd: Float,
            top: Float,
            cellTop: Float,
            cellBottom: Float,
        ) {
            var x = start
            side.forEachIndexed { j, key ->
                val kw = widths[j]
                key.visual.set(x + hGap / 2, top, x + kw - hGap / 2, top + keyH)
                key.cell.set(
                    if (j == 0) cellStart else x,
                    cellTop,
                    if (j == side.lastIndex) cellEnd else x + kw,
                    cellBottom,
                )
                x += kw
            }
        }

        override fun onDraw(canvas: Canvas) {
            val la = (labelAlpha * 255).toInt().coerceIn(0, 255)
            val scale = labelScale * keySize.labelScale
            fun faded(c: Int): Int = ColorUtils.setAlphaComponent(c, Color.alpha(c) * la / 255)
            keys.forEach { row ->
                row.forEach { key ->
                    if (key.id == "pad" || key.id == "gap") return@forEach
                    val bg = when {
                        key.id == "ret" -> palette.accent
                        key.id == "shift" && shiftState > 0 -> palette.key
                        key.id == "char" || key.id == "space" -> palette.key
                        else -> palette.keyFn
                    }
                    val face = if (key in pressed && !trackpadActive) ColorUtils.blendARGB(bg, Color.BLACK, 0.10f) else bg
                    canvas.drawRoundRect(key.visual, radius, radius, shadowPaint)
                    facePaint.color = face
                    val r = faceRect.apply { set(key.visual); bottom -= edge }
                    canvas.drawRoundRect(r, radius, radius, facePaint)
                    if (la == 0) return@forEach

                    val iconColor = when (key.id) {
                        "ret" -> Color.WHITE
                        else -> palette.text
                    }
                    if (key.icon != null) {
                        drawKeyIcon(canvas, key.icon, r.centerX(), r.centerY(), labelH * 0.41f, faded(iconColor))
                        if (key.id == "lang") drawHoldMark(canvas, r, faded(palette.textSecondary))
                    } else if (key.id == "comma") {
                        drawKeyIcon(
                            canvas, KeyIcon.EMOJI, r.centerX(), r.top + keyH * 0.32f,
                            labelH * 0.30f, faded(palette.textSecondary),
                        )
                        labelPaint.typeface = Typeface.DEFAULT
                        labelPaint.textSize = sp(30f * scale)
                        labelPaint.color = faded(palette.text)
                        drawGlyph(canvas, key.label, r.centerX(), r.top + keyH * 0.67f, labelPaint)
                    } else if (key.id == "punct") {
                        labelPaint.typeface = Typeface.DEFAULT
                        labelPaint.textSize = sp(21f * scale)
                        labelPaint.color = faded(palette.textSecondary)
                        drawGlyph(canvas, punctHint(), r.centerX(), r.top + keyH * 0.35f, labelPaint)
                        labelPaint.textSize = sp(30f * scale)
                        labelPaint.color = faded(palette.text)
                        drawGlyph(canvas, key.label, r.centerX(), r.top + keyH * 0.67f, labelPaint)
                    } else {
                        labelPaint.color = faded(when (key.id) {
                            "ret" -> Color.WHITE
                            "space" -> palette.textSecondary
                            else -> palette.text
                        })
                        labelPaint.textSize = when (key.id) {
                            "char" -> sp(26.4f * scale)
                            "space" -> sp(14f * scale)
                            "sym", "symtoggle" -> sp(13f * scale)
                            else -> sp(18f * scale)
                        }
                        labelPaint.typeface =
                            if (key.id == "sym" || key.id == "symtoggle") Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                        val cy = r.centerY() - (labelPaint.ascent() + labelPaint.descent()) / 2
                        canvas.drawText(key.label, r.centerX(), cy, labelPaint)
                    }
                }
            }
        }

        private fun positionOf(target: Key): Pair<Int, Int> {
            keys.forEachIndexed { r, row ->
                val c = row.indexOfFirst { it === target }
                if (c >= 0) return r to c
            }
            return -1 to -1
        }

        private fun dispatchKey(key: Key, fromTouch: Boolean) {
            settleVoice()
            when (key.id) {
                "char" -> typeChar(key.label)
                "punct" -> punctTapped(key.label)
                "zwnj" -> typeChar(ZWNJ)
                "bs" -> {
                    backspace()
                    if (fromTouch) startRepeat()
                }
                "shift" -> shiftTapped()
                "sym" -> symbolsTapped()
                "symtoggle" -> symPageTapped()
                "lang" -> langTapped()
                "comma" -> typeChar(key.label)
                "ret" -> returnTapped()
                "space" -> if (!fromTouch) spaceTapped()
            }
        }

        private fun keyDescription(key: Key): String = when (key.id) {
            "char", "punct", "comma" -> if (passwordField) getString(R.string.kb_a11y_hidden) else key.label
            "space" -> getString(R.string.kb_a11y_space)
            "bs" -> getString(R.string.kb_a11y_backspace)
            "ret" -> getString(R.string.kb_a11y_enter)
            "shift" -> getString(R.string.kb_a11y_shift)
            "lang" -> getString(R.string.kb_a11y_language)
            "zwnj" -> getString(R.string.kb_a11y_zwnj)
            else -> key.label
        }

        private fun keyByIndex(index: Int): Key? {
            var i = 0
            keys.forEach { row ->
                row.forEach { k ->
                    if (i == index) return k
                    i++
                }
            }
            return null
        }

        private fun indexOf(target: Key): Int {
            var i = 0
            keys.forEach { row ->
                row.forEach { k ->
                    if (k === target) return i
                    i++
                }
            }
            return ExploreByTouchHelper.INVALID_ID
        }

        private val a11y = object : ExploreByTouchHelper(this) {
            override fun getVirtualViewAt(x: Float, y: Float): Int {
                val key = keyAt(x, y) ?: return HOST_ID
                if (key.id == "pad" || key.id == "gap") return HOST_ID
                return indexOf(key)
            }

            override fun getVisibleVirtualViews(ids: MutableList<Int>) {
                var i = 0
                keys.forEach { row ->
                    row.forEach { k ->
                        if (k.id != "pad" && k.id != "gap") ids.add(i)
                        i++
                    }
                }
            }

            @Suppress("DEPRECATION")
            override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
                val key = keyByIndex(id)
                if (key == null) {
                    node.contentDescription = ""
                    node.setBoundsInParent(Rect(0, 0, 1, 1))
                    return
                }
                node.contentDescription = keyDescription(key)
                node.className = "android.widget.Button"
                node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK)
                if (key.id == "comma") {
                    node.addAction(
                        AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                            AccessibilityNodeInfoCompat.ACTION_LONG_CLICK,
                            getString(R.string.kb_a11y_emoji),
                        ),
                    )
                } else if (key.id == "punct" || key.id == "lang" ||
                    (key.id == "char" && letterAlternates(key.label).size > 1)
                ) {
                    node.addAction(AccessibilityNodeInfoCompat.ACTION_LONG_CLICK)
                }
                val r = Rect()
                key.visual.round(r)
                if (r.isEmpty) r.set(0, 0, 1, 1)
                node.setBoundsInParent(r)
            }

            override fun onPerformActionForVirtualView(id: Int, action: Int, arguments: Bundle?): Boolean {
                val key = keyByIndex(id) ?: return false
                if (action == AccessibilityNodeInfoCompat.ACTION_LONG_CLICK) {
                    haptic()
                    when (key.id) {
                        "punct" -> {
                            sound(key.id)
                            typeChar(punctAlternates().first())
                        }
                        "char" -> {
                            val alt = letterAlternates(key.label).getOrNull(1) ?: return false
                            sound(key.id)
                            typeChar(alt)
                        }
                        "comma" -> openEmojiPanel()
                        "lang" -> showKeyboardMenu()
                        else -> return false
                    }
                    return true
                }
                if (action != AccessibilityNodeInfoCompat.ACTION_CLICK) return false
                haptic()
                sound(key.id)
                dispatchKey(key, fromTouch = false)
                invalidate()
                return true
            }
        }

        override fun dispatchHoverEvent(event: MotionEvent): Boolean =
            a11y.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

        private fun keyAt(x: Float, y: Float): Key? {
            val row = keys.getOrNull(KeyZones.rowAt(y, faceTops, rowShifts)) ?: return null
            var nearest: Key? = null
            var nearestDist = Float.MAX_VALUE
            for (key in row) {
                if (key.id == "pad") continue
                if (x >= key.cell.left && x < key.cell.right) return if (key.id == "gap") null else key
                if (key.id == "gap") continue
                val d = abs(x - key.visual.centerX())
                if (d < nearestDist) {
                    nearestDist = d
                    nearest = key
                }
            }
            return nearest
        }

        private fun refreshShifts() {
            val offsets = if (compactKeys || splitKeys) null else TouchCalibration.current()
            val density = resources.displayMetrics.density
            for (i in rowShifts.indices) {
                rowShifts[i] = offsets?.shiftDp(i, rowGap / density, keyH / density)?.times(density) ?: 0f
            }
        }

        private fun learnTouch(t: Touch) {
            if (compactKeys || splitKeys || passwordField || noLearningField) return
            if (!t.slid && !t.key.visual.contains(t.downX, t.downY)) return
            val density = resources.displayMetrics.density
            TouchCalibration.record(t.row, (t.downY - t.key.visual.centerY()) / density, (keyH + rowGap) / density)
        }

        private fun rebuildPressed() {
            pressed.clear()
            active.values.forEach { pressed.add(it.key) }
        }

        private fun scheduleAlternates(t: Touch, pointerId: Int, anchor: RectF, chars: List<String>) {
            t.holdRunnable?.let { handler.removeCallbacks(it) }
            t.holdRunnable = null
            if (chars.size < 2) return
            val r = Runnable {
                if (isAttachedToWindow && active[pointerId] === t && !t.committed) {
                    openAlternates(anchor, chars, pointerId)
                }
            }
            t.holdRunnable = r
            handler.postDelayed(r, ALT_HOLD_MS)
        }

        private fun commitChar(t: Touch) {
            t.committed = true
            t.holdRunnable?.let { handler.removeCallbacks(it) }
            t.holdRunnable = null
            learnTouch(t)
            dispatchKey(t.key, fromTouch = true)
        }

        private fun retarget(t: Touch, pointerId: Int, x: Float, y: Float) {
            val next = keyAt(x, y) ?: return
            if (next === t.key || next.id != "char") return
            val cell = t.key.cell
            if (KeyZones.distanceOutside(cell.left, cell.top, cell.right, cell.bottom, x, y) < hysteresis) return
            val (row, col) = positionOf(next)
            t.key = next
            t.row = row
            t.col = col
            t.anchorX = x
            t.anchorY = y
            t.slid = true
            rebuildPressed()
            haptic()
            sound(next.id)
            val anchor = rectInWindow(next)
            showKeyPopup(next.label, anchor)
            scheduleAlternates(t, pointerId, anchor, letterAlternates(next.label))
            invalidate()
        }

        fun cancelTouches() {
            active.values.forEach { t -> t.holdRunnable?.let { handler.removeCallbacks(it) } }
            hideAlternates()
            hideCommaMenu()
            active.clear()
            pressed.clear()
            stopRepeat()
            setTrackpad(false)
            invalidate()
        }

        private fun startRepeat() {
            stopRepeat()
            val r = object : Runnable {
                override fun run() {
                    backspace()
                    handler.postDelayed(this, 70)
                }
            }
            repeatRunnable = r
            handler.postDelayed(r, 380)
        }

        private fun stopRepeat() {
            repeatRunnable?.let { handler.removeCallbacks(it) }
            repeatRunnable = null
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    val idx = e.actionIndex
                    flushPending()
                    refreshShifts()
                    val key = keyAt(e.getX(idx), e.getY(idx)) ?: return true
                    val (row, col) = positionOf(key)
                    val pointerId = e.getPointerId(idx)
                    val touch = Touch(key, row, col, e.getX(idx), e.getY(idx))
                    active[pointerId] = touch
                    pressed.add(key)
                    haptic()
                    sound(key.id)
                    if (key.id == "space") {
                        val r = Runnable { if (active.containsValue(touch)) engageTrackpad(touch) }
                        touch.holdRunnable = r
                        handler.postDelayed(r, 400)
                    }
                    if (key.id == "lang") {
                        val r = Runnable { if (isAttachedToWindow && active.containsValue(touch)) showKeyboardMenu() }
                        touch.holdRunnable = r
                        handler.postDelayed(r, ALT_HOLD_MS)
                    }
                    if (key.id == "char" || key.id == "punct") {
                        val anchor = rectInWindow(key)
                        showKeyPopup(key.label, anchor)
                        val chars =
                            if (key.id == "char") letterAlternates(key.label) else punctAlternates()
                        scheduleAlternates(touch, pointerId, anchor, chars)
                    }
                    if (key.id == "comma") {
                        val anchor = rectInWindow(key)
                        showKeyPopup(key.label, anchor)
                        val r = Runnable {
                            if (isAttachedToWindow && active.containsValue(touch)) {
                                dismissKeyPopup()
                                openCommaMenu(anchor, pointerId)
                            }
                        }
                        touch.holdRunnable = r
                        handler.postDelayed(r, ALT_HOLD_MS)
                    }
                    if (key.id != "char" && key.id != "punct" && key.id != "lang" && key.id != "comma") {
                        dispatchKey(key, fromTouch = true)
                    }
                    invalidate()
                }

                MotionEvent.ACTION_MOVE -> {
                    for (i in 0 until e.pointerCount) {
                        val id = e.getPointerId(i)
                        val t = active[id] ?: continue
                        if (id == altPointer) {
                            moveAlternates(e.getX(i))
                            continue
                        }
                        if (id == commaPointer) {
                            moveCommaMenu(e.getX(i))
                            continue
                        }
                        if (t.key.id == "char") {
                            val hold = t.holdRunnable
                            if (hold != null &&
                                (abs(e.getX(i) - t.anchorX) > slop * 2 || abs(e.getY(i) - t.anchorY) > slop * 2)
                            ) {
                                handler.removeCallbacks(hold)
                                t.holdRunnable = null
                            }
                            if (!t.committed) retarget(t, id, e.getX(i), e.getY(i))
                            continue
                        }
                        if (t.key.id != "space") continue
                        val dx = e.getX(i) - t.downX
                        val dy = e.getY(i) - t.downY
                        if (abs(dx) > slop * 2 || abs(dy) > slop * 2) engageTrackpad(t)
                        val nx = (dx / stepX).toInt()
                        if (nx != t.stepsX) { engageTrackpad(t); moveCaretH(nx - t.stepsX); t.stepsX = nx }
                        val ny = (dy / stepY).toInt()
                        if (ny != t.stepsY) { engageTrackpad(t); moveCaretV(ny - t.stepsY); t.stepsY = ny }
                    }
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                    val pointerId = e.getPointerId(e.actionIndex)
                    val t = active.remove(pointerId)
                    if (t != null) {
                        pressed.remove(t.key)
                        t.holdRunnable?.let { handler.removeCallbacks(it) }
                        val ownsAlternates = pointerId == altPointer
                        when (t.key.id) {
                            "space" -> {
                                if (!t.moved) {
                                    spaceTapped()
                                    learnTouch(t)
                                }
                                if (active.values.none { it.key.id == "space" }) setTrackpad(false)
                            }
                            "bs" -> stopRepeat()
                            "lang" -> dispatchKey(t.key, fromTouch = true)
                            "punct" -> {
                                if (!t.committed && !(ownsAlternates && commitAlternate())) {
                                    dispatchKey(t.key, fromTouch = true)
                                }
                                if (noPreviewKeysLeft()) fadeOutKeyPopup()
                            }
                            "char" -> {
                                if (ownsAlternates) commitAlternate() else if (!t.committed) commitChar(t)
                                if (noPreviewKeysLeft()) fadeOutKeyPopup()
                            }
                            "comma" -> {
                                if (!t.committed && !commitCommaMenu(pointerId)) {
                                    dispatchKey(t.key, fromTouch = true)
                                }
                                if (noPreviewKeysLeft()) fadeOutKeyPopup()
                            }
                        }
                        invalidate()
                    }
                }

                MotionEvent.ACTION_CANCEL -> {
                    cancelTouches()
                    fadeOutKeyPopup()
                }
            }
            return true
        }

        private fun noPreviewKeysLeft(): Boolean =
            active.values.none { it.key.id == "char" || it.key.id == "punct" || it.key.id == "comma" }

        private fun flushPending() {
            if (alternatesOpen() || commaMenuOpen()) return
            for (t in active.values.toList()) {
                if (t.committed) continue
                when (t.key.id) {
                    "char" -> commitChar(t)
                    "punct", "comma" -> {
                        t.committed = true
                        t.holdRunnable?.let { handler.removeCallbacks(it) }
                        t.holdRunnable = null
                        dispatchKey(t.key, fromTouch = true)
                    }
                }
            }
        }

        private fun openCommaMenu(anchor: RectF, pointerId: Int) {
            val loc = IntArray(2)
            getLocationInWindow(loc)
            showCommaMenu(anchor, loc[0].toFloat(), pointerId)
        }

        private fun openAlternates(anchor: RectF, chars: List<String>, pointerId: Int) {
            val loc = IntArray(2)
            getLocationInWindow(loc)
            hideKeyPopup()
            showAlternates(anchor, loc[0].toFloat(), chars, pointerId)
        }

        private fun rectInWindow(key: Key): RectF {
            val loc = IntArray(2)
            getLocationInWindow(loc)
            return RectF(
                key.visual.left + loc[0],
                key.visual.top + loc[1],
                key.visual.right + loc[0],
                key.visual.bottom + loc[1],
            )
        }
    }

    private companion object {
        private val FULL_WIDTH = mapOf(
            "," to "\uFF0C", "." to "\u3002", "?" to "\uFF1F", "!" to "\uFF01",
            ":" to "\uFF1A", ";" to "\uFF1B", "(" to "\uFF08", ")" to "\uFF09",
            "<" to "\u300A", ">" to "\u300B", "\\" to "\u3001", "$" to "\uFFE5",
            "~" to "\uFF5E", "_" to "\u2014\u2014", "^" to "\u2026\u2026",
        )

        private val PERSIAN_PUNCT = mapOf("," to "\u060C", "?" to "\u061F", ";" to "\u061B")

        private val PUNCT_ALTERNATES = listOf(",", "?", "!", ":", ";", "-")

        private val SPANISH_PUNCT_ALTERNATES = listOf(",", "?", "¿", "!", "¡", ":", "-")

        const val ZWNJ = "\u200C"
        const val ZWNJ_LABEL = "\u0640 \u0640"
        const val ALT_HOLD_MS = 300L

        const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
        const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
        const val COMPOSE_ICON_ID = 0x4B430001
        const val VOICE_ICON_ID = 0x4B430002
        const val CHIP_HEIGHT_DP = 30f
        const val PROFILE_TEXT_MIN_DP = 36f
        const val GAP_CARD_INSET_DP = 4f
        const val COMPOSE_ACTION_HEIGHT_DP = 34f
        const val COMPOSE_ACTION_COMPACT_DP = 26f
        const val FIELD_MIN_DP = 24f
        const val LARGE_SCREEN_DP = 600
        const val CIPHER_TAIL_CHARS = 24
        const val BAR_BUTTON_DP = 56f
        const val BAR_BUTTON_RADIUS_DP = 12f
        const val BAR_ICON_DP = 21f
        const val BAR_SEND_BADGE_DP = 16f
        const val BAR_MIC_DP = 44f
        const val BAR_TIGHT_SMALL_DP = 36f
        const val BAR_TIGHT_BUTTON_DP = 44f
        const val BAR_TIGHT_GAP_DP = 4f
        const val BAR_CHIPS_ROOMY_DP = 130f
        const val BAR_CHIPS_MIN_DP = 64f
        const val BAR_CHIPS_TIGHT_DP = 12f
        const val BAR_MIC_HEIGHT_DP = 36f
        const val BAR_BUTTON_COMPACT_DP = 36f
        const val BAR_SUGGESTIONS_DP = 210f
        const val BAR_MIC_RADIUS_DP = 16f
        const val BAR_MIC_ICON_DP = 18f
        const val VOICE_MAX_MS = 120_000L
        const val VOICE_FINISH_MS = 5_000L
        const val VOICE_PULSE_SCALE = 1.09f
        const val VOICE_PULSE_MS = 520L
        const val SEND_ASSIST_ATTEMPTS = 7
        const val SEND_ASSIST_FIRST_MS = 250L
        const val SEND_ASSIST_RETRY_MS = 250L
        const val FIELD_READ_MAX = 64 * 1024
        const val FIELD_CLEAR_CHUNK = 4096
        const val FIELD_CLEAR_ROUNDS = 64
        const val CARET_WINDOW_CHARS = 8192
        const val CARET_WINDOW_LINES = 64

        @Volatile private var live: KryptosImeService? = null
        private var purgeHooked = false
    }
}

internal fun kryptosKeyboardSelected(context: Context): Boolean = runCatching {
    val current = android.provider.Settings.Secure.getString(
        context.contentResolver,
        android.provider.Settings.Secure.DEFAULT_INPUT_METHOD,
    ) ?: return false
    android.content.ComponentName.unflattenFromString(current)?.packageName == context.packageName
}.getOrDefault(false)
