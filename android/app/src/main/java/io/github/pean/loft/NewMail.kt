package io.github.pean.loft

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

private const val CHANNEL = "mail"
private const val WORK = "new-mail"

/** More than this many new conversations from one account become one notification. */
private const val MAX_SEPARATE = 3

/** A mail's date may differ a little from the phone's clock. */
private const val SLACK_MS = 2 * 60 * 1000L

/** What the check for new mail remembers of an account: the conversations it saw, as "id:historyId", and when it looked. */
private fun seenKey(email: String) = "seen:$email"

private fun checkedKey(email: String) = "checked:$email"

private fun seenId(id: String, historyId: String) = "$id:$historyId"

private fun ThreadStub.key() = seenId(id, historyId)

/** The inbox conversations that have changed since they were last seen, here or in the app. */
fun changedStubs(stubs: List<ThreadStub>, seen: Set<String>): List<ThreadStub> = stubs.filter { it.key() !in seen }

/**
 * The conversations to tell you about: unread and in the inbox, with a message that came after the last check. One you
 * read elsewhere, or archived and brought back, doesn't count.
 */
fun freshMail(rows: List<ThreadRow>, checkedMs: Long): List<ThreadRow> =
    rows.filter { it.inbox && it.unread && !it.draft && it.dateMs >= checkedMs - SLACK_MS }

/**
 * Looks in each inbox about every 15 minutes, which is the shortest Android allows, and says what is new. loft has no
 * server to push to it, so this is the only way mail reaches you while the app is closed. It never changes the cache:
 * the app reads the mail itself when it opens.
 */
class NewMailWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        val db = openDb(app)
        try {
            val dao = db.dao()
            val prefs = Prefs(app.getSharedPreferences("loft", Context.MODE_PRIVATE))
            val gmail = GmailClient()
            val tokens = Tokens(app as android.app.Application)
            val started = System.currentTimeMillis()
            for (a in dao.accountList()) {
                try {
                    val token = tokens.get(a.email)
                    val stubs = gmail.inbox(token)
                    // What the app has read counts as seen: you were there.
                    val seen = prefs.strings(seenKey(a.email)) + dao.known(a.email).map { seenId(it.id, it.historyId) }
                    val checked = prefs.string(checkedKey(a.email))?.toLongOrNull()
                    val changed = changedStubs(stubs, seen)
                    // The first check only learns what is there.
                    if (checked != null && changed.isNotEmpty()) {
                        val rows = gmail.threads(token, a.email, changed.map { it.id })
                        notifyNew(app, a, freshMail(rows, checked))
                    }
                    prefs.putStrings(seenKey(a.email), stubs.map { it.key() }.toSet())
                    prefs.putString(checkedKey(a.email), started.toString())
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Offline, or the account needs signing in again: the next check tries again.
                }
            }
        } finally {
            db.close()
        }
        return Result.success()
    }
}

private fun notifyNew(context: Context, account: AccountRow, fresh: List<ThreadRow>) {
    if (fresh.isEmpty()) return
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
    val manager = context.getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(NotificationChannel(CHANNEL, "New mail", NotificationManager.IMPORTANCE_DEFAULT))
    val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    fun builder() =
        NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_EMAIL)
            .setGroup(account.email)
    // On the lock screen only that there is mail, not whose or what.
    fun private(title: String, text: String?) =
        builder()
            .setContentTitle(title)
            .setContentText(text)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(builder().setContentTitle("New mail").build())
            .build()
    if (fresh.size > MAX_SEPARATE) {
        manager.notify(account.email.hashCode(), private("${fresh.size} new mails", account.name))
    } else {
        fresh.forEach { manager.notify("${it.account}/${it.id}".hashCode(), private(it.sender, it.subject)) }
    }
}

/** Starts the checks, once; they go on after the app is closed and the phone is restarted. */
fun scheduleMailChecks(context: Context) {
    val request =
        PeriodicWorkRequestBuilder<NewMailWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
    WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
}
