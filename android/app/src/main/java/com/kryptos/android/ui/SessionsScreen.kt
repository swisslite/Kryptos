package com.kryptos.android.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.ArrowBackIosNew
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.FileCopy
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.em
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kryptos.android.files.FileJobs
import com.kryptos.android.signal.SafetyCode
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.PopupProperties
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.kryptos.android.KryptosApp
import com.kryptos.android.R
import com.kryptos.android.security.launchFromApp
import com.kryptos.android.core.GroupFormat
import com.kryptos.android.core.KeyQr
import com.kryptos.android.signal.ChatId
import com.kryptos.android.signal.Contact
import com.kryptos.android.signal.GroupView
import com.kryptos.android.signal.PendingJoinView
import com.kryptos.android.signal.SignalService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SessionsScreen(
    modifier: Modifier = Modifier,
    homeSignal: Int = 0,
    onChatOpenChanged: (Boolean) -> Unit = {},
    onHowTo: () -> Unit = {},
) {
    val bgScope = rememberCoroutineScope()
    val contacts by SignalService.contacts.collectAsState()
    val groups by SignalService.groups.collectAsState()
    val joins by SignalService.pendingJoins.collectAsState()
    val profiles by SignalService.profiles.collectAsState()
    val currentID by SignalService.currentID.collectAsState()
    var openContact by remember { mutableStateOf<Contact?>(null) }
    var openGroup by remember { mutableStateOf<String?>(null) }
    var showMyKey by remember { mutableStateOf(false) }
    var showAdd by remember { mutableStateOf(false) }
    var showNewGroup by remember { mutableStateOf(false) }
    var showJoin by remember { mutableStateOf<String?>(null) }
    var joinName by remember { mutableStateOf("") }
    var tokens by remember { mutableStateOf<GroupTokens?>(null) }
    var showProfiles by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<Contact?>(null) }
    var confirmClear by remember { mutableStateOf<String?>(null) }
    var renameContact by remember { mutableStateOf<Contact?>(null) }
    var profileError by remember { mutableStateOf<String?>(null) }

    val selected: Any? = openContact ?: openGroup
    val focusManager = LocalFocusManager.current
    BackHandler(enabled = selected != null) { openContact = null; openGroup = null }

    LaunchedEffect(selected) {
        focusManager.clearFocus(force = true)
        onChatOpenChanged(selected != null)
    }
    DisposableEffect(Unit) { onDispose { onChatOpenChanged(false) } }

    var seenHomeSignal by remember { mutableIntStateOf(homeSignal) }
    LaunchedEffect(homeSignal) {
        if (homeSignal != seenHomeSignal) {
            seenHomeSignal = homeSignal
            openContact = null
            openGroup = null
        }
    }

    val list: @Composable (String?) -> Unit = { highlighted ->
        SessionsList(
            contacts = contacts,
            groups = groups,
            joins = joins,
            profiles = profiles,
            currentID = currentID,
            profileError = profileError,
            highlighted = highlighted,
            onProfileError = { profileError = it },
            onOpen = { openGroup = null; openContact = it },
            onOpenGroup = { openContact = null; openGroup = it },
            onPin = { chat, value ->
                bgScope.launch(Dispatchers.Default + NonCancellable) {
                    SignalService.setPinned(chat, value)
                }
            },
            onRename = { renameContact = it },
            onClear = { confirmClear = it },
            onDelete = { confirmDelete = it },
            onMyKey = { showMyKey = true },
            onAdd = { showAdd = true },
            onNewGroup = { showNewGroup = true },
            onJoin = { joinName = ""; showJoin = "" },
            onProfiles = { showProfiles = true },
            onHowTo = onHowTo,
        )
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val twoPane = maxWidth >= TWO_PANE_MIN_WIDTH
        val listWidth = (maxWidth * LIST_PANE_FRACTION).coerceIn(LIST_PANE_MIN_WIDTH, LIST_PANE_MAX_WIDTH)
        Row(Modifier.fillMaxSize()) {
            if (twoPane) {
                Box(Modifier.width(listWidth).fillMaxHeight()) {
                    list((selected as? Contact)?.fingerprint ?: (selected as? String)?.let(ChatId::group))
                }
                Box(Modifier.width(1.dp).fillMaxHeight().background(K.hairline))
            }
            AnimatedContent(
                targetState = selected,
                modifier = Modifier.weight(1f).fillMaxHeight(),
                transitionSpec = {
                    if (twoPane) {
                        fadeIn(tween(180)) togetherWith fadeOut(tween(120))
                    } else {
                        val push = targetState != null
                        val spec = tween<IntOffset>(durationMillis = 340, easing = FastOutSlowInEasing)
                        val fade = tween<Float>(durationMillis = 340, easing = FastOutSlowInEasing)
                        if (push) {
                            (slideInHorizontally(spec) { it } togetherWith
                                slideOutHorizontally(spec) { -it / 3 } + fadeOut(fade))
                                .apply { targetContentZIndex = 1f }
                        } else {
                            (slideInHorizontally(spec) { -it / 3 } + fadeIn(fade) togetherWith
                                slideOutHorizontally(spec) { it })
                                .apply { targetContentZIndex = 0f }
                        }
                    }
                },
                label = "chatNav",
            ) { target ->
                when {
                    target is Contact -> ChatScreen(target, Modifier.fillMaxSize()) { openContact = null }
                    target is String -> GroupChatScreen(target, Modifier.fillMaxSize(), onTokens = { tokens = it }) { openGroup = null }
                    twoPane -> EmptyChatPane()
                    else -> list(null)
                }
            }
        }
    }

    if (showMyKey) MyKeySheet { showMyKey = false }
    if (showAdd) {
        AddContactSheet(onDismiss = { showAdd = false }) { invite, name ->
            showAdd = false
            joinName = name
            showJoin = invite
        }
    }
    if (showNewGroup) {
        NewGroupSheet(onDismiss = { showNewGroup = false }) { id, invite ->
            openContact = null
            openGroup = id
            tokens = GroupTokens(R.string.group_invite_title, listOf(invite))
        }
    }
    showJoin?.let { initial ->
        JoinGroupSheet(initial, joinName, onDismiss = { showJoin = null }) { request ->
            tokens = GroupTokens(R.string.group_request_title, listOf(request))
        }
    }
    tokens?.let { GroupTokensSheet(it) { tokens = null } }
    if (showProfiles) ProfilesSheet { showProfiles = false }
    confirmDelete?.let { contact ->
        ConfirmDialog(
            title = stringResource(R.string.confirm_delete_contact_title),
            text = stringResource(R.string.confirm_delete_contact_text),
            confirmLabel = stringResource(R.string.delete),
            onConfirm = {
                if (openContact?.fingerprint == contact.fingerprint) openContact = null
                bgScope.launch(Dispatchers.Default + NonCancellable) {
                    SignalService.removeContact(contact)
                }
            },
            onDismiss = { confirmDelete = null },
        )
    }
    confirmClear?.let { chat ->
        ConfirmDialog(
            title = stringResource(R.string.confirm_clear_chat_title),
            text = stringResource(R.string.confirm_clear_chat_text),
            confirmLabel = stringResource(R.string.clear_chat),
            onConfirm = {
                bgScope.launch(Dispatchers.Default + NonCancellable) {
                    SignalService.clearChat(chat)
                }
            },
            onDismiss = { confirmClear = null },
        )
    }
    renameContact?.let { contact ->
        PromptDialog(
            title = stringResource(R.string.rename_contact),
            initial = contact.displayName,
            placeholder = stringResource(R.string.contact_name),
            confirmLabel = stringResource(R.string.save),
            onConfirm = { name ->
                bgScope.launch(Dispatchers.Default + NonCancellable) {
                    SignalService.renameContact(contact, name)
                }
            },
            onDismiss = { renameContact = null },
        )
    }
}

@Composable
private fun SessionsList(
    contacts: List<Contact>,
    groups: List<GroupView>,
    joins: List<PendingJoinView>,
    profiles: List<com.kryptos.android.signal.Profile>,
    currentID: String,
    profileError: String?,
    highlighted: String?,
    onProfileError: (String?) -> Unit,
    onOpen: (Contact) -> Unit,
    onOpenGroup: (String) -> Unit,
    onPin: (String, Boolean) -> Unit,
    onRename: (Contact) -> Unit,
    onClear: (String) -> Unit,
    onDelete: (Contact) -> Unit,
    onMyKey: () -> Unit,
    onAdd: () -> Unit,
    onNewGroup: () -> Unit,
    onJoin: () -> Unit,
    onProfiles: () -> Unit,
    onHowTo: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val autoDeleteMap by SignalService.autoDelete.collectAsState()
    val pinnedSet by SignalService.pinned.collectAsState()
    val verifiedSet by SignalService.verified.collectAsState()
    val unavailable by SignalService.unavailableProfiles.collectAsState()
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(2.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            var menu by remember { mutableStateOf(false) }
            Box(Modifier.weight(1f)) {
                Row(
                    Modifier.quietClickable { menu = true },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        profiles.firstOrNull { it.id == currentID }?.name ?: stringResource(R.string.tab_chats),
                        fontSize = 30.sp, fontWeight = FontWeight.Bold, color = K.textPrimary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(6.dp))
                    Icon(Icons.Default.ExpandMore, null, Modifier.size(22.dp), tint = K.textSecondary)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    ObscuredTouchGuard()
                    profiles.forEach { p ->
                        DropdownMenuItem(
                            leadingIcon = {
                                Icon(
                                    if (p.id == currentID) Icons.Default.Check else Icons.Default.Person,
                                    null, Modifier.size(18.dp),
                                    tint = if (p.id == currentID) K.accent else K.textSecondary,
                                )
                            },
                            text = {
                                Text(
                                    p.name, color = K.textPrimary,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
                                )
                            },
                            onClick = {
                                menu = false
                                onProfileError(null)
                                scope.launch {
                                    val ok = withContext(Dispatchers.Default + NonCancellable) {
                                        runCatching { SignalService.switchTo(p.id) }.getOrDefault(false)
                                    }
                                    if (!ok) onProfileError(p.name)
                                }
                            },
                        )
                    }
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Default.PersonAdd, null, Modifier.size(18.dp), tint = K.accent) },
                        text = { Text(stringResource(R.string.manage_profiles), color = K.textPrimary) },
                        onClick = { menu = false; onProfiles() },
                    )
                }
            }
            GlassIconButton(Icons.Default.QrCode, stringResource(R.string.my_key), onClick = onMyKey)
            Spacer(Modifier.width(10.dp))
            Box {
                var addMenu by remember { mutableStateOf(false) }
                GlassIconButton(Icons.Default.Add, stringResource(R.string.add_contact)) { addMenu = true }
                DropdownMenu(expanded = addMenu, onDismissRequest = { addMenu = false }) {
                    ObscuredTouchGuard()
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Default.PersonAdd, null, Modifier.size(18.dp), tint = K.accent) },
                        text = { Text(stringResource(R.string.add_contact), color = K.textPrimary) },
                        onClick = { addMenu = false; onAdd() },
                    )
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Default.Groups, null, Modifier.size(18.dp), tint = K.accent) },
                        text = { Text(stringResource(R.string.group_new), color = K.textPrimary) },
                        onClick = { addMenu = false; onNewGroup() },
                    )
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Default.GroupAdd, null, Modifier.size(18.dp), tint = K.accent) },
                        text = { Text(stringResource(R.string.group_join), color = K.textPrimary) },
                        onClick = { addMenu = false; onJoin() },
                    )
                }
            }
        }

        val brokenNames = (
            listOfNotNull(profileError) + profiles.filter { it.id in unavailable }.map { it.name }
            ).distinct()
        brokenNames.forEach { name ->
            Banner(stringResource(R.string.profile_unavailable, name), BannerKind.Error)
        }

        joins.forEach { join ->
            PendingJoinCard(join, contacts.firstOrNull { it.fingerprint == join.owner }?.displayName ?: join.owner.take(8))
        }
        if (contacts.isEmpty() && groups.isEmpty() && joins.isEmpty()) {
            EngineCard()
            GlassCard {
                Icon(Icons.AutoMirrored.Filled.Chat, null, Modifier.size(26.dp), tint = K.accent)
                Text(
                    stringResource(R.string.empty_title),
                    fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = K.textPrimary,
                )
                EmptyHint(onHowTo)
            }
        } else {
            val entries: List<Any> = groups + contacts
            val ordered = entries.partition { entry ->
                (if (entry is GroupView) entry.chat else (entry as Contact).fingerprint) in pinnedSet
            }.let { it.first + it.second }
            ordered.forEach { entry ->
                if (entry is GroupView) {
                    val isPinned = entry.chat in pinnedSet
                    GroupCard(
                        entry,
                        autoDelete = autoDeleteMap[entry.chat]?.let { it > 0 } == true,
                        pinned = isPinned,
                        selected = entry.chat == highlighted,
                        onOpen = { onOpenGroup(entry.id) },
                        onPin = { onPin(entry.chat, !isPinned) },
                        onClear = { onClear(entry.chat) },
                    )
                    return@forEach
                }
                val contact = entry as Contact
                val isPinned = contact.fingerprint in pinnedSet
                ContactCard(
                    contact,
                    autoDelete = autoDeleteMap[contact.fingerprint]?.let { it > 0 } == true,
                    pinned = isPinned,
                    verified = contact.fingerprint in verifiedSet,
                    selected = contact.fingerprint == highlighted,
                    onOpen = { onOpen(contact) },
                    onPin = { onPin(contact.fingerprint, !isPinned) },
                    onRename = { onRename(contact) },
                    onClear = { onClear(contact.fingerprint) },
                    onDelete = { onDelete(contact) },
                )
            }
        }
        Spacer(Modifier.height(8.dp + LocalTabBarInset.current))
    }
}

@Composable
private fun EmptyHint(onHowTo: () -> Unit) {
    val label = stringResource(R.string.help_howto)
    val hint = stringResource(R.string.empty_hint, label)
    val start = hint.lastIndexOf(label)
    val text = buildAnnotatedString {
        if (start < 0) {
            append(hint)
        } else {
            append(hint.substring(0, start))
            val style = TextLinkStyles(SpanStyle(color = K.accent, fontWeight = FontWeight.SemiBold))
            withLink(LinkAnnotation.Clickable(HOW_TO_LINK, style) { onHowTo() }) { append(label) }
            append(hint.substring(start + label.length))
        }
    }
    Text(text, lineHeight = 20.sp, color = K.textSecondary, autoSize = keepWordsWhole(14.sp))
}

private const val HOW_TO_LINK = "howto"

private val TWO_PANE_MIN_WIDTH = 640.dp
private const val LIST_PANE_FRACTION = 0.4f
private val LIST_PANE_MIN_WIDTH = 340.dp
private val LIST_PANE_MAX_WIDTH = 400.dp

@Composable
private fun EmptyChatPane() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Icon(
            Icons.AutoMirrored.Outlined.Chat, null,
            Modifier.size(56.dp),
            tint = K.textSecondary.copy(alpha = 0.35f),
        )
    }
}

@Composable
private fun EngineCard() {
    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.CheckCircle, null, Modifier.size(22.dp), tint = K.success)
            Spacer(Modifier.width(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    stringResource(R.string.engine_title),
                    fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = K.textPrimary,
                )
                Text(
                    stringResource(R.string.engine_ok),
                    fontSize = 14.sp, lineHeight = 20.sp, color = K.textSecondary,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContactCard(
    contact: Contact,
    autoDelete: Boolean,
    pinned: Boolean,
    verified: Boolean,
    selected: Boolean,
    onOpen: () -> Unit,
    onPin: () -> Unit,
    onRename: () -> Unit,
    onClear: () -> Unit,
    onDelete: () -> Unit,
) {
    val shape = RoundedCornerShape(KShape.corner)
    var menu by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction, pressedScale = 0.97f)
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .shadow(6.dp, shape, ambientColor = Color.Black.copy(alpha = 0.5f), spotColor = Color.Black.copy(alpha = 0.5f))
                .clip(shape)
                .background(K.card)
                .background(if (selected) K.accent.copy(alpha = 0.10f) else Color.Transparent)
                .border(1.dp, if (selected) K.accent.copy(alpha = 0.30f) else K.hairline, shape)
                .combinedClickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = onOpen,
                    onLongClick = { menu = true },
                )
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(contact.displayName)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    contact.displayName,
                    fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = K.textPrimary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
                )
                SafetyCodeLine(contact.fingerprint, verified, 11.sp)
            }
            if (pinned) {
                Icon(Icons.Default.PushPin, null, Modifier.size(15.dp), tint = K.textSecondary)
                Spacer(Modifier.width(6.dp))
            }
            if (autoDelete) {
                Icon(Icons.Default.Timer, null, Modifier.size(15.dp), tint = K.accent)
                Spacer(Modifier.width(6.dp))
            }
            Text("›", fontSize = 17.sp, color = K.textSecondary)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            ObscuredTouchGuard()
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Default.PushPin, null, Modifier.size(18.dp), tint = K.accent) },
                text = {
                    Text(
                        stringResource(if (pinned) R.string.unpin_chat else R.string.pin_chat),
                        color = K.textPrimary,
                    )
                },
                onClick = { menu = false; onPin() },
            )
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Default.Edit, null, Modifier.size(18.dp), tint = K.accent) },
                text = { Text(stringResource(R.string.rename), color = K.textPrimary) },
                onClick = { menu = false; onRename() },
            )
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Default.Delete, null, Modifier.size(18.dp), tint = K.danger) },
                text = { Text(stringResource(R.string.clear_chat), color = K.danger) },
                onClick = { menu = false; onClear() },
            )
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Default.Close, null, Modifier.size(18.dp), tint = K.danger) },
                text = { Text(stringResource(R.string.delete_contact), color = K.danger) },
                onClick = { menu = false; onDelete() },
            )
        }
    }
}

@Composable
internal fun ScrollToBottom(visible: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(150)) + scaleIn(tween(150), initialScale = 0.8f),
        exit = fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.8f),
        modifier = modifier,
    ) {
        GlassIconButton(
            Icons.Default.ExpandMore,
            stringResource(R.string.chat_scroll_bottom),
            size = 40.dp,
            onClick = onClick,
        )
    }
}

@Composable
private fun ChatScreen(contact: Contact, modifier: Modifier = Modifier, onBack: () -> Unit) {
    val context = LocalContext.current
    val messages by SignalService.messages.collectAsState()
    var lastCipher by remember { mutableStateOf<SentCipher?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var autoDeleteOpen by remember { mutableStateOf(false) }
    var compareOpen by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var decrypting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val profileId by SignalService.currentID.collectAsState()
    var viewing by remember { mutableStateOf<SignalService.OpenedFile?>(null) }
    val fileJobs by FileJobs.active.collectAsState()

    val allContacts by SignalService.contacts.collectAsState()
    val live = allContacts.firstOrNull { it.fingerprint == contact.fingerprint } ?: contact
    val msgs = messages[contact.fingerprint] ?: emptyList()
    val autoDeleteMap by SignalService.autoDelete.collectAsState()
    val autoDeleteSecs = autoDeleteMap[contact.fingerprint]?.takeIf { it > 0 }
    val verifiedSet by SignalService.verified.collectAsState()
    val hasExpiring = msgs.any { it.expiryAt != null }

    LaunchedEffect(hasExpiring) {
        if (!hasExpiring) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(5_000)
            withContext(Dispatchers.Default) { runCatching { SignalService.purgeExpiredMessages() } }
        }
    }

    LaunchedEffect(msgs.size) {
        if (msgs.isNotEmpty()) listState.animateScrollToItem(0)
    }

    var settledCount by remember { mutableIntStateOf(msgs.size) }
    val removing = msgs.size < settledCount
    LaunchedEffect(msgs.size) {
        withFrameNanos { }
        settledCount = msgs.size
    }

    Column(
        modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassIconButton(Icons.Default.ArrowBackIosNew, null, size = 40.dp, mirrored = true) { onBack() }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    live.displayName,
                    fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = K.textPrimary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
                )
                SafetyCodeLine(live.fingerprint, live.fingerprint in verifiedSet, 10.sp)
            }
            Spacer(Modifier.width(10.dp))
            Box {
                GlassIconButton(Icons.Default.MoreVert, null, size = 40.dp, tint = K.textPrimary) { menuOpen = true }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                    properties = MENU_OVER_KEYBOARD,
                ) {
                    ObscuredTouchGuard()
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Default.VerifiedUser, null, Modifier.size(18.dp), tint = K.accent) },
                        text = { Text(stringResource(R.string.compare_keys), color = K.textPrimary) },
                        onClick = { menuOpen = false; compareOpen = true },
                    )
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Default.Timer, null, Modifier.size(18.dp), tint = K.accent) },
                        text = { Text(stringResource(R.string.auto_delete), color = K.textPrimary) },
                        onClick = { menuOpen = false; autoDeleteOpen = true },
                    )
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Default.Edit, null, Modifier.size(18.dp), tint = K.accent) },
                        text = { Text(stringResource(R.string.rename_contact), color = K.textPrimary) },
                        onClick = { menuOpen = false; renaming = true },
                    )
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Default.Delete, null, Modifier.size(18.dp), tint = K.danger) },
                        text = { Text(stringResource(R.string.clear_chat), color = K.danger) },
                        onClick = { menuOpen = false; confirmClear = true },
                    )
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Default.Close, null, Modifier.size(18.dp), tint = K.danger) },
                        text = { Text(stringResource(R.string.delete_contact), color = K.danger) },
                        onClick = { menuOpen = false; confirmDelete = true },
                    )
                }
            }
        }

        val atBottom by remember {
            derivedStateOf {
                listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
            }
        }
        Box(Modifier.weight(1f)) {
            LazyColumn(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
                state = listState,
                reverseLayout = true,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(msgs.asReversed(), key = { it.id }) { msg ->
                    val file = msg.file
                    if (file != null) {
                        FileBubble(
                            profileId, file, msg.mine,
                            Modifier.animateItem(placementSpec = if (removing) MESSAGE_MOVE else null),
                            onOpen = { viewing = SignalService.OpenedFile(profileId, live.fingerprint, live.displayName, msg, file) },
                            onDelete = {
                                scope.launch(Dispatchers.Default + NonCancellable) {
                                    SignalService.deleteMessage(contact, msg.id)
                                }
                            },
                        )
                        return@items
                    }
                    Bubble(
                        msg.text, msg.mine, Modifier.animateItem(placementSpec = if (removing) MESSAGE_MOVE else null),
                        onCopy = { copySensitive(context, msg.text, context.getString(R.string.copied)) },
                        onDelete = {
                            scope.launch(Dispatchers.Default + NonCancellable) {
                                SignalService.deleteMessage(contact, msg.id)
                            }
                        },
                    )
                }
                if (autoDeleteSecs != null) {
                    item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                            Row(
                                Modifier
                                    .clip(CircleShape)
                                    .background(K.fieldFill)
                                    .border(1.dp, K.hairline, CircleShape)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Default.Timer, null, Modifier.size(12.dp), tint = K.textSecondary)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    stringResource(R.string.auto_delete_hint, autoDeleteLabel(autoDeleteSecs)),
                                    fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = K.textSecondary,
                                )
                            }
                        }
                    }
                }
                if (msgs.isEmpty()) {
                    item {
                        Text(
                            stringResource(R.string.chat_hint),
                            fontSize = 12.sp, lineHeight = 16.sp, fontFamily = FontFamily.Monospace,
                            color = K.textSecondary, textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                        )
                    }
                }
            }
            ScrollToBottom(
                visible = !atBottom,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 12.dp, bottom = 12.dp),
            ) {
                scope.launch { listState.animateScrollToItem(0) }
            }
        }

        val shownError = remember { mutableStateOf("") }
        LaunchedEffect(error) { error?.let { shownError.value = it } }
        AnimatedVisibility(
            visible = error != null,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Text(
                shownError.value, fontSize = 13.sp, color = K.danger,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }

        SentCipherBanner(lastCipher) { lastCipher = null }

        fileJobs.filter { it.profile == profileId && it.contact == contact.fingerprint }.forEach { job ->
            FileJobCard(job, Modifier.padding(horizontal = 12.dp).align(Alignment.CenterHorizontally))
        }

        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            GlassIconButton(
                Icons.Default.Archive, stringResource(R.string.paste_and_decrypt),
                size = 48.dp, enabled = !decrypting,
            ) {
                error = null
                val clip = clipboardText(context)
                if (clip.isBlank()) {
                    error = context.getString(R.string.clipboard_empty)
                    return@GlassIconButton
                }
                decrypting = true
                scope.launch {
                    error = pasteAndOpen(context, clip, contact.fingerprint)
                    decrypting = false
                }
            }
            ChatInput(
                onFiles = { sources ->
                    error = null
                    scope.launch {
                        val outcome = KryptosApp.scope.async(Dispatchers.Main) {
                            exchangeFiles(context.applicationContext, sources, profileId, contact.fingerprint)
                        }.await()
                        error = outcome.error?.let { context.getString(it) }
                        if (outcome.sealed.isNotEmpty() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                            FileIntents.share(context, outcome.sealed)
                        }
                    }
                },
            ) { text ->
                error = null
                val outcome = withContext(Dispatchers.Default + NonCancellable) {
                    runCatching {
                        val sealed = SignalService.encrypt(text, contact)
                        copyCipher(context, sealed.armored, null)
                        SentCipher(sealed.armored, sealed.hidden)
                    }
                }
                outcome.fold(
                    onSuccess = { sent ->
                        lastCipher = sent
                        true
                    },
                    onFailure = { e ->
                        error = context.getString(
                            when (e) {
                                is com.kryptos.android.signal.NoSessionForContactException -> R.string.session_lost
                                is com.kryptos.android.signal.StorageUnavailableException -> R.string.storage_unavailable
                                else -> R.string.encrypt_failed
                            }
                        )
                        false
                    },
                )
            }
        }
    }

    if (renaming) {
        PromptDialog(
            title = stringResource(R.string.rename_contact),
            initial = live.displayName,
            placeholder = stringResource(R.string.contact_name),
            confirmLabel = stringResource(R.string.save),
            onConfirm = { name ->
                scope.launch(Dispatchers.Default + NonCancellable) {
                    SignalService.renameContact(contact, name)
                }
            },
            onDismiss = { renaming = false },
        )
    }
    if (confirmClear) {
        ConfirmDialog(
            title = stringResource(R.string.confirm_clear_chat_title),
            text = stringResource(R.string.confirm_clear_chat_text),
            confirmLabel = stringResource(R.string.clear_chat),
            onConfirm = {
                scope.launch(Dispatchers.Default + NonCancellable) { SignalService.clearChat(contact) }
            },
            onDismiss = { confirmClear = false },
        )
    }
    if (confirmDelete) {
        ConfirmDialog(
            title = stringResource(R.string.confirm_delete_contact_title),
            text = stringResource(R.string.confirm_delete_contact_text),
            confirmLabel = stringResource(R.string.delete),
            onConfirm = {
                scope.launch(Dispatchers.Default + NonCancellable) { SignalService.removeContact(contact) }
                onBack()
            },
            onDismiss = { confirmDelete = false },
        )
    }

    if (compareOpen) CompareKeysSheet(live) { compareOpen = false }

    viewing?.let { opened ->
        if (msgs.any { it.id == opened.message.id }) {
            FileViewerDialog(opened) { viewing = null }
        } else {
            viewing = null
        }
    }

    if (autoDeleteOpen) {
        AutoDeleteSheet(autoDeleteSecs, onDismiss = { autoDeleteOpen = false }) { secs ->
            scope.launch(Dispatchers.Default + NonCancellable) {
                SignalService.setAutoDelete(secs, contact)
            }
        }
    }
}

internal suspend fun pasteAndOpen(context: Context, clip: String, chat: String): String? {
    val outcome = withContext(Dispatchers.Default + NonCancellable) {
        runCatching { SignalService.open(clip) }.also { result ->
            if (result.isSuccess && com.kryptos.android.signal.AppSettingsStore.clearClipboardOnDecrypt) {
                com.kryptos.android.security.ClipboardGuard.clearIfOurs(context, clip)
            }
        }
    }
    return outcome.fold(
        onSuccess = { opened ->
            if (opened is SignalService.Opened.Text && opened.chat != chat) {
                context.getString(R.string.decrypted_other_contact, opened.title)
            } else {
                null
            }
        },
        onFailure = { e -> context.getString(decryptError(e)) },
    )
}

internal fun decryptError(e: Throwable): Int = when {
    (e as? com.kryptos.android.core.CipherException)?.kind == com.kryptos.android.core.CipherException.Kind.UNSUPPORTED_FORMAT ->
        R.string.msg_newer_version
    e is com.kryptos.android.signal.NoSessionForContactException -> R.string.session_lost
    e is com.kryptos.android.signal.PreKeyUnavailableException -> R.string.decrypt_prekey_used
    e is com.kryptos.android.signal.StorageUnavailableException -> R.string.storage_unavailable
    else -> R.string.decrypt_failed
}

@Composable
internal fun ColumnScope.SentCipherBanner(lastCipher: SentCipher?, onDone: () -> Unit) {
    val context = LocalContext.current
    val shownCipher = remember { mutableStateOf(SentCipher("", false)) }
    LaunchedEffect(lastCipher) {
        val sent = lastCipher
        if (sent != null) {
            shownCipher.value = sent
            kotlinx.coroutines.delay(SENT_BANNER_MS)
            onDone()
        } else {
            kotlinx.coroutines.delay(400)
            shownCipher.value = SentCipher("", false)
        }
    }
    AnimatedVisibility(
        visible = lastCipher != null,
        enter = expandVertically(spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow)) + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        val cipher = shownCipher.value.text
        val hidden = shownCipher.value.hidden
        Row(
            Modifier
                .padding(horizontal = 12.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(KShape.corner))
                .background(K.card)
                .border(1.dp, K.hairline, RoundedCornerShape(KShape.corner))
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (hidden) Icons.Default.VisibilityOff else Icons.Default.Check,
                null, Modifier.size(18.dp), tint = K.success,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                stringResource(if (hidden) R.string.sent_banner_stego else R.string.sent_banner),
                fontSize = 13.sp, lineHeight = 17.sp, color = K.textPrimary,
                modifier = Modifier.weight(1f),
            )
            Icon(
                Icons.Default.Share, stringResource(R.string.share),
                Modifier
                    .size(20.dp)
                    .quietClickable { shareText(context, cipher) },
                tint = K.accent,
            )
            Spacer(Modifier.width(12.dp))
            Icon(
                Icons.Default.Close, null,
                Modifier
                    .size(20.dp)
                    .quietClickable(onClick = onDone),
                tint = K.textSecondary,
            )
        }
    }
}

@Composable
internal fun AutoDeleteSheet(current: Double?, onDismiss: () -> Unit, onPick: (Double?) -> Unit) {
    val presets = listOf(
        stringResource(R.string.off) to null,
        stringResource(R.string.s30) to 30.0,
        stringResource(R.string.m5) to 300.0,
        stringResource(R.string.h1) to 3600.0,
        stringResource(R.string.h8) to 8 * 3600.0,
        stringResource(R.string.d1) to 24 * 3600.0,
        stringResource(R.string.w1) to 7 * 24 * 3600.0,
    )
    KSheet(stringResource(R.string.auto_delete), onDismiss = onDismiss) {
        GlassCard(spacing = 0.dp) {
            presets.forEachIndexed { i, (label, secs) ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .quietClickable {
                            onDismiss()
                            onPick(secs)
                        }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(label, fontSize = 15.sp, color = K.textPrimary, modifier = Modifier.weight(1f))
                    if (current == secs) {
                        Icon(Icons.Default.Check, null, Modifier.size(18.dp), tint = K.accent)
                    }
                }
                if (i < presets.lastIndex) CardDivider()
            }
        }
    }
}

@Composable
internal fun rememberSafetyCode(fingerprint: String): String? {
    val mine by SignalService.myFingerprint.collectAsState()
    var code by remember(mine, fingerprint) { mutableStateOf(SignalService.cachedSafetyCode(fingerprint)) }
    LaunchedEffect(mine, fingerprint) {
        if (code == null) code = withContext(Dispatchers.Default) { SignalService.safetyCode(fingerprint) }
    }
    return code
}

@Composable
internal fun SafetyCodeLine(fingerprint: String, verified: Boolean, fontSize: TextUnit) {
    val code = rememberSafetyCode(fingerprint)?.let(SafetyCode::short).orEmpty()
    val label = stringResource(R.string.verified)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val tint = K.textSecondary
    val text = buildAnnotatedString {
        if (verified && !rtl) {
            appendInlineContent(VERIFIED_MARK, label)
            append(' ')
        }
        append(code)
        if (verified && rtl) {
            append(' ')
            appendInlineContent(VERIFIED_MARK, label)
        }
    }
    Text(
        text,
        color = tint,
        autoSize = shrinkToFit(fontSize, SAFETY_CODE_MIN_SP),
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        inlineContent = mapOf(
            VERIFIED_MARK to InlineTextContent(Placeholder(1.3.em, 1.3.em, PlaceholderVerticalAlign.TextCenter)) {
                Icon(Icons.Outlined.VerifiedUser, null, Modifier.fillMaxSize(), tint = tint)
            },
        ),
        style = monoValueStyle(),
    )
}

private const val VERIFIED_MARK = "verified"
private const val SAFETY_CODE_MIN_SP = 6f

@Composable
internal fun CompareKeysSheet(contact: Contact, onDismiss: () -> Unit) {
    val code = rememberSafetyCode(contact.fingerprint)
    val verifiedSet by SignalService.verified.collectAsState()
    val verified = contact.fingerprint in verifiedSet
    val scope = rememberCoroutineScope()
    val style = LocalTextStyle.current.copy(
        fontFamily = FontFamily.Monospace,
        textDirection = TextDirection.Ltr,
        textAlign = TextAlign.Center,
    )
    KSheet(stringResource(R.string.compare_keys), onDismiss) {
        Text(
            contact.displayName,
            fontSize = 15.sp, color = K.textSecondary,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
        GlassCard(spacing = 6.dp) {
            SafetyCode.rows(code.orEmpty()).forEachIndexed { i, row ->
                if (i == 2) Spacer(Modifier.height(10.dp))
                Text(
                    row,
                    modifier = Modifier.fillMaxWidth(),
                    color = K.textPrimary,
                    autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = 22.sp),
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                    style = style,
                )
            }
        }
        if (verified) {
            SecondaryButton(stringResource(R.string.clear_verification), Modifier.fillMaxWidth(), enabled = code != null) {
                scope.launch(Dispatchers.Default + NonCancellable) { SignalService.setVerified(contact, false) }
            }
        } else {
            PrimaryButton(stringResource(R.string.mark_verified), Modifier.fillMaxWidth(), enabled = code != null) {
                scope.launch(Dispatchers.Default + NonCancellable) { SignalService.setVerified(contact, true) }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Bubble(
    text: String,
    mine: Boolean,
    modifier: Modifier = Modifier,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    val bright = K.accentBright
    val accent = K.accent
    val incoming = K.incomingBubble
    val fill = remember(mine, bright, accent, incoming) {
        if (mine) Brush.verticalGradient(listOf(bright, accent)) else SolidColor(incoming)
    }
    var menu by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val linkColor = if (mine) Color.White else K.link
    val links = remember(text) { MessageLinks.find(text) }
    val body = remember(text, linkColor, links) { MessageLinks.styled(text, linkColor, links) }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Box(
        modifier.fillMaxWidth(),
        contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box {
            Text(
                body,
                fontSize = 16.sp,
                lineHeight = 21.sp,
                color = if (mine) Color.White else K.textPrimary,
                style = LocalTextStyle.current.copy(textDirection = TextDirection.ContentOrLtr),
                onTextLayout = { layout = it },
                modifier = Modifier
                    .widthIn(max = 300.dp)
                    .clip(shape)
                    .background(fill)
                    .then(if (mine) Modifier else Modifier.border(1.dp, K.hairline, shape))
                    .combinedClickable(
                        interactionSource = null,
                        indication = null,
                        onClick = {},
                        onLongClick = { menu = true },
                    )
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onLongPress = { menu = true },
                            onTap = { position ->
                                MessageLinks.hit(links, layout, position)
                                    ?.let { MessageLinks.open(context, it) }
                            },
                        )
                    },
            )
            DropdownMenu(
                expanded = menu,
                onDismissRequest = { menu = false },
                properties = MENU_OVER_KEYBOARD,
            ) {
                ObscuredTouchGuard()
                DropdownMenuItem(
                    leadingIcon = { Icon(Icons.Outlined.FileCopy, null, Modifier.size(18.dp), tint = K.accent) },
                    text = { Text(stringResource(R.string.copy), color = K.textPrimary) },
                    onClick = { menu = false; onCopy() },
                )
                DropdownMenuItem(
                    leadingIcon = { Icon(Icons.Default.Delete, null, Modifier.size(18.dp), tint = K.danger) },
                    text = { Text(stringResource(R.string.delete_message), color = K.danger) },
                    onClick = { menu = false; onDelete() },
                )
            }
        }
    }
}

private const val SENT_BANNER_MS = 7000L

internal val MESSAGE_MOVE = spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntOffset.VisibilityThreshold)

internal val MENU_OVER_KEYBOARD = PopupProperties(
    flags = WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM,
)

internal class SentCipher(val text: String, val hidden: Boolean)

@Composable
internal fun autoDeleteLabel(secs: Double): String = when (secs) {
    30.0 -> stringResource(R.string.s30)
    300.0 -> stringResource(R.string.m5)
    3600.0 -> stringResource(R.string.h1)
    8 * 3600.0 -> stringResource(R.string.h8)
    24 * 3600.0 -> stringResource(R.string.d1)
    7 * 24 * 3600.0 -> stringResource(R.string.w1)
    else -> "${secs.toInt()} s"
}

private val QR_PLATE_PADDING = 6.dp
private val KEY_QR_MAX = 420.dp
private val QR_SHEET_CHROME = 64.dp

private class QrRender(val bitmap: Bitmap?)

private fun hostWindow(view: View): Window? {
    var node: Any? = view
    while (node is View) {
        if (node is DialogWindowProvider) return node.window
        node = node.parent
    }
    return (view.context as? Activity)?.window
}

@Composable
fun KeepScreenBright() {
    val view = LocalView.current
    val window = remember(view) { hostWindow(view) }
    DisposableEffect(window) {
        val previous = window?.attributes?.screenBrightness
        window?.let { it.attributes = it.attributes.apply { screenBrightness = 1f } }
        onDispose {
            if (window != null && previous != null) {
                window.attributes = window.attributes.apply { screenBrightness = previous }
            }
        }
    }
}

@Composable
internal fun QrPlate(payload: ByteArray?, unavailable: String?, onHide: () -> Unit) {
    KeepScreenBright()
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val windowHeight = LocalWindowInfo.current.containerDpSize.height
        val safe = WindowInsets.safeDrawing
        val room = windowHeight - with(density) { (safe.getTop(density) + safe.getBottom(density)).toDp() } -
            QR_SHEET_CHROME
        val qrPlate = remember { BringIntoViewRequester() }
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            val availablePx = with(density) {
                (minOf(maxWidth, KEY_QR_MAX, room) - QR_PLATE_PADDING * 2).roundToPx()
            }
            val rendered by produceState<QrRender?>(null, payload, availablePx) {
                val bytes = payload ?: return@produceState
                value = QrRender(withContext(Dispatchers.Default) { KeyQr.bitmap(bytes, availablePx) })
            }
            val qr = rendered?.bitmap
            if (qr != null) {
                LaunchedEffect(qr) { qrPlate.bringIntoView() }
                Box(
                    Modifier
                        .bringIntoViewRequester(qrPlate)
                        .shadow(10.dp, RoundedCornerShape(KShape.cornerSmall))
                        .clip(RoundedCornerShape(KShape.cornerSmall))
                        .background(Color.White)
                        .padding(QR_PLATE_PADDING)
                ) {
                    Image(
                        qr.asImageBitmap(),
                        null,
                        Modifier.size(with(density) { qr.width.toDp() }),
                        filterQuality = FilterQuality.None,
                    )
                }
            } else if (rendered != null && unavailable != null) {
                Banner(unavailable, BannerKind.Warning)
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.quietClickable(onClick = onHide),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.VisibilityOff, null, Modifier.size(16.dp), tint = K.accent)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.hide_qr), fontSize = 14.sp, color = K.accent)
        }
    }
}

@Composable
private fun MyKeySheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val share by produceState<SignalService.KeyShare?>(initialValue = null) {
        value = withContext(Dispatchers.Default) { runCatching { SignalService.myKeyShare() }.getOrNull() }
    }
    val keyString = share?.text ?: ""
    val safety by SignalService.mySafetyNumber.collectAsState()
    val profiles by SignalService.profiles.collectAsState()
    val scope = rememberCoroutineScope()
    val currentID by SignalService.currentID.collectAsState()
    var showQR by remember { mutableStateOf(false) }

    KSheet(stringResource(R.string.my_key), onDismiss) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(CircleShape)
                .background(K.accent.copy(alpha = 0.12f))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Person, null, Modifier.size(18.dp), tint = K.accent)
            Spacer(Modifier.width(8.dp))
            FieldLabel(stringResource(R.string.key_for_profile))
            Spacer(Modifier.width(6.dp))
            Text(
                profiles.firstOrNull { it.id == currentID }?.name ?: "",
                fontSize = 12.sp, fontWeight = FontWeight.Bold, color = K.textPrimary,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
                modifier = Modifier.weight(1f, fill = false),
            )
        }

        if (showQR) {
            QrPlate(share?.payload, stringResource(R.string.qr_unavailable)) { showQR = false }
        } else {
            GlassCard(onClick = { if (keyString.isNotEmpty()) showQR = true }) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(Icons.Default.QrCode, null, Modifier.size(44.dp), tint = K.accent)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        stringResource(R.string.show_qr),
                        fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = K.textPrimary,
                    )
                    Text(
                        stringResource(R.string.qr_scan_hint),
                        fontSize = 14.sp, color = K.textSecondary, textAlign = TextAlign.Center,
                    )
                }
            }
        }

        GlassCard(spacing = 8.dp) {
            FieldLabel(stringResource(R.string.safety_number))
            Text(
                SafetyCode.rows(safety).joinToString("\n"),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold, color = K.accent,
                style = monoValueStyle(),
            )
            Text(
                stringResource(R.string.key_public_hint),
                fontSize = 13.sp, lineHeight = 18.sp, color = K.textSecondary,
            )
        }

        Row {
            SecondaryButton(
                stringResource(R.string.copy_key),
                Modifier.weight(1f),
                icon = Icons.Outlined.FileCopy,
                accent = true,
                enabled = keyString.isNotEmpty(),
            ) {
                com.kryptos.android.security.ClipboardGuard.copyPlain(
                    context, keyString, context.getString(R.string.copied),
                )
            }
            Spacer(Modifier.width(12.dp))
            PrimaryButton(
                stringResource(R.string.share),
                Modifier.weight(1f),
                icon = Icons.Default.Share,
                enabled = keyString.isNotEmpty(),
                busy = keyString.isEmpty(),
            ) { shareText(context, keyString) }
        }
    }
}

@Composable
internal fun rememberQrScan(onDenied: () -> Unit, onScanned: (ByteArray) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.let { onScanned(it.toByteArray(Charsets.ISO_8859_1)) }
    }
    val startScan = {
        scanLauncher.launchFromApp(
            ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setBeepEnabled(false)
                .setOrientationLocked(false)
                .setCaptureActivity(PortraitCaptureActivity::class.java)
                .addExtra("TRY_HARDER", true)
                .addExtra("CHARACTER_SET", KeyQr.CHARSET)
        )
    }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startScan() else onDenied()
    }
    return {
        if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startScan()
        } else {
            cameraLauncher.launchFromApp(Manifest.permission.CAMERA)
        }
    }
}

@Composable
private fun AddContactSheet(onDismiss: () -> Unit, onInvite: (String, String) -> Unit) {
    val context = LocalContext.current
    var name by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var scanned by remember { mutableStateOf<ByteArray?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var cameraDenied by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val scan = rememberQrScan(onDenied = { cameraDenied = true }) { bytes ->
        val invite = GroupFormat.decodeInviteQr(bytes)
        if (invite != null) {
            onInvite(GroupFormat.encodeInvite(invite.code, invite.bundle), name)
        } else {
            scanned = bytes
            key = ""
            error = null
        }
    }

    KSheet(stringResource(R.string.add_contact), onDismiss) {
        GlassCard {
            FieldLabel(stringResource(R.string.contact_name))
            KTextField(name, { name = it }, placeholder = stringResource(R.string.contact_name_hint), maxLines = 1)
            FieldLabel(stringResource(R.string.paste_key))
            KTextField(key, { key = it; scanned = null }, mono = true, minLines = 3, maxLines = 6)
            if (scanned != null) Banner(stringResource(R.string.scan_captured), BannerKind.Success)
            SecondaryButton(
                stringResource(R.string.scan_qr),
                Modifier.fillMaxWidth(),
                icon = Icons.Default.QrCodeScanner,
                accent = true,
            ) {
                cameraDenied = false
                scan()
            }
            SecondaryButton(
                stringResource(R.string.paste),
                Modifier.fillMaxWidth(),
                icon = Icons.Default.ContentPaste,
                accent = true,
            ) {
                error = null
                val clip = clipboardText(context)
                if (clip.isBlank()) {
                    error = context.getString(R.string.clipboard_empty)
                } else {
                    key = clip
                    scanned = null
                }
            }
            PrimaryButton(
                stringResource(R.string.add),
                Modifier.fillMaxWidth(),
                icon = Icons.Default.Add,
                enabled = (key.isNotBlank() || scanned != null) && !adding,
                busy = adding,
            ) {
                val raw = key
                val payload = scanned
                val display = name.trim()
                error = null
                if (payload == null && SignalService.isGroupInvite(raw)) {
                    onInvite(raw, name)
                    return@PrimaryButton
                }
                adding = true
                scope.launch {
                    val outcome = withContext(Dispatchers.Default + NonCancellable) {
                        runCatching {
                            if (payload != null) SignalService.addContactFromScan(payload, display)
                            else SignalService.addContact(raw, display)
                        }
                    }
                    adding = false
                    outcome.onSuccess { onDismiss() }.onFailure { e ->
                        error = context.getString(
                            when {
                                e is com.kryptos.android.signal.OwnKeyException -> R.string.add_own_key
                                e is com.kryptos.android.signal.StorageUnavailableException ||
                                    e is IllegalStateException -> R.string.storage_unavailable
                                payload != null -> R.string.scan_unreadable
                                else -> R.string.not_a_kryptos_message
                            }
                        )
                    }
                }
            }
            if (cameraDenied) CameraDeniedNotice()
            error?.let { Banner(it, BannerKind.Error) }
        }
    }
}

@Composable
internal fun CameraDeniedNotice() {
    val context = LocalContext.current
    Banner(stringResource(R.string.camera_denied), BannerKind.Warning)
    SecondaryButton(
        stringResource(R.string.open_app_settings),
        Modifier.fillMaxWidth(),
        icon = Icons.AutoMirrored.Filled.OpenInNew,
    ) { openAppSettings(context) }
}

private fun openAppSettings(context: Context) {
    openSystemSettings(
        context,
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        ),
    )
}

@Composable
private fun ProfilesSheet(onDismiss: () -> Unit) {
    val profiles by SignalService.profiles.collectAsState()
    val scope = rememberCoroutineScope()
    val currentID by SignalService.currentID.collectAsState()
    var newName by remember { mutableStateOf("") }
    var confirmRegenerate by remember { mutableStateOf(false) }
    var actionError by remember { mutableStateOf<String?>(null) }
    val current = profiles.firstOrNull { it.id == currentID }
    var confirmDeleteProfile by remember { mutableStateOf<com.kryptos.android.signal.Profile?>(null) }
    var renameProfile by remember { mutableStateOf<com.kryptos.android.signal.Profile?>(null) }
    val safety by SignalService.mySafetyNumber.collectAsState()

    KSheet(stringResource(R.string.profiles), onDismiss) {
        GlassCard {
            Text(
                stringResource(R.string.profiles_intro),
                fontSize = 14.sp, lineHeight = 20.sp, color = K.textSecondary,
            )
        }

        GlassCard(spacing = 0.dp) {
            FieldLabel(stringResource(R.string.profiles).uppercase())
            Spacer(Modifier.height(10.dp))
            profiles.forEach { p ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .quietClickable {
                            actionError = null
                            scope.launch {
                                val ok = withContext(Dispatchers.Default + NonCancellable) {
                                    runCatching { SignalService.switchTo(p.id) }.getOrDefault(false)
                                }
                                if (!ok) actionError = p.name
                            }
                        }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        if (p.id == currentID) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                        null, Modifier.size(20.dp),
                        tint = if (p.id == currentID) K.accent else K.textSecondary,
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        p.name,
                        fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = K.textPrimary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        Modifier
                            .size(36.dp)
                            .quietClickable { renameProfile = p },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.Edit, stringResource(R.string.rename), Modifier.size(18.dp), tint = K.accent)
                    }
                    if (profiles.size > 1) {
                        Box(
                            Modifier
                                .size(36.dp)
                                .quietClickable { confirmDeleteProfile = p },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Default.Delete, stringResource(R.string.delete), Modifier.size(18.dp), tint = K.danger)
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            CardDivider()
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                KTextField(
                    newName, { newName = it },
                    Modifier.weight(1f),
                    placeholder = stringResource(R.string.profile_name),
                    maxLines = 1,
                )
                Spacer(Modifier.width(10.dp))
                GlassIconButton(
                    Icons.Default.Add,
                    stringResource(R.string.new_profile),
                    filled = true,
                ) {
                    val name = newName
                    newName = ""
                    actionError = null
                    scope.launch {
                        val created = withContext(Dispatchers.Default + NonCancellable) {
                            runCatching { SignalService.createProfile(name) }.getOrNull()
                        }
                        if (created == null) actionError = name
                    }
                }
            }
        }

        renameProfile?.let { p ->
            PromptDialog(
                title = stringResource(R.string.rename_profile),
                initial = p.name,
                placeholder = stringResource(R.string.profile_name),
                confirmLabel = stringResource(R.string.save),
                onConfirm = { name ->
                    scope.launch(Dispatchers.Default + NonCancellable) {
                        SignalService.renameProfile(p.id, name)
                    }
                },
                onDismiss = { renameProfile = null },
            )
        }

        confirmDeleteProfile?.let { p ->
            ConfirmDialog(
                title = stringResource(R.string.confirm_delete_profile_title),
                text = stringResource(R.string.confirm_delete_profile_text),
                confirmLabel = stringResource(R.string.delete),
                onConfirm = {
                    actionError = null
                    scope.launch {
                        val ok = withContext(Dispatchers.Default + NonCancellable) {
                            runCatching { SignalService.deleteProfile(p.id) }.getOrDefault(false)
                        }
                        if (!ok) actionError = p.name
                    }
                },
                onDismiss = { confirmDeleteProfile = null },
            )
        }

        actionError?.let { name ->
            Banner(stringResource(R.string.profile_unavailable, name), BannerKind.Error)
        }

        GlassCard {
            FieldLabel(stringResource(R.string.current_profile))
            Text(
                current?.name.orEmpty(),
                fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = K.textPrimary,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
            )
            FieldLabel(stringResource(R.string.safety_number_label))
            Text(
                SafetyCode.rows(safety).joinToString("\n"),
                fontSize = 14.sp,
                color = K.accent,
                style = monoValueStyle(),
            )
            SecondaryButton(
                stringResource(R.string.regenerate_key),
                Modifier.fillMaxWidth(),
            ) { confirmRegenerate = true }
        }

        if (confirmRegenerate) {
            ConfirmDialog(
                title = stringResource(R.string.regenerate_title),
                text = stringResource(R.string.regenerate_text),
                confirmLabel = stringResource(R.string.regenerate_confirm),
                onConfirm = {
                    actionError = null
                    val name = current?.name.orEmpty()
                    scope.launch {
                        val ok = withContext(Dispatchers.Default + NonCancellable) {
                            runCatching { SignalService.regenerateCurrentIdentity() }.getOrDefault(false)
                        }
                        if (!ok) actionError = name
                    }
                },
                onDismiss = { confirmRegenerate = false },
            )
        }
    }
}

@Composable
internal fun RowScope.ChatInput(onFiles: ((List<Uri>) -> Unit)?, onSend: suspend (String) -> Boolean) {
    var draft by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val shape = RoundedCornerShape(24.dp)
    Spacer(Modifier.width(10.dp))
    Box(Modifier.weight(1f)) {
        BasicTextField(
            draft, { draft = it },
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(K.card)
                .border(1.dp, K.hairline, shape)
                .padding(start = 18.dp, end = if (onFiles != null) 46.dp else 18.dp, top = 14.dp, bottom = 14.dp),
            textStyle = TextStyle(fontSize = 16.sp, color = K.textPrimary, textDirection = TextDirection.Content),
            cursorBrush = SolidColor(K.accent),
            maxLines = 4,
            decorationBox = { inner ->
                Box {
                    if (draft.isEmpty()) Text(stringResource(R.string.message), fontSize = 16.sp, color = K.textSecondary)
                    Box(Modifier.fillMaxWidth(), propagateMinConstraints = true) { inner() }
                }
            },
        )
        if (onFiles != null) AttachButton(Modifier.align(Alignment.BottomEnd), onFiles)
    }
    Spacer(Modifier.width(10.dp))
    GlassIconButton(
        Icons.Default.Lock, stringResource(R.string.encrypt_and_copy),
        size = 48.dp, filled = true,
        enabled = draft.isNotBlank() && !sending,
    ) {
        if (sending) return@GlassIconButton
        val text = draft.trim()
        sending = true
        scope.launch {
            if (onSend(text)) draft = ""
            sending = false
        }
    }
}

@Composable
private fun AttachButton(modifier: Modifier, onFiles: (List<Uri>) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { picked ->
        if (picked.isNotEmpty()) onFiles(picked.take(FileIntents.MAX_SOURCES))
    }
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { picked ->
        if (picked.isNotEmpty()) onFiles(picked.take(FileIntents.MAX_SOURCES))
    }
    Box(
        modifier
            .size(48.dp)
            .clip(CircleShape)
            .quietClickable { menu = true },
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Default.AttachFile, stringResource(R.string.files_files), Modifier.size(22.dp), tint = K.accent)
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, properties = MENU_OVER_KEYBOARD) {
            ObscuredTouchGuard()
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Default.Image, null, Modifier.size(18.dp), tint = K.accent) },
                text = { Text(stringResource(R.string.files_gallery), color = K.textPrimary) },
                onClick = {
                    menu = false
                    runCatching { gallery.launchFromApp(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
                },
            )
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.InsertDriveFile, null, Modifier.size(18.dp), tint = K.accent) },
                text = { Text(stringResource(R.string.files_files), color = K.textPrimary) },
                onClick = {
                    menu = false
                    runCatching { documents.launchFromApp(arrayOf("*/*")) }
                },
            )
        }
    }
}

internal class FileExchange(val sealed: List<SignalService.OpenedFile>, val error: Int?)

internal suspend fun exchangeFiles(context: Context, sources: List<Uri>, profile: String, contact: String): FileExchange {
    val (ours, plain) = sources.partition { FileJobs.isOurs(context, it) }
    var error: Int? = null
    for (source in ours) {
        try {
            FileJobs.receive(context, source)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = withContext(Dispatchers.IO) { fileError(e, sending = false) }
        }
    }
    val (sealed, failed) = sealAll(context, plain, profile, contact)
    return FileExchange(sealed, failed ?: error)
}
