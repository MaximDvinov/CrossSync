@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.cross.sync.core.db

import com.cross.sync.core.db.entities.CategoryCopiedDataCrossRef
import com.cross.sync.core.db.entities.CategoryEntity
import com.cross.sync.core.db.entities.CopiedDataEntity
import com.cross.sync.core.db.entities.CopiedDataType
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class NativeHistoryPerformanceTest {
    @Test
    fun searchOldestHistoryEntry() = runTest(timeout = 180.seconds) {
        val directory = NSTemporaryDirectory() + "CrossSyncRoomPerformanceTest-${kotlin.random.Random.nextLong()}"
        val database = createNativeDatabase(directory)
        try {
            val clipboard = database.getClipboardDao()
            val categories = database.getCategoryDao()
            categories.insert(CategoryEntity(categoryId = 7, name = "Synthetic"))
            for (index in 0 until 10_000) {
                clipboard.insert(CopiedDataEntity(
                    copiedDataId = index.toLong(),
                    type = CopiedDataType.TEXT,
                    dateTime = 10_000L - index,
                    applicationId = null,
                    content = "QA-HISTORY-${index.toString().padStart(5, '0')}",
                ))
            }
            categories.insert(CategoryCopiedDataCrossRef(7, 9999))
            val times = mutableListOf<Long>()
            repeat(5) {
                val started = TimeSource.Monotonic.markNow()
                val rows = clipboard.searchCopiedDataPage("%QA-HISTORY-09999%", 7, false, 50, 0)
                times += started.elapsedNow().inWholeMicroseconds
                assertEquals(listOf(9999L), rows.map { it.copiedDataId })
            }
            println("Native Room search 10000 rows, microseconds: $times")
        } finally {
            database.close()
            NSFileManager.defaultManager.removeItemAtPath(directory, null)
        }
    }
}
