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
}
