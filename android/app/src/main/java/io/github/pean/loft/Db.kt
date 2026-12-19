package io.github.pean.loft

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "accounts")
data class AccountRow(
    @PrimaryKey val email: String,
    val name: String,
    /** Index of the account's chip and avatar colour. */
    val hue: Int,
    val position: Int,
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
)

data class Known(val id: String, val historyId: String)

@Dao
interface LoftDao {
    @Query("SELECT * FROM accounts ORDER BY position") fun accounts(): Flow<List<AccountRow>>

    @Query("SELECT * FROM accounts ORDER BY position") suspend fun accountList(): List<AccountRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putAccount(account: AccountRow)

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
}

@Database(entities = [AccountRow::class, ThreadRow::class], version = 1, exportSchema = false)
abstract class LoftDb : RoomDatabase() {
    abstract fun dao(): LoftDao
}
