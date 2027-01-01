package io.github.pean.loft

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.scale
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** A stroke icon from the design's path data, drawn like the design's 24px line icons. */
internal fun strokeIcon(path: String, filled: Boolean = false): ImageVector =
    ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(
            addPathNodes(path),
            fill = if (filled) SolidColor(Color.Black) else null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
        .build()

internal object TriageIcons {
    val Inbox = strokeIcon("M3 13l3-8h12l3 8v6H3zM3 13h5l1 3h6l1-3h5")
    val Archive = strokeIcon("M3 5h18v4H3zM5 9v10h14V9M10 13h4")
    val Delete = strokeIcon("M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13")
    val Label = strokeIcon("M20.6 13.4l-7.2 7.2a2 2 0 0 1-2.8 0L3 13V3h10l7.6 7.6a2 2 0 0 1 0 2.8zM7.5 7.5h.01")
    val Star = strokeIcon("M12 3l2.8 5.7 6.2.9-4.5 4.4 1.1 6.2L12 17.3 6.4 20.2l1.1-6.2L3 9.6l6.2-.9z")
    val StarFilled = strokeIcon("M12 3l2.8 5.7 6.2.9-4.5 4.4 1.1 6.2L12 17.3 6.4 20.2l1.1-6.2L3 9.6l6.2-.9z", filled = true)
    val Mail = strokeIcon("M3 5h18v14H3zM3 6l9 7 9-7")
    val Clock = strokeIcon("M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18ZM12 7v5l3 2")
    /** A bird in flight over two roofs. */
    val Flyover = strokeIcon("M5 6c2 0 3.5.8 4.5 2.4M9.5 8.4c.6-1.6 1.3-2.4 2.5-2.4s1.9.8 2.5 2.4M14.5 8.4C15.5 6.8 17 6 19 6M3 20v-4l3-2.2 3 2.2v4M9 20v-6l4-3 4 3v6M2.5 20h19")
}

/** The five swipe slots: Mocha's green, mauve, red, yellow and sky with dark text. INBOX takes ARCHIVE's place in a folder. */
enum class Swipe(val label: String, val colour: Color, val icon: ImageVector) {
    ARCHIVE("Archive", Color(0xFFA6E3A1), TriageIcons.Archive),
    MOVE("Move to…", Mauve, TriageIcons.Label),
    DELETE("Delete", Color(0xFFF38BA8), TriageIcons.Delete),
    STAR("Star", StarYellow, TriageIcons.Star),
    SNOOZE("Snooze", SnoozeSky, TriageIcons.Clock),
    INBOX("Inbox", Color(0xFFA6E3A1), TriageIcons.Inbox),
}

/** How far across the row a swipe has to go for its first, second and third action, as a share of the row's width. */
private const val FIRST_SWIPE = 0.15f
private const val SECOND_SWIPE = 0.3f
private const val THIRD_SWIPE = 0.45f

/** How far sideways a finger goes before the row follows it, in touch slops: the list starts to scroll after one. */
private const val SWIPE_START = 2f

/** How long a row that comes back stays away, so its colour can be read, or so the list can drop it first. */
private const val AWAY_MS = 300L

/** How long a chosen row takes to slide out. */
private const val SLIDE_MS = 180

/**
 * The action for a swipe [across] the row, as a share of its width: positive to the right. There is room for three
 * each way. The first ones depend on the list; the others are the same everywhere. Left has two, so it stays on the
 * second however far it goes.
 */
fun swipeFor(across: Float, shortRight: Swipe, shortLeft: Swipe?): Swipe? {
    val right = across > 0
    val far = abs(across)
    return when {
        far >= THIRD_SWIPE -> if (right) Swipe.SNOOZE else Swipe.STAR
        far >= SECOND_SWIPE -> if (right) Swipe.MOVE else Swipe.STAR
        far >= FIRST_SWIPE -> if (right) shortRight else shortLeft
        else -> null
    }
}

/** Whether a finger that has moved [dx], [dy] is swiping the row, and not scrolling the list: [start] sideways, and mostly that. */
fun startsSwipe(dx: Float, dy: Float, start: Float): Boolean = abs(dx) >= start && abs(dx) >= 2 * abs(dy)

/**
 * Like `detectHorizontalDragGestures`, for rows in a list that scrolls. That one lets sideways and up or down race on
 * equal terms, so a slanted scroll drags the row along. Here the row waits for [startsSwipe], the list wins if it
 * starts to scroll first, and a touch that stops a moving list never swipes.
 */
private suspend fun PointerInputScope.detectRowSwipe(onStart: () -> Unit, onDrag: (Float) -> Unit, onEnd: () -> Unit, onCancel: () -> Unit) {
    val start = SWIPE_START * viewConfiguration.touchSlop
    awaitEachGesture {
        // The list takes the touch that stops it in the first pass, before the row's own click does.
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (down.isConsumed) return@awaitEachGesture
        awaitPointerEvent(PointerEventPass.Final) // the rest of the touch itself, which the row's click takes
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
            if (!change.pressed || change.isConsumed) return@awaitEachGesture
            val moved = change.position - down.position
            if (startsSwipe(moved.x, moved.y, start)) {
                change.consume()
                onStart()
                // From where it started to count, so the row doesn't jump.
                onDrag(moved.x - if (moved.x > 0) start else -start)
                break
            }
            // The list has its say after the row: taken now, it is scrolling.
            if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.id == down.id && it.isConsumed }) return@awaitEachGesture
        }
        val done = horizontalDrag(down.id) {
            val dx = it.positionChange().x
            it.consume()
            onDrag(dx)
        }
        if (done) onEnd() else onCancel()
    }
}

/** Star toggles: a starred conversation's swipe says Unstar. */
private fun labelOf(swipe: Swipe, starred: Boolean) = if (swipe == Swipe.STAR && starred) "Unstar" else swipe.label

/**
 * A row with up to three swipe actions each way (see [swipeFor]). The colour, icon and a haptic tick change at each
 * threshold, before you let go. Letting go slides the row all the way out the way it was going, whatever the action,
 * so its colour fills the row and says what was chosen.
 *
 * [leaves] says whether an action takes the row out of the list. If it doesn't, the row slides back in, once [waits]
 * is false: while the sheet that asks where or when is open, and until its answer has been carried out.
 */
@Composable
fun SwipeRow(
    enabled: Boolean,
    starred: Boolean,
    onSwipe: (Swipe) -> Unit,
    modifier: Modifier = Modifier,
    shortRight: Swipe = Swipe.ARCHIVE,
    /** Null where the short swipe left does nothing. */
    shortLeft: Swipe? = Swipe.DELETE,
    leaves: (Swipe) -> Boolean = { it == Swipe.ARCHIVE || it == Swipe.DELETE },
    waits: () -> Boolean = { false },
    content: @Composable () -> Unit,
) {
    // The gesture outlives a recomposition, and must act on the row as it is now.
    val swiped by rememberUpdatedState(onSwipe)
    val goes by rememberUpdatedState(leaves)
    val waiting by rememberUpdatedState(waits)
    val star by rememberUpdatedState(starred)
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    var width by remember { mutableIntStateOf(1) }
    var was by remember { mutableStateOf<Swipe?>(null) }
    // The action chosen on release, so the row keeps its colour while it slides away.
    var chosen by remember { mutableStateOf<Swipe?>(null) }
    // Whether it was starred then: the label says what was done, also once the star has changed.
    var wasStarred by remember { mutableStateOf(false) }

    fun pick(x: Float): Swipe? = swipeFor(x / width, shortRight, shortLeft)

    Box(modifier.onSizeChanged { width = maxOf(it.width, 1) }.clip(RectangleShape)) {
        val x = offset.value
        if (x != 0f) {
            val shown = chosen ?: pick(x) ?: if (x > 0) shortRight else shortLeft ?: Swipe.STAR
            // Until the swipe counts it is a faint hint; past the threshold the colour fills in and the icon pops.
            val armed = chosen != null || pick(x) != null
            val label = labelOf(shown, if (chosen != null) wasStarred else starred)
            val ink = if (armed) OnPastel else MaterialTheme.colorScheme.onSurfaceVariant
            val pop by animateFloatAsState(if (armed) 1.3f else 0.9f, label = "pop")
            Row(
                Modifier.matchParentSize().background(if (armed) shown.colour else shown.colour.copy(alpha = 0.22f)).padding(horizontal = 24.dp),
                horizontalArrangement = if (x > 0) Arrangement.Start else Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (x > 0) {
                    Icon(shown.icon, contentDescription = null, tint = ink, modifier = Modifier.scale(pop))
                    Text(label, Modifier.padding(start = 12.dp), color = ink, fontSize = 16.sp)
                } else {
                    Text(label, Modifier.padding(end = 12.dp), color = ink, fontSize = 16.sp)
                    Icon(shown.icon, contentDescription = null, tint = ink, modifier = Modifier.scale(pop))
                }
            }
        }
        Box(
            Modifier.offset { IntOffset(offset.value.roundToInt(), 0) }
                .background(MaterialTheme.colorScheme.surface)
                .pointerInput(enabled, shortRight, shortLeft) {
                    if (!enabled) return@pointerInput
                    detectRowSwipe(
                        onStart = {
                            was = null
                            chosen = null
                        },
                        onCancel = { scope.launch { offset.animateTo(0f) } },
                        onEnd = {
                            val swipe = pick(offset.value)
                            val x = offset.value
                            chosen = swipe
                            wasStarred = star
                            scope.launch {
                                if (swipe == null) {
                                    offset.animateTo(0f)
                                } else {
                                    val away = goes(swipe)
                                    offset.animateTo(if (x > 0) width.toFloat() else -width.toFloat(), tween(SLIDE_MS))
                                    swiped(swipe)
                                    // A row that leaves the list keeps its colour until it is gone.
                                    if (!away) {
                                        do {
                                            snapshotFlow { waiting() }.first { !it }
                                            delay(AWAY_MS)
                                        } while (waiting())
                                        offset.animateTo(0f)
                                        chosen = null
                                    }
                                }
                            }
                        },
                        onDrag = { dx ->
                            scope.launch {
                                offset.snapTo(offset.value + dx)
                                val now = pick(offset.value)
                                // A tick when the swipe starts to count, and another when it becomes the next one.
                                if (now != was) {
                                    was = now
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            }
                        },
                    )
                }
        ) {
            content()
        }
    }
}

/** Triage buttons for [count] marked conversations, in the order the design has them. */
@Composable
fun SelectionBar(
    count: Int,
    from: String?,
    onClear: () -> Unit,
    onFrom: () -> Unit,
    onAll: () -> Unit,
    onArchive: () -> Unit,
    /** Null in the trash. */
    onDelete: (() -> Unit)?,
    onMove: () -> Unit,
    onStar: () -> Unit,
    onSnooze: () -> Unit,
    onUnread: () -> Unit,
    modifier: Modifier = Modifier,
    /** Set in a folder, where it takes archive's place. */
    onInbox: (() -> Unit)? = null,
) {
    Surface(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)) {
        Column(Modifier.navigationBarsPadding().padding(top = 4.dp)) {
            Row(Modifier.height(56.dp).padding(start = 4.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(onClick = onClear) { Icon(Icons.Default.Close, contentDescription = "Clear selection") }
                Text("$count selected", Modifier.weight(1f), fontSize = 18.sp, maxLines = 1)
                if (from != null) Chip("From $from", onClick = onFrom)
                Chip("All", onClick = onAll)
            }
            Row(Modifier.padding(horizontal = 4.dp)) {
                if (onInbox != null) BarButton(TriageIcons.Inbox, "Inbox", onInbox, Swipe.INBOX.colour) else BarButton(TriageIcons.Archive, "Archive", onArchive, Swipe.ARCHIVE.colour)
                if (onDelete != null) BarButton(TriageIcons.Delete, "Delete", onDelete, Swipe.DELETE.colour)
                BarButton(TriageIcons.Label, "Label", onMove, Swipe.MOVE.colour)
                BarButton(TriageIcons.Star, "Star", onStar, Swipe.STAR.colour)
                BarButton(TriageIcons.Clock, "Snooze", onSnooze, Swipe.SNOOZE.colour)
                BarButton(TriageIcons.Mail, "Unread", onUnread, UnreadBlue)
            }
        }
    }
}

/** An icon in the desktop toolbar's colour, with its name for screen readers: no label under it. */
@Composable
private fun androidx.compose.foundation.layout.RowScope.BarButton(icon: ImageVector, label: String, onClick: () -> Unit, tint: Color) {
    Box(
        Modifier.weight(1f).height(56.dp).clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = tint)
    }
}

/** The action buttons of a conversation's bottom bar. */
@Composable
fun ConversationActions(starred: Boolean, onArchive: () -> Unit, onDelete: (() -> Unit)?, onMove: () -> Unit, onStar: () -> Unit, onSnooze: () -> Unit, onUnread: () -> Unit, onInbox: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onInbox != null) BarButton(TriageIcons.Inbox, "Inbox", onInbox, Swipe.INBOX.colour) else BarButton(TriageIcons.Archive, "Archive", onArchive, Swipe.ARCHIVE.colour)
        if (onDelete != null) BarButton(TriageIcons.Delete, "Delete", onDelete, Swipe.DELETE.colour)
        BarButton(TriageIcons.Label, "Move to label", onMove, Swipe.MOVE.colour)
        // Filled when starred, like on desktop.
        BarButton(if (starred) TriageIcons.StarFilled else TriageIcons.Star, if (starred) "Unstar" else "Star", onStar, Swipe.STAR.colour)
        BarButton(TriageIcons.Clock, "Snooze", onSnooze, Swipe.SNOOZE.colour)
        BarButton(TriageIcons.Mail, "Mark unread", onUnread, UnreadBlue)
    }
}

/** The snooze sheet: the times to choose from, and a date. [onPick] gets where the conversations come back. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SnoozeSheet(subtitle: String, onPick: (LocalDateTime) -> Unit, onDismiss: () -> Unit) {
    val now = remember { LocalDateTime.now() }
    var asking by remember { mutableStateOf(false) }
    if (asking) {
        val today = LocalDate.now()
        val picker = rememberDatePickerState(
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = !pickedDay(utcTimeMillis).isBefore(today)
            },
        )
        DatePickerDialog(
            onDismissRequest = { asking = false },
            confirmButton = {
                TextButton(onClick = { picker.selectedDateMillis?.let { onPick(morningOf(pickedDay(it))) } }, enabled = picker.selectedDateMillis != null) { Text("Snooze") }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } },
        ) {
            DatePicker(picker)
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(bottom = 24.dp)) {
            Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
                Text("Snooze until", fontSize = 22.sp)
                Text(subtitle, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            snoozeChoices(now).forEach { c ->
                Row(
                    Modifier.fillMaxWidth().height(56.dp).clickable { if (c.at != null) onPick(c.at) else asking = true }.padding(horizontal = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Icon(TriageIcons.Clock, contentDescription = null, tint = SnoozeSky)
                    Text(c.name, Modifier.weight(1f), fontSize = 16.sp)
                    if (c.at != null) Text(snoozeText(c.at, now), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** The label sheet: recent labels as chips, a filter over all of the account's labels, and a new label. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LabelSheet(
    subtitle: String,
    account: String,
    recents: List<Label>,
    load: suspend () -> List<Label>,
    onPick: (Label) -> Unit,
    onCreate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var labels by remember { mutableStateOf<List<Label>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    LaunchedEffect(account) {
        try {
            labels = load()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    if (creating) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { creating = false },
            title = { Text("New label") },
            text = { OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true) },
            confirmButton = { TextButton(onClick = { if (name.isNotBlank()) onCreate(name.trim()) }) { Text("Create and move") } },
        )
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(bottom = 24.dp)) {
            Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
                Text("Move to", fontSize = 22.sp)
                Text(subtitle, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            if (recents.isNotEmpty()) {
                Text("Recent", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(Modifier.padding(horizontal = 24.dp).padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    recents.forEach { l ->
                        Surface(onClick = { onPick(l) }, shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.height(40.dp)) {
                            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(TriageIcons.Label, contentDescription = null, Modifier.size(18.dp))
                                Text(l.name, fontSize = 14.sp)
                            }
                        }
                    }
                }
            }
            OutlinedTextField(
                filter,
                { filter = it },
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                placeholder = { Text("Filter labels") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
            )
            val shown = labels?.filter { it.name.contains(filter, ignoreCase = true) }.orEmpty()
            when {
                failed -> Text("Could not load labels. Check the connection.", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                labels == null -> Text("Loading labels…", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                else ->
                    LazyColumn(Modifier.height(280.dp)) {
                        items(shown, key = { it.id }) { l ->
                            Row(Modifier.fillMaxWidth().height(56.dp).clickable { onPick(l) }.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                Icon(TriageIcons.Label, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(l.name, fontSize = 16.sp, maxLines = 1)
                            }
                        }
                    }
            }
            Row(Modifier.fillMaxWidth().height(56.dp).clickable { creating = true }.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Icon(Icons.Default.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text("New label", fontSize = 16.sp, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}
