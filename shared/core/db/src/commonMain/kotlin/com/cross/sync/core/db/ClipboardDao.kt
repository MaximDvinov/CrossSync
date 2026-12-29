package com.cross.sync.core.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy.Companion.IGNORE
import androidx.room.Query
import androidx.room.Transaction
import com.cross.sync.core.db.entities.CopiedDataEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ClipboardDao {
    @Insert(onConflict = IGNORE)
    suspend fun insert(copiedData: CopiedDataEntity)

    @Query("SELECT * FROM copied_data WHERE copiedDataId = :id")
    suspend fun getById(id: Long): CopiedDataEntity?

    @Query("SELECT * FROM copied_data ORDER BY dateTime DESC LIMIT 1")
    suspend fun getLastCopiedData(): CopiedDataEntity?

    @Query("SELECT * FROM copied_data ORDER BY dateTime DESC")
    fun getAllCopiedDataFlow(): Flow<List<CopiedDataEntity>>

    @Query("SELECT * FROM copied_data ORDER BY dateTime DESC, copiedDataId DESC LIMIT :limit OFFSET :offset")
    fun getCopiedDataPageFlow(limit: Int, offset: Int): Flow<List<CopiedDataEntity>>

    @Query("SELECT * FROM copied_data ORDER BY dateTime DESC, copiedDataId DESC LIMIT :limit OFFSET :offset")
    suspend fun getCopiedDataPage(limit: Int, offset: Int): List<CopiedDataEntity>

    @Query(
        """
        SELECT cd.* FROM copied_data cd
        LEFT JOIN applications app ON app.id = cd.applicationId
        WHERE (
            cd.content LIKE :query ESCAPE '\'
            OR COALESCE(cd.plainText, '') LIKE :query ESCAPE '\'
            OR COALESCE(cd.filePaths, '') LIKE :query ESCAPE '\'
            OR COALESCE(app.name, cd.applicationId, '') LIKE :query ESCAPE '\'
        )
        AND (:categoryId IS NULL OR EXISTS (
            SELECT 1 FROM CategoryCopiedDataCrossRef c
            WHERE c.copiedDataId = cd.copiedDataId AND c.categoryId = :categoryId
        ))
        AND (:uncategorized = 0 OR NOT EXISTS (
            SELECT 1 FROM CategoryCopiedDataCrossRef c
            WHERE c.copiedDataId = cd.copiedDataId
        ))
        ORDER BY cd.dateTime DESC, cd.copiedDataId DESC
        LIMIT :limit OFFSET :offset
        """
    )
    fun searchCopiedDataPageFlow(
        query: String,
        categoryId: Long?,
        uncategorized: Boolean,
        limit: Int,
        offset: Int,
    ): Flow<List<CopiedDataEntity>>

    @Query(
        """
        SELECT cd.* FROM copied_data cd
        LEFT JOIN applications app ON app.id = cd.applicationId
        WHERE (
            cd.content LIKE :query ESCAPE '\'
            OR COALESCE(cd.plainText, '') LIKE :query ESCAPE '\'
            OR COALESCE(cd.filePaths, '') LIKE :query ESCAPE '\'
            OR COALESCE(app.name, cd.applicationId, '') LIKE :query ESCAPE '\'
        )
        AND (:categoryId IS NULL OR EXISTS (
            SELECT 1 FROM CategoryCopiedDataCrossRef c
            WHERE c.copiedDataId = cd.copiedDataId AND c.categoryId = :categoryId
        ))
        AND (:uncategorized = 0 OR NOT EXISTS (
            SELECT 1 FROM CategoryCopiedDataCrossRef c
            WHERE c.copiedDataId = cd.copiedDataId
        ))
        ORDER BY cd.dateTime DESC, cd.copiedDataId DESC
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun searchCopiedDataPage(
        query: String,
        categoryId: Long?,
        uncategorized: Boolean,
        limit: Int,
        offset: Int,
    ): List<CopiedDataEntity>

    @Query(
        """
        SELECT * FROM copied_data cd
        WHERE NOT EXISTS (
            SELECT 1 FROM CategoryCopiedDataCrossRef c
            WHERE c.copiedDataId = cd.copiedDataId
        )
        ORDER BY dateTime DESC
        """
    )
    fun getUncategorizedCopiedDataFlow(): Flow<List<CopiedDataEntity>>

    @Query(
        """
        SELECT cd.* FROM copied_data cd
        WHERE NOT EXISTS (
            SELECT 1 FROM CategoryCopiedDataCrossRef c
            WHERE c.copiedDataId = cd.copiedDataId
        )
        ORDER BY cd.dateTime DESC, cd.copiedDataId DESC
        LIMIT :limit OFFSET :offset
        """
    )
    fun getUncategorizedCopiedDataPageFlow(limit: Int, offset: Int): Flow<List<CopiedDataEntity>>

    @Query(
        """
        SELECT cd.* FROM copied_data cd
        WHERE NOT EXISTS (
            SELECT 1 FROM CategoryCopiedDataCrossRef c
            WHERE c.copiedDataId = cd.copiedDataId
        )
        ORDER BY cd.dateTime DESC, cd.copiedDataId DESC
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun getUncategorizedCopiedDataPage(limit: Int, offset: Int): List<CopiedDataEntity>

    @Query("SELECT * FROM copied_data ORDER BY dateTime DESC")
    suspend fun getAllCopiedData(): List<CopiedDataEntity>

    @Query("SELECT copiedDataId FROM copied_data")
    suspend fun getAllCopiedDataIds(): List<Long>

    @Query("DELETE FROM copied_data WHERE copiedDataId = :id")
    suspend fun deleteRow(id: Long)

    @Query("DELETE FROM CategoryCopiedDataCrossRef WHERE copiedDataId = :id")
    suspend fun removeBindings(id: Long)

    @Transaction
    suspend fun deleteById(id: Long) {
        removeBindings(id)
        deleteRow(id)
    }

    @Query("DELETE FROM copied_data")
    suspend fun deleteAllRows()

    @Query("DELETE FROM CategoryCopiedDataCrossRef")
    suspend fun removeAllBindings()

    @Transaction
    suspend fun deleteAll() {
        removeAllBindings()
        deleteAllRows()
    }

    @Query(
        """
        DELETE FROM copied_data
        WHERE dateTime < :olderThanEpochMillis
          AND NOT EXISTS (
            SELECT 1
            FROM CategoryCopiedDataCrossRef c
            WHERE c.copiedDataId = copied_data.copiedDataId
          )
        """
    )
    suspend fun deleteOlderThan(olderThanEpochMillis: Long)

    @Query(
        """
        DELETE FROM copied_data
        WHERE copiedDataId IN (
            SELECT cd.copiedDataId
            FROM copied_data cd
            WHERE NOT EXISTS (
                SELECT 1 FROM CategoryCopiedDataCrossRef c
                WHERE c.copiedDataId = cd.copiedDataId
            )
        )
        """
    )
    suspend fun deleteUncategorized()
}
