package com.cross.sync.syncing.network

/** Tracks accepted remote event IDs independently of their clipboard contents. */
class IncomingEventIdDeduplicator(private val capacity: Int = 512) {
    private val remembered = LinkedHashSet<String>()

    init {
        require(capacity > 0)
    }

    fun contains(eventId: String): Boolean = eventId in remembered

    fun remember(eventId: String) {
        remembered.remove(eventId)
        remembered.add(eventId)
        if (remembered.size > capacity) remembered.remove(remembered.first())
    }
}
