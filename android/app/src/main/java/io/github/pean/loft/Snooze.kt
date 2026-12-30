package io.github.pean.loft

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.coroutines.CancellationException

/**
 * Snooze. loft has no server, so a snoozed conversation is kept in Gmail itself: it loses INBOX and gets a label of your
 * own that says when it comes back, `loft/snoozed/2027-01-02T08:00` (local time). Every loft client, on every check,
 * brings back what is due, so the phone and the Mac agree without talking to each other. Bringing back is
 * idempotent: a second client that gets there later finds nothing to do. Same as desktop's `snooze.rs`.
 */
const val SNOOZE_PREFIX = "loft/snoozed/"

/** loft's name for the snoozed mailboxes, which have no label of their own in Gmail. */
const val SNOOZED = "SNOOZED"

private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm", Locale.ROOT)

fun isSnoozeLabel(name: String) = name.startsWith(SNOOZE_PREFIX)

fun snoozeLabelName(until: LocalDateTime) = SNOOZE_PREFIX + until.format(STAMP)

/** The moment a snooze label says, or null for any other label. */
fun snoozeUntil(name: String): LocalDateTime? =
    if (!isSnoozeLabel(name)) null
    else try {
        LocalDateTime.parse(name.removePrefix(SNOOZE_PREFIX), STAMP)
    } catch (_: DateTimeParseException) {
        null
    }

/** What holds a conversation back: the label it has, and when it comes back. */
data class SnoozeInfo(val label: String, val until: LocalDateTime)

enum class When { LATER, TOMORROW, WEEKEND, WEEK, DATE }

/** A time to choose from; [at] is null for "Pick a date…", which asks. */
data class SnoozeChoice(val id: When, val name: String, val at: LocalDateTime?)

private const val MORNING = 8
private const val LATER_HOURS = 3L

private fun morning(now: LocalDateTime, daysAhead: Long) = now.toLocalDate().plusDays(daysAhead).atTime(MORNING, 0)

/** [day] at 08:00. */
fun morningOf(day: LocalDate): LocalDateTime = day.atTime(MORNING, 0)

/**
 * What can be chosen now, like desktop's `choices`. This weekend is left out from Friday, when Tomorrow is Saturday
 * already, and Next week on Sunday, when Tomorrow is Monday.
 */
fun snoozeChoices(now: LocalDateTime): List<SnoozeChoice> {
    val dow = now.dayOfWeek.value % 7 // 0 = Sunday
    val out = mutableListOf(
        SnoozeChoice(When.LATER, "Later today", now.plusHours(LATER_HOURS).truncatedTo(ChronoUnit.MINUTES)),
        SnoozeChoice(When.TOMORROW, "Tomorrow", morning(now, 1)),
    )
    if (dow in 1..4) out += SnoozeChoice(When.WEEKEND, "This weekend", morning(now, (6 - dow).toLong()))
    if (dow != 0) out += SnoozeChoice(When.WEEK, "Next week", morning(now, ((8 - dow) % 7).takeIf { it != 0 }?.toLong() ?: 7L))
    out += SnoozeChoice(When.DATE, "Pick a date…", null)
    return out
}

/** "Tomorrow 08:00", "Thu 14:30", "Thu 14 Jan 08:00": when it comes back, for rows and notes. */
fun snoozeText(until: LocalDateTime, now: LocalDateTime = LocalDateTime.now(), locale: Locale = Locale.getDefault()): String {
    val time = until.format(DateTimeFormatter.ofPattern("HH:mm", locale))
    val days = ChronoUnit.DAYS.between(now.toLocalDate(), until.toLocalDate())
    return when {
        days <= 0 -> "Today $time"
        days == 1L -> "Tomorrow $time"
        days < 7 -> until.format(DateTimeFormatter.ofPattern("EEE", locale)) + " $time"
        until.year == now.year -> until.format(DateTimeFormatter.ofPattern("EEE d MMM", locale)) + " $time"
        else -> until.format(DateTimeFormatter.ofPattern("EEE d MMM yyyy", locale)) + " $time"
    }
}

/** The day a date picker answers with (midnight UTC, in milliseconds). */
fun pickedDay(utcMillis: Long): LocalDate = Instant.ofEpochMilli(utcMillis).atZone(ZoneOffset.UTC).toLocalDate()

/** Makes the snooze labels and brings snoozed mail back. */
class Snoozes(private val gmail: GmailClient, private val tokens: Tokens) {
    /** The account's label for [until], made when it isn't there yet. */
    suspend fun label(account: String, until: LocalDateTime): Label {
        val token = tokens.get(account)
        val name = snoozeLabelName(until)
        return gmail.allLabels(token).firstOrNull { it.name == name } ?: gmail.createLabel(token, name)
    }

    /**
     * Brings back the account's conversations whose time has come: they get the inbox and unread again and lose the
     * label. Gives what came back, for a notification. A label with nothing left on it is deleted. Not when it is in
     * the inbox already (you moved it yourself); then it only loses the label.
     */
    suspend fun wake(account: String, token: String, now: LocalDateTime = LocalDateTime.now()): List<ThreadRow> {
        val due = gmail.allLabels(token).mapNotNull { l -> snoozeUntil(l.name)?.takeIf { it <= now }?.let { l } }
        val back = mutableListOf<ThreadRow>()
        for (label in due) {
            // Gmail leaves what is in the trash or spam out of the list by itself.
            val stubs = gmail.stubsWith(token, label.id)
            for (row in gmail.threads(token, account, stubs.map { it.id })) {
                if (row.inbox) {
                    gmail.relabel(token, row.id, LabelChange(remove = listOf(label.id)))
                } else {
                    gmail.relabel(token, row.id, LabelChange(add = listOf("INBOX", "UNREAD"), remove = listOf(label.id)))
                    back += row.copy(inbox = true, unread = true)
                }
            }
            // A full page may have more behind it: the label stays for the next check.
            if (stubs.size < PAGE) {
                try {
                    gmail.deleteLabel(token, label.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: GmailException) {
                    if (e.code != 404) throw e
                }
            }
        }
        return back
    }

    private companion object {
        const val PAGE = 50
    }
}
