package io.github.pean.loft

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlyoverTest {
    private fun row(id: String) = ThreadRow("me@x.se", id, "1", "Anna", "Plans $id", "snip", 1000, 1, unread = true, starred = false)

    private val run = FlyoverRun(listOf(row("a"), row("b"), row("c")))

    @Test
    fun startsAtTheTop() {
        assertEquals("a", run.current?.id)
        assertEquals("1 of 3", run.place)
        assertFalse(run.finished)
    }

    @Test
    fun movesOnAfterEachOutcome() {
        val next = run.after(Outcome.ARCHIVED).after(Outcome.SKIPPED)
        assertEquals("c", next.current?.id)
        assertEquals("3 of 3", next.place)
    }

    @Test
    fun aLateAnswerAboutAnEarlierConversationDoesNotSkipThisOne() {
        val next = run.after(Outcome.ARCHIVED)
        // "a" was moved a moment ago, but the Flyover is on "b" now.
        assertEquals(next, next.after(Outcome.MOVED, key = "me@x.se/a"))
        assertEquals("c", next.after(Outcome.MOVED, key = "me@x.se/b").current?.id)
    }

    @Test
    fun snoozingGoesOnAndIsInTheSummary() {
        val done = run.after(Outcome.SNOOZED).after(Outcome.ARCHIVED).after(Outcome.SKIPPED)
        assertEquals("Archived 1, snoozed 1, skipped 1", done.summary())
        // a snoozed conversation is out of the inbox, so Previous doesn't go back to it
        assertNull(run.after(Outcome.SNOOZED).previousAt)
    }

    @Test
    fun finishesAfterTheLast() {
        val done = run.after(Outcome.ARCHIVED).after(Outcome.DELETED).after(Outcome.SKIPPED)
        assertTrue(done.finished)
        assertNull(done.current)
        assertEquals("3 of 3", done.place)
        // Nothing more to do once it is over.
        assertEquals(done, done.after(Outcome.ARCHIVED))
    }

    @Test
    fun summaryCountsWhatWasDone() {
        val done = FlyoverRun(listOf(row("a"), row("b"), row("c"), row("d"), row("e")))
            .after(Outcome.ARCHIVED).after(Outcome.ARCHIVED).after(Outcome.DELETED).after(Outcome.SKIPPED).after(Outcome.OTHER)
        assertEquals("Archived 2, deleted 1, skipped 1", done.summary())
        assertEquals("Nothing to go through", FlyoverRun(emptyList()).summary())
        assertTrue(FlyoverRun(emptyList()).finished)
    }

    @Test
    fun undoGoesBackToTheConversation() {
        val after = run.after(Outcome.ARCHIVED).after(Outcome.DELETED)
        val back = after.undone(setOf("me@x.se/b"))
        assertEquals("b", back.current?.id)
        assertEquals(0, back.count(Outcome.DELETED))
        assertEquals(1, back.count(Outcome.ARCHIVED))
    }

    @Test
    fun previousGoesBackToTheLastOneStillInTheInbox() {
        val after = run.after(Outcome.SKIPPED).after(Outcome.ARCHIVED)
        // b was archived, so it is not where "previous" goes: a, which was skipped, is.
        val back = after.previous()
        assertEquals("a", back.current?.id)
        assertEquals(0, back.count(Outcome.SKIPPED))
        assertEquals(1, back.count(Outcome.ARCHIVED))
    }

    @Test
    fun previousHasNowhereToGoWhenEverythingBeforeIsGone() {
        assertNull(run.previousAt)
        assertEquals(run, run.previous())
        val after = run.after(Outcome.ARCHIVED).after(Outcome.DELETED)
        assertNull(after.previousAt)
        assertEquals(after, after.previous())
    }

    @Test
    fun undoOfSomethingElseChangesNothing() {
        val after = run.after(Outcome.ARCHIVED)
        assertEquals(after, after.undone(setOf("me@x.se/c")))
    }
}
