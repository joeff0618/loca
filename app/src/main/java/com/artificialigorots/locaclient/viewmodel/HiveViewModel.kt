package com.artificialigorots.locaclient.viewmodel

import android.app.Application
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.artificialigorots.locaclient.ai.AnalysisResult
import com.artificialigorots.locaclient.ai.HiveAnalyzer
import com.artificialigorots.locaclient.data.local.AppDatabase
import com.artificialigorots.locaclient.data.model.ScanRecord
import com.artificialigorots.locaclient.data.repository.ScanRepository
import com.artificialigorots.locaclient.util.ImageStorageHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed class ScanState {
    object Idle : ScanState()
    object Analyzing : ScanState()
    data class Success(val imageUri: Uri, val results: AnalysisResult) : ScanState()
    data class Error(val message: String) : ScanState()
}

class HiveViewModel(application: Application) : AndroidViewModel(application) {
    private val analyzer = HiveAnalyzer(application)
    private val repository: ScanRepository
    private val _scanState = MutableStateFlow<ScanState>(ScanState.Idle)
    val scanState = _scanState.asStateFlow()

    init {
        val database = AppDatabase.getDatabase(application)
        repository = ScanRepository(database.scanDao())
    }

    fun analyzeImage(uri: Uri) {
        Log.d("HiveViewModel", "Analyzing image: $uri")
        _scanState.value = ScanState.Analyzing

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val bitmap = uriToBitmap(uri)
                if (bitmap != null) {
                    Log.d("HiveViewModel", "Bitmap loaded: ${bitmap.width}x${bitmap.height}")
                    val finalResults = analyzer.analyzeImage(bitmap)
                    if (finalResults != null) {
                        Log.d("HiveViewModel", "Analysis success: $finalResults")
                        // Save image and result
                        val imagePath = ImageStorageHelper.saveImage(getApplication(), bitmap)
                        if (imagePath != null) {
                            val record = ScanRecord(
                                timestamp = System.currentTimeMillis(),
                                imagePath = imagePath,
                                cappedCount = finalResults.cappedCount,
                                eggsCount = finalResults.eggsCount,
                                larvaeCount = finalResults.larvaeCount,
                                otherCount = finalResults.otherCount
                            )
                            repository.insert(record)
                        }
                        _scanState.value = ScanState.Success(uri, finalResults)
                    } else {
                        _scanState.value = ScanState.Error("Analysis failed or model not loaded.")
                    }
                } else {
                    _scanState.value = ScanState.Error("Could not load image.")
                }
            } catch (e: Exception) {
                _scanState.value = ScanState.Error(e.message ?: "Analysis failed")
            }
        }
    }

    private fun uriToBitmap(uri: Uri): Bitmap? {
        val context = getApplication<Application>()
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val source = ImageDecoder.createSource(context.contentResolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.isMutableRequired = true
                }
            } else {
                @Suppress("DEPRECATION")
                MediaStore.Images.Media.getBitmap(context.contentResolver, uri)
            }
        } catch (e: Exception) { null }
    }

    override fun onCleared() {
        super.onCleared()
        analyzer.close()
    }
}