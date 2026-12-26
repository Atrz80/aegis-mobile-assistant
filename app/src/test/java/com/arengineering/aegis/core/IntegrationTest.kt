package com.arengineering.aegis.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * End-to-end simulation of the real flow, minus Android:
 * voice transcript -> parse -> (local memory list | task queue)
 * -> bridge file -> read back and verify. This mirrors AegisService.
 */
class IntegrationTest {

    /** Minimal stand-in for the SQLite memory layer, using the same bounds. */
    private class FakeMemory {
        val entries = mutableListOf<Pair<String, String>>()
        fun remember(kind: String, text: String) {
            entries.add(kind to Limits.boundText(text))
            while (entries.size > Limits.MAX_MEMORY_ENTRIES) entries.removeAt(0)
        }
    }

    private fun handle(
        heard: String, memory: FakeMemory, queue: TaskQueue, bridge: TaskBridge
    ): ParsedCommand {
        val cmd = CommandParser.parse(heard)
        when (cmd.type) {
            CommandType.REMEMBER, CommandType.NOTE, CommandType.REMIND, CommandType.SEARCH, CommandType.STATUS ->
                memory.remember(cmd.type.name.lowercase(), cmd.text)
            CommandType.DELEGATE -> {
                val task = queue.enqueue(cmd.text, nowMillis = 42L)
                val result = bridge.dispatch(task)
                if (result.ok) queue.markDispatched(task.id)
                else queue.markFailed(task.id, result.message)
            }
        }
        return cmd
    }

    @Test fun voiceToBridgeFileRoundTrip() {
        val dir = Files.createTempDirectory("aegis-it").toFile()
        val queueFile = File(dir, "aegis-task-queue.jsonl")
        val memory = FakeMemory(); val queue = TaskQueue()
        val bridge = FileQueueBridge(queueFile)

        handle("Aegis, remember that the car is parked on level 2", memory, queue, bridge)
        handle("Aegis, remind me to call the dentist", memory, queue, bridge)
        handle("Aegis, delegate check my email for invoices and summarise them", memory, queue, bridge)
        handle("Aegis, delegate book a table for \"two\" tonight", memory, queue, bridge)

        // Local layer: memory kept on device, nothing delegated.
        assertEquals(2, memory.entries.size)
        assertEquals("the car is parked on level 2", memory.entries[0].second)

        // Power layer: both delegated tasks dispatched, none left pending.
        assertEquals(0, queue.pending().size)
        assertEquals(2, queue.all().count { it.status == TaskStatus.DISPATCHED })

        // Bridge file read back: exactly 2 JSON lines, content intact, escaped.
        val lines = queueFile.readLines().filter { it.isNotBlank() }
        assertEquals(2, lines.size)
        assertTrue(lines[0].contains("check my email for invoices"))
        assertTrue(lines[0].contains("\"status\":\"QUEUED\""))
        assertTrue(lines[1].contains("\\\"two\\\""))
        lines.forEach { assertTrue(it.startsWith("{") && it.endsWith("}")) }
    }

    @Test fun failedBridgeMarksTaskFailedNotLost() {
        val memory = FakeMemory(); val queue = TaskQueue()
        val badBridge = HttpBridge("http://insecure.example/hook")
        handle("delegate do the thing", memory, queue, badBridge)
        assertEquals(1, queue.all().size)
        assertEquals(TaskStatus.FAILED, queue.all().first().status)
        assertFalse(queue.all().first().lastError.isNullOrBlank())
    }

    @Test fun memoryStaysBoundedUnderLoad() {
        val memory = FakeMemory(); val queue = TaskQueue()
        val bridge = FileQueueBridge(File(Files.createTempDirectory("aegis-load").toFile(), "q.jsonl"))
        repeat(Limits.MAX_MEMORY_ENTRIES + 250) {
            handle("note entry $it", memory, queue, bridge)
        }
        assertEquals(Limits.MAX_MEMORY_ENTRIES, memory.entries.size)
        assertEquals("entry 250", memory.entries.first().second)
    }
}
