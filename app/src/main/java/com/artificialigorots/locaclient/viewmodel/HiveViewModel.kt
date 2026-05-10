package com.artificialigorots.locaclient.viewmodel

import android.app.Application
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.artificialigorots.locaclient.ai.AnalysisResult
import com.artificialigorots.locaclient.ai.HiveAnalyzer
import com.artificialigorots.locaclient.ai.ScanSummary
import com.artificialigorots.locaclient.data.local.AppDatabase
import com.artificialigorots.locaclient.data.model.ScanRecord
import com.artificialigorots.locaclient.data.repository.ScanRepository
import com.artificialigorots.locaclient.util.ImageStorageHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed class ScanState {
    object Idle : ScanState()
    object Analyzing : ScanState()
    data class Success(val imageUri: Uri, val summary: ScanSummary) : ScanState()
    data class Error(val message: String) : ScanState()
}

class HiveViewModel(application: Application) : AndroidViewModel(application) {
    private val analyzer = HiveAnalyzer(application)
    private val repository: ScanRepository
    private val _scanState = MutableStateFlow<ScanState>(ScanState.Idle)
    val scanState = _scanState.asStateFlow()
    val scanHistory by lazy {
        repository.allScans.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )
    }
    private val _selectedScan = MutableStateFlow<ScanRecord?>(null)
    val selectedScan = _selectedScan.asStateFlow()

    init {
        val database = AppDatabase.getDatabase(application)
        repository = ScanRepository(database.scanDao())
    }

    fun analyzeImage(uri: Uri) {
        _selectedScan.value = null
        _scanState.value = ScanState.Analyzing

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val bitmap = uriToBitmap(uri)
                if (bitmap != null) {
                    when (val result = analyzer.analyzeImage(bitmap)) {
                        is AnalysisResult.Success -> {
                            // save image and result locally
                            saveScanResult(bitmap, result.summary)
                            _scanState.value = ScanState.Success(uri, result.summary)
                        }
                        is AnalysisResult.Error -> {
                            _scanState.value = ScanState.Error(result.message)
                        }
                    }
                } else {
                    _scanState.value = ScanState.Error("Could not load image.")
                }
            } catch (e: Exception) {
                _scanState.value = ScanState.Error(e.message ?: "Analysis failed")
            }
        }
    }

    fun selectScan(scan: ScanRecord) {
        _selectedScan.value = scan
        _scanState.value = ScanState.Idle
    }

    fun clearSelectedScan() {
        _selectedScan.value = null
    }

    private suspend fun saveScanResult(bitmap: Bitmap, summary: ScanSummary) {
        val imagePath = ImageStorageHelper.saveImage(getApplication(), bitmap)
        if (imagePath != null) {
            val record = ScanRecord(
                timestamp = System.currentTimeMillis(),
                imagePath = imagePath,
                cappedCount = summary.cappedCount,
                eggsCount = summary.eggsCount,
                larvaeCount = summary.larvaeCount,
                otherCount = summary.otherCount
            )
            repository.insert(record)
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
