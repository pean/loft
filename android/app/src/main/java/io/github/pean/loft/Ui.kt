package io.github.pean.loft

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

@Composable
fun LoftApp(vm: MainViewModel, onAddAccount: () -> Unit, onSignIn: (String) -> Unit = {}) {
    val snackbar = remember { SnackbarHostState() }
    val writing by vm.composer.writing.collectAsStateWithLifecycle()
    val state by vm.mailboxes.state.collectAsStateWithLifecycle()
    // Without accounts loaded there is no one to send from yet.
    val open = writing?.takeIf { state.accounts.isNotEmpty() }
    Box {
        // The composer lies on top, so the list or conversation is where you left it when it closes.
        Box(if (open == null) Modifier else Modifier.clearAndSetSemantics {}) { MailScreens(vm, state, snackbar, onAddAccount, onSignIn) }
        if (open != null) key(open.id) { ComposerScreen(open, state.accounts, snackbar, vm.composer, vm::attach) }
    }
}

/** The list of conversations with its drawer, search and selection, or the conversation that is open. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MailScreens(vm: MainViewModel, state: InboxState, snackbar: SnackbarHostState, onAddAccount: () -> Unit, onSignIn: (String) -> Unit) {
    val pending by vm.pending.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val drawer = rememberDrawerState(androidx.compose.material3.DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    val undo by vm.triage.undo.collectAsStateWithLifecycle()
    LaunchedEffect(undo) {
        val u = undo ?: return@LaunchedEffect
        val result = snackbar.showSnackbar(u.text, actionLabel = "Undo", duration = SnackbarDuration.Long)
        if (result == SnackbarResult.ActionPerformed) vm.triage.undoLast() else vm.triage.undoGone(u.batch)
    }
    // The conversations the label sheet is for, when it is open.
    var moving by remember { mutableStateOf<List<ThreadRow>?>(null) }
    // The ones the snooze sheet is for, when it is open.
    var snoozing by remember { mutableStateOf<List<ThreadRow>?>(null) }
    val busy by vm.triage.busy.collectAsStateWithLifecycle()
    // The marked conversations, as account/id keys, and the last one marked.
    var marked by rememberSaveable { mutableStateOf(setOf<String>()) }
    var lastMarked by remember { mutableStateOf<ThreadRow?>(null) }

    // The search field, out here so a conversation opened from the results comes back to it.
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var everywhere by rememberSaveable { mutableStateOf(false) }
    // Set when the search is opened, so the keyboard comes up then and not when a conversation brings you back to it.
    var focusSearch by remember { mutableStateOf(false) }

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
    val mailboxList = rememberSaveable(place.mailbox.account, place.mailbox.label, place.mailbox.group, saver = LazyListState.Saver) { LazyListState() }
    val foundList = rememberSaveable(place.search?.query, place.search?.account, saver = LazyListState.Saver) { LazyListState() }
    val list = if (place.search == null) mailboxList else foundList
    fun toggleStar(row: ThreadRow) {
        val on = !row.starred
        vm.triage.act(listOf(row), if (on) Kind.STAR else Kind.UNSTAR, verb = if (on) "Starred" else "Unstarred")
    }
    val flyover by vm.flyover.run.collectAsStateWithLifecycle()
    val run = flyover
    // The mailbox a Flyover waits to start in, until the list shows it.
    var starting by remember { mutableStateOf<Mailbox?>(null) }
    fun startFlyover() {
        // From an inbox it goes through that inbox; from anywhere else, through all of them.
        val target = if (place.search == null && place.mailbox.label == INBOX) place.mailbox else AllInboxes
        marked = emptySet()
        vm.mailboxes.select(target)
        starting = target
    }
    LaunchedEffect(starting, state.place, state.threads) {
        val target = starting ?: return@LaunchedEffect
        if (state.place == Place(target)) {
            starting = null
            vm.flyover.start(state.threads)
        }
    }
    if (run != null && run.finished) {
        BackHandler(onBack = vm.flyover::leave)
        Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
            Box(Modifier.padding(padding).fillMaxSize()) {
                NothingInFlight(run.summary())
                Button(onClick = vm.flyover::leave, Modifier.align(Alignment.BottomCenter).padding(24.dp).fillMaxWidth().height(56.dp)) { Text("Back to the inbox") }
            }
        }
        return
    }
    val opened by vm.conversations.opened.collectAsStateWithLifecycle()
    opened?.let { was ->
        // The row as it is now, or as it was if the conversation has left the inbox meanwhile.
        val at = state.threads.indexOfFirst { it.key == was.key }
        val row = state.threads.getOrNull(at) ?: was
        val account = state.accounts.firstOrNull { it.email == row.account }
        if (account != null) {
            MoveSheet(vm, state, moving, onClose = { moving = null }, onMoved = { if (run != null) vm.flyover.done(Outcome.MOVED, was.key) else vm.conversations.close() })
            SnoozeSheetFor(vm, snoozing, onClose = { snoozing = null }, onSnoozed = { if (run != null) vm.flyover.done(Outcome.SNOOZED, was.key) else vm.conversations.close() })
            ConversationRoute(
                vm, state, row, account,
                // "3 of 87" only says something in a Flyover, where the list is a fixed run.
                position = run?.place.orEmpty(),
                inFlyover = run != null,
                canPrevious = run?.previousAt != null,
                snackbar = snackbar,
                onMove = { moving = listOf(row) },
                onStar = { toggleStar(row) },
                onSnooze = { snoozing = listOf(row) },
                onInbox = if (place.isFolder) ({ vm.triage.toInbox(listOf(row)) }) else null,
            )
            return
        }
    }

    ModalNavigationDrawer(
        drawerState = drawer,
        // Only the menu button opens it, so a swipe on a row can never be taken for the drawer; once open, a swipe closes it.
        gesturesEnabled = drawer.isOpen,
        drawerContent = {
            val labels by vm.labels.all.collectAsStateWithLifecycle()
            val folded by vm.folded.collectAsStateWithLifecycle()
            val signedOut by vm.signedOut.collectAsStateWithLifecycle()
            LaunchedEffect(drawer.isOpen) { if (drawer.isOpen) vm.labels.refresh() }
            DrawerContent(
                accounts = state.accounts,
                unread = state.unread,
                open = place.mailbox,
                labels = labels,
                folded = folded,
                signedOut = signedOut,
                onSelect = { mailbox ->
                    vm.mailboxes.select(mailbox)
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
        val keys = state.threads.map { it.key }.toSet()
        // Conversations that have left the list can't stay marked.
        val picked = state.threads.filter { it.key in marked }
        val selecting = picked.isNotEmpty()
        fun closeSearch() {
            searching = false
            query = TextFieldValue()
            vm.mailboxes.closeSearch()
        }
        fun runSearch() = vm.mailboxes.search(Search(query.text.trim(), account?.email?.takeIf { !everywhere }))
        // The last one that is enabled wins: the drawer, then marks, then the search, then the mailbox.
        BackHandler(enabled = place.mailbox != AllInboxes) { vm.mailboxes.select(AllInboxes) }
        BackHandler(enabled = searching) { closeSearch() }
        BackHandler(enabled = selecting) { marked = emptySet() }
        BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }
        MoveSheet(vm, state, moving, onClose = { moving = null }, onMoved = { marked = emptySet() })
        SnoozeSheetFor(vm, snoozing, onClose = { snoozing = null }, onSnoozed = { marked = emptySet() })
        fun mark(rows: List<ThreadRow>, on: Boolean) {
            val ks = rows.map { it.key }
            marked = if (on) (marked intersect keys) + ks else marked - ks.toSet()
            if (on) lastMarked = rows.lastOrNull()
        }
        fun triage(kind: Kind, verb: String) {
            vm.triage.act(picked, kind, verb = verb)
            marked = emptySet()
        }
        var sheetHeight by remember { mutableStateOf(0.dp) }
        val density = LocalDensity.current
        val barSpace = if (selecting) SelectionSpace else if (searching) sheetHeight else BarSpace
        // The snackbar sits above the floating bar.
        Scaffold(snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = barSpace)) }) { padding ->
            Box(Modifier.padding(top = padding.calculateTopPadding()).fillMaxSize()) {
                Column(Modifier.fillMaxSize()) {
                    ListHeader(state, account)
                    val signedOut by vm.signedOut.collectAsStateWithLifecycle()
                    state.error?.let { ErrorBanner(it, signedOut.firstOrNull(), onSignIn, onRetry = { vm.mailboxes.refresh(pulled = true) }) }
                    PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = { vm.mailboxes.refresh(pulled = true) }, modifier = Modifier.weight(1f)) {
                        ThreadList(
                            state,
                            list,
                            bottomPadding = padding.calculateBottomPadding() + barSpace + 16.dp,
                            selecting = selecting,
                            marked = marked,
                            onSwipe = { row, swipe ->
                                when (swipe) {
                                    Swipe.ARCHIVE -> vm.triage.act(listOf(row), Kind.ARCHIVE, verb = "Archived")
                                    Swipe.DELETE -> vm.triage.act(listOf(row), Kind.TRASH, verb = "Deleted")
                                    Swipe.MOVE -> moving = listOf(row)
                                    Swipe.INBOX -> vm.triage.toInbox(listOf(row))
                                    Swipe.STAR -> toggleStar(row)
                                    Swipe.SNOOZE -> snoozing = listOf(row)
                                }
                            },
                            waits = { row -> row.key in busy || listOfNotNull(moving, snoozing).any { rows -> rows.any { it.key == row.key } } },
                            onClick = { row ->
                                when {
                                    selecting -> mark(listOf(row), row.key !in marked)
                                    // From Drafts straight to writing, like on desktop.
                                    place.search == null && place.mailbox.label == "DRAFT" -> vm.composer.resume(row.account, row.id)
                                    else -> vm.conversations.open(row)
                                }
                            },
                            onLongClick = { row -> mark(listOf(row), row.key !in marked) },
                        )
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
                            if (fromRows.all { it.key in marked }) mark(fromRows.filter { it.key != lastMarked?.key }, false)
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
                        onSnooze = { snoozing = picked },
                        onUnread = { if (picked.all { it.unread }) triage(Kind.READ, "Marked read") else triage(Kind.UNREAD, "Marked unread") },
                        modifier = Modifier.align(Alignment.BottomCenter),
                        onInbox = if (place.isFolder) ({ vm.triage.toInbox(picked); marked = emptySet() }) else null,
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
                            vm.mailboxes.closeSearch()
                        },
                        onClose = ::closeSearch,
                        autofocus = focusSearch,
                        onFocused = { focusSearch = false },
                        modifier = Modifier.align(Alignment.BottomCenter).onSizeChanged { sheetHeight = with(density) { it.height.toDp() } },
                    )
                } else {
                    BottomBar(
                        onMenu = { scope.launch { drawer.open() } },
                        onSearch = {
                            everywhere = false
                            focusSearch = true
                            searching = true
                        },
                        onFlyover = ::startFlyover,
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

/** The open conversation. Archiving, deleting and the like close it; starring doesn't. */
@Composable
private fun ConversationRoute(
    vm: MainViewModel,
    state: InboxState,
    row: ThreadRow,
    account: AccountRow,
    position: String,
    inFlyover: Boolean,
    canPrevious: Boolean,
    snackbar: SnackbarHostState,
    onMove: () -> Unit,
    onStar: () -> Unit,
    onSnooze: () -> Unit,
    onInbox: (() -> Unit)?,
) {
    val conversation by vm.conversations.conversation.collectAsStateWithLifecycle()
    val imagesOn by vm.conversations.imagesOn.collectAsStateWithLifecycle()
    LaunchedEffect(row.account, row.id, row.historyId) { vm.conversations.load(row) }
    fun closeAfter(kind: Kind, verb: String, outcome: Outcome) {
        vm.triage.act(listOf(row), kind, verb = verb)
        // In a Flyover the next conversation opens; otherwise it is back to the list.
        if (inFlyover) vm.flyover.done(outcome) else vm.conversations.close()
    }
    // Each conversation opens at its top.
    key(row.key) {
    ConversationScreen(
        row = row,
        account = account,
        place = position,
        conversation = conversation,
        imagesOn = imagesOn,
        snackbar = snackbar,
        onBack = if (inFlyover) vm.flyover::leave else vm.conversations::close,
        onRetry = { vm.conversations.load(row) },
        onImages = vm.conversations::setImages,
        onLink = vm.files::openLink,
        onAttachment = { vm.files.open(row.account, it) },
        onSave = { vm.files.save(row.account, it) },
        onArchive = { closeAfter(Kind.ARCHIVE, "Archived", Outcome.ARCHIVED) },
        onDelete = if (state.place.canDelete) ({ closeAfter(Kind.TRASH, "Deleted", Outcome.DELETED) }) else null,
        onMove = onMove,
        onStar = onStar,
        onSnooze = onSnooze,
        onUnread = { closeAfter(Kind.UNREAD, "Marked unread", Outcome.OTHER) },
        onInbox = onInbox?.let { toInbox -> { toInbox(); vm.conversations.close() } },
        onReply = { m -> vm.composer.start(replyDraft(row.account, row.id, row.subject, m, state.accounts.map { it.email })) },
        onForward = { m -> vm.composer.start(forwardDraft(row.account, row.subject, m)) },
        onDraft = if (row.draft) ({ vm.composer.resume(row.account, row.id) }) else null,
        onSkip = if (inFlyover) vm.flyover::skip else null,
        onPrevious = if (inFlyover && canPrevious) vm.flyover::previous else null,
    )
    }
}

/** The label sheet for [rows], on top of whichever screen is showing. */
@Composable
private fun MoveSheet(vm: MainViewModel, state: InboxState, rows: List<ThreadRow>?, onClose: () -> Unit, onMoved: () -> Unit) {
    if (rows.isNullOrEmpty()) return
    val account = state.accounts.firstOrNull { it.email == rows[0].account } ?: return
    val subtitle = (if (rows.size == 1) "${rows[0].sender} · ${rows[0].subject}" else "${rows.size} conversations") + " · ${account.name}"
    LabelSheet(
        subtitle = subtitle,
        account = account.email,
        recents = vm.labels.recents(account.email),
        load = { vm.labels.of(account.email) },
        onPick = { vm.triage.move(rows, it); onClose(); onMoved() },
        onCreate = { vm.triage.createLabelAndMove(rows, it, onMoved); onClose() },
        onDismiss = onClose,
    )
}

/** The snooze sheet for [rows], on top of whichever screen is showing. */
@Composable
private fun SnoozeSheetFor(vm: MainViewModel, rows: List<ThreadRow>?, onClose: () -> Unit, onSnoozed: () -> Unit) {
    if (rows.isNullOrEmpty()) return
    val subtitle = if (rows.size == 1) "${rows[0].sender} · ${rows[0].subject}" else "${rows.size} conversations"
    SnoozeSheet(subtitle, onPick = { until -> vm.triage.snooze(rows, until); onClose(); onSnoozed() }, onDismiss = onClose)
}

/** Mailboxes, search and compose, within reach of the thumb. */
@Composable
private fun BottomBar(onMenu: () -> Unit, onSearch: () -> Unit, onFlyover: () -> Unit, onCompose: () -> Unit, modifier: Modifier = Modifier) {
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
        // Like compose, but in the tertiary colour, so the two are not taken for each other.
        FloatingActionButton(
            onClick = onFlyover,
            shape = RoundedCornerShape(16.dp),
            containerColor = colors.tertiaryContainer,
            contentColor = colors.onTertiaryContainer,
        ) {
            Icon(TriageIcons.Flyover, contentDescription = "Flyover")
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

