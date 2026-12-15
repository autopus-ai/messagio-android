package com.msgmcp.cdp

/**
 * One queued item. [requeued] records that the item already went through the 401
 * identity_token_invalid recovery, so a second rejection drops it instead of looping.
 */
data class QueueEntry(val item: JsonValue.Obj, val requeued: Boolean = false)

/** Durable queue of items waiting to be sent, oldest first. */
interface QueueStore {
    fun load(): List<QueueEntry>

    /** Appends one entry, dropping the oldest entries beyond [Limits.QUEUE_MAX_ITEMS]. */
    fun append(entry: QueueEntry)

    /** Replaces the whole queue (after a send, a 401 strip, or a consent denial). */
    fun replaceAll(entries: List<QueueEntry>)
}

/** Small string settings: the anonymous id and the analytics consent decision. */
interface KeyValueStore {
    fun get(key: String): String?
    fun put(key: String, value: String)
    fun remove(key: String)
}

/**
 * Holds the server-issued identity token. It is a bearer credential for the user's identity, so
 * platform implementations should prefer encrypted storage.
 */
interface TokenStore {
    fun load(): String?
    fun save(token: String)
    fun clear()
}

class InMemoryQueueStore(private val maxItems: Int = Limits.QUEUE_MAX_ITEMS) : QueueStore {
    private val entries = ArrayList<QueueEntry>()

    @Synchronized override fun load(): List<QueueEntry> = entries.toList()

    @Synchronized override fun append(entry: QueueEntry) {
        entries.add(entry)
        while (entries.size > maxItems) entries.removeAt(0)
    }

    @Synchronized override fun replaceAll(entries: List<QueueEntry>) {
        this.entries.clear()
        this.entries.addAll(entries.takeLast(maxItems))
    }
}

class InMemoryKeyValueStore : KeyValueStore {
    private val values = HashMap<String, String>()

    @Synchronized override fun get(key: String): String? = values[key]
    @Synchronized override fun put(key: String, value: String) { values[key] = value }
    @Synchronized override fun remove(key: String) { values.remove(key) }
}

class InMemoryTokenStore : TokenStore {
    @Volatile private var token: String? = null

    override fun load(): String? = token
    override fun save(token: String) { this.token = token }
    override fun clear() { token = null }
}
