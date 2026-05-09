package com.artificialigorots.locaclient.data.local

import androidx.room.*
import com.artificialigorots.locaclient.data.model.ScanRecord
import kotlinx.coroutines.flow.Flow

@Dao
interface ScanDao {
    @Insert
    suspend fun insertScan(scan: ScanRecord): Long

    @Query("SELECT * FROM scan_records ORDER BY timestamp DESC")
    fun getAllScans(): Flow<List<ScanRecord>>

    @Query("SELECT * FROM scan_records WHERE id = :id")
    suspend fun getScanById(id: Long): ScanRecord?

    @Delete
    suspend fun deleteScan(scan: ScanRecord)
}
