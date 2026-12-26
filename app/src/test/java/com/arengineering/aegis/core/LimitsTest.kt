package com.arengineering.aegis.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class LimitsTest {
    @Test fun clampRecentBounds() {
        assertEquals(1, Limits.clampRecent(0))
        assertEquals(1, Limits.clampRecent(-5))
        assertEquals(50, Limits.clampRecent(50))
        assertEquals(Limits.MAX_RECENT, Limits.clampRecent(10_000))
    }

    @Test fun boundTextTruncatesAndTrims() {
        assertEquals("hi", Limits.boundText("  hi  "))
        assertEquals(Limits.MAX_TEXT_CHARS, Limits.boundText("x".repeat(10_000)).length)
    }

    @Test fun memoryPrunePolicy() {
        assertEquals(0, Limits.memoryPruneCount(0))
        assertEquals(0, Limits.memoryPruneCount(Limits.MAX_MEMORY_ENTRIES - 1))
        assertEquals(1, Limits.memoryPruneCount(Limits.MAX_MEMORY_ENTRIES))
        assertEquals(101, Limits.memoryPruneCount(Limits.MAX_MEMORY_ENTRIES + 100))
    }

    @Test fun queueNeverExceedsCap() {
        val q = TaskQueue()
        repeat(Limits.MAX_QUEUE_TASKS) { q.enqueue("task $it", nowMillis = it.toLong()) }
        assertEquals(Limits.MAX_QUEUE_TASKS, q.size())
        // All pending -> next enqueue is refused, size unchanged.
        try {
            q.enqueue("one too many")
            throw AssertionError("expected IllegalStateException")
        } catch (expected: IllegalStateException) { }
        assertEquals(Limits.MAX_QUEUE_TASKS, q.size())
        // Finish one -> eviction makes room.
        q.markDone(q.all().first().id)
        q.enqueue("fits now")
        assertEquals(Limits.MAX_QUEUE_TASKS, q.size())
        assertTrue(q.all().any { it.text == "fits now" })
    }

    @Test fun queueTruncatesLongText() {
        val t = TaskQueue().enqueue("y".repeat(50_000))
        assertEquals(Limits.MAX_TEXT_CHARS, t.text.length)
    }

    @Test fun parserCapsInput() {
        val cmd = CommandParser.parse("delegate " + "z".repeat(50_000))
        assertTrue(cmd.raw.length <= Limits.MAX_INPUT_CHARS)
        assertTrue(cmd.text.length <= Limits.MAX_INPUT_CHARS)
    }

    @Test fun fileBridgeRotatesPastCap() {
        val dir = Files.createTempDirectory("aegis-rotate").toFile()
        val file = File(dir, "queue.jsonl")
        file.writeText("x".repeat((Limits.MAX_BRIDGE_FILE_BYTES + 10).toInt()))
        val result = FileQueueBridge(file).dispatch(AegisTask(1, "fresh", 1L))
        assertTrue(result.ok)
        assertTrue(File(dir, "queue.jsonl.1").exists())
        assertTrue(file.readText().contains("fresh"))
        assertTrue(file.length() < Limits.MAX_BRIDGE_FILE_BYTES)
    }

    @Test fun estimatedQueueBytesIsSmall() {
        // Worst case in-memory queue must stay in low single-digit MB.
        assertTrue(Limits.estimatedQueueBytes() < 4_000_000L)
    }
}
