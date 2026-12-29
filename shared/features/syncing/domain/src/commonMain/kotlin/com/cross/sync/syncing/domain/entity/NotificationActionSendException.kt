package com.cross.sync.syncing.domain.entity

open class NotificationActionNotSentException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

class NotificationActionUnavailableException(
    val deviceId: String,
) : NotificationActionNotSentException("Android device is offline")

class NotificationActionOutcomeUnknownException(
    val deviceId: String,
    cause: Throwable,
) : Exception("Could not confirm whether the notification action was sent", cause)
