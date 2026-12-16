package com.kryptos.android.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ArrowBackIosNew
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kryptos.android.KryptosApp
import com.kryptos.android.R
import com.kryptos.android.core.GroupFormat
import com.kryptos.android.files.FileJobs
import com.kryptos.android.signal.BadKeyStringException
import com.kryptos.android.signal.ChatMessage
import com.kryptos.android.signal.Contact
import com.kryptos.android.signal.FileRef
import com.kryptos.android.signal.GroupEvents
import com.kryptos.android.signal.GroupFullException
import com.kryptos.android.signal.GroupMemberException
import com.kryptos.android.signal.GroupView
import com.kryptos.android.signal.GroupWire
import com.kryptos.android.signal.MemberUnreachableException
import com.kryptos.android.signal.OwnInviteException
import com.kryptos.android.signal.PendingJoinView
import com.kryptos.android.signal.SignalService
import com.kryptos.android.signal.StorageUnavailableException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class GroupTokens(@StringRes val title: Int, val tokens: List<String>)

@Composable
private fun rememberNames(group: GroupView?): (String) -> String {
    val contacts by SignalService.contacts.collectAsState()
    val you = stringResource(R.string.group_you)
    return remember(group, contacts, you) {
        { fingerprint ->
            if (group?.members?.any { it.fingerprint == fingerprint && it.me } == true) {
                you
            } else {
                GroupWire.memberLabel(fingerprint, contacts, group?.names.orEmpty())
            }
        }
    }
}

@Composable
private fun eventText(code: String, nameOf: (String) -> String, me: String): String {
    fun names(rest: String) = rest.split(',').filter { it.isNotEmpty() }.joinToString(", ", transform = nameOf)
    return when {
        code == GroupEvents.CREATED -> stringResource(R.string.group_event_created)
        code == GroupEvents.JOINED -> stringResource(R.string.group_event_joined)
        code == GroupEvents.CLOSED -> stringResource(R.string.group_closed)
        code == GroupEvents.REKEYED -> stringResource(R.string.group_event_rekeyed)
        code.startsWith(GroupEvents.ADDED) -> stringResource(R.string.group_event_added, names(code.removePrefix(GroupEvents.ADDED)))
        code.startsWith(GroupEvents.REMOVED) -> stringResource(R.string.group_event_removed, names(code.removePrefix(GroupEvents.REMOVED)))
        code.startsWith(GroupEvents.LEFT) -> {
            val who = code.removePrefix(GroupEvents.LEFT)
            if (who == me) stringResource(R.string.group_left) else stringResource(R.string.group_event_left, nameOf(who))
        }
        else -> ""
    }
}

@Composable
private fun statusText(group: GroupView): String? = when {
    group.status == com.kryptos.android.signal.GroupRecord.LEFT -> stringResource(R.string.group_left)
    group.status == com.kryptos.android.signal.GroupRecord.CLOSED -> stringResource(R.string.group_closed)
    else -> null
}

@Composable
internal fun GroupAvatar(size: androidx.compose.ui.unit.Dp = 44.dp) {
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(K.accent.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Default.Groups, null, Modifier.size(size * 0.55f), tint = K.accent)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun GroupCard(
    group: GroupView,
    autoDelete: Boolean,
    pinned: Boolean,
    selected: Boolean,
    onOpen: () -> Unit,
    onPin: () -> Unit,
    onClear: () -> Unit,
) {
    val shape = RoundedCornerShape(KShape.corner)
    var menu by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction, pressedScale = 0.97f)
    val attention = group.isOwner && (group.updatePending || group.requests.any { !it.approved })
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
            GroupAvatar()
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    group.name,
                    fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = K.textPrimary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
                )
                Text(
                    statusText(group) ?: stringResource(R.string.group_members_count, group.members.size),
                    fontSize = 12.sp, color = K.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (attention) {
                Box(Modifier.size(9.dp).clip(CircleShape).background(K.accent))
                Spacer(Modifier.width(8.dp))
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
                text = { Text(stringResource(if (pinned) R.string.unpin_chat else R.string.pin_chat), color = K.textPrimary) },
                onClick = { menu = false; onPin() },
            )
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Default.Delete, null, Modifier.size(18.dp), tint = K.danger) },
                text = { Text(stringResource(R.string.clear_chat), color = K.danger) },
                onClick = { menu = false; onClear() },
            )
        }
    }
}

@Composable
internal fun PendingJoinCard(join: PendingJoinView, ownerName: String) {
    val scope = rememberCoroutineScope()
    val shape = RoundedCornerShape(KShape.corner)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(K.card)
            .border(1.dp, K.hairline, shape)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(K.fieldFill),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Default.HourglassEmpty, null, Modifier.size(22.dp), tint = K.textSecondary)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                ownerName,
                fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = K.textPrimary,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
            )
            Text(stringResource(R.string.group_waiting), fontSize = 12.sp, color = K.textSecondary)
        }
        Icon(
            Icons.Default.Close, stringResource(R.string.cancel),
            Modifier
                .size(22.dp)
                .quietClickable {
                    scope.launch(Dispatchers.Default + NonCancellable) { SignalService.cancelJoin(join.owner, join.code) }
                },
            tint = K.textSecondary,
        )
    }
}

@Composable
private fun ContactPicker(contacts: List<Contact>, chosen: Set<String>, excluded: Set<String>, onToggle: (String) -> Unit) {
    val available = contacts.filterNot { it.fingerprint in excluded }
    if (available.isEmpty()) return
    GlassCard(spacing = 0.dp) {
        FieldLabel(stringResource(R.string.group_members))
        available.forEachIndexed { i, contact ->
            val on = contact.fingerprint in chosen
            Row(
                Modifier
                    .fillMaxWidth()
                    .quietClickable { onToggle(contact.fingerprint) }
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(contact.displayName, 32.dp)
                Spacer(Modifier.width(12.dp))
                Text(
                    contact.displayName,
                    fontSize = 15.sp, color = K.textPrimary, modifier = Modifier.weight(1f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
                )
                Icon(
                    if (on) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                    null, Modifier.size(22.dp), tint = if (on) K.accent else K.textSecondary,
                )
            }
            if (i < available.lastIndex) CardDivider()
        }
    }
}

@Composable
internal fun NewGroupSheet(onDismiss: () -> Unit, onCreated: (String, String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val contacts by SignalService.contacts.collectAsState()
    var name by remember { mutableStateOf("") }
    var myName by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf(setOf<String>()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    KSheet(stringResource(R.string.group_new), onDismiss) {
        GlassCard {
            FieldLabel(stringResource(R.string.group_name))
            KTextField(name, { name = it }, placeholder = stringResource(R.string.group_name), maxLines = 1)
            FieldLabel(stringResource(R.string.group_my_name))
            KTextField(myName, { myName = it }, placeholder = stringResource(R.string.group_my_name), maxLines = 1)
        }
        ContactPicker(contacts, chosen, emptySet()) { fp ->
            error = null
            chosen = when {
                fp in chosen -> chosen - fp
                chosen.size >= GroupFormat.MAX_MEMBERS - 1 -> chosen.also { error = context.getString(R.string.group_full) }
                else -> chosen + fp
            }
        }
        error?.let { Banner(it, BannerKind.Error) }
        PrimaryButton(
            stringResource(R.string.group_create),
            Modifier.fillMaxWidth(),
            icon = Icons.Default.Groups,
            enabled = GroupFormat.cleanName(name).isNotEmpty() && !busy,
            busy = busy,
        ) {
            busy = true
            error = null
            scope.launch {
                val outcome = withContext(Dispatchers.Default + NonCancellable) {
                    runCatching { SignalService.createGroup(name, myName, chosen.toList()) }
                }
                busy = false
                outcome.onSuccess {
                    onDismiss()
                    onCreated(it.id, it.invite)
                }.onFailure { e ->
                    error = context.getString(if (e is StorageUnavailableException) R.string.storage_unavailable else R.string.encrypt_failed)
                }
            }
        }
    }
}

@Composable
internal fun JoinGroupSheet(initial: String, initialName: String, onDismiss: () -> Unit, onJoined: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var invite by remember { mutableStateOf(initial) }
    var ownerName by remember { mutableStateOf(initialName) }
    var myName by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var cameraDenied by remember { mutableStateOf(false) }
    val scan = rememberQrScan(onDenied = { cameraDenied = true }) { bytes ->
        val found = GroupFormat.decodeInviteQr(bytes)
        if (found != null) {
            invite = GroupFormat.encodeInvite(found.code, found.bundle)
        } else {
            error = context.getString(R.string.scan_unreadable)
        }
    }
    KSheet(stringResource(R.string.group_join), onDismiss) {
        GlassCard {
            FieldLabel(stringResource(R.string.contact_name))
            KTextField(ownerName, { ownerName = it }, placeholder = stringResource(R.string.contact_name_hint), maxLines = 1)
            FieldLabel(stringResource(R.string.group_my_name))
            KTextField(myName, { myName = it }, placeholder = stringResource(R.string.group_my_name), maxLines = 1)
            FieldLabel(stringResource(R.string.group_invite_title))
            KTextField(invite, { invite = it }, mono = true, minLines = 3, maxLines = 6)
            SecondaryButton(
                stringResource(R.string.scan_qr),
                Modifier.fillMaxWidth(),
                icon = Icons.Default.QrCodeScanner,
                accent = true,
            ) {
                error = null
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
                if (clip.isBlank()) error = context.getString(R.string.clipboard_empty) else invite = clip
            }
            PrimaryButton(
                stringResource(R.string.group_join),
                Modifier.fillMaxWidth(),
                icon = Icons.Default.GroupAdd,
                enabled = invite.isNotBlank() && !busy,
                busy = busy,
            ) {
                busy = true
                error = null
                val text = invite
                scope.launch {
                    val outcome = withContext(Dispatchers.Default + NonCancellable) {
                        runCatching { SignalService.joinGroup(text, ownerName, myName) }
                    }
                    busy = false
                    outcome.onSuccess {
                        onDismiss()
                        onJoined(it)
                    }.onFailure { e ->
                        error = context.getString(
                            when (e) {
                                is OwnInviteException -> R.string.group_own_invite
                                is StorageUnavailableException -> R.string.storage_unavailable
                                is BadKeyStringException -> R.string.not_a_kryptos_message
                                is com.kryptos.android.signal.NoSessionForContactException -> R.string.session_lost
                                else -> R.string.not_a_kryptos_message
                            },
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
internal fun GroupTokensSheet(tokens: GroupTokens, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val qr = remember(tokens) { tokens.tokens.singleOrNull()?.let(GroupFormat::inviteQr) }
    var showQR by remember(tokens) { mutableStateOf(false) }
    KSheet(stringResource(tokens.title), onDismiss) {
        tokens.tokens.forEachIndexed { i, token ->
            GlassCard {
                if (tokens.tokens.size > 1) FieldLabel(stringResource(R.string.group_update_part, i + 1, tokens.tokens.size))
                Text(
                    token,
                    fontSize = 12.sp, lineHeight = 16.sp, fontFamily = FontFamily.Monospace, color = K.textSecondary,
                    maxLines = 3, overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SecondaryButton(
                        stringResource(R.string.copy),
                        Modifier.weight(1f),
                        icon = Icons.Default.ContentCopy,
                        accent = true,
                    ) { copyCipher(context, token, context.getString(R.string.copied)) }
                    SecondaryButton(
                        stringResource(R.string.share),
                        Modifier.weight(1f),
                        icon = Icons.Default.Share,
                        accent = true,
                    ) { shareText(context, token) }
                }
            }
        }
        if (qr != null) {
            if (showQR) {
                QrPlate(qr, null) { showQR = false }
            } else {
                GlassCard(onClick = { showQR = true }) {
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
                    }
                }
            }
        }
    }
}

private fun updateError(context: android.content.Context, e: Throwable, nameOf: (String) -> String): String = when (e) {
    is GroupFullException -> context.getString(R.string.group_full)
    is MemberUnreachableException -> context.getString(R.string.group_member_unreachable, nameOf(e.fingerprint))
    is GroupMemberException -> context.getString(R.string.group_not_member)
    is StorageUnavailableException -> context.getString(R.string.storage_unavailable)
    else -> context.getString(R.string.encrypt_failed)
}

@Composable
internal fun GroupChatScreen(
    groupId: String,
    modifier: Modifier = Modifier,
    onTokens: (GroupTokens) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val groups by SignalService.groups.collectAsState()
    val group = groups.firstOrNull { it.id == groupId }
    if (group == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val chat = group.chat
    val messages by SignalService.messages.collectAsState()
    val me by SignalService.myFingerprint.collectAsState()
    val autoDeleteMap by SignalService.autoDelete.collectAsState()
    val autoDeleteSecs = autoDeleteMap[chat]?.takeIf { it > 0 }
    val msgs = messages[chat].orEmpty()
    val nameOf = rememberNames(group)
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var lastCipher by remember { mutableStateOf<SentCipher?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var infoOpen by remember { mutableStateOf(false) }
    var autoDeleteOpen by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var decrypting by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var viewing by remember { mutableStateOf<SignalService.OpenedFile?>(null) }
    val profileId by SignalService.currentID.collectAsState()
    val fileJobs by FileJobs.active.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val writable = group.active && group.members.any { it.me }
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

    val sendUpdate: () -> Unit = {
        if (!sending) {
            sending = true
            error = null
            scope.launch {
                val outcome = withContext(Dispatchers.Default + NonCancellable) {
                    runCatching { SignalService.sendGroupUpdate(groupId) }
                }
                sending = false
                outcome.onSuccess { tokens ->
                    if (tokens.isNotEmpty()) onTokens(GroupTokens(R.string.group_update_title, tokens))
                }.onFailure { error = updateError(context, it, nameOf) }
            }
        }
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
            Column(
                Modifier
                    .weight(1f)
                    .quietClickable { infoOpen = true },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    group.name,
                    fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = K.textPrimary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
                )
                Text(
                    statusText(group) ?: stringResource(R.string.group_members_count, group.members.size),
                    fontSize = 11.sp, color = K.textSecondary, maxLines = 1,
                )
            }
            Spacer(Modifier.width(10.dp))
            Box {
                GlassIconButton(Icons.Default.MoreVert, null, size = 40.dp, tint = K.textPrimary) { menuOpen = true }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }, properties = MENU_OVER_KEYBOARD) {
                    ObscuredTouchGuard()
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Default.Groups, null, Modifier.size(18.dp), tint = K.accent) },
                        text = { Text(stringResource(R.string.group_members), color = K.textPrimary) },
                        onClick = { menuOpen = false; infoOpen = true },
                    )
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Default.Timer, null, Modifier.size(18.dp), tint = K.accent) },
                        text = { Text(stringResource(R.string.auto_delete), color = K.textPrimary) },
                        onClick = { menuOpen = false; autoDeleteOpen = true },
                    )
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Default.Delete, null, Modifier.size(18.dp), tint = K.danger) },
                        text = { Text(stringResource(R.string.clear_chat), color = K.danger) },
                        onClick = { menuOpen = false; confirmClear = true },
                    )
                }
            }
        }

        if (group.isOwner && group.active && group.updatePending) {
            Row(
                Modifier
                    .padding(horizontal = 12.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(KShape.corner))
                    .background(K.accent.copy(alpha = 0.12f))
                    .quietClickable(enabled = !sending, onClick = sendUpdate)
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.group_update_needed),
                    fontSize = 13.sp, color = K.textPrimary, modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(10.dp))
                Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.group_update), Modifier.size(20.dp), tint = K.accent)
            }
        } else if (group.isOwner && group.requests.any { !it.approved }) {
            Row(
                Modifier
                    .padding(horizontal = 12.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(KShape.corner))
                    .background(K.accent.copy(alpha = 0.12f))
                    .quietClickable { infoOpen = true }
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.group_requests) + ": " + group.requests.count { !it.approved },
                    fontSize = 13.sp, color = K.textPrimary, modifier = Modifier.weight(1f),
                )
                Text("›", fontSize = 17.sp, color = K.textSecondary)
            }
        }

        val atBottom by remember {
            derivedStateOf { listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0 }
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
                    GroupMessage(
                        msg, nameOf, me, profileId,
                        Modifier.animateItem(placementSpec = if (removing) MESSAGE_MOVE else null),
                        onOpen = { file ->
                            val sender = msg.sender
                            val title = if (msg.mine || sender == null) group.name else "${nameOf(sender)} \u00B7 ${group.name}"
                            viewing = SignalService.OpenedFile(profileId, chat, title, msg, file)
                        },
                        onCopy = { copySensitive(context, msg.text, context.getString(R.string.copied)) },
                        onDelete = {
                            scope.launch(Dispatchers.Default + NonCancellable) { SignalService.deleteMessage(chat, msg.id) }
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

        error?.let {
            Text(it, fontSize = 13.sp, color = K.danger, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        }
        SentCipherBanner(lastCipher) { lastCipher = null }

        fileJobs.filter { it.profile == profileId && it.contact == chat }.forEach { job ->
            FileJobCard(job, Modifier.padding(horizontal = 12.dp).align(Alignment.CenterHorizontally))
        }

        if (writable) {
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
                        error = pasteAndOpen(context, clip, chat)
                        decrypting = false
                    }
                }
                ChatInput(
                    onFiles = { sources ->
                        error = null
                        scope.launch {
                            val outcome = KryptosApp.scope.async(Dispatchers.Main) {
                                exchangeFiles(context.applicationContext, sources, profileId, chat)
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
                            val sealed = SignalService.encryptGroup(text, groupId)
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
                                    is GroupMemberException -> R.string.group_not_member
                                    is StorageUnavailableException -> R.string.storage_unavailable
                                    else -> R.string.encrypt_failed
                                },
                            )
                            false
                        },
                    )
                }
            }
        } else {
            Text(
                statusText(group) ?: stringResource(R.string.group_not_member),
                fontSize = 13.sp, color = K.textSecondary, textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
            )
        }
    }

    if (infoOpen) {
        GroupInfoSheet(group, nameOf, onDismiss = { infoOpen = false }, onTokens = onTokens, onSendUpdate = sendUpdate, onGone = onBack)
    }
    viewing?.let { opened ->
        if (msgs.any { it.id == opened.message.id }) {
            FileViewerDialog(opened) { viewing = null }
        } else {
            viewing = null
        }
    }
    if (confirmClear) {
        ConfirmDialog(
            title = stringResource(R.string.confirm_clear_chat_title),
            text = stringResource(R.string.confirm_clear_chat_text),
            confirmLabel = stringResource(R.string.clear_chat),
            onConfirm = { scope.launch(Dispatchers.Default + NonCancellable) { SignalService.clearChat(chat) } },
            onDismiss = { confirmClear = false },
        )
    }
    if (autoDeleteOpen) {
        AutoDeleteSheet(autoDeleteSecs, onDismiss = { autoDeleteOpen = false }) { secs ->
            scope.launch(Dispatchers.Default + NonCancellable) { SignalService.setAutoDelete(secs, chat) }
        }
    }
}

@Composable
private fun GroupMessage(
    message: ChatMessage,
    nameOf: (String) -> String,
    me: String,
    profile: String,
    modifier: Modifier,
    onOpen: (FileRef) -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
) {
    val event = message.event
    if (event != null) {
        Text(
            eventText(event, nameOf, me),
            fontSize = 12.sp, lineHeight = 16.sp, color = K.textSecondary, textAlign = TextAlign.Center,
            modifier = modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
        )
        return
    }
    val file = message.file
    val content: @Composable (Modifier) -> Unit = { placed ->
        if (file != null) {
            FileBubble(profile, file, message.mine, placed, onOpen = { onOpen(file) }, onDelete = onDelete)
        } else {
            Bubble(message.text, message.mine, placed, onCopy = onCopy, onDelete = onDelete)
        }
    }
    val sender = message.sender
    if (message.mine || sender == null) {
        content(modifier)
        return
    }
    Column(modifier.fillMaxWidth()) {
        Text(
            nameOf(sender),
            fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = K.accent,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
            modifier = Modifier.padding(start = 12.dp, bottom = 2.dp),
        )
        content(Modifier)
    }
}

@Composable
private fun GroupInfoSheet(
    group: GroupView,
    nameOf: (String) -> String,
    onDismiss: () -> Unit,
    onTokens: (GroupTokens) -> Unit,
    onSendUpdate: () -> Unit,
    onGone: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val contacts by SignalService.contacts.collectAsState()
    val verifiedSet by SignalService.verified.collectAsState()
    var compare by remember { mutableStateOf<Contact?>(null) }
    var inviting by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<Int?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val id = group.id

    fun background(block: () -> Unit) {
        error = null
        scope.launch {
            val outcome = withContext(Dispatchers.Default + NonCancellable) { runCatching(block) }
            outcome.onFailure { error = updateError(context, it, nameOf) }
        }
    }

    KSheet(group.name, onDismiss) {
        if (group.isOwner && group.active && group.keysAgeDays >= GroupFormat.RETENTION_DAYS) {
            Banner(stringResource(R.string.group_keys_old), BannerKind.Warning)
        }
        statusText(group)?.let { Banner(it, BannerKind.Warning) }
        GlassCard(spacing = 0.dp) {
            FieldLabel(stringResource(R.string.group_members_count, group.members.size))
            group.members.forEachIndexed { i, member -> key(member.fingerprint) {
                val name = nameOf(member.fingerprint)
                val notes = buildList {
                    if (member.owner) add(stringResource(R.string.group_owner))
                    if (member.fingerprint in group.removals) add(stringResource(R.string.group_removing))
                    if (member.fingerprint in group.departures) add(stringResource(R.string.group_departed))
                    if (!member.me && member.fingerprint !in verifiedSet && contacts.none { it.fingerprint == member.fingerprint }) {
                        add(stringResource(R.string.group_unverified))
                    }
                }
                var menu by remember { mutableStateOf(false) }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .quietClickable(enabled = !member.me) { compare = Contact(member.fingerprint, name) }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(name, 36.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            name,
                            fontSize = 15.sp, fontWeight = FontWeight.Medium, color = K.textPrimary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
                        )
                        if (notes.isNotEmpty()) {
                            Text(notes.joinToString(" · "), fontSize = 11.sp, color = K.textSecondary, maxLines = 1)
                        }
                        if (!member.me) SafetyCodeLine(member.fingerprint, member.fingerprint in verifiedSet, 10.sp)
                    }
                    if (group.isOwner && group.active && !member.me) {
                        Box {
                            Icon(
                                Icons.Default.MoreVert, null,
                                Modifier
                                    .size(22.dp)
                                    .quietClickable { menu = true },
                                tint = K.textSecondary,
                            )
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                ObscuredTouchGuard()
                                val removing = member.fingerprint in group.removals
                                DropdownMenuItem(
                                    leadingIcon = {
                                        Icon(
                                            if (removing) Icons.Default.Check else Icons.Default.Close,
                                            null, Modifier.size(18.dp), tint = if (removing) K.accent else K.danger,
                                        )
                                    },
                                    text = {
                                        Text(
                                            stringResource(if (removing) R.string.group_keep_member else R.string.group_remove_member),
                                            color = if (removing) K.textPrimary else K.danger,
                                        )
                                    },
                                    onClick = {
                                        menu = false
                                        background { SignalService.setGroupRemoval(id, member.fingerprint, !removing) }
                                    },
                                )
                            }
                        }
                    }
                }
                if (i < group.members.lastIndex) CardDivider()
            } }
        }

        if (group.isOwner && group.active && group.requests.isNotEmpty()) {
            GlassCard(spacing = 0.dp) {
                FieldLabel(stringResource(R.string.group_requests))
                group.requests.forEachIndexed { i, request ->
                    val name = GroupWire.memberLabel(request.fingerprint, contacts, mapOf(request.fingerprint to request.name))
                    Column(Modifier.padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            name,
                            fontSize = 15.sp, fontWeight = FontWeight.Medium, color = K.textPrimary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
                        )
                        SafetyCodeLine(request.fingerprint, request.fingerprint in verifiedSet, 10.sp)
                        if (request.approved) {
                            Text(stringResource(R.string.group_accepted), fontSize = 12.sp, color = K.success)
                            SecondaryButton(stringResource(R.string.group_decline), Modifier.fillMaxWidth(), danger = true) {
                                background { SignalService.answerJoin(id, request.fingerprint, false) }
                            }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                SecondaryButton(stringResource(R.string.group_accept), Modifier.weight(1f), accent = true) {
                                    background { SignalService.answerJoin(id, request.fingerprint, true) }
                                }
                                SecondaryButton(stringResource(R.string.group_decline), Modifier.weight(1f), danger = true) {
                                    background { SignalService.answerJoin(id, request.fingerprint, false) }
                                }
                            }
                        }
                    }
                    if (i < group.requests.lastIndex) CardDivider()
                }
            }
        }

        val resendUpdate = {
            val tokens = SignalService.groupUpdateTokens(id)
            if (tokens.isNotEmpty()) {
                onDismiss()
                onTokens(GroupTokens(R.string.group_update_title, tokens))
            }
        }
        if (group.isOwner && group.active) {
            PrimaryButton(
                stringResource(R.string.group_update),
                Modifier.fillMaxWidth(),
                icon = Icons.AutoMirrored.Filled.Send,
                enabled = group.updatePending,
            ) {
                onDismiss()
                onSendUpdate()
            }
            SecondaryButton(stringResource(R.string.group_invite), Modifier.fillMaxWidth(), icon = Icons.Default.PersonAdd, accent = true) {
                inviting = true
            }
            if (group.canResend) {
                SecondaryButton(stringResource(R.string.group_update_again), Modifier.fillMaxWidth(), icon = Icons.Default.Share, accent = true, onClick = resendUpdate)
            }
            SecondaryButton(stringResource(R.string.group_refresh_keys), Modifier.fillMaxWidth(), icon = Icons.Default.Key, accent = true) {
                background { SignalService.refreshGroupKeys(id) }
            }
            SecondaryButton(stringResource(R.string.group_rename), Modifier.fillMaxWidth(), icon = Icons.Default.Edit, accent = true) {
                renaming = true
            }
            SecondaryButton(stringResource(R.string.group_close), Modifier.fillMaxWidth(), icon = Icons.Default.Close, danger = true) {
                confirm = R.string.group_close
            }
        } else if (group.active) {
            SecondaryButton(stringResource(R.string.group_leave), Modifier.fillMaxWidth(), icon = Icons.AutoMirrored.Filled.ExitToApp, danger = true) {
                confirm = R.string.group_leave
            }
        } else {
            if (group.canResend) {
                SecondaryButton(stringResource(R.string.group_update_again), Modifier.fillMaxWidth(), icon = Icons.Default.Share, accent = true, onClick = resendUpdate)
            }
            SecondaryButton(stringResource(R.string.group_delete), Modifier.fillMaxWidth(), icon = Icons.Default.Delete, danger = true) {
                confirm = R.string.group_delete
            }
        }
        error?.let { Banner(it, BannerKind.Error) }
        Spacer(Modifier.height(4.dp))
    }

    compare?.let { CompareKeysSheet(it) { compare = null } }
    if (inviting) {
        InviteSheet(group, onDismiss = { inviting = false }) { invite ->
            onDismiss()
            onTokens(GroupTokens(R.string.group_invite_title, listOf(invite)))
        }
    }
    if (renaming) {
        PromptDialog(
            title = stringResource(R.string.group_rename),
            initial = group.name,
            placeholder = stringResource(R.string.group_name),
            confirmLabel = stringResource(R.string.save),
            onConfirm = { name -> background { SignalService.renameGroup(id, name) } },
            onDismiss = { renaming = false },
        )
    }
    confirm?.let { action ->
        val text = when (action) {
            R.string.group_close -> R.string.group_close_text
            R.string.group_leave -> R.string.group_leave_text
            else -> R.string.group_delete_text
        }
        ConfirmDialog(
            title = stringResource(action),
            text = stringResource(text),
            confirmLabel = stringResource(action),
            onConfirm = {
                error = null
                scope.launch {
                    val outcome = withContext(Dispatchers.Default + NonCancellable) {
                        runCatching {
                            when (action) {
                                R.string.group_close -> {
                                    SignalService.closeGroup(id)
                                    GroupTokens(R.string.group_update_title, SignalService.sendGroupUpdate(id))
                                }
                                R.string.group_leave -> SignalService.leaveGroup(id)?.let { GroupTokens(R.string.group_leave, listOf(it)) }
                                else -> {
                                    SignalService.deleteGroup(id)
                                    null
                                }
                            }
                        }
                    }
                    outcome.onSuccess { tokens ->
                        onDismiss()
                        if (action == R.string.group_delete) onGone()
                        if (tokens != null && tokens.tokens.isNotEmpty()) onTokens(tokens)
                    }.onFailure { error = updateError(context, it, nameOf) }
                }
            },
            onDismiss = { confirm = null },
        )
    }
}

@Composable
private fun InviteSheet(group: GroupView, onDismiss: () -> Unit, onInvite: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val contacts by SignalService.contacts.collectAsState()
    var chosen by remember { mutableStateOf(setOf<String>()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val members = group.members.mapTo(HashSet()) { it.fingerprint }
    KSheet(stringResource(R.string.group_invite), onDismiss) {
        ContactPicker(contacts, chosen, members) { fp ->
            error = null
            chosen = when {
                fp in chosen -> chosen - fp
                members.size + chosen.size >= GroupFormat.MAX_MEMBERS -> chosen.also { error = context.getString(R.string.group_full) }
                else -> chosen + fp
            }
        }
        error?.let { Banner(it, BannerKind.Error) }
        PrimaryButton(
            stringResource(R.string.group_invite),
            Modifier.fillMaxWidth(),
            icon = Icons.Default.PersonAdd,
            enabled = !busy,
            busy = busy,
        ) {
            busy = true
            scope.launch {
                val outcome = withContext(Dispatchers.Default + NonCancellable) {
                    runCatching { SignalService.groupInvite(group.id, chosen.toList()) }
                }
                busy = false
                outcome.onSuccess {
                    onDismiss()
                    onInvite(it)
                }.onFailure { e -> error = updateError(context, e) { fp -> fp.take(8) } }
            }
        }
    }
}
