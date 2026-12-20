package io.github.pean.loft

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ActionsTest {
    private val row = ThreadRow("me@x.se", "t1", "1", "Anna", "Plans", "snip", 1000, 2, unread = true, starred = false)

    @Test
    fun inversesComeBack() {
        Kind.entries.forEach { assertEquals(it, it.inverse().inverse()) }
    }

    @Test
    fun labelChanges() {
        assertEquals(LabelChange(remove = listOf("INBOX")), Kind.ARCHIVE.change(""))
        assertEquals(LabelChange(add = listOf("Label_7"), remove = listOf("INBOX")), Kind.MOVE.change("Label_7"))
        assertEquals(LabelChange(add = listOf("INBOX"), remove = listOf("Label_7")), Kind.UNMOVE.change("Label_7"))
        assertEquals(LabelChange(add = listOf("STARRED")), Kind.STAR.change(""))
    }

    @Test
    fun inboxRowAfterAnAction() {
        assertNull(Kind.ARCHIVE.applyTo(row))
        assertNull(Kind.TRASH.applyTo(row))
        assertNull(Kind.MOVE.applyTo(row))
        assertEquals(true, Kind.STAR.applyTo(row)!!.starred)
        assertEquals(false, Kind.READ.applyTo(row)!!.unread)
        assertEquals(row, Kind.UNARCHIVE.applyTo(row))
    }

    @Test
    fun snackbarText() {
        assertEquals("Archived “Plans”", doneText("Archived", listOf(row)))
        assertEquals("Deleted 2 conversations", doneText("Deleted", listOf(row, row)))
    }

    @Test
    fun foldersGoBackToTheInbox() {
        assertEquals(Kind.UNARCHIVE, Folder.Archive.toInbox)
        assertEquals(Kind.UNTRASH, Folder.Trash.toInbox)
        assertEquals(Kind.UNMOVE, Folder.of(Label("Label_1", "Receipts")).toInbox)
    }
}
