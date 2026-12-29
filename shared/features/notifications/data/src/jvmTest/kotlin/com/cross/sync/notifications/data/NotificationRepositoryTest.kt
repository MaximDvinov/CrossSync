package com.cross.sync.notifications.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.cross.sync.core.db.AppDatabase
import com.cross.sync.core.db.getRoomDatabase
import com.cross.sync.notifications.domain.entity.SyncedNotification
import com.cross.sync.notifications.domain.repository.NotificationSnapshotPublisher
import com.cross.sync.notifications.domain.usecase.SynchronizeNotificationSnapshotsUseCase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class NotificationRepositoryTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun missingRemovalEventIsRepairedWhileConnectionStaysOpen() = runTest {
        getRoomDatabase(Room.inMemoryDatabaseBuilder<AppDatabase>()).withRepository { repository ->
            repository.upsert(notification())
            var phoneKeys = listOf("message")
            var capturedAt = 200L
            val publisher = object : NotificationSnapshotPublisher {
                override suspend fun publishActive(force: Boolean): Result<Unit> {
                    repository.reconcileActive("phone", phoneKeys, capturedAt)
                    return Result.success(Unit)
                }
            }
            val sync = backgroundScope.launch {
                SynchronizeNotificationSnapshotsUseCase(publisher)(MutableStateFlow(true)) { throw it }
            }
            runCurrent()
            assertTrue(repository.observeNotifications().first().single().isActive)

            // The phone removed/read the message, but its removal event was lost.
            phoneKeys = emptyList()
            capturedAt = 300
            advanceTimeBy(15_000)
            runCurrent()
            assertFalse(repository.observeNotifications().first().single().isActive)
            sync.cancel()
        }
    }

    @Test
    fun dismissalSurvivesReconnectAndDatabaseReopening() = runTest {
        val file = java.nio.file.Files.createTempFile("notification-test", ".db").toFile()
        file.delete()
        fun open() = getRoomDatabase(Room.databaseBuilder<AppDatabase>(file.absolutePath))
        try {
            open().withRepository { repository ->
                repository.upsert(notification())
                repository.dismiss("phone", "message")
            }
            open().withRepository { repository ->
                repository.upsert(notification().copy(updatedAt = 200))
                val stored = repository.observeNotifications().first().single()
                assertFalse(stored.isActive)
                assertTrue(stored.isRead)

                repository.upsert(notification().copy(body = "New message", updatedAt = 300))
                val updated = repository.observeNotifications().first().single()
                assertTrue(updated.isActive)
                assertFalse(updated.isRead)
                assertEquals("New message", updated.body)
            }
        } finally {
            file.delete()
            java.io.File(file.path + "-wal").delete()
            java.io.File(file.path + "-shm").delete()
        }
    }

    @Test
    fun lastSuccessfulSnapshotIsStoredForEmptySnapshotAndSurvivesReopening() = runTest {
        val file = java.nio.file.Files.createTempFile("notification-sync-time", ".db").toFile()
        file.delete()
        fun open() = getRoomDatabase(Room.databaseBuilder<AppDatabase>(file.absolutePath))
        var storedTime = 0L
        try {
            open().withRepository { repository ->
                repository.reconcileActive("phone", emptyList(), capturedAt = 300L)
                storedTime = assertNotNull(repository.observeLastSyncAt().first())
                assertTrue(storedTime > 0L)
                assertTrue(repository.observeNotifications().first().isEmpty())
            }
            open().withRepository { repository ->
                assertEquals(storedTime, repository.observeLastSyncAt().first())
                repository.clear()
                assertEquals(storedTime, repository.observeLastSyncAt().first())
            }
        } finally {
            file.delete()
            java.io.File(file.path + "-wal").delete()
            java.io.File(file.path + "-shm").delete()
        }
    }

    @Test
    fun version6DatabaseFixtureMigratesToVersion7WithoutLosingNotificationRows() = runTest {
        val file = java.nio.file.Files.createTempFile("notification-v6", ".db").toFile()
        file.delete()
        fun open() = getRoomDatabase(Room.databaseBuilder<AppDatabase>(file.absolutePath))
        val schema = Json.parseToJsonElement(
            checkNotNull(javaClass.getResourceAsStream("/room-v6.json")).bufferedReader().use { it.readText() },
        ).jsonObject.getValue("database").jsonObject
        try {
            BundledSQLiteDriver().open(file.absolutePath).use { connection ->
                fun execute(sql: String) {
                    connection.prepare(sql).use { it.step() }
                }
                for (entity in schema.getValue("entities").jsonArray) {
                    val entityJson = entity.jsonObject
                    val table = entityJson.getValue("tableName").jsonPrimitive.content
                    val createSql = entityJson.getValue("createSql").jsonPrimitive.content
                        .replace("\${TABLE_NAME}", table)
                    execute(createSql)
                    for (index in entityJson["indices"]?.jsonArray.orEmpty()) {
                        execute(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                    }
                }
                execute("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
                execute("INSERT INTO room_master_table (id, identity_hash) VALUES (42, '${schema.getValue("identityHash").jsonPrimitive.content}')")
                execute("PRAGMA user_version = 6")
                execute(
                    """INSERT INTO synced_notifications VALUES (
                        'phone', 'saved', 'example', 'Example', 'Saved title', 'Saved body', '',
                        100, 200, 1, 0, 0, '', 0, 'Other', 1, '', '[]'
                    )""".trimIndent(),
                )
            }

            open().withRepository { repository ->
                assertEquals("Saved body", repository.observeNotifications().first().single().body)
                assertEquals(null, repository.observeLastSyncAt().first())
                repository.reconcileActive("phone", emptyList(), capturedAt = 300L)
                assertNotNull(repository.observeLastSyncAt().first())
            }
        } finally {
            file.delete()
            java.io.File(file.path + "-wal").delete()
            java.io.File(file.path + "-shm").delete()
        }
    }

    @Test
    fun repeatedSnapshotPreservesReadStateAndDoesNotCreateAnotherBannerVersion() = runTest {
        getRoomDatabase(Room.inMemoryDatabaseBuilder<AppDatabase>()).withRepository { repository ->
            repository.upsert(notification())
            repository.markRead("phone", "message")
            repository.upsert(notification().copy(updatedAt = 200))
            val stored = repository.observeNotifications().first().single()
            assertTrue(stored.isRead)
            assertEquals(100L, stored.updatedAt)
        }
    }

    @Test
    fun repeatedReconnectSnapshotAndDuplicateEventPreserveLocalDismissal() = runTest {
        getRoomDatabase(Room.inMemoryDatabaseBuilder<AppDatabase>()).withRepository { repository ->
            repository.upsert(notification())
            repository.dismiss("phone", "message")

            repository.reconcileActive("phone", listOf("message"), capturedAt = 200L)
            repository.upsert(notification().copy(updatedAt = 300L))
            repository.reconcileActive("phone", listOf("message"), capturedAt = 400L)

            val stored = repository.observeNotifications().first().single()
            assertFalse(stored.isActive)
            assertTrue(stored.isRead)
            assertEquals(100L, stored.updatedAt)
        }
    }

    @Test
    fun reconnectSnapshotRemovesMissingEntriesOnlyForItsDeviceAndTime() = runTest {
        getRoomDatabase(Room.inMemoryDatabaseBuilder<AppDatabase>()).withRepository { repository ->
            repository.upsert(notification())
            repository.upsert(notification().copy(notificationKey = "active"))
            repository.upsert(notification().copy(notificationKey = "newer", updatedAt = 300))
            repository.upsert(notification().copy(deviceId = "other-phone"))
            repository.reconcileActive("phone", listOf("active"), 200)
            val entries = repository.observeNotifications().first()
            assertFalse(entries.single { it.deviceId == "phone" && it.notificationKey == "message" }.isActive)
            assertTrue(entries.single { it.notificationKey == "active" }.isActive)
            assertTrue(entries.single { it.notificationKey == "newer" }.isActive)
            assertTrue(entries.single { it.deviceId == "other-phone" }.isActive)

            repository.reconcileActive("phone", emptyList(), 400)
            assertTrue(repository.observeNotifications().first().filter { it.deviceId == "phone" }.none { it.isActive })
        }
    }

    @Test
    fun backgroundObservationExcludesArchivedPayloadsAndRetainsHistoryOnDisk() = runTest {
        getRoomDatabase(Room.inMemoryDatabaseBuilder<AppDatabase>()).withRepository { repository ->
            repeat(25) { index ->
                repository.upsert(notification().copy(notificationKey = "archive-$index", body = "x".repeat(4096)))
                repository.dismiss("phone", "archive-$index")
            }
            repository.upsert(notification())
            assertEquals(listOf("message"), repository.observeActiveNotifications().first().map { it.notificationKey })
            assertEquals(26, repository.observeNotifications().first().size)
            repository.dismiss("phone", "message")
            assertTrue(repository.observeActiveNotifications().first().isEmpty())
            assertEquals(26, repository.observeNotifications().first().size)
        }
    }

    private suspend fun AppDatabase.withRepository(block: suspend (NotificationRepositoryImpl) -> Unit) {
        try {
            block(NotificationRepositoryImpl(getNotificationDao()))
        } finally {
            close()
        }
    }

    private fun notification() = SyncedNotification(
        deviceId = "phone",
        notificationKey = "message",
        packageName = "example",
        appName = "Example",
        title = "Message",
        body = "Hello",
        postedAt = 50,
        updatedAt = 100,
    )
}
