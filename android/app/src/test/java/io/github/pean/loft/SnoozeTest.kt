package io.github.pean.loft

import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SnoozeTest {
    // 2027-01-01 is a Friday
    private fun day(d: Int, h: Int = 10, min: Int = 30) = LocalDateTime.of(2027, 1, d, h, min)

    private fun ids(now: LocalDateTime) = snoozeChoices(now).map { it.id }

    private fun at(now: LocalDateTime, id: When) = snoozeChoices(now).first { it.id == id }.at?.let { snoozeLabelName(it) }

    @Test
    fun aLabelNameHoldsTheTime() {
        val name = snoozeLabelName(day(2, 8, 0))
        assertEquals("loft/snoozed/2027-01-02T08:00", name)
        assertTrue(isSnoozeLabel(name))
        assertEquals(day(2, 8, 0), snoozeUntil(name))
    }

    @Test
    fun otherLabelsAreNotSnoozeLabels() {
        assertNull(snoozeUntil("Receipts"))
        assertNull(snoozeUntil("loft/snoozed/soon"))
        assertNull(snoozeUntil("loft/snoozed/2027-13-02T08:00"))
    }

    @Test
    fun onAWednesdayThereAreAllTheChoices() {
        val now = day(6)
        assertEquals(listOf(When.LATER, When.TOMORROW, When.WEEKEND, When.WEEK, When.DATE), ids(now))
        assertEquals("loft/snoozed/2027-01-06T13:30", at(now, When.LATER))
        assertEquals("loft/snoozed/2027-01-07T08:00", at(now, When.TOMORROW))
        assertEquals("loft/snoozed/2027-01-09T08:00", at(now, When.WEEKEND))
        assertEquals("loft/snoozed/2027-01-11T08:00", at(now, When.WEEK))
        assertNull(at(now, When.DATE))
    }

    @Test
    fun laterTodayIsAlwaysThreeHours() {
        assertEquals("loft/snoozed/2027-01-07T02:00", at(day(6, 23, 0), When.LATER))
        assertEquals("loft/snoozed/2027-01-06T08:15", at(day(6, 5, 15), When.LATER))
    }

    @Test
    fun theChoicesAreTheSameEveryDay() {
        (1..7).forEach { assertEquals(listOf(When.LATER, When.TOMORROW, When.WEEKEND, When.WEEK, When.DATE), ids(day(it))) }
        assertEquals("loft/snoozed/2027-01-02T08:00", at(day(1), When.WEEKEND)) // Friday: Saturday
        assertEquals("loft/snoozed/2027-01-03T08:00", at(day(2), When.WEEKEND)) // Saturday: Sunday
        assertEquals("loft/snoozed/2027-01-09T08:00", at(day(3), When.WEEKEND)) // Sunday: the next Saturday
        assertEquals(listOf("This weekend", "This weekend", "Next weekend"), (1..3).map { d -> snoozeChoices(day(d)).first { it.id == When.WEEKEND }.name })
        (1..3).forEach { assertEquals("loft/snoozed/2027-01-04T08:00", at(day(it), When.WEEK)) }
    }

    @Test
    fun onAMondayNextWeekIsTheMondayAfter() {
        assertEquals("loft/snoozed/2027-01-11T08:00", at(day(4), When.WEEK))
        assertEquals("loft/snoozed/2027-01-09T08:00", at(day(4), When.WEEKEND))
    }

    @Test
    fun aPickedDayComesBackAtEight() {
        assertEquals(day(14, 8, 0), morningOf(LocalDate.of(2027, 1, 14)))
        // the date picker answers with midnight UTC
        assertEquals(LocalDate.of(2027, 1, 14), pickedDay(1_799_884_800_000L))
    }

    @Test
    fun sayingWhenItComesBack() {
        val now = day(6)
        val en = Locale.ENGLISH
        assertEquals("Today 13:30", snoozeText(day(6, 13, 30), now, en))
        assertEquals("Tomorrow 08:00", snoozeText(day(7, 8, 0), now, en))
        assertEquals("Sat 08:00", snoozeText(day(9, 8, 0), now, en))
        assertEquals("Thu 14 Jan 08:00", snoozeText(day(14, 8, 0), now, en))
        assertEquals("Tue 11 Jan 2028 08:00", snoozeText(LocalDateTime.of(2028, 1, 11, 8, 0), now, en))
    }
}
