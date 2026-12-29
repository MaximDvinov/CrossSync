package com.cross.sync.syncing.network

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IncomingEventIdDeduplicatorTest {
    @Test
    fun distinctEventIdsAreAcceptedAndRetryIsDuplicate() {
        val deduplicator = IncomingEventIdDeduplicator()
        val firstEventId = "remote-event-1"
        val secondEventId = "remote-event-2"

        assertFalse(deduplicator.contains(firstEventId))
        deduplicator.remember(firstEventId)

        assertTrue(deduplicator.contains(firstEventId))
        assertFalse(deduplicator.contains(secondEventId))
    }

    @Test
    fun oldestAcceptedEventIdIsEvictedAtCapacity() {
        val deduplicator = IncomingEventIdDeduplicator(capacity = 2)

        deduplicator.remember("one")
        deduplicator.remember("two")
        deduplicator.remember("three")

        assertFalse(deduplicator.contains("one"))
        assertTrue(deduplicator.contains("two"))
        assertTrue(deduplicator.contains("three"))
    }
}
