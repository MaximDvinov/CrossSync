package com.cross.sync.clipboard.domain.entity

/** A clipboard value tied to the platform revision that produced it. */
data class ClipboardObservation(
    val data: CopiedData,
    val revision: Long?,
    val eventId: String?,
    val sourceDeviceId: String?,
    val isRemote: Boolean = false,
    val shouldSync: Boolean = true,
)
