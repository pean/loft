package io.github.pean.loft

import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The name part of a From header: `"Anna Lind" <anna@x.se>` gives Anna Lind, a bare address stays. */
fun senderName(from: String, selfEmail: String): String {
    val lt = from.indexOf('<')
    val address = if (lt >= 0) from.substring(lt + 1).substringBefore('>').trim() else from.trim()
    if (address.equals(selfEmail, ignoreCase = true)) return "me"
    val name = if (lt >= 0) from.substring(0, lt).trim().trim('"').trim() else ""
    return name.ifEmpty { address }
}

/** Short name for the inbox chip, from the address: work.example gives "work", gmail.com users get their local part. */
fun suggestedName(email: String): String {
    val local = email.substringBefore('@')
    val domain = email.substringAfter('@', "").lowercase()
    val common = setOf("gmail.com", "googlemail.com")
    return if (domain.isEmpty() || domain in common) local else domain.substringBefore('.')
}

/** The list's date: the time today, then Yesterday, the weekday for a week, then day and month. */
fun listDate(ms: Long, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
    val day = Instant.ofEpochMilli(ms).atZone(zone)
    val today = now.atZone(zone).toLocalDate()
    val days = java.time.temporal.ChronoUnit.DAYS.between(day.toLocalDate(), today)
    return when {
        days <= 0 -> day.format(DateTimeFormatter.ofPattern("HH:mm", locale))
        days == 1L -> if (locale.language == "sv") "Igår" else "Yesterday"
        days < 7 -> day.format(DateTimeFormatter.ofPattern("EEE", locale))
        day.toLocalDate().year == today.year -> day.format(DateTimeFormatter.ofPattern("d MMM", locale))
        else -> day.format(DateTimeFormatter.ofPattern("d MMM yyyy", locale))
    }
}

/** An open message's date: "Today, 11:46" or "16 Dec, 09:12". */
fun messageDate(ms: Long, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
    val at = Instant.ofEpochMilli(ms).atZone(zone)
    val today = now.atZone(zone).toLocalDate()
    val time = at.format(DateTimeFormatter.ofPattern("HH:mm", locale))
    val day = when {
        at.toLocalDate() == today -> if (locale.language == "sv") "Idag" else "Today"
        at.year == today.year -> at.format(DateTimeFormatter.ofPattern("d MMM", locale))
        else -> at.format(DateTimeFormatter.ofPattern("d MMM yyyy", locale))
    }
    return "$day, $time"
}

/** 184320 gives "180 KB". */
fun fileSize(n: Long): String =
    when {
        n < 1024 -> "$n B"
        n < 1024 * 1024 -> "${Math.round(n / 1024.0)} KB"
        else -> String.format(Locale.ROOT, "%.1f MB", n / 1024.0 / 1024.0)
    }

/** The conversation in Gmail on the web, signed in as [account]. Same address as desktop's. */
fun gmailUrl(account: String, thread: String): String =
    "https://mail.google.com/mail/?authuser=${URLEncoder.encode(account, "UTF-8")}#all/$thread"
