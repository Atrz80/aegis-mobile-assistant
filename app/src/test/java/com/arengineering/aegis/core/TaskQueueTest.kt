package com.arengineering.aegis.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class TaskQueueTest {
    @Test fun enqueueAndTrackStatus() {
        val queue = TaskQueue()
        val task = queue.enqueue("book a table", nowMillis = 1000L)
        assertEquals(1, queue.pending().size)
        queue.markDispatched(task.id)
        assertEquals(0, queue.pending().size)
        assertEquals(TaskStatus.DISPATCHED, queue.all().first().status)
    }

    @Test(expected = IllegalArgumentException::class)
    fun blankTaskRejected() {
        TaskQueue().enqueue("   ")
    }

    @Test fun jsonEscapesQuotes() {
        val task = AegisTask(id = 7, text = "say \"hi\"", createdAtMillis = 5L)
        assertTrue(task.toJson().contains("\\\"hi\\\""))
    }

    @Test fun fileBridgeAppendsJsonLines() {
        val dir = Files.createTempDirectory("aegis-test").toFile()
        val file = File(dir, "queue.jsonl")
        val bridge = FileQueueBridge(file)
        val result = bridge.dispatch(AegisTask(id = 1, text = "do the thing", createdAtMillis = 1L))
        assertTrue(result.ok)
        assertTrue(file.readText().contains("do the thing"))
    }

    @Test fun httpBridgeRejectsPlainHttp() {
        val bridge = HttpBridge("http://example.com/hook")
        assertEquals(false, bridge.dispatch(AegisTask(1, "x", 1L)).ok)
    }

    @Test fun idsAreMonotonic() {
        val q = TaskQueue()
        assertEquals(1L, q.enqueue("a").id); assertEquals(2L, q.enqueue("b").id)
    }

    @Test fun statusTransitionsAndErrors() {
        val q = TaskQueue(); val t = q.enqueue("x")
        q.markFailed(t.id, "boom")
        assertEquals(TaskStatus.FAILED, q.all().first().status)
        assertEquals("boom", q.all().first().lastError)
        q.markDone(t.id)
        assertEquals(null, q.all().first().lastError)
        q.markDone(999L) // unknown id: no crash, no change
        assertEquals(1, q.size())
    }

    @Test fun jsonEscapesControlChars() {
        val json = AegisTask(1, "a\nb\tc\\d", 1L).toJson()
        assertTrue(json.contains("a\\nb\\tc\\\\d"))
        assertTrue(!json.contains("\n"))
    }

    @Test fun pendingAsJsonLinesOnlyPending() {
        val q = TaskQueue(); q.enqueue("one"); val two = q.enqueue("two")
        q.markDispatched(two.id)
        val lines = q.pendingAsJsonLines().lines()
        assertEquals(1, lines.size); assertTrue(lines[0].contains("one"))
    }

    @Test fun fileBridgeCreatesParentDirs() {
        val dir = Files.createTempDirectory("aegis-nested").toFile()
        val file = File(dir, "a/b/queue.jsonl")
        assertTrue(FileQueueBridge(file).dispatch(AegisTask(1, "deep", 1L)).ok)
        assertTrue(file.readText().contains("deep"))
    }

    @Test fun httpBridgeRejectsNonHttpsVariants() {
        for (bad in listOf("ftp://x", "example.com", "", "HTTPS://upper.example")) {
            assertEquals(false, HttpBridge(bad).dispatch(AegisTask(1, "x", 1L)).ok)
        }
    }
}
