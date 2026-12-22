package io.github.pean.loft

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "accounts")
data class AccountRow(
    @PrimaryKey val email: String,
    val name: String,
    /** Index of the account's chip and avatar colour. */
    val hue: Int,
    val position: Int,
    /** Accounts with the same group are listed together in the drawer and share a colour. Empty: none. */
    @ColumnInfo(defaultValue = "''") val groupName: String = "",
)

@Entity(tableName = "threads", primaryKeys = ["account", "id"])
data class ThreadRow(
    val account: String,
    val id: String,
    val historyId: String,
    val sender: String,
    val subject: String,
    val snippet: String,
    val dateMs: Long,
    val count: Int,
    val unread: Boolean,
    val starred: Boolean,
    /** Always true for the rows kept on the phone; a list read from Gmail has others too. */
    @ColumnInfo(defaultValue = "1") val inbox: Boolean = true,
    /** Has a draft you haven't sent. */
    @ColumnInfo(defaultValue = "0") val draft: Boolean = false,
)

/** A triage action waiting to go to Gmail, in order. It waits a few seconds first so Undo can cancel it. */
@Entity(tableName = "pending")
data class PendingRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val batch: Long,
    val account: String,
    val threadId: String,
    val kind: String,
    val arg: String,
    val readyAt: Long,
)

data class Known(val id: String, val historyId: String)

@Dao
interface LoftDao {
    @Query("SELECT * FROM accounts ORDER BY position") fun accounts(): Flow<List<AccountRow>>

    @Query("SELECT * FROM accounts ORDER BY position") suspend fun accountList(): List<AccountRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putAccount(account: AccountRow)

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putAccounts(accounts: List<AccountRow>)

    @Query("UPDATE accounts SET name = :name WHERE email = :email")
    suspend fun rename(email: String, name: String)

    @Query("DELETE FROM accounts WHERE email = :email") suspend fun deleteAccount(email: String)

    @Query("DELETE FROM threads WHERE account = :email") suspend fun deleteThreads(email: String)

    @Query("SELECT * FROM threads ORDER BY dateMs DESC") fun threads(): Flow<List<ThreadRow>>

    @Query("SELECT * FROM threads ORDER BY dateMs DESC") suspend fun threadList(): List<ThreadRow>

    @Query("SELECT id, historyId FROM threads WHERE account = :account")
    suspend fun known(account: String): List<Known>

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putThreads(threads: List<ThreadRow>)

    @Query("DELETE FROM threads WHERE account = :account AND id IN (:ids)")
    suspend fun dropThreads(account: String, ids: List<String>)

    @Insert suspend fun enqueue(rows: List<PendingRow>)

    @Query("SELECT * FROM pending WHERE readyAt <= :now ORDER BY id LIMIT 1") suspend fun nextReady(now: Long): PendingRow?

    @Query("DELETE FROM pending WHERE id = :id") suspend fun done(id: Long)

    /** Ends the wait for Undo: everything queued may go to Gmail now. */
    @Query("UPDATE pending SET readyAt = 0") suspend fun hurry()

    @Query("SELECT * FROM pending WHERE batch = :batch") suspend fun inBatch(batch: Long): List<PendingRow>

    @Query("DELETE FROM pending WHERE batch = :batch") suspend fun cancel(batch: Long)

    /** Conversations with actions on their way, which a sync must leave as they are on the phone. */
    @Query("SELECT threadId FROM pending WHERE account = :account") suspend fun busy(account: String): List<String>

    @Query("DELETE FROM pending WHERE account = :account") suspend fun deletePending(account: String)
}

@Database(entities = [AccountRow::class, ThreadRow::class, PendingRow::class], version = 5, exportSchema = false)
abstract class LoftDb : RoomDatabase() {
    abstract fun dao(): LoftDao
}

/** The database on the phone, for the app and for the check for new mail that runs without it. */
fun openDb(context: Context): LoftDb =
    Room.databaseBuilder(context, LoftDb::class.java, "loft.db")
        .addMigrations(Migration1To2, Migration2To3, Migration3To4, Migration4To5)
        .build()

/** Version 2 adds the queue of triage actions. Accounts and the cache stay. */
val Migration1To2 =
    object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS pending (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, batch INTEGER NOT NULL, " +
                    "account TEXT NOT NULL, threadId TEXT NOT NULL, kind TEXT NOT NULL, arg TEXT NOT NULL, readyAt INTEGER NOT NULL)"
            )
        }
    }

/** Version 3 notes whether a conversation is in the inbox. */
val Migration2To3 =
    object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE threads ADD COLUMN inbox INTEGER NOT NULL DEFAULT 1")
        }
    }

/** Version 4 notes which conversations have a draft. Forgetting the history ids makes the next sync read them again. */
val Migration3To4 =
    object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE threads ADD COLUMN draft INTEGER NOT NULL DEFAULT 0")
            db.execSQL("UPDATE threads SET historyId = ''")
        }
    }

/** Version 5 adds the accounts' groups. */
val Migration4To5 =
    object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE accounts ADD COLUMN groupName TEXT NOT NULL DEFAULT ''")
        }
    }
