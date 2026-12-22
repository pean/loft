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
    fun rowAfterAnAction() {
        listOf(Kind.ARCHIVE, Kind.TRASH, Kind.MOVE).forEach { assertEquals(false, it.after(row).inbox) }
        assertEquals(true, Kind.STAR.after(row).starred)
        assertEquals(false, Kind.READ.after(row).unread)
        assertEquals(row, Kind.UNARCHIVE.after(row))
    }

    @Test
    fun outsideTheInboxUndoDoesNotPutItThere() {
        val filed = row.copy(inbox = false)
        assertNull(Kind.ARCHIVE.forRow(filed))
        assertEquals(LabelChange(remove = listOf("Label_7")), Kind.MOVE.forRow(filed)!!.inverse().change("Label_7"))
        assertEquals(LabelChange(), Kind.TRASH.forRow(filed)!!.inverse().change(""))
        assertEquals(Kind.TRASH, Kind.TRASH.forRow(row))
        // Taken out of a label while it was in the inbox all along: undo only puts the label back.
        assertEquals(LabelChange(add = listOf("Label_7")), Kind.UNMOVE.forRow(row)!!.inverse().change("Label_7"))
    }

    @Test
    fun snackbarText() {
        assertEquals("Archived “Plans”", doneText("Archived", listOf(row)))
        assertEquals("Deleted 2 conversations", doneText("Deleted", listOf(row, row)))
    }

    @Test
    fun relabelSwapsTheLabelsAndUndoSwapsThemBack() {
        val filed = row.copy(inbox = false)
        val kind = Kind.RELABEL.forRow(filed)!!
        assertEquals(LabelChange(add = listOf("Label_7"), remove = listOf("TRASH")), kind.change("Label_7 TRASH"))
        assertEquals(LabelChange(add = listOf("TRASH"), remove = listOf("Label_7")), kind.inverse().change("Label_7 TRASH"))
        assertEquals(filed, kind.after(filed))
    }
}
