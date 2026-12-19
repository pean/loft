package io.github.pean.loft

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

private val StarYellow = Color(0xFFF9E2AF)

/** Solid pastel chips with dark text, Catppuccin Mocha's: pink, teal, then colours that are not swipe actions. */
private val ChipPastels = listOf(0xFFF5C2E7, 0xFF94E2D5, 0xFFFAB387, 0xFF89DCEB, 0xFFB4BEFE, 0xFFF2CDCD).map { Color(it) }
private val ChipText = Color(0xFF11111B)

private fun chipColors(index: Int): Pair<Color, Color> = ChipPastels[Math.floorMod(index, ChipPastels.size)] to ChipText

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoftApp(vm: MainViewModel, onAddAccount: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val pending by vm.pending.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val drawer = rememberDrawerState(androidx.compose.material3.DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    LaunchedEffect(message, state.error) {
        (message ?: state.error)?.let {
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
        FirstRun(onAddAccount)
        return
    }

    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            DrawerContent(
                state = state,
                onSelect = { email ->
                    vm.select(email)
                    scope.launch { drawer.close() }
                },
                onRename = vm::rename,
                onRemove = vm::remove,
                onAdd = {
                    scope.launch { drawer.close() }
                    onAddAccount()
                },
            )
        },
    ) {
        val account = state.accounts.firstOrNull { it.email == state.selected }
        Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
            Column(Modifier.padding(padding).fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { scope.launch { drawer.open() } }) {
                        Icon(Icons.Default.Menu, contentDescription = "Open mailboxes")
                    }
                    Text(
                        account?.name ?: "All inboxes",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f),
                    )
                    val unread = if (account == null) state.unread.values.sum() else state.unread[account.email] ?: 0
                    Text(
                        "$unread unread · ${state.threads.size}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 16.dp),
                    )
                }
                PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = vm::refresh, modifier = Modifier.weight(1f)) {
                    when {
                        state.threads.isNotEmpty() ->
                            LazyColumn(Modifier.fillMaxSize()) {
                                items(state.threads, key = { it.account + "/" + it.id }) { row ->
                                    ThreadItem(row, state.accounts.first { it.email == row.account })
                                }
                            }
                        state.synced && state.error == null -> InboxZero()
                        else -> LazyColumn(Modifier.fillMaxSize()) {} // lets the pull gesture work while empty
                    }
                }
            }
        }
    }
}

@Composable
private fun FirstRun(onAdd: () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.padding(horizontal = 24.dp, vertical = 72.dp),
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
private fun InboxZero() {
    Column(
        Modifier.fillMaxSize().padding(bottom = 120.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Image(painterResource(R.drawable.logo), contentDescription = "loft's bird sitting on a stack of mail", modifier = Modifier.size(128.dp))
        Spacer(Modifier.height(16.dp))
        Text("Inbox zero", style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
private fun ThreadItem(row: ThreadRow, account: AccountRow) {
    val (chipBg, chipFg) = chipColors(account.hue)
    val weight = if (row.unread) FontWeight.Bold else FontWeight.Normal
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(chipBg), contentAlignment = Alignment.Center) {
            Text(row.sender.firstOrNull()?.uppercase() ?: "?", color = chipFg, fontWeight = FontWeight.Medium)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(row.sender, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = weight, fontSize = 16.sp)
                Text(
                    account.name,
                    Modifier.clip(RoundedCornerShape(6.dp)).background(chipBg).padding(horizontal = 6.dp, vertical = 2.dp),
                    color = chipFg,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
                Text(
                    listDate(row.dateMs),
                    fontSize = 12.sp,
                    fontWeight = weight,
                    color = if (row.unread) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val subject = if (row.count > 1) "${row.subject} (${row.count})" else row.subject
            Text(subject, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = weight, fontSize = 14.sp)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    row.snippet,
                    Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (row.starred) Icon(Icons.Default.Star, contentDescription = "Starred", tint = StarYellow, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrawerContent(
    state: InboxState,
    onSelect: (String?) -> Unit,
    onRename: (String, String) -> Unit,
    onRemove: (String) -> Unit,
    onAdd: () -> Unit,
) {
    var renaming by remember { mutableStateOf<AccountRow?>(null) }
    renaming?.let { a ->
        NameDialog("Rename account", a.email, a.name, onSave = { onRename(a.email, it); renaming = null }, onDismiss = { renaming = null })
    }
    ModalDrawerSheet {
        Column(Modifier.padding(12.dp).fillMaxSize()) {
            Text("loft", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(16.dp, 16.dp, 16.dp, 12.dp))
            DrawerRow("All inboxes", state.selected == null, state.unread.values.sum(), null, onClick = { onSelect(null) })
            Spacer(Modifier.height(8.dp))
            state.accounts.forEach { a ->
                var menu by remember { mutableStateOf(false) }
                Box {
                    DrawerRow(a.name, state.selected == a.email, state.unread[a.email] ?: 0, a.hue, onClick = { onSelect(a.email) }, onLongClick = { menu = true })
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; renaming = a })
                        DropdownMenuItem(text = { Text("Remove") }, onClick = { menu = false; onRemove(a.email) })
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            DrawerRow("Add account", false, 0, null, onClick = onAdd, icon = true)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrawerRow(
    label: String,
    selected: Boolean,
    unread: Int,
    hue: Int?,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    icon: Boolean = false,
) {
    Surface(
        shape = CircleShape,
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        modifier = Modifier.fillMaxWidth().height(56.dp).clip(CircleShape).combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            when {
                icon -> Icon(Icons.Default.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                hue != null -> {
                    val (bg, fg) = chipColors(hue)
                    Box(Modifier.size(28.dp).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) {
                        Text(label.firstOrNull()?.uppercase() ?: "?", color = fg, fontSize = 13.sp)
                    }
                }
                else -> Spacer(Modifier.size(28.dp))
            }
            Text(label, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (icon) MaterialTheme.colorScheme.primary else Color.Unspecified)
            if (unread > 0) Text("$unread", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun NameDialog(title: String, text: String, initial: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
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

