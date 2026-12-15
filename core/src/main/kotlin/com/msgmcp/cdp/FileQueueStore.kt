package com.msgmcp.cdp

import java.io.File
import java.io.IOException

/**
 * A JSON Lines queue file: one {"item":...,"requeued":bool} object per line. Appends are a single
 * line write so tracking an event never rewrites the file; trimming and removals rewrite it via a
 * temporary file and rename so a crash leaves either the old or the new queue, never half of one.
 * A line that fails to parse (a torn final write) is skipped rather than poisoning the queue.
 */
class FileQueueStore(
    private val file: File,
    private val maxItems: Int = Limits.QUEUE_MAX_ITEMS,
) : QueueStore {
    private var count = -1

    @Synchronized
    override fun load(): List<QueueEntry> {
        val entries = readEntries()
        // Rewriting once per load drops torn lines, so the next append cannot be glued onto
        // the end of a half-written line and lost with it.
        if (file.exists()) replaceAll(entries) else count = 0
        return entries
    }

    @Synchronized
    override fun append(entry: QueueEntry) {
        if (count < 0) load()
        if (count + 1 > maxItems) {
            replaceAll(readEntries() + entry)
            return
        }
        file.parentFile?.mkdirs()
        file.appendText(encode(entry) + "\n", Charsets.UTF_8)
        count++
    }

    @Synchronized
    override fun replaceAll(entries: List<QueueEntry>) {
        val kept = entries.takeLast(maxItems)
        file.parentFile?.mkdirs()
        val temp = File(file.path + ".tmp")
        temp.writeText(kept.joinToString("") { encode(it) + "\n" }, Charsets.UTF_8)
        if (!temp.renameTo(file)) {
            // Some file systems refuse to rename over an existing file; fall back to delete+rename.
            file.delete()
            if (!temp.renameTo(file)) throw IOException("cannot replace ${file.path}")
        }
        count = kept.size
    }

    private fun readEntries(): List<QueueEntry> {
        if (!file.exists()) return emptyList()
        return file.readLines(Charsets.UTF_8).mapNotNull { decode(it) }.takeLast(maxItems)
    }

    private fun encode(entry: QueueEntry): String =
        JsonValue.obj("item" to entry.item, "requeued" to JsonValue.Bool(entry.requeued)).encode()

    private fun decode(line: String): QueueEntry? {
        if (line.isBlank()) return null
        val value = try {
            JsonValue.parse(line) as? JsonValue.Obj
        } catch (_: JsonParseException) {
            null
        } ?: return null
        val item = value["item"] as? JsonValue.Obj ?: return null
        return QueueEntry(item, value["requeued"] == JsonValue.Bool(true))
    }
}
