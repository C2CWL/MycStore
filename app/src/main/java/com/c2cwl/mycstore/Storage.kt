package com.c2cwl.mycstore

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import java.util.UUID

val Context.settings by preferencesDataStore("preferences")
val fileConnections = intPreferencesKey("file_connections")
val simultaneousDownloads = intPreferencesKey("simultaneous_downloads")
val automatic = booleanPreferencesKey("automatic")
val refreshOnOpen = booleanPreferencesKey("refresh-on-open")
val theme = intPreferencesKey("theme")
val language = intPreferencesKey("language")
val shizuku = booleanPreferencesKey("shizuku")
val installer = stringPreferencesKey("installer")
val quota = stringPreferencesKey("quota")
val resetAt = longPreferencesKey("reset")
val blockedUntil = longPreferencesKey("blocked")

@Entity
data class Source(
    @PrimaryKey val key: String,
    val release: String = "",
    val checked: Long = 0,
    val error: String = "",
    val ignored: String = "",
    val pkg: String = "",
    val signer: String = "",
    val variant: String = "",
    @ColumnInfo(defaultValue = "''") val verifiedAsset: String = "",
    @ColumnInfo(defaultValue = "''") val verifiedTag: String = "",
    @ColumnInfo(defaultValue = "-1") val verifiedCode: Long = -1
)

@Entity(primaryKeys = ["source", "tag"])
data class Revision(val source: String, val tag: String, val seen: Long,
                    val code: Long? = null, val pkg: String = "")

@Entity(indices = [Index("source")])
data class Transfer(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val source: String, val tag: String, val file: String,
    val state: String = "queued", val percent: Int = 0, val error: String = "",
    val pkg: String = "", val version: String = "", val code: Long = 0,
    val signer: String = "", val sha: String = "", val changed: Long = now(),
    @ColumnInfo(defaultValue = "0") val segmentCount: Int = 0,
    @ColumnInfo(defaultValue = "0") val received: Long = 0,
    @ColumnInfo(defaultValue = "0") val total: Long = 0,
    @ColumnInfo(defaultValue = "0") val speed: Long = 0,
    @ColumnInfo(defaultValue = "''") val fractions: String = ""
)

fun now() = System.currentTimeMillis()

@Dao
abstract class Records {
    @Query("SELECT * FROM Source ORDER BY `key`")
    abstract fun watchSources(): Flow<List<Source>>
    @Query("SELECT * FROM Source") abstract suspend fun sources(): List<Source>
    @Query("SELECT * FROM Source WHERE `key`=:key") abstract suspend fun source(key: String): Source?
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract suspend fun add(rows: List<Source>)
    @Query("UPDATE Source SET ignored=:tag WHERE `key`=:key") abstract suspend fun ignore(key: String, tag: String)
    @Query("UPDATE Source SET error=:error WHERE `key`=:key") abstract suspend fun error(key: String, error: String)
    @Query("UPDATE Source SET release=:json, checked=:time, error='' WHERE `key`=:key")
    abstract suspend fun updateRelease(key: String, json: String, time: Long): Int
    @Query("UPDATE Source SET pkg=:pkg, signer=:signer, variant=:variant WHERE `key`=:key AND (pkg='' OR (pkg=:pkg AND signer=:signer AND variant=:variant))")
    abstract suspend fun bind(key: String, pkg: String, signer: String, variant: String): Int
    @Query("UPDATE Source SET verifiedAsset=:file, verifiedTag=:tag, verifiedCode=:code WHERE `key`=:key")
    abstract suspend fun verified(key: String, file: String, tag: String, code: Long)
    @Query("DELETE FROM Source WHERE `key`=:key") abstract suspend fun remove(key: String)
    @Query("DELETE FROM Revision WHERE source=:key") abstract suspend fun clearHistory(key: String)
    @Query("SELECT * FROM Revision WHERE code IS NOT NULL")
    abstract fun watchInspected(): Flow<List<Revision>>
    @Query("SELECT * FROM Revision WHERE source=:key ORDER BY seen DESC LIMIT 10")
    abstract fun history(key: String): Flow<List<Revision>>
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract suspend fun record(row: Revision)
    @Query("UPDATE Revision SET code=:code, pkg=:pkg WHERE source=:key AND tag=:tag")
    abstract suspend fun inspected(key: String, tag: String, code: Long, pkg: String)
    @Transaction
    open suspend fun save(key: String, result: Release) {
        val time = now()
        if (updateRelease(key, result.encode(), time) > 0) record(Revision(key, result.tag, time))
    }

    @Query("SELECT * FROM Transfer ORDER BY changed DESC") abstract fun watchTasks(): Flow<List<Transfer>>
    @Query("SELECT * FROM Transfer") abstract suspend fun tasks(): List<Transfer>
    @Query("SELECT * FROM Transfer WHERE id=:id") abstract suspend fun task(id: String): Transfer?
    @Insert abstract suspend fun insert(task: Transfer)
    @Query("SELECT count(*) FROM Transfer WHERE source=:key AND (state IN ('queued','running','retry','paused') OR (state='ready' AND tag=:tag))")
    abstract suspend fun busy(key: String, tag: String): Int
    @Transaction
    open suspend fun enqueue(task: Transfer): Boolean {
        val current = source(task.source) ?: return false
        if (busy(task.source, task.tag) > 0 || current.ignored == task.tag || current.latest()?.tag != task.tag) return false
        insert(task)
        return true
    }
    // An explicit selection is tied to the exact release and file from the detail cache.
    @Transaction
    open suspend fun enqueueListed(task: Transfer, listed: Release): Boolean {
        val current = source(task.source) ?: return false
        val file = task.asset()
        if (!candidate(current, listed) || task.tag != listed.tag || file !in listed.files ||
            busy(task.source, task.tag) > 0) return false
        if (current.pkg.isNotEmpty() && variant(file.name, listed.tag) != current.variant) return false
        if (fdroidPackage(task.source) != null && !validSignedAsset(file)) return false
        insert(task)
        return true
    }
    // The caller verifies this explicit version against the pinned repository cache.
    @Transaction
    open suspend fun enqueueRepoVersion(task: Transfer): Boolean {
        if (fdroidPackage(task.source) == null) return false
        val current = source(task.source) ?: return false
        if (current.ignored == task.tag || busy(task.source, task.tag) > 0) return false
        insert(task)
        return true
    }
    @Query("UPDATE Transfer SET state='running', segmentCount=:count, speed=0, error='', changed=MAX(:time,changed+1) WHERE id=:id AND state IN ('queued','running','retry')")
    abstract suspend fun claim(id: String, time: Long, count: Int = 1): Int
    @Query("UPDATE Transfer SET received=:received, total=:total, speed=:speed, fractions=:fractions, segmentCount=:count, percent=:percent WHERE id=:id AND state='running'")
    abstract suspend fun report(id: String, received: Long, total: Long, speed: Long, fractions: String, count: Int, percent: Int): Int
    @Query("UPDATE Transfer SET state='paused', error='', changed=MAX(:time,changed+1) WHERE id=:id AND state IN ('queued','running','retry')")
    abstract suspend fun pause(id: String, time: Long): Int
    @Query("UPDATE Transfer SET state='paused', error='', changed=MAX(:time,changed+1) WHERE id=:id AND state='running' AND changed=:started")
    abstract suspend fun pauseRun(id: String, started: Long, time: Long): Int
    @Query("UPDATE Transfer SET state=:state, percent=:percent, error=:error, changed=CASE WHEN state=:state THEN changed ELSE :time END WHERE id=:id AND state='running'")
    abstract suspend fun progress(id: String, state: String, percent: Int, error: String, time: Long): Int
    @Query("UPDATE Transfer SET state='ready', percent=100, error='', pkg=:pkg, version=:version, code=:code, signer=:signer, sha=:sha, changed=:time WHERE id=:id AND state='running'")
    abstract suspend fun finish(id: String, pkg: String, version: String, code: Long, signer: String, sha: String, time: Long): Int
    @Query("DELETE FROM Transfer WHERE id=:id") abstract suspend fun deleteTask(id: String)
    @Transaction
    open suspend fun retry(id: String, time: Long): Boolean {
        val row = task(id) ?: return false
        val current = source(row.source) ?: return false
        if (current.ignored == row.tag || busyOthers(id, row.source, row.tag) > 0) return false
        return requeue(id, time) > 0
    }
    @Query("SELECT count(*) FROM Transfer WHERE id!=:id AND source=:source AND (state IN ('queued','running','retry','paused') OR (state='ready' AND tag=:tag))")
    abstract suspend fun busyOthers(id: String, source: String, tag: String): Int
    @Query("UPDATE Transfer SET state='queued', error='', changed=MAX(:time,changed+1) WHERE id=:id AND state IN ('failed','paused')")
    abstract suspend fun requeue(id: String, time: Long): Int
}

@Database(entities = [Source::class, Revision::class, Transfer::class], version = 3, exportSchema = false)
abstract class LibraryDb : RoomDatabase() {
    abstract fun records(): Records
    companion object {
        val upgrade = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Source ADD COLUMN verifiedAsset TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE Source ADD COLUMN verifiedTag TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE Source ADD COLUMN verifiedCode INTEGER NOT NULL DEFAULT -1")
            }
        }
        val downloadUpgrade = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (column in listOf("segmentCount", "received", "total", "speed"))
                    db.execSQL("ALTER TABLE Transfer ADD COLUMN $column INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE Transfer ADD COLUMN fractions TEXT NOT NULL DEFAULT ''")
            }
        }
        @Volatile private var db: LibraryDb? = null
        fun open(context: Context): LibraryDb = db ?: synchronized(this) {
            db ?: Room.databaseBuilder(context.applicationContext, LibraryDb::class.java, "library.db")
                .addMigrations(upgrade, downloadUpgrade).build().also { db = it }
        }
    }
}

// A successful check may find no eligible version. Do not keep advertising a stale candidate.
internal suspend fun Records.saveSelection(key: String, release: Release?) {
    if (release != null) return save(key, release)
    val previous = if (fdroidPackage(key) == null) null else source(key)?.release?.takeIf { it.isNotEmpty() }
    val retained = previous?.let { decode(it).copy(suppressed = true).encode() }
    updateRelease(key, retained.orEmpty(), now())
}

fun Context.records() = LibraryDb.open(this).records()

suspend fun migrate(context: Context, dao: Records) {
    val old = context.getSharedPreferences("sources", 0)
    val repos = old.getStringSet("repos", null) ?: return
    dao.add(repos.mapNotNull { runCatching { Source(sourceKey("GitHub", it, false)) }.getOrNull() })
    // Only retire legacy storage after Room commits; IGNORE protects newer bindings on replay.
    old.edit().remove("repos").commit()
}
