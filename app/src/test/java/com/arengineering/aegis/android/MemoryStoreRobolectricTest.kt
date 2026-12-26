package com.arengineering.aegis.android

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import com.arengineering.aegis.core.TaskStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Real SQLite on the JVM via Robolectric: memory + task persistence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MemoryStoreRobolectricTest {

    // Null name = private in-memory DB per test: no shared aegis.db state
    // leaking between tests (counts below assume an empty store).
    private fun store(): MemoryStore =
        MemoryStore(ApplicationProvider.getApplicationContext<Context>(), dbName = null)

    @Test fun rememberAndReadBack() {
        val store = store()
        val id = store.remember("note", "car on level 2")
        assertTrue(id > 0)
        assertTrue(store.recentMemory().any { it.text == "car on level 2" })
        assertTrue(store.allMemory().any { it.id == id })
    }

    @Test fun reminderDueAndFired() {
        val store = store()
        val due = System.currentTimeMillis() + 60_000
        val id = store.remember("remind", "stretch", due)
        assertTrue(store.pendingReminders().any { it.id == id })
        store.markReminderFired(id)
        assertTrue(store.pendingReminders().none { it.id == id })
    }

    @Test fun taskQueueCountsAndStatus() {
        val store = store()
        val id = store.enqueueTask("check email")
        assertEquals(1, store.taskCounts()[TaskStatus.QUEUED] ?: 0)
        store.setTaskStatus(id, TaskStatus.DISPATCHED)
        assertEquals(1, store.taskCounts()[TaskStatus.DISPATCHED] ?: 0)
        assertTrue(store.tasks().any { it.id == id })
    }
}
