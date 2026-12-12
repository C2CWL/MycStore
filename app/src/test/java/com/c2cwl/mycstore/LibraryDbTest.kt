package com.c2cwl.mycstore

import androidx.room.Room
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class LibraryDbTest {
    @Test fun legacyReplayPreservesTrustAndIgnore() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(app, LibraryDb::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.records()
            val old = app.getSharedPreferences("sources", 0)
            val key = "GitHub|0|owner/app"
            val release = Release("v1", listOf(Asset(1, "app.apk", 42, null)), false, "Notes")
            val task = Transfer(source = key, tag = release.tag, file = release.files.single().json().toString())
            fun seed() { old.edit().putStringSet("repos", setOf("Owner/App", "owner/app", "x/y")).commit() }
            seed()
            migrate(app, dao)
            assertFalse(old.contains("repos"))
            dao.save(key, release)
            dao.ignore(key, release.tag)
            assertEquals(1, dao.bind(key, "com.example", "a", "app.apk"))
            assertEquals(0, dao.bind(key, "com.example", "b", "app.apk"))
            seed()
            migrate(app, dao)
            assertEquals(2, dao.sources().size)
            assertEquals("a", dao.source(key)!!.signer)
            assertEquals(release, dao.source(key)!!.latest())
            assertFalse(dao.enqueue(task))
            dao.ignore(key, "")
            assertTrue(dao.enqueue(task))
            assertFalse(dao.enqueue(task.copy(id = "duplicate")))
            dao.deleteTask(task.id)
            assertEquals(0, dao.progress(task.id, "running", 50, "", now()))
            assertNull(dao.task(task.id))
        } finally { db.close() }
    }
    @Test fun pausedTaskKeepsProgressAndCannotBeClaimedOrDuplicated() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(app, LibraryDb::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.records()
            val key = "GitHub|0|owner/app"
            val file = Asset(1, "app.apk", 42, null)
            val release = Release("v1", listOf(file), false, "Notes")
            dao.add(listOf(Source(key)))
            dao.save(key, release)
            val task = Transfer(source = key, tag = release.tag, file = file.json().toString())
            assertTrue(dao.enqueue(task))
            assertEquals(1, dao.claim(task.id, now()))
            assertEquals(1, dao.progress(task.id, "running", 50, "", now()))
            assertEquals(1, dao.pause(task.id, now()))
            assertEquals("paused", dao.task(task.id)?.state)
            assertEquals(50, dao.task(task.id)?.percent)
            assertEquals(0, dao.claim(task.id, now()))
            assertEquals(0, dao.progress(task.id, "retry", 60, "network", now()))
            assertEquals(0, dao.finish(task.id, "pkg", "v1", 1, "signer", "hash", now()))
            assertFalse(dao.enqueue(task.copy(id = "another")))
            assertTrue(dao.retry(task.id, now()))
            assertEquals("queued", dao.task(task.id)?.state)
            assertEquals(50, dao.task(task.id)?.percent)
            assertFalse(dao.retry(task.id, now()))
            assertEquals(1, dao.claim(task.id, now()))
            assertEquals(1, dao.finish(task.id, "pkg", "v1", 1, "signer", "hash", now()))
        } finally { db.close() }
    }
    @Test fun staleNotificationCannotPauseANewerRun() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(app, LibraryDb::class.java).allowMainThreadQueries().build()
        try {
            val dao = db.records()
            val key = "GitHub|0|owner/app"
            val task = Transfer(source = key, tag = "v1", file = "{}", changed = 1L)
            dao.add(listOf(Source(key)))
            dao.insert(task)
            assertEquals(1, dao.claim(task.id, 2L))
            val previous = dao.task(task.id)!!.changed
            assertEquals(1, dao.progress(task.id, "running", 50, "", 5L))
            assertEquals(1, dao.pauseRun(task.id, previous, 3L))
            assertEquals("paused", dao.task(task.id)!!.state)
            assertEquals(50, dao.task(task.id)!!.percent)
            assertTrue(dao.retry(task.id, 3L))
            assertEquals(1, dao.claim(task.id, 3L))
            assertEquals(0, dao.pauseRun(task.id, previous, 3L))
            assertEquals("running", dao.task(task.id)!!.state)
        } finally { db.close() }
    }
}
