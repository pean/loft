package io.github.pean.loft

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.view.ContextThemeWrapper
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView

/** An open conversation. [messages] is null until it has loaded, from the phone or from Gmail. */
data class Conversation(
    val messages: List<Message>? = null,
    val error: String? = null,
    /** Ids of the messages that were unread when it opened, or came in since. */
    val unread: Set<String> = emptySet(),
)

/** One conversation: earlier messages folded to a line, the unread and the newest open. Back returns to the list. */
@Composable
fun ConversationScreen(
    row: ThreadRow,
    account: AccountRow,
    /** Where it is in the list, like "1 of 7". */
    place: String,
    conversation: Conversation,
    /** Sender addresses whose remote images are allowed. */
    imagesOn: Set<String>,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onImages: (sender: String, on: Boolean) -> Unit,
    onLink: (String) -> Unit,
    onAttachment: (Attachment) -> Unit,
    onSave: (List<Attachment>) -> Unit,
    onArchive: () -> Unit,
    /** Null in the trash. */
    onDelete: (() -> Unit)?,
    onMove: () -> Unit,
    onStar: () -> Unit,
    onSnooze: () -> Unit,
    onUnread: () -> Unit,
    /** Set for a conversation in a folder, where it takes archive's place. */
    onInbox: (() -> Unit)? = null,
    onReply: (Message) -> Unit,
    onForward: (Message) -> Unit,
    /** Set when the conversation has a draft. */
    onDraft: (() -> Unit)? = null,
    /** Set in a Flyover: leaves this conversation in the inbox and goes on. */
    onSkip: (() -> Unit)? = null,
    /** In a Flyover: the conversation before this one; null on the first. */
    onPrevious: (() -> Unit)? = null,
) {
    BackHandler(onBack = onBack)
    val messages = conversation.messages
    // Messages the reader has folded or unfolded by hand; the rest follow the rule.
    val folds = remember(row.account, row.id) { mutableStateMapOf<String, Boolean>() }
    // Material's body text is spaced wider than the design.
    ProvideTextStyle(LocalTextStyle.current.copy(letterSpacing = 0.sp)) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                ConversationBar(place, row.starred, onBack, onArchive, onDelete, onMove, onStar, onSnooze, onUnread, onInbox, onSkip, onPrevious)
            },
        ) { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // The conversation's menu sits in the first open message's header, by reply and forward.
                val firstOpen = messages?.indexOfFirst { m -> folds[m.id] ?: (m.id == messages.last().id || m.id in conversation.unread) }
                val menu: @Composable () -> Unit = {
                    ConversationMenu(messages.orEmpty(), imagesOn, { onLink(gmailUrl(row.account, row.id)) }, onSave, onImages)
                }
                Column(Modifier.padding(start = 4.dp, end = 4.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SelectionContainer { Text(row.subject, fontSize = 24.sp, lineHeight = 32.sp) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            account.name,
                            Modifier.clip(RoundedCornerShape(8.dp)).background(accountPastel(account.hue)).padding(horizontal = 8.dp, vertical = 4.dp),
                            color = OnPastel,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        // Every message folded by hand: the menu is here instead.
                        if (messages != null && firstOpen == -1) {
                            Spacer(Modifier.weight(1f))
                            menu()
                        }
                    }
                }
                when {
                    messages != null ->
                        messages.forEachIndexed { i, m ->
                            key(m.id) {
                                val open = folds[m.id] ?: (i == messages.lastIndex || m.id in conversation.unread)
                                if (open) {
                                    OpenMessage(m, account, m.fromEmail in imagesOn, { folds[m.id] = false }, onLink, onAttachment, { onReply(m) }, { onForward(m) }, if (i == firstOpen) menu else null)
                                } else {
                                    FoldedMessage(m, m.id in conversation.unread) { folds[m.id] = true }
                                }
                            }
                        }
                    conversation.error != null ->
                        Column(Modifier.padding(4.dp)) {
                            Text(conversation.error, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = onRetry) { Text("Try again") }
                        }
                    else ->
                        Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                }
                if (messages != null && onDraft != null) DraftCard(onDraft)
            }
        }
    }
}

/** The actions, and in a Flyover a row above them to go back, see where it is, and step to the previous or next. */
@Composable
private fun ConversationBar(
    place: String,
    starred: Boolean,
    onBack: () -> Unit,
    onArchive: () -> Unit,
    onDelete: (() -> Unit)?,
    onMove: () -> Unit,
    onStar: () -> Unit,
    onSnooze: () -> Unit,
    onUnread: () -> Unit,
    onInbox: (() -> Unit)?,
    onSkip: (() -> Unit)?,
    onPrevious: (() -> Unit)?,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)) {
        Column(Modifier.navigationBarsPadding()) {
            if (onSkip != null) {
                Row(
                    Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Leave the Flyover") }
                    Text(place, Modifier.weight(1f), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { onPrevious?.invoke() }, enabled = onPrevious != null) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.padding(end = 4.dp).size(18.dp))
                        Text("Previous")
                    }
                    TextButton(onClick = onSkip) {
                        Text("Skip")
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.padding(start = 4.dp).size(18.dp))
                    }
                }
            }
            ConversationActions(starred, onArchive, onDelete, onMove, onStar, onSnooze, onUnread, onInbox)
        }
    }
}

/** Open in Gmail, save attachments and the remote images of each sender. */
@Composable
private fun ConversationMenu(
    messages: List<Message>,
    imagesOn: Set<String>,
    onGmail: () -> Unit,
    onSave: (List<Attachment>) -> Unit,
    onImages: (String, Boolean) -> Unit,
) {
    // Only HTML mail has images.
    val senders = messages.filter { it.html != null }.distinctBy { it.fromEmail }
    val attachments = messages.flatMap { it.attachments }
    var menu by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "More", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Open in Gmail") }, onClick = { menu = false; onGmail() })
            if (attachments.isNotEmpty()) {
                DropdownMenuItem(
                    text = { Text(if (attachments.size == 1) "Save attachment" else "Save all ${attachments.size} attachments") },
                    onClick = { menu = false; onSave(attachments) },
                )
            }
            senders.forEach { m ->
                val on = m.fromEmail in imagesOn
                DropdownMenuItem(
                    text = { Text(if (on) "Turn off images from ${m.from}" else "Show images from ${m.from}") },
                    onClick = { menu = false; onImages(m.fromEmail, !on) },
                )
            }
        }
    }
}

private val CardShape = RoundedCornerShape(16.dp)

@Composable
internal fun Avatar(name: String, size: Int, background: Color, color: Color) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(background), contentAlignment = Alignment.Center) {
        Text(name.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?", color = color, fontSize = (size * 0.4).sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun FoldedMessage(m: Message, unread: Boolean, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().clip(CardShape).background(colors.surfaceContainer)) {
        Row(
            Modifier.fillMaxWidth()
                .clickable(onClickLabel = "Open message", onClick = onOpen).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Avatar(m.from, 32, colors.surfaceContainerHighest, colors.onSurfaceVariant)
            Column(Modifier.weight(1f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(m.from, Modifier.weight(1f).alignByBaseline(), fontSize = 14.sp, lineHeight = 18.sp, fontWeight = if (unread) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listDate(m.dateMs), Modifier.alignByBaseline(), fontSize = 12.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant)
                }
                Text(m.snippet, fontSize = 14.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (m.attachments.isNotEmpty()) Icon(Clip, contentDescription = "Has attachments", tint = colors.onSurfaceVariant, modifier = Modifier.size(18.dp))
        }
        m.authWarning?.let { SenderWarning(it) }
    }
}

private val Clip = strokeIcon("m21 11-8.5 8.5a5 5 0 0 1-7-7L14 4a3.5 3.5 0 0 1 5 5l-8.5 8.5a2 2 0 0 1-3-3L15 7")

private val ReplyAll = strokeIcon("M7 7l-5 5 5 5M12 7l-5 5 5 5M7 12h8a6 6 0 0 1 6 6v1")
private val Forward = strokeIcon("M15 5l6 6-6 6M21 11H9a6 6 0 0 0-6 6v2")

/** The conversation's unsent reply, after its messages. */
@Composable
private fun DraftCard(onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(CardShape).background(colors.surfaceContainer).clickable(onClick = onOpen).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Draft", Modifier.weight(1f), color = colors.error, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Text("Continue writing", color = colors.primary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

/** Gmail's sender checks failed. Shown on a folded message too, before you open it. */
@Composable
private fun SenderWarning(text: String) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(colors.errorContainer).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.Default.Warning, contentDescription = null, tint = colors.onErrorContainer, modifier = Modifier.size(18.dp))
        Text("$text Be careful with links, attachments and requests for money or passwords.", fontSize = 13.sp, lineHeight = 18.sp, color = colors.onErrorContainer)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OpenMessage(
    m: Message,
    account: AccountRow,
    imagesOn: Boolean,
    onFold: () -> Unit,
    onLink: (String) -> Unit,
    onAttachment: (Attachment) -> Unit,
    onReply: () -> Unit,
    onForward: () -> Unit,
    /** The conversation's menu, on the first open message. */
    menu: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().clip(CardShape).background(colors.surfaceContainer)) {
        Row(
            Modifier.fillMaxWidth().clickable(onClickLabel = "Fold message", onClick = onFold).padding(start = 16.dp, top = 12.dp, end = 4.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Avatar(m.from, 40, accountPastel(account.hue), OnPastel)
            Column(Modifier.weight(1f)) {
                Text(m.from, fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row {
                    Text("to ${m.to.ifEmpty { "undisclosed recipients" }}", Modifier.weight(1f, fill = false), fontSize = 12.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(" · ${messageDate(m.dateMs)}", fontSize = 12.sp, lineHeight = 16.sp, color = colors.onSurfaceVariant, maxLines = 1)
                }
            }
            Row {
                IconButton(onClick = onReply) { Icon(ReplyAll, contentDescription = "Reply all", tint = colors.onSurfaceVariant, modifier = Modifier.size(22.dp)) }
                IconButton(onClick = onForward) { Icon(Forward, contentDescription = "Forward", tint = colors.onSurfaceVariant, modifier = Modifier.size(22.dp)) }
                menu?.invoke()
            }
        }
        m.authWarning?.let { SenderWarning(it) }
        if (m.html != null) HtmlBody(m.html, imagesOn, onLink) else PlainBody(m.text ?: m.snippet, onLink)
        if (m.attachments.isNotEmpty()) {
            FlowRow(
                Modifier.padding(start = 16.dp, end = 16.dp, top = if (m.html != null) 12.dp else 0.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                m.attachments.forEach { AttachmentChip(it) { onAttachment(it) } }
            }
        }
    }
}

@Composable
private fun AttachmentChip(a: Attachment, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(8.dp), color = Color.Transparent, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Row(Modifier.height(40.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(painterResource(R.drawable.ic_file), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Text(a.filename, Modifier.weight(1f, fill = false), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(fileSize(a.size), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PlainBody(text: String, onLink: (String) -> Unit) {
    val trackers = remember(text) { linkRanges(text).count { cleanUrl(text.substring(it)) != text.substring(it) } }
    val link = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary))
    val open by rememberUpdatedState(onLink)
    val body = remember(text, link) {
        val s = text.replace("\r\n", "\n").trimEnd()
        buildAnnotatedString {
            append(s)
            linkRanges(s).forEach { r ->
                val url = s.substring(r)
                addLink(LinkAnnotation.Clickable(url, link) { open(url) }, r.first, r.last + 1)
            }
        }
    }
    SelectionContainer(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) { Text(body, fontSize = 15.sp, lineHeight = 22.sp) }
    BlockedNote(trackers)
}

/** A quiet note of what loft kept out of the mail. */
@Composable
private fun BlockedNote(count: Int) {
    if (count == 0) return
    Text(
        "Blocked $count ${if (count == 1) "tracker" else "trackers"}",
        Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        fontSize = 12.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Sanitised HTML on a light card, as tall as the mail. Runs no scripts and opens nothing itself. */
@SuppressLint("ClickableViewAccessibility")
@Composable
internal fun HtmlBody(html: String, imagesOn: Boolean, onLink: (String) -> Unit) {
    val prepared = remember(html, imagesOn) { prepareMail(html, imagesOn) }
    val document = prepared.html
    val open by rememberUpdatedState(onLink)
    AndroidView(
        modifier = Modifier.fillMaxWidth(),
        factory = { context ->
            // A light theme, or mail's own dark-mode styles would be used on the light card.
            WebView(ContextThemeWrapper(context, android.R.style.Theme_Material_Light_NoActionBar)).apply {
                layoutParams = android.view.ViewGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                setBackgroundColor(AndroidColor.rgb(0xEF, 0xF1, 0xF5))
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                settings.apply {
                    javaScriptEnabled = false
                    allowFileAccess = false
                    allowContentAccess = false
                    setGeolocationEnabled(false)
                    // Mail wider than the phone is shrunk to fit; pinch to read it closer.
                    useWideViewPort = true
                    loadWithOverviewMode = true
                    builtInZoomControls = true
                    displayZoomControls = false
                }
                webViewClient =
                    object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            if (request.hasGesture()) open(request.url.toString())
                            return true
                        }
                    }
            }
        },
        update = { view ->
            if (view.tag != document) {
                view.tag = document
                view.settings.blockNetworkLoads = !imagesOn
                view.loadDataWithBaseURL(null, document, "text/html", "utf-8", null)
            }
        },
        onRelease = { it.destroy() },
    )
    BlockedNote(prepared.trackers)
}
