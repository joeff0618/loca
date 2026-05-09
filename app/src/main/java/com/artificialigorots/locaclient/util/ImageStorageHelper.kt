package com.artificialigorots.locaclient.util

import android.content.Context
import android.graphics.Bitmap
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

object ImageStorageHelper {
    private const val SCANS_DIRECTORY = "scans"

    fun saveImage(context: Context, bitmap: Bitmap): String? {
        val fileName = "${UUID.randomUUID()}.jpg"
        val directory = File(context.filesDir, SCANS_DIRECTORY)
        if (!directory.exists()) {
            directory.mkdirs()
        }

        val file = File(directory, fileName)
        return try {
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
            }
            file.absolutePath
        } catch (e: IOException) {
            e.printStackTrace()
            null
        }
    }

    fun deleteImage(path: String): Boolean {
        val file = File(path)
        return if (file.exists()) {
            file.delete()
        } else {
            false
        }
    }
}
