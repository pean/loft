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
import androidx.compose.material3.DropdownMenu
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
    val Inbox = strokeIcon("M3 13l3-8h12l3 8v6H3zM3 13h5l1 3h6l1-3h5")
    val Drafts = strokeIcon("M4 20h4L19 9l-4-4L4 16zM14 6l4 4")
    val Sent = strokeIcon("M21 3L3 10l7 3 3 7zM10 13l11-10")
    val Fold = strokeIcon("M6 9l6 6 6-6")

    fun of(label: String): ImageVector =
        when (label) {
            INBOX -> Inbox
            "DRAFT" -> Drafts
            "SENT" -> Sent
            STARRED -> TriageIcons.Star
            ARCHIVE -> TriageIcons.Archive
            TRASH -> TriageIcons.Delete
            else -> TriageIcons.Label
        }
}

/** Every mailbox: the two that span all accounts, then each account's own and its labels, in sections that fold. */
@Composable
fun DrawerContent(
    accounts: List<AccountRow>,
    /** Unread conversations in the inbox, per account. */
    unread: Map<String, Int>,
    open: Mailbox,
    labels: Map<String, List<Label>>,
    folded: Set<String>,
    onSelect: (Mailbox) -> Unit,
    onFold: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onRemove: (String) -> Unit,
    onAdd: () -> Unit,
) {
    var renaming by remember { mutableStateOf<AccountRow?>(null) }
    renaming?.let { a ->
        NameDialog("Rename account", a.email, a.name, onSave = { onRename(a.email, it); renaming = null }, onDismiss = { renaming = null })
    }

    @Composable
    fun Entry(mailbox: Mailbox, height: Dp, indent: Dp, count: Int = 0, tint: Color? = null) {
        DrawerRow(
            mailbox.name,
            selected = mailbox.account == open.account && mailbox.label == open.label,
            count = count,
            height = height,
            indent = indent,
            onClick = { onSelect(mailbox) },
        ) {
            Icon(MailboxIcons.of(mailbox.label), contentDescription = null, tint = tint ?: MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(if (indent > 0.dp) 20.dp else 24.dp))
        }
    }

    ModalDrawerSheet {
        Column(Modifier.padding(12.dp).fillMaxSize()) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Text("loft", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(16.dp, 16.dp, 16.dp, 12.dp))
                Entry(AllInboxes, 56.dp, 0.dp, unread.values.sum())
                Entry(AllStarred, 56.dp, 0.dp, tint = StarYellow)
                Spacer(Modifier.height(12.dp))
                accounts.forEach { a ->
                    key(a.email) {
                        val section = "a:${a.email}"
                        var menu by remember { mutableStateOf(false) }
                        Box {
                            DrawerRow(
                                a.name,
                                count = unread[a.email] ?: 0,
                                unfolded = section !in folded,
                                onClick = { onFold(section) },
                                onLongClick = { menu = true },
                            ) {
                                Box(Modifier.size(28.dp).clip(CircleShape).background(accountPastel(a.hue)), contentAlignment = Alignment.Center) {
                                    Text(a.name.firstOrNull()?.uppercase() ?: "?", color = AvatarText, fontSize = 13.sp)
                                }
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; renaming = a })
                                DropdownMenuItem(text = { Text("Remove") }, onClick = { menu = false; onRemove(a.email) })
                            }
                        }
                        if (section !in folded) {
                            mailboxesOf(a.email).forEach { Entry(it, 48.dp, 28.dp, if (it.label == INBOX) unread[a.email] ?: 0 else 0) }
                            val own = labels[a.email].orEmpty()
                            if (own.isNotEmpty()) {
                                val labelSection = "l:${a.email}"
                                DrawerRow(
                                    "Labels",
                                    height = 48.dp,
                                    indent = 28.dp,
                                    muted = true,
                                    unfolded = labelSection !in folded,
                                    onClick = { onFold(labelSection) },
                                )
                                if (labelSection !in folded) own.forEach { Entry(Mailbox(a.email, it.id, it.name), 48.dp, 28.dp) }
                            }
                            Spacer(Modifier.height(8.dp))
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrawerRow(
    label: String,
    onClick: () -> Unit,
    selected: Boolean = false,
    count: Int = 0,
    height: Dp = 56.dp,
    indent: Dp = 0.dp,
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
        modifier = Modifier.padding(start = indent).fillMaxWidth().height(height).clip(CircleShape)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = if (onLongClick != null) "Rename or remove" else null)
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
