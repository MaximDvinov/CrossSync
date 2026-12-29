package com.cross.sync.syncing.network

import com.cross.sync.syncing.network.model.CopiedDataDto
import com.cross.sync.syncing.network.model.SyncPayloadDto
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull

class SyncPayloadEventIdCompatibilityTest {
    private val json = Json

    @Test
    fun legacyCopiedDataPayloadRemainsDecodableWithoutEventId() {
        val wire = json.encodeToString<SyncPayloadDto>(
            SyncPayloadDto.CopiedDataPayload(data = copiedData()),
        )

        assertFalse("eventId" in wire)
        val decoded = assertIs<SyncPayloadDto.CopiedDataPayload>(json.decodeFromString<SyncPayloadDto>(wire))
        assertEquals(null, decoded.eventId)
    }

    @Test
    fun proofRouteCopiedDataPayloadCarriesEventId() {
        val wire = json.encodeToString<SyncPayloadDto>(
            SyncPayloadDto.CopiedDataPayload(data = copiedData(), eventId = "event-42"),
        )
        val decoded = assertIs<SyncPayloadDto.CopiedDataPayload>(json.decodeFromString<SyncPayloadDto>(wire))

        assertEquals("event-42", decoded.eventId)
        assertNotNull(decoded.data)
    }

    @Test
    fun historyPayloadKeepsItsExistingShapeAndMeaning() {
        val wire = json.encodeToString<SyncPayloadDto>(
            SyncPayloadDto.HistoryCopiedDataPayload(data = copiedData()),
        )
        val decoded = assertIs<SyncPayloadDto.HistoryCopiedDataPayload>(json.decodeFromString<SyncPayloadDto>(wire))

        assertEquals(7L, decoded.data.id)
    }

    @Test
    fun privateDeliveryHasADistinctWireTypeAndReceipt() {
        val privateWire = json.encodeToString<SyncPayloadDto>(
            SyncPayloadDto.TransientCopiedDataPayload(copiedData(), "private-1"),
        )
        assertFalse("CopiedDataPayload" in privateWire)
        val decoded = assertIs<SyncPayloadDto.TransientCopiedDataPayload>(json.decodeFromString<SyncPayloadDto>(privateWire))
        assertEquals("private-1", decoded.eventId)
        val receipt = json.encodeToString<SyncPayloadDto>(SyncPayloadDto.PrivateClipboardReceipt(decoded.eventId, true))
        assertEquals(true, assertIs<SyncPayloadDto.PrivateClipboardReceipt>(json.decodeFromString<SyncPayloadDto>(receipt)).accepted)
    }

    private fun copiedData() = CopiedDataDto.TextDto(
        id = 7L,
        text = "same text",
        applicationId = "test",
    )
}
