package com.artificialigorots.locaclient.data.repository

import com.artificialigorots.locaclient.data.local.ScanDao
import com.artificialigorots.locaclient.data.model.ScanRecord
import kotlinx.coroutines.flow.Flow

class ScanRepository(private val scanDao: ScanDao) {
    val allScans: Flow<List<ScanRecord>> = scanDao.getAllScans()

    suspend fun insert(scan: ScanRecord) {
        scanDao.insertScan(scan)
    }

    suspend fun delete(scan: ScanRecord) {
        scanDao.deleteScan(scan)
    }

    suspend fun getScanById(id: Long): ScanRecord? {
        return scanDao.getScanById(id)
    }
}
