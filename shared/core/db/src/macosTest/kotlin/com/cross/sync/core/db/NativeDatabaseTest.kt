@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.cross.sync.core.db

import com.cross.sync.core.db.entities.CopiedDataEntity
import com.cross.sync.core.db.entities.CopiedDataType
import com.cross.sync.core.db.entities.ApplicationEntity
import com.cross.sync.core.db.entities.CategoryCopiedDataCrossRef
import com.cross.sync.core.db.entities.CategoryEntity
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.onEach
import platform.Foundation.NSTemporaryDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

class NativeDatabaseTest {
    @Test
    fun observersReceiveCommittedWrites() = runTest(timeout = 15.seconds) {
        val directory = NSTemporaryDirectory() + "CrossSyncRoomFlowTest-${kotlin.random.Random.nextLong()}"
        val database = createNativeDatabase(directory)
        try {
            val initial = CompletableDeferred<Unit>()
            val observer = async {
                database.getClipboardDao().getAllCopiedDataFlow().onEach { initial.complete(Unit) }.first { it.isNotEmpty() }
            }
            initial.await()
            database.getClipboardDao().insert(CopiedDataEntity(123, CopiedDataType.TEXT, 1, null, "fixture"))
            assertEquals("fixture", observer.await().single().content)
        } finally { database.close() }
    }
    @Test
    fun concurrentObserversAndWritersInitializeOnce() = runTest(timeout = 15.seconds) {
        val directory = NSTemporaryDirectory() + "CrossSyncRoomConcurrentTest-${kotlin.random.Random.nextLong()}"
        val database = createNativeDatabase(directory)
        try {
            val operations = listOf(
                async { database.getApplicationDao().insertApplications(emptyList()) },
                async { database.getClipboardDao().insert(CopiedDataEntity(123, CopiedDataType.TEXT, 1, null, "fixture")) },
                async { database.getClipboardDao().getAllCopiedDataFlow().first() },
                async { database.getNotificationDao().observeAll().first() },
            )
            operations.awaitAll()
            assertEquals("fixture", database.getClipboardDao().getById(123)?.content)
        } finally { database.close() }
    }
    @Test
    fun writeReadAndReopenPreserveSchema() = runTest(timeout = 15.seconds) {
        val directory = NSTemporaryDirectory() + "CrossSyncRoomTest-${kotlin.random.Random.nextLong()}"
        val database = createNativeDatabase(directory)
        try {
            database.getClipboardDao().insert(CopiedDataEntity(123, CopiedDataType.TEXT, 1, null, "fixture"))
            assertEquals("fixture", database.getClipboardDao().getById(123)?.content)
        } finally { database.close() }
        val reopened = createNativeDatabase(directory)
        try { assertEquals("fixture", reopened.getClipboardDao().getById(123)?.content) }
        finally { reopened.close() }
    }

    @Test
    fun searchMatchesContentAndApplicationWithinCategoryPages() = runTest(timeout = 15.seconds) {
        val directory = NSTemporaryDirectory() + "CrossSyncRoomSearchTest-${kotlin.random.Random.nextLong()}"
        val database = createNativeDatabase(directory)
        try {
            val clipboard = database.getClipboardDao()
            val categories = database.getCategoryDao()
            database.getApplicationDao().insertApplications(
                listOf(ApplicationEntity("fixture.app", null, "Fixture Tool", "/fixture")),
            )
            categories.insert(CategoryEntity(categoryId = 7, name = "Work"))
            clipboard.insert(CopiedDataEntity(1, CopiedDataType.TEXT, 1, null, "needle in text"))
            clipboard.insert(CopiedDataEntity(2, CopiedDataType.TEXT, 2, "fixture.app", "unrelated"))
            clipboard.insert(CopiedDataEntity(3, CopiedDataType.FORMATTED_TEXT, 3, null, "<b>source</b>", plainText = "needle in rich text"))
            clipboard.insert(CopiedDataEntity(4, CopiedDataType.TEXT, 4, null, "literal 100% complete"))
            categories.insert(CategoryCopiedDataCrossRef(7, 1))
            categories.insert(CategoryCopiedDataCrossRef(7, 3))

            val allMatches = clipboard.searchCopiedDataPage("%needle%", null, false, 1, 0)
            assertEquals(listOf(3L), allMatches.map { it.copiedDataId })
            assertEquals(
                listOf(1L),
                clipboard.searchCopiedDataPage("%needle%", 7, false, 1, 1).map { it.copiedDataId },
            )
            assertEquals(
                listOf(2L),
                clipboard.searchCopiedDataPage("%Fixture%", null, true, 10, 0).map { it.copiedDataId },
            )
            assertEquals(
                listOf(4L),
                clipboard.searchCopiedDataPage("%100\\%%", null, false, 10, 0).map { it.copiedDataId },
            )
            assertEquals(
                listOf(3L),
                clipboard.searchCopiedDataPage("%needle%", 7, false, 1, 0).map { it.copiedDataId },
            )
        } finally {
            database.close()
        }
    }
}
