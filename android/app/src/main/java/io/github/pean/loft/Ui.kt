package io.github.pean.loft

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

internal val StarYellow = Color(0xFFF9E2AF)

private val UnreadBlue = Color(0xFF89B4FA)

/** A marked conversation, like the swipe colour for moving. */
private val Mauve = Color(0xFFCBA6F7)

/** An account's colour, Catppuccin Mocha's pastels: pink, teal, then colours that are not swipe actions. */
private val AccountPastels = listOf(0xFFF5C2E7, 0xFF94E2D5, 0xFFFAB387, 0xFF89DCEB, 0xFFB4BEFE, 0xFFF2CDCD).map { Color(it) }
/** The inbox chip: the account's pastel as text on Mocha's surface. */
private val ChipSurface = Color(0xFF313244)
/** Text on a solid pastel, for the drawer's avatars. */
internal val AvatarText = Color(0xFF11111B)

internal fun accountPastel(index: Int): Color = AccountPastels[Math.floorMod(index, AccountPastels.size)]

@Composable
fun LoftApp(vm: MainViewModel, onAddAccount: () -> Unit, onSignIn: (String) -> Unit = {}) {
    val snackbar = remember { SnackbarHostState() }
    val writing by vm.composer.writing.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    // Without accounts loaded there is no one to send from yet.
    val open = writing?.takeIf { state.accounts.isNotEmpty() }
    Box {
        // The composer lies on top, so the list or conversation is where you left it when it closes.
        Box(if (open == null) Modifier else Modifier.clearAndSetSemantics {}) { MailScreens(vm, state, snackbar, onAddAccount, onSignIn) }
        if (open != null) key(open.id) { ComposerScreen(open, state.accounts, snackbar, vm.composer, vm::attach) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MailScreens(vm: MainViewModel, state: InboxState, snackbar: SnackbarHostState, onAddAccount: () -> Unit, onSignIn: (String) -> Unit) {
    val pending by vm.pending.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val drawer = rememberDrawerState(androidx.compose.material3.DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    val undo by vm.undo.collectAsStateWithLifecycle()
    LaunchedEffect(undo) {
        val u = undo ?: return@LaunchedEffect
        val result = snackbar.showSnackbar(u.text, actionLabel = "Undo", duration = SnackbarDuration.Long)
        if (result == SnackbarResult.ActionPerformed) vm.undoLast() else vm.undoGone(u.batch)
    }
    // The conversations the label sheet is for, when it is open.
    var moving by remember { mutableStateOf<List<ThreadRow>?>(null) }
    // The marked conversations, as account/id keys, and the last one marked.
    var marked by rememberSaveable { mutableStateOf(setOf<String>()) }
    var lastMarked by remember { mutableStateOf<ThreadRow?>(null) }

    // The search field, out here so a conversation opened from the results comes back to it.
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var everywhere by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            vm.messageShown()
        }
    }

    pending?.let { p ->
        NameDialog(
            title = "Name this account",
            text = "${p.email} is added. The name shows on its conversations in the inbox.",
            initial = p.suggestedName,
            onSave = vm::savePending,
            onDismiss = { vm.savePending(p.suggestedName) },
        )
    }

    if (state.accounts.isEmpty()) {
        Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
            FirstRun(onAddAccount, Modifier.padding(padding))
        }
        return
    }

    // Outside the conversation, so the list is where you left it on the way back.
    val place = state.place
    val mailboxList = rememberSaveable(place.mailbox.account, place.mailbox.label, saver = LazyListState.Saver) { LazyListState() }
    val foundList = rememberSaveable(place.search?.query, place.search?.account, saver = LazyListState.Saver) { LazyListState() }
    val list = if (place.search == null) mailboxList else foundList
    fun toInbox(rows: List<ThreadRow>) {
        val (kind, arg) = place.toInbox()
        vm.act(rows, kind, arg, "Moved to the inbox:")
    }
    val opened by vm.opened.collectAsStateWithLifecycle()
    opened?.let { was ->
        // The row as it is now, or as it was if the conversation has left the inbox meanwhile.
        val at = state.threads.indexOfFirst { it.account == was.account && it.id == was.id }
        val row = state.threads.getOrNull(at) ?: was
        val account = state.accounts.firstOrNull { it.email == row.account }
        if (account != null) {
            val conversation by vm.conversation.collectAsStateWithLifecycle()
            val imagesOff by vm.imagesOff.collectAsStateWithLifecycle()
            LaunchedEffect(row.account, row.id, row.historyId) { vm.load(row) }
            MoveSheet(vm, state, moving, onClose = { moving = null }, onMoved = vm::close)
            ConversationScreen(
                row = row,
                account = account,
                place = if (at >= 0) "${at + 1} of ${state.threads.size}" else "",
                conversation = conversation,
                imagesOff = imagesOff,
                snackbar = snackbar,
                onBack = vm::close,
                onRetry = { vm.load(row) },
                onImages = vm::setImages,
                onLink = vm::openLink,
                onAttachment = { vm.openAttachment(row.account, it) },
                onSave = { vm.saveAttachments(row.account, it) },
                onArchive = { vm.act(listOf(row), Kind.ARCHIVE, verb = "Archived"); vm.close() },
                onDelete = if (place.canDelete) ({ vm.act(listOf(row), Kind.TRASH, verb = "Deleted"); vm.close() }) else null,
                onMove = { moving = listOf(row) },
                onStar = {
                    val on = !row.starred
                    vm.act(listOf(row), if (on) Kind.STAR else Kind.UNSTAR, verb = if (on) "Starred" else "Unstarred")
                },
                onUnread = { vm.act(listOf(row), Kind.UNREAD, verb = "Marked unread"); vm.close() },
                onInbox = if (place.isFolder) ({ toInbox(listOf(row)); vm.close() }) else null,
                onReply = { m -> vm.composer.start(replyDraft(row.account, row.id, row.subject, m, state.accounts.map { it.email })) },
                onForward = { m -> vm.composer.start(forwardDraft(row.account, row.subject, m)) },
                onDraft = if (row.draft) ({ vm.composer.resume(row.account, row.id) }) else null,
            )
            return
        }
    }

    ModalNavigationDrawer(
        drawerState = drawer,
        // Only the menu button opens it, so a swipe on a row can never be taken for the drawer; once open, a swipe closes it.
        gesturesEnabled = drawer.isOpen,
        drawerContent = {
            val labels by vm.labels.collectAsStateWithLifecycle()
            val folded by vm.folded.collectAsStateWithLifecycle()
            val signedOut by vm.signedOut.collectAsStateWithLifecycle()
            LaunchedEffect(drawer.isOpen) { if (drawer.isOpen) vm.refreshLabels() }
            DrawerContent(
                accounts = state.accounts,
                unread = state.unread,
                open = place.mailbox,
                labels = labels,
                folded = folded,
                signedOut = signedOut,
                onSelect = { mailbox ->
                    vm.select(mailbox)
                    marked = emptySet()
                    scope.launch { drawer.close() }
                },
                onFold = vm::fold,
                onRename = vm::rename,
                onRemove = vm::remove,
                onSignIn = { scope.launch { drawer.close() }; onSignIn(it) },
                onGroup = vm::group,
                onMove = vm::moveAccount,
                onRenameGroup = vm::renameGroup,
                onMoveGroup = vm::moveGroup,
                onAdd = {
                    scope.launch { drawer.close() }
                    onAddAccount()
                },
            )
        },
    ) {
        val account = state.accounts.firstOrNull { it.email == place.mailbox.account }
        val keys = state.threads.map { it.account + "/" + it.id }.toSet()
        // Conversations that have left the list can't stay marked.
        val picked = state.threads.filter { it.account + "/" + it.id in marked }
        val selecting = picked.isNotEmpty()
        fun closeSearch() {
            searching = false
            query = TextFieldValue()
            vm.closeSearch()
        }
        fun runSearch() = vm.search(Search(query.text.trim(), account?.email?.takeIf { !everywhere }))
        // The last one that is enabled wins: the drawer, then marks, then the search, then the mailbox.
        BackHandler(enabled = place.mailbox != AllInboxes) { vm.select(AllInboxes) }
        BackHandler(enabled = searching) { closeSearch() }
        BackHandler(enabled = selecting) { marked = emptySet() }
        BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }
        MoveSheet(vm, state, moving, onClose = { moving = null }, onMoved = { marked = emptySet() })
        fun mark(rows: List<ThreadRow>, on: Boolean) {
            val ks = rows.map { it.account + "/" + it.id }
            marked = if (on) (marked intersect keys) + ks else marked - ks.toSet()
            if (on) lastMarked = rows.lastOrNull()
        }
        fun triage(kind: Kind, verb: String) {
            vm.act(picked, kind, verb = verb)
            marked = emptySet()
        }
        var sheetHeight by remember { mutableStateOf(0.dp) }
        val density = LocalDensity.current
        val barSpace = if (selecting) SelectionSpace else if (searching) sheetHeight else BarSpace
        // The snackbar sits above the floating bar.
        Scaffold(snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = barSpace)) }) { padding ->
            Box(Modifier.padding(top = padding.calculateTopPadding()).fillMaxSize()) {
                Column(Modifier.fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)) {
                        val count = "${state.threads.size}${if (state.more) "+" else ""}"
                        if (place.search != null) {
                            val where = state.accounts.firstOrNull { it.email == place.search.account }?.name ?: "all accounts"
                            Text(
                                if (state.synced) "$count ${if (count == "1") "conversation" else "conversations"} in $where" else "Searching $where…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            return@Row
                        }
                        Text(
                            when {
                                account == null -> place.mailbox.name
                                place.mailbox.label == INBOX -> account.name
                                else -> "${place.mailbox.name} · ${account.name}"
                            },
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).alignByBaseline(),
                        )
                        if (state.threads.isNotEmpty()) {
                            val unread = if (account == null) state.unread.values.sum() else state.unread[account.email] ?: 0
                            Text(
                                if (place.isLive) count else "$unread unread · $count",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.alignByBaseline(),
                            )
                        }
                    }
                    val signedOut by vm.signedOut.collectAsStateWithLifecycle()
                    state.error?.let { error ->
                        // Stays until the next read works, with the way out beside it.
                        val first = signedOut.firstOrNull()
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.errorContainer).padding(start = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(error, Modifier.weight(1f).padding(vertical = 8.dp), color = MaterialTheme.colorScheme.onErrorContainer, fontSize = 14.sp)
                            TextButton(onClick = { if (first != null) onSignIn(first) else vm.refresh(pulled = true) }) {
                                Text(if (first != null) "Sign in" else "Retry")
                            }
                        }
                    }
                    PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = { vm.refresh(pulled = true) }, modifier = Modifier.weight(1f)) {
                        when {
                            state.threads.isNotEmpty() ->
                                LazyColumn(
                                    Modifier.fillMaxSize(),
                                    state = list,
                                    // The last conversation scrolls clear of the floating bar.
                                    contentPadding = PaddingValues(bottom = padding.calculateBottomPadding() + barSpace + 16.dp),
                                ) {
                                    items(state.threads, key = { it.account + "/" + it.id }) { row ->
                                        val key = row.account + "/" + row.id
                                        SwipeRow(
                                            enabled = !selecting,
                                            starred = row.starred,
                                            shortRight = place.shortRight,
                                            shortLeft = place.shortLeft,
                                            leaves = { swipe ->
                                                when (swipe) {
                                                    Swipe.ARCHIVE -> place.loses(Kind.ARCHIVE)
                                                    Swipe.DELETE, Swipe.INBOX -> true
                                                    Swipe.STAR -> row.starred && place.loses(Kind.UNSTAR)
                                                    Swipe.MOVE -> false // it opens the label sheet first
                                                }
                                            },
                                            onSwipe = { swipe ->
                                                when (swipe) {
                                                    Swipe.ARCHIVE -> vm.act(listOf(row), Kind.ARCHIVE, verb = "Archived")
                                                    Swipe.DELETE -> vm.act(listOf(row), Kind.TRASH, verb = "Deleted")
                                                    Swipe.MOVE -> moving = listOf(row)
                                                    Swipe.INBOX -> toInbox(listOf(row))
                                                    Swipe.STAR -> {
                                                        val on = !row.starred
                                                        vm.act(listOf(row), if (on) Kind.STAR else Kind.UNSTAR, verb = if (on) "Starred" else "Unstarred")
                                                    }
                                                }
                                            },
                                            modifier = Modifier.animateItem(),
                                        ) {
                                            ThreadItem(
                                                row,
                                                state.accounts.first { it.email == row.account },
                                                marked = key in marked,
                                                onClick = {
                                                    when {
                                                        selecting -> mark(listOf(row), key !in marked)
                                                        // From Drafts straight to writing, like on desktop.
                                                        place.search == null && place.mailbox.label == "DRAFT" -> vm.composer.resume(row.account, row.id)
                                                        else -> vm.open(row)
                                                    }
                                                },
                                                onLongClick = { mark(listOf(row), key !in marked) },
                                            )
                                        }
                                    }
                                }
                            place.isLive && !state.synced ->
                                Box(Modifier.fillMaxSize().padding(top = 48.dp), contentAlignment = Alignment.TopCenter) { CircularProgressIndicator() }
                            place.isLive && state.error == null ->
                                // A list, so the pull gesture works while empty.
                                LazyColumn(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                                    item {
                                        Text(
                                            if (place.search != null) "No conversations match" else "Nothing here",
                                            Modifier.padding(top = 48.dp),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            state.synced && state.error == null -> NothingInFlight()
                            else -> LazyColumn(Modifier.fillMaxSize()) {} // lets the pull gesture work while empty
                        }
                    }
                }
                if (selecting) {
                    val from = lastMarked?.sender
                    val fromRows = if (from == null) emptyList() else state.threads.filter { it.sender == from }
                    SelectionBar(
                        count = picked.size,
                        from = from?.takeIf { picked.any { it.sender == from } },
                        onClear = { marked = emptySet() },
                        onFrom = {
                            // A second tap lets go of the others from this sender, but the one you marked stays marked.
                            if (fromRows.all { it.account + "/" + it.id in marked }) mark(fromRows.filter { it.account != lastMarked?.account || it.id != lastMarked?.id }, false)
                            else mark(fromRows, true)
                        },
                        onAll = { if (picked.size == state.threads.size) marked = emptySet() else mark(state.threads, true) },
                        onArchive = { triage(Kind.ARCHIVE, "Archived") },
                        onDelete = if (place.canDelete) ({ triage(Kind.TRASH, "Deleted") }) else null,
                        onMove = {
                            if (picked.map { it.account }.distinct().size > 1) vm.message.value = "Pick conversations from one account to move them"
                            else moving = picked
                        },
                        onStar = { if (picked.all { it.starred }) triage(Kind.UNSTAR, "Unstarred") else triage(Kind.STAR, "Starred") },
                        onUnread = { if (picked.all { it.unread }) triage(Kind.READ, "Marked read") else triage(Kind.UNREAD, "Marked unread") },
                        modifier = Modifier.align(Alignment.BottomCenter),
                        onInbox = if (place.isFolder) ({ toInbox(picked); marked = emptySet() }) else null,
                    )
                } else if (searching) {
                    SearchSheet(
                        text = query,
                        onText = { query = it },
                        account = account,
                        everywhere = everywhere,
                        onEverywhere = {
                            everywhere = it
                            if (place.search != null) runSearch()
                        },
                        onSearch = ::runSearch,
                        onClear = {
                            query = TextFieldValue()
                            vm.closeSearch()
                        },
                        onClose = ::closeSearch,
                        modifier = Modifier.align(Alignment.BottomCenter).onSizeChanged { sheetHeight = with(density) { it.height.toDp() } },
                    )
                } else {
                    BottomBar(
                        onMenu = { scope.launch { drawer.open() } },
                        onSearch = {
                            everywhere = false
                            searching = true
                        },
                        // With several accounts, you say which one sends it.
                        onCompose = { vm.composer.start(Draft(state.accounts.singleOrNull()?.email)) },
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = padding.calculateBottomPadding()),
                    )
                }
            }
        }
    }
}

/** The floating bar and the gap under it. */
private val BarSpace = 72.dp

/** The selection bar is taller. */
private val SelectionSpace = 150.dp

/** The label sheet for [rows], on top of whichever screen is showing. */
@Composable
private fun MoveSheet(vm: MainViewModel, state: InboxState, rows: List<ThreadRow>?, onClose: () -> Unit, onMoved: () -> Unit) {
    if (rows.isNullOrEmpty()) return
    val account = state.accounts.firstOrNull { it.email == rows[0].account } ?: return
    val subtitle = (if (rows.size == 1) "${rows[0].sender} · ${rows[0].subject}" else "${rows.size} conversations") + " · ${account.name}"
    LabelSheet(
        subtitle = subtitle,
        account = account.email,
        recents = vm.recents(account.email),
        load = { vm.labels(account.email) },
        onPick = { vm.move(rows, it); onClose(); onMoved() },
        onCreate = { vm.createLabelAndMove(rows, it); onClose(); onMoved() },
        onDismiss = onClose,
    )
}

/** Mailboxes, search and compose, within reach of the thumb. */
@Composable
private fun BottomBar(onMenu: () -> Unit, onSearch: () -> Unit, onCompose: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            onClick = onSearch,
            modifier = Modifier.weight(1f).height(56.dp),
            shape = CircleShape,
            color = colors.surfaceContainerHigh,
            contentColor = colors.onSurfaceVariant,
            shadowElevation = 6.dp,
        ) {
            Row(
                Modifier.padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IconButton(onClick = onMenu, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Default.Menu, contentDescription = "Open mailboxes")
                }
                Text("Search mail", Modifier.weight(1f), fontSize = 16.sp, maxLines = 1)
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Search, contentDescription = null)
                }
            }
        }
        FloatingActionButton(
            onClick = onCompose,
            shape = RoundedCornerShape(16.dp),
            containerColor = colors.primaryContainer,
            contentColor = colors.onPrimaryContainer,
        ) {
            Icon(Icons.Outlined.Edit, contentDescription = "Compose")
        }
    }
}

@Composable
private fun FirstRun(onAdd: () -> Unit, modifier: Modifier = Modifier) {
    Surface(modifier.fillMaxSize()) {
        Column(
            Modifier.padding(horizontal = 24.dp, vertical = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Image(painterResource(R.drawable.logo), contentDescription = null, modifier = Modifier.size(96.dp))
            Text("loft", style = MaterialTheme.typography.displaySmall)
            Text(
                "Add the Google accounts on this phone that you want in loft. That's all the setup there is.",
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            Text(
                "Each account opens Android's account picker, Google asks once to approve loft, and you give it a short name.",
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onAdd, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("Add account") }
        }
    }
}

@Composable
private fun NothingInFlight() {
    Box(Modifier.fillMaxSize()) {
        Image(
            painterResource(R.drawable.skyline),
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
            alignment = Alignment.BottomCenter,
        )
        Column(
            Modifier.fillMaxSize().padding(bottom = 120.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Image(painterResource(R.drawable.logo), contentDescription = "loft's bird sitting on a stack of mail", modifier = Modifier.size(128.dp))
            Spacer(Modifier.height(16.dp))
            Text("Nothing in flight", style = MaterialTheme.typography.titleLarge, color = Color.White)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ThreadItem(row: ThreadRow, account: AccountRow, marked: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val weight = if (row.unread) FontWeight.Bold else FontWeight.Normal
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    // Tighter than Material's body text, so more conversations fit.
    val text = LocalTextStyle.current.copy(lineHeight = 1.2.em, letterSpacing = 0.sp)
    Row(
        Modifier.fillMaxWidth()
            .background(if (marked) Mauve.copy(alpha = 0.16f) else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.padding(top = 6.dp).size(10.dp).then(
                when {
                    marked -> Modifier.clip(RoundedCornerShape(3.dp)).background(Mauve).semantics { contentDescription = "Selected" }
                    row.unread -> Modifier.padding(1.dp).clip(CircleShape).background(UnreadBlue).semantics { contentDescription = "Unread" }
                    else -> Modifier
                },
            ),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(row.sender, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = weight, fontSize = 16.sp, style = text)
                Text(
                    account.name,
                    Modifier.clip(RoundedCornerShape(4.dp)).background(ChipSurface).padding(horizontal = 6.dp, vertical = 1.dp),
                    color = accountPastel(account.hue),
                    fontSize = 11.sp,
                    maxLines = 1,
                    style = text,
                )
                Text(
                    listDate(row.dateMs),
                    fontSize = 12.sp,
                    fontWeight = weight,
                    color = if (row.unread) MaterialTheme.colorScheme.primary else muted,
                    style = text,
                )
            }
            val subject = if (row.count > 1) "${row.subject} (${row.count})" else row.subject
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (row.draft) {
                    val red = MaterialTheme.colorScheme.error
                    Text(
                        "Draft",
                        Modifier.border(1.dp, red, RoundedCornerShape(4.dp)).padding(horizontal = 5.dp),
                        color = red,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = text,
                    )
                }
                Text(subject, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = weight, fontSize = 14.sp, style = text)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(row.snippet, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp, color = muted, style = text)
                if (row.starred) Icon(Icons.Default.Star, contentDescription = "Starred", tint = StarYellow, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
internal fun NameDialog(title: String, text: String, initial: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(name) }) { Text("Save") } },
    )
}

