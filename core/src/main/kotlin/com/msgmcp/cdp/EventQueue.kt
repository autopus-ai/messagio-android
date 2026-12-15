package com.msgmcp.cdp

/**
 * The client's view of queued items. While analytics consent is pending the queue lives only in
 * memory (nothing may touch disk before the user decides); once consent is granted it becomes
 * durable and every change is written through to the [QueueStore].
 */
internal class EventQueue(private val store: QueueStore, private val maxItems: Int = Limits.QUEUE_MAX_ITEMS) {
    private val entries = ArrayList<QueueEntry>()
    private var durable = false

    /** Adopts the persisted queue (consent granted earlier) plus anything buffered in memory. */
    @Synchronized
    fun makeDurable() {
        if (durable) return
        val combined = (store.load() + entries).takeLast(maxItems)
        entries.clear()
        entries.addAll(combined)
        store.replaceAll(combined)
        durable = true
    }

    /** Appends one entry; past the cap the oldest entry is dropped, matching the store. */
    @Synchronized
    fun add(entry: QueueEntry) {
        entries.add(entry)
        while (entries.size > maxItems) entries.removeAt(0)
        if (durable) store.append(entry)
    }

    /**
     * Empties memory and the store; a denial must also erase what an earlier grant persisted.
     * [keepDurable] keeps writing through afterwards (reset on logout keeps the consent).
     */
    @Synchronized
    fun clear(keepDurable: Boolean = false) {
        entries.clear()
        store.replaceAll(emptyList())
        durable = durable && keepDurable
    }

    @Synchronized
    fun snapshot(): List<QueueEntry> = entries.toList()

    @Synchronized
    fun size(): Int = entries.size

    /** Applies removals (value null) and substitutions in one store write. */
    @Synchronized
    fun update(changes: Map<QueueEntry, QueueEntry?>) {
        if (changes.isEmpty()) return
        val next = ArrayList<QueueEntry>(entries.size)
        for (entry in entries) {
            if (!changes.containsKey(entry)) next.add(entry) else changes[entry]?.let { next.add(it) }
        }
        entries.clear()
        entries.addAll(next)
        if (durable) store.replaceAll(next)
    }
}
