package io.github.pean.loft

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.IconButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private object MailboxIcons {
    val Drafts = strokeIcon("M4 20h4L19 9l-4-4L4 16zM14 6l4 4")
    val Sent = strokeIcon("M21 3L3 10l7 3 3 7zM10 13l11-10")
    val Fold = strokeIcon("M6 9l6 6 6-6")

    fun of(label: String): ImageVector =
        when (label) {
            INBOX -> TriageIcons.Inbox
            "DRAFT" -> Drafts
            "SENT" -> Sent
            STARRED -> TriageIcons.Star
            SNOOZED -> TriageIcons.Clock
            ARCHIVE -> TriageIcons.Archive
            TRASH -> TriageIcons.Delete
            else -> TriageIcons.Label
        }
}

/** Every mailbox: the two that span all accounts, then each group's accounts with their own and their labels, in sections that fold. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DrawerContent(
    accounts: List<AccountRow>,
    /** Unread conversations in the inbox, per account. */
    unread: Map<String, Int>,
    open: Mailbox,
    labels: Map<String, List<Label>>,
    folded: Set<String>,
    /** Accounts that need signing in again. */
    signedOut: Set<String>,
    onSelect: (Mailbox) -> Unit,
    onFold: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onRemove: (String) -> Unit,
    onAdd: () -> Unit,
    onSignIn: (String) -> Unit = {},
    onGroup: (String, String) -> Unit = { _, _ -> },
    onMove: (String, Int) -> Unit = { _, _ -> },
    onRenameGroup: (String, String) -> Unit = { _, _ -> },
    onMoveGroup: (String, Int) -> Unit = { _, _ -> },
) {
    var renaming by remember { mutableStateOf<AccountRow?>(null) }
    renaming?.let { a ->
        NameDialog("Rename account", a.email, a.name, onSave = { onRename(a.email, it); renaming = null }, onDismiss = { renaming = null })
    }
    var grouping by remember { mutableStateOf<AccountRow?>(null) }
    grouping?.let { a ->
        GroupDialog(a, accounts.map { it.groupName }.filter { it.isNotEmpty() }.distinct(), onSave = { onGroup(a.email, it); grouping = null }, onDismiss = { grouping = null })
    }
    var renamingGroup by remember { mutableStateOf<String?>(null) }
    renamingGroup?.let { g ->
        NameDialog("Rename group", "Every account in $g moves to the new name.", g, onSave = { onRenameGroup(g, it); renamingGroup = null }, onDismiss = { renamingGroup = null })
    }
    var filter by remember { mutableStateOf("") }
    var finding by remember { mutableStateOf(false) }

    @Composable
    fun Entry(mailbox: Mailbox, height: Dp, indent: Dp, count: Int = 0, tint: Color? = null) {
        DrawerRow(
            mailbox.name,
            selected = mailbox.account == open.account && mailbox.label == open.label && mailbox.group == open.group,
            count = count,
            height = height,
            indent = indent,
            onClick = { onSelect(mailbox) },
        ) {
            Icon(MailboxIcons.of(mailbox.label), contentDescription = null, tint = tint ?: MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(if (indent > 0.dp) 20.dp else 24.dp))
        }
    }

    @Composable
    fun AccountSection(a: AccountRow, lead: Dp) {
        val section = "a:${a.email}"
        var menu by remember { mutableStateOf(false) }
        Box {
            DrawerRow(
                a.name,
                count = unread[a.email] ?: 0,
                unfolded = section !in folded,
                lead = lead,
                onClick = { onFold(section) },
                onLongClick = { menu = true },
            ) {
                Box(Modifier.size(28.dp).clip(CircleShape).background(accountPastel(a.hue)), contentAlignment = Alignment.Center) {
                    Text(a.name.firstOrNull()?.uppercase() ?: "?", color = OnPastel, fontSize = 13.sp)
                }
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (a.email in signedOut) DropdownMenuItem(text = { Text("Sign in again") }, onClick = { menu = false; onSignIn(a.email) })
                DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; renaming = a })
                DropdownMenuItem(text = { Text("Group…") }, onClick = { menu = false; grouping = a })
                DropdownMenuItem(text = { Text("Move up") }, onClick = { menu = false; onMove(a.email, -1) })
                DropdownMenuItem(text = { Text("Move down") }, onClick = { menu = false; onMove(a.email, 1) })
                DropdownMenuItem(text = { Text("Remove") }, onClick = { menu = false; onRemove(a.email) })
            }
        }
        if (section !in folded) {
            if (a.email in signedOut) {
                DrawerRow("Sign in", colour = MaterialTheme.colorScheme.error, height = 48.dp, indent = 28.dp + lead, onClick = { onSignIn(a.email) })
            }
            mailboxesOf(a.email).forEach { Entry(it, 48.dp, 28.dp + lead, if (it.label == INBOX) unread[a.email] ?: 0 else 0) }
            val own = labels[a.email].orEmpty()
            if (own.isNotEmpty()) {
                val labelSection = "l:${a.email}"
                DrawerRow(
                    "Labels",
                    height = 48.dp,
                    indent = 28.dp + lead,
                    muted = true,
                    unfolded = labelSection !in folded,
                    onClick = { onFold(labelSection) },
                )
                if (labelSection !in folded) own.forEach { Entry(Mailbox(a.email, it.id, it.name), 48.dp, 28.dp + lead) }
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    ModalDrawerSheet {
        Column(Modifier.padding(12.dp).fillMaxSize()) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                // The filter is a magnifier until it is tapped: then the field takes the title's place.
                if (finding) {
                    val focus = remember { FocusRequester() }
                    LaunchedEffect(Unit) { focus.requestFocus() }
                    OutlinedTextField(
                        filter,
                        { filter = it },
                        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp).focusRequester(focus),
                        placeholder = { Text("Find mailbox or label") },
                        singleLine = true,
                        shape = CircleShape,
                        trailingIcon = {
                            IconButton(onClick = { finding = false; filter = "" }) { Icon(Icons.Default.Close, contentDescription = "Close the filter") }
                        },
                    )
                } else {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("loft", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        IconButton(onClick = { finding = true }) { Icon(Icons.Default.Search, contentDescription = "Find mailbox or label") }
                    }
                }
                Spacer(Modifier.height(8.dp))
                val wanted = filter.trim()
                if (wanted.isNotEmpty()) {
                    val found = accounts.flatMap { a ->
                        (mailboxesOf(a.email) + labels[a.email].orEmpty().map { Mailbox(a.email, it.id, it.name) })
                            .filter { it.name.contains(wanted, ignoreCase = true) }
                            .map { a to it }
                    }
                    if (found.isEmpty()) Text("Nothing matches", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    found.forEach { (a, m) ->
                        key(a.email + "/" + m.label) {
                            Entry(m.copy(name = "${m.name} · ${a.name}"), 48.dp, 0.dp)
                        }
                    }
                    return@Column
                }
                Entry(AllInboxes, 56.dp, 0.dp, unread.values.sum())
                Entry(AllStarred, 56.dp, 0.dp, tint = StarYellow)
                Entry(AllSnoozed, 56.dp, 0.dp, tint = SnoozeSky)
                Spacer(Modifier.height(12.dp))
                sections(accounts).forEach { s ->
                    if (s.group.isEmpty()) {
                        s.accounts.forEach { key(it.email) { AccountSection(it, 0.dp) } }
                        return@forEach
                    }
                    key("g:${s.group}") {
                        val section = "g:${s.group}"
                        var menu by remember { mutableStateOf(false) }
                        Box {
                            DrawerRow(
                                s.group,
                                count = s.accounts.sumOf { unread[it.email] ?: 0 },
                                colour = accountPastel(s.accounts.first().hue),
                                unfolded = section !in folded,
                                onClick = { onFold(section) },
                                onLongClick = { menu = true },
                            )
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text("Rename group") }, onClick = { menu = false; renamingGroup = s.group })
                                DropdownMenuItem(text = { Text("Move up") }, onClick = { menu = false; onMoveGroup(s.group, -1) })
                                DropdownMenuItem(text = { Text("Move down") }, onClick = { menu = false; onMoveGroup(s.group, 1) })
                            }
                        }
                        if (section !in folded) {
                            // One account's inbox and starred are the group's own already.
                            if (s.accounts.size > 1) {
                                Entry(groupInbox(s.group), 48.dp, 28.dp, s.accounts.sumOf { unread[it.email] ?: 0 })
                                Entry(groupStarred(s.group), 48.dp, 28.dp, tint = StarYellow)
                                Entry(groupSnoozed(s.group), 48.dp, 28.dp, tint = SnoozeSky)
                            }
                            s.accounts.forEach { key(it.email) { AccountSection(it, 12.dp) } }
                        }
                    }
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            DrawerRow("Add account", colour = MaterialTheme.colorScheme.primary, onClick = onAdd) {
                Icon(Icons.Default.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

/** Sets an account's group: one of the existing groups, a new name, or none. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GroupDialog(account: AccountRow, groups: List<String>, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(account.groupName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Group for ${account.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Accounts in a group are listed together and share a colour. Leave it empty for no group.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(name, { name = it }, label = { Text("Group") }, singleLine = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    groups.forEach { g -> FilterChip(selected = name == g, onClick = { name = g }, label = { Text(g) }) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(name) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrawerRow(
    label: String,
    onClick: () -> Unit,
    selected: Boolean = false,
    count: Int = 0,
    height: Dp = 56.dp,
    indent: Dp = 0.dp,
    /** Extra space at the start, for an account inside a group. */
    lead: Dp = 0.dp,
    muted: Boolean = false,
    colour: Color = Color.Unspecified,
    /** Set on a section's header: whether it is open. */
    unfolded: Boolean? = null,
    onLongClick: (() -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
) {
    val soft = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        shape = CircleShape,
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        modifier = Modifier.padding(start = indent + lead).fillMaxWidth().height(height).clip(CircleShape)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = if (onLongClick != null) "More" else null)
            .semantics { if (unfolded != null) stateDescription = if (unfolded) "Expanded" else "Collapsed" },
    ) {
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            icon?.invoke()
            Text(
                label,
                Modifier.weight(1f),
                fontWeight = if (indent > 0.dp) FontWeight.Medium else FontWeight.SemiBold,
                fontSize = if (muted) 12.sp else 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (muted) soft else colour,
            )
            if (count > 0) Text("$count", fontSize = 14.sp, color = soft)
            if (unfolded != null) {
                val turn by animateFloatAsState(if (unfolded) 180f else 0f, label = "fold")
                Icon(MailboxIcons.Fold, contentDescription = null, tint = soft, modifier = Modifier.size(20.dp).rotate(turn))
            }
        }
    }
}
