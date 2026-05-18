package com.artificialigorots.locaclient.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.artificialigorots.locaclient.data.model.ScanRecord
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class ScanDaoTest {
    private lateinit var scanDao: ScanDao
    private lateinit var db: AppDatabase

    @Before
    fun createDb() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        scanDao = db.scanDao()
    }

    @After
    @Throws(IOException::class)
    fun closeDb() {
        db.close()
    }

    @Test
    @Throws(Exception::class)
    fun writeScanAndReadInList() = runBlocking {
        val scan = ScanRecord(
            timestamp = 123456789L,
            imagePath = "/path/to/image",
            cappedCount = 10,
            eggsCount = 5,
            larvaeCount = 2,
            otherCount = 1,
            processingTimeSeconds = 1.25
        )
        scanDao.insertScan(scan)
        val allScans = scanDao.getAllScans().first()
        assertEquals(allScans[0].cappedCount, 10)
        assertEquals(1.25, allScans[0].processingTimeSeconds, 0.001)
    }
}
