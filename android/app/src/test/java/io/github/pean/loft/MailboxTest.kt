package io.github.pean.loft

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MailboxTest {
    private fun row(id: String, date: Long, inbox: Boolean = false, starred: Boolean = false) =
        ThreadRow("me@x.se", id, "1", "Anna", "Plans", "snip", date, 1, unread = false, starred = starred, inbox = inbox)

    private fun place(label: String) = Place(Mailbox("me@x.se", label, label))

    @Test
    fun onlyInboxesAreKept() {
        assertFalse(Place(AllInboxes).isLive)
        assertFalse(place(INBOX).isLive)
        assertTrue(Place(AllStarred).isLive)
        assertTrue(Place(AllInboxes, Search("from:anna", null)).isLive)
    }

    @Test
    fun aGroupsMailboxesHoldItsAccountsOnly() {
        val accounts = listOf(AccountRow("a@x.se", "A", 0, 0, "Work"), AccountRow("b@x.se", "B", 0, 1, "Work"), AccountRow("c@x.se", "C", 1, 2))
        val rows = listOf("a@x.se", "b@x.se", "c@x.se").map { row("1", 1).copy(account = it) }
        assertEquals(listOf("a@x.se", "b@x.se"), rows.inGroup(groupStarred("Work"), accounts).map { it.account })
        assertEquals(rows, rows.inGroup(AllStarred, accounts))
        assertFalse(Place(groupInbox("Work")).isLive)
        assertTrue(Place(groupStarred("Work")).isLive)
        assertEquals(listOf(rows[1]), afterSteps(Place(groupStarred("Work")), rows.take(2), listOf(Step(rows[0], Kind.UNSTAR)), ""))
    }

    @Test
    fun foldersAreArchiveTrashAndLabels() {
        assertEquals(listOf("Snoozed", "Archive", "Trash"), mailboxesOf("me@x.se").filter { it.isFolder }.map { it.name })
        assertTrue(place("Label_7").isFolder)
        assertFalse(Place(Mailbox("me@x.se", TRASH, "Trash"), Search("x", null)).isFolder)
    }

    @Test
    fun movingToTheInboxLeavesTheFolder() {
        listOf(ARCHIVE, TRASH, "Label_7").forEach {
            val at = place(it)
            val (kind, arg) = at.toInbox()
            assertTrue(it, at.loses(kind, arg))
            assertTrue(it, kind.after(row("a", 1)).inbox)
        }
    }

    @Test
    fun starredLosesTheUnstarredButNotTheArchived() {
        val rows = listOf(row("a", 2, inbox = true, starred = true), row("b", 1, starred = true))
        val at = Place(AllStarred)
        assertEquals(rows.map { it.copy(inbox = false) }, afterSteps(at, rows, listOf(Step(rows[0], Kind.ARCHIVE)), ""))
        assertEquals(listOf(rows[1]), afterSteps(at, rows, listOf(Step(rows[0], Kind.UNSTAR)), ""))
    }

    @Test
    fun searchResultsStayUntilDeleted() {
        val at = Place(AllInboxes, Search("x", null))
        assertEquals(listOf(Kind.TRASH, Kind.DISCARD), Kind.entries.filter { at.loses(it) })
    }

    @Test
    fun undoPutsRowsBackByDate() {
        val before = listOf(row("a", 3), row("b", 2, starred = true), row("c", 1))
        val now = listOf(before[0], before[2])
        assertEquals(before, restored(now, before, setOf("me@x.se/b")))
    }

    @Test
    fun operatorsGoInAtTheCursor() {
        assertEquals("from:" to 5, insertOperator("", 0, "from:"))
        assertEquals("invoice is:unread " to 18, insertOperator("invoice", 7, "is:unread"))
        assertEquals("invoice from: 2026" to 13, insertOperator("invoice 2026", 7, "from:"))
    }

    @Test
    fun movingToALabelLeavesTheFolderItWasIn() {
        assertEquals(Kind.MOVE to "Label_9", Place(AllInboxes).moveTo("Label_9"))
        // Mail in Archive has no label to leave, and still counts as archived.
        assertEquals(Kind.MOVE to "Label_9", place(ARCHIVE).moveTo("Label_9"))
        assertEquals(Kind.LABEL, Kind.MOVE.forRow(row("a", 1)))
        assertFalse(place(ARCHIVE).loses(Kind.LABEL, "Label_9"))
        listOf(TRASH, "Label_7").forEach {
            val (kind, arg) = place(it).moveTo("Label_9")!!
            assertEquals(LabelChange(add = listOf("Label_9"), remove = listOf(it)), kind.change(arg))
            assertTrue(it, place(it).loses(kind, arg))
        }
        assertNull(place("Label_7").moveTo("Label_7"))
        // A search from a label is about all mail, so it moves out of the inbox.
        assertEquals(Kind.MOVE to "Label_9", Place(Mailbox("me@x.se", "Label_7", "Work"), Search("x", null)).moveTo("Label_9"))
    }

    @Test
    fun swipes() {
        fun swipes(at: Place) = listOf(0.1f, 0.2f, 0.35f, 0.5f, -0.1f, -0.2f, -0.35f, -0.5f).map { swipeFor(it, at.shortRight, at.shortLeft) }
        assertEquals(listOf(null, Swipe.ARCHIVE, Swipe.MOVE, Swipe.SNOOZE, null, Swipe.DELETE, Swipe.STAR, Swipe.STAR), swipes(Place(AllInboxes)))
        listOf(ARCHIVE, "Label_7", SNOOZED).forEach {
            assertEquals(it, listOf(null, Swipe.INBOX, Swipe.MOVE, Swipe.SNOOZE, null, Swipe.DELETE, Swipe.STAR, Swipe.STAR), swipes(place(it)))
        }
        assertEquals(listOf(null, Swipe.INBOX, Swipe.MOVE, Swipe.SNOOZE, null, null, Swipe.STAR, Swipe.STAR), swipes(place(TRASH)))
    }

    @Test
    fun aSwipeStartsSidewaysAndAScrollDoesNot() {
        assertTrue(startsSwipe(16f, 0f, 16f))
        assertTrue(startsSwipe(-20f, 10f, 16f))
        // not far enough yet, or too much up or down
        assertFalse(startsSwipe(12f, 0f, 16f))
        assertFalse(startsSwipe(20f, 12f, 16f))
        assertFalse(startsSwipe(-20f, -40f, 16f))
    }

    @Test
    fun snoozedIsReadFromGmailAndLetsGoOfWhatWakesOrMoves() {
        assertTrue(Place(AllSnoozed).isLive)
        assertTrue(Place(groupSnoozed("Work")).isLive)
        val at = place(SNOOZED)
        // brought back to the inbox, moved to a label, swapped for another snooze, deleted
        assertTrue(at.loses(Kind.UNMOVE, "Label_9"))
        assertTrue(at.loses(Kind.RELABEL, "Label_10 Label_9"))
        assertTrue(at.loses(Kind.LABEL.inverse(), "Label_9"))
        assertTrue(at.loses(Kind.DISCARD))
        // starring and reading leave it where it is
        assertFalse(at.loses(Kind.STAR))
        assertFalse(at.loses(Kind.READ))
    }

    @Test
    fun snoozingPutsTheConversationUnderTheLabelAndOutOfTheInbox() {
        assertEquals(LabelChange(add = listOf("Label_9"), remove = listOf("INBOX")), Kind.MOVE.change("Label_9"))
        assertEquals(LabelChange(add = listOf("INBOX"), remove = listOf("Label_9")), Kind.MOVE.inverse().change("Label_9"))
        assertEquals(LabelChange(add = listOf("Label_10"), remove = listOf("Label_9")), Kind.RELABEL.change("Label_10 Label_9"))
    }

    @Test
    fun deletingLeavesArchiveAndLabelsButStarringDoesNot() {
        listOf(ARCHIVE, "Label_7").forEach {
            assertTrue(it, place(it).loses(Kind.TRASH.forRow(row("a", 1))!!))
            assertFalse(it, place(it).loses(Kind.STAR))
            assertFalse(it, place(it).loses(Kind.UNREAD))
        }
    }
}
