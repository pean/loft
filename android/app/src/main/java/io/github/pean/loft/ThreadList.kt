package io.github.pean.loft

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
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/** The inbox chip: the account's pastel as text on Mocha's surface. */
private val ChipSurface = Color(0xFF313244)

/** The list of conversations, or what stands in for it while it is empty or on its way. */
@Composable
internal fun ThreadList(
    state: InboxState,
    list: LazyListState,
    bottomPadding: Dp,
    selecting: Boolean,
    marked: Set<String>,
    onSwipe: (ThreadRow, Swipe) -> Unit,
    /** Whether a swiped row is still waiting for its sheet, or for what was picked there. */
    waits: (ThreadRow) -> Boolean,
    onClick: (ThreadRow) -> Unit,
    onLongClick: (ThreadRow) -> Unit,
) {
    val place = state.place
    val accounts = remember(state.accounts) { state.accounts.associateBy { it.email } }
    when {
        state.threads.isNotEmpty() ->
            LazyColumn(
                Modifier.fillMaxSize(),
                state = list,
                // The last conversation scrolls clear of the floating bar.
                contentPadding = PaddingValues(bottom = bottomPadding),
            ) {
                items(state.threads, key = { it.key }) { row ->
                    // An account that was just removed may still have rows for a moment.
                    val account = accounts[row.account] ?: return@items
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
                                Swipe.MOVE, Swipe.SNOOZE -> false // they open their sheets first
                            }
                        },
                        onSwipe = { onSwipe(row, it) },
                        waits = { waits(row) },
                        modifier = Modifier.animateItem(),
                    ) {
                        ThreadItem(
                            row,
                            account,
                            snooze = state.snoozes[row.key],
                            marked = row.key in marked,
                            onClick = { onClick(row) },
                            onLongClick = { onLongClick(row) },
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

/** The mailbox's name and counts, or what a search is looking through. */
@Composable
internal fun ListHeader(state: InboxState, account: AccountRow?) {
    val place = state.place
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)) {
        val count = "${state.threads.size}${if (state.more) "+" else ""}"
        if (place.search != null) {
            val where = state.accounts.firstOrNull { it.email == place.search.account }?.name ?: "all accounts"
            Text(
                if (state.synced) "$count ${if (count == "1") "conversation" else "conversations"} in $where" else "Searching $where…",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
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
    }
}

/** A failed read. It stays until the next read works, with the way out beside it. */
@Composable
internal fun ErrorBanner(error: String, signIn: String?, onSignIn: (String) -> Unit, onRetry: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.errorContainer).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(error, Modifier.weight(1f).padding(vertical = 8.dp), color = MaterialTheme.colorScheme.onErrorContainer, fontSize = 14.sp)
        TextButton(onClick = { if (signIn != null) onSignIn(signIn) else onRetry() }) {
            Text(if (signIn != null) "Sign in" else "Retry")
        }
    }
}

@Composable
internal fun NothingInFlight(summary: String? = null) {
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
            if (summary != null) Text(summary, Modifier.padding(top = 8.dp), color = Color.White.copy(alpha = 0.8f))
        }
    }
}


@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ThreadItem(row: ThreadRow, account: AccountRow, snooze: SnoozeInfo?, marked: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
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
                // In Snoozed, when it comes back is what matters, not when it came.
                Text(
                    if (snooze != null) snoozeText(snooze.until) else listDate(row.dateMs),
                    fontSize = 12.sp,
                    fontWeight = weight,
                    color = if (snooze != null) SnoozeSky else if (row.unread) MaterialTheme.colorScheme.primary else muted,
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
