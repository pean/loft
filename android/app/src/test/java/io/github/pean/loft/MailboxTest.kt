package io.github.pean.loft

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun foldersAreArchiveTrashAndLabels() {
        assertEquals(listOf("Archive", "Trash"), mailboxesOf("me@x.se").filter { it.isFolder }.map { it.name })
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
}
