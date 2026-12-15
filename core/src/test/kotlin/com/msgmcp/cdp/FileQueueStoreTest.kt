package com.msgmcp.cdp

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class FileQueueStoreTest {
    @TempDir
    lateinit var dir: File

    private fun entry(n: Int, requeued: Boolean = false) =
        QueueEntry(JsonValue.obj("event_id" to JsonValue.Str("e$n"), "n" to JsonValue.Num(n.toDouble())), requeued)

    @Test
    fun `persists entries across instances as JSON lines`() {
        val file = File(dir, "queue/msgmcp.jsonl")
        FileQueueStore(file).apply {
            append(entry(1))
            append(entry(2, requeued = true))
        }
        assertEquals(2, file.readLines().size)
        assertEquals(listOf(entry(1), entry(2, requeued = true)), FileQueueStore(file).load())
    }

    @Test
    fun `drops the oldest entries beyond the cap`() {
        val file = File(dir, "q.jsonl")
        val store = FileQueueStore(file, maxItems = 500)
        (1..505).forEach { store.append(entry(it)) }
        val loaded = FileQueueStore(file).load()
        assertEquals(500, loaded.size)
        assertEquals(entry(6), loaded.first())
        assertEquals(entry(505), loaded.last())
    }

    @Test
    fun `replaceAll rewrites atomically and leaves no temp file`() {
        val file = File(dir, "q.jsonl")
        val store = FileQueueStore(file)
        (1..3).forEach { store.append(entry(it)) }
        store.replaceAll(listOf(entry(3)))
        assertEquals(listOf(entry(3)), FileQueueStore(file).load())
        assertFalse(File(dir, "q.jsonl.tmp").exists())
        store.replaceAll(emptyList())
        assertTrue(FileQueueStore(file).load().isEmpty())
    }

    @Test
    fun `skips a torn line and keeps appending cleanly`() {
        val file = File(dir, "q.jsonl")
        file.writeText(entry(1).let { "{\"item\":${it.item.encode()},\"requeued\":false}\n" } + "{\"item\":{\"event_id\"")
        val store = FileQueueStore(file)
        assertEquals(listOf(entry(1)), store.load())
        store.append(entry(2))
        assertEquals(listOf(entry(1), entry(2)), FileQueueStore(file).load())
    }

    @Test
    fun `in-memory store applies the same cap`() {
        val store = InMemoryQueueStore(maxItems = 3)
        (1..5).forEach { store.append(entry(it)) }
        assertEquals(listOf(entry(3), entry(4), entry(5)), store.load())
    }
}
