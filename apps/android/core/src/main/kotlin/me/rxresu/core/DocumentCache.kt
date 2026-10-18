package me.rxresu.core

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

@Entity(tableName = "documents")
data class Document(
    @PrimaryKey val key: String,
    val id: String,
    val type: String,
    val name: String,
    val tags: List<String>,
    val isLocked: Boolean,
    val isPublic: Boolean,
    val slug: String?,
    val trashedAt: Long?,
    val createdAt: Long,
    val updatedAt: Long,
    val applicationId: String?,
    val company: String?,
    val role: String?,
    val template: String?,
)

@Entity(tableName = "snapshots")
data class DocumentSnapshot(@PrimaryKey val id: Int = 1, val refreshedAt: Long)

class DocumentConverters {
    @TypeConverter fun readTags(value: String): List<String> = Json.decodeFromString(value)

    @TypeConverter fun writeTags(value: List<String>): String = Json.encodeToString(value)
}

@Dao
interface DocumentsDao {
    @Query("SELECT * FROM documents ORDER BY updatedAt DESC") suspend fun all(): List<Document>

    @Query("SELECT * FROM snapshots WHERE id = 1") suspend fun snapshot(): DocumentSnapshot?

    @Query("DELETE FROM documents") suspend fun clear()

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insert(documents: List<Document>)

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun stamp(snapshot: DocumentSnapshot)
}

/**
 * Each opened document's on-device copy: unsaved edits until the server confirms them, then the
 * confirmed copy, so it opens offline. `key` is `kind:id`; sign-out deletes the database.
 */
@Entity(tableName = "drafts")
data class DraftRow(
    @PrimaryKey val key: String,
    val kind: String,
    val id: String,
    val baseline: String,
    val document: String,
    val sessionId: String,
    val copyId: String?,
    val storedAt: Long,
)

@Dao
interface DraftsDao {
    @Query("SELECT * FROM drafts WHERE `key` = :key") suspend fun get(key: String): DraftRow?

    @Query("SELECT * FROM drafts") suspend fun all(): List<DraftRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(row: DraftRow)
}

@Database(
    entities =
        [
            Document::class,
            DocumentSnapshot::class,
            DraftRow::class,
            me.rxresu.core.agent.AgentComposerRow::class,
            me.rxresu.core.applications.ApplicationSnapshot::class,
            me.rxresu.core.applications.ApplicationNoteDraft::class,
        ],
    version = 4,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4)],
)
@TypeConverters(DocumentConverters::class)
abstract class DocumentsDatabase : RoomDatabase() {
    abstract fun documents(): DocumentsDao

    abstract fun applications(): me.rxresu.core.applications.ApplicationsDao

    abstract fun drafts(): DraftsDao

    abstract fun agentComposers(): me.rxresu.core.agent.AgentComposersDao
}

/** Databases live under noBackupFilesDir; neither cloud backup nor device transfer copies cache. */
class DocumentCache(context: Context) {
    private val context = context.applicationContext
    private val gate = Mutex()
    private val databases = mutableMapOf<String, DocumentsDatabase>()
    private val composers = mutableMapOf<Pair<String, String>, me.rxresu.core.agent.AgentComposerStore>()

    /** One live composer per sign-in/thread: reopening cannot race an older visit's queued writes. */
    internal fun composer(
        owner: Session,
        threadId: String,
        create: () -> me.rxresu.core.agent.AgentComposerStore,
    ): me.rxresu.core.agent.AgentComposerStore = synchronized(composers) {
        composers.keys.removeAll { it.first != owner.sessionId }
        composers.getOrPut(owner.sessionId to threadId, create)
    }

    private fun file(session: Session) =
        java.io.File(context.noBackupFilesDir, "documents.${session.storageKey}.db")

    suspend fun <T> use(session: Session, block: suspend (DocumentsDatabase) -> T): T =
        withContext(Dispatchers.IO) {
            gate.withLock {
                val db =
                    databases.getOrPut(session.storageKey) {
                        Room.databaseBuilder(
                                context,
                                DocumentsDatabase::class.java,
                                file(session).absolutePath,
                            )
                            .build()
                    }
                block(db)
            }
        }

    suspend fun delete(session: Session) =
        withContext(Dispatchers.IO) {
            gate.withLock {
                synchronized(composers) { composers.keys.removeAll { it.first == session.sessionId } }
                databases.remove(session.storageKey)?.close()
                android.database.sqlite.SQLiteDatabase.deleteDatabase(file(session))
                Unit
            }
        }
}
