package io.github.pean.loft

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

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

private const val ACTION = "io.github.pean.loft.NOTIFICATION_ACTION"
private const val ACCOUNT = "account"
private const val THREAD = "thread"
private const val DO = "do"

private fun notificationId(account: String, thread: String) = "$account/$thread".hashCode()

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
            val snoozes = Snoozes(gmail, tokens)
            // Archives and deletes from a notification that had no network wait here.
            Outbox(dao, gmail, tokens) {}.drain()
            val started = System.currentTimeMillis()
            val accounts = dao.accountList()
            for (a in accounts) {
                try {
                    val token = tokens.get(a.email)
                    // What is snoozed and due comes back, and you hear of it: it is mail again.
                    notifyNew(app, a, snoozes.wake(a.email, token), nameAccount = accounts.size > 1, back = true)
                    val stubs = gmail.inbox(token)
                    // What the app has read counts as seen: you were there.
                    val seen = prefs.strings(seenKey(a.email)) + dao.known(a.email).map { seenId(it.id, it.historyId) }
                    val checked = prefs.string(checkedKey(a.email))?.toLongOrNull()
                    val changed = changedStubs(stubs, seen)
                    // The first check only learns what is there.
                    if (checked != null && changed.isNotEmpty()) {
                        val rows = gmail.threads(token, a.email, changed.map { it.id })
                        notifyNew(app, a, freshMail(rows, checked), nameAccount = accounts.size > 1)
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

/**
 * Tells you of [fresh] mail; with [back], of snoozed mail whose time has come. [nameAccount]: say which account the
 * mail came to, beside loft's name at the top.
 */
private fun notifyNew(context: Context, account: AccountRow, fresh: List<ThreadRow>, nameAccount: Boolean, back: Boolean = false) {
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
    fun private(title: String, text: String?, row: ThreadRow? = null) =
        builder()
            .setContentTitle(title)
            .setContentText(text)
            .setSubText(account.name.takeIf { nameAccount })
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(builder().setContentTitle(if (back) "Snoozed mail" else "New mail").build())
            .apply {
                if (row != null) {
                    addAction(0, "Archive", button(context, row, Kind.ARCHIVE))
                    addAction(0, "Delete", button(context, row, Kind.TRASH))
                }
            }
            .build()
    if (fresh.size > MAX_SEPARATE) {
        manager.notify(account.email.hashCode() + if (back) 1 else 0, private("${fresh.size} ${if (back) "back from snooze" else "new mails"}", null))
    } else {
        fresh.forEach { manager.notify(notificationId(it.account, it.id), private(if (back) "Snoozed: ${it.sender}" else it.sender, it.subject, it)) }
    }
}

private fun button(context: Context, row: ThreadRow, kind: Kind): PendingIntent {
    val intent =
        Intent(context, NotificationActionReceiver::class.java)
            .setAction(ACTION)
            .putExtra(ACCOUNT, row.account)
            .putExtra(THREAD, row.id)
            .putExtra(DO, kind.name)
    return PendingIntent.getBroadcast(context, "${row.account}/${row.id}/${kind.name}".hashCode(), intent, PendingIntent.FLAG_IMMUTABLE)
}

/**
 * Archive and Delete in a notification. The action is queued like any other and sent at once; with no network it stays
 * queued and goes with the next check or when the app opens.
 */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val account = intent.getStringExtra(ACCOUNT) ?: return
        val thread = intent.getStringExtra(THREAD) ?: return
        val kind = intent.getStringExtra(DO)?.let { runCatching { Kind.valueOf(it) }.getOrNull() } ?: return
        if (kind != Kind.ARCHIVE && kind != Kind.TRASH) return
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            val db = openDb(app)
            try {
                val dao = db.dao()
                val outbox = Outbox(dao, GmailClient(), Tokens(app as android.app.Application)) {}
                dao.enqueue(listOf(PendingRow(0, outbox.nextBatch(), account, thread, kind.name, "", 0)))
                outbox.drain()
                app.getSystemService(NotificationManager::class.java).cancel(notificationId(account, thread))
            } finally {
                db.close()
                pending.finish()
            }
        }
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
