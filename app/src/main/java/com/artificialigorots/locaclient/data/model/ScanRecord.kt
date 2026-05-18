package com.artificialigorots.locaclient.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "scan_records")
data class ScanRecord(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val timestamp: Long,
    val imagePath: String,
    val cappedCount: Int,
    val eggsCount: Int,
    val larvaeCount: Int,
    val otherCount: Int,
    val processingTimeSeconds: Double = 0.0
)
