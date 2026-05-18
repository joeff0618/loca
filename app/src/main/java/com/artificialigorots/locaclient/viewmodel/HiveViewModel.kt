package com.artificialigorots.locaclient.viewmodel

import android.app.Application
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.SystemClock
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
import kotlin.math.roundToInt

data class ImageCrop(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f
)

sealed class ScanState {
    object Idle : ScanState()
    data class Analyzing(val startTimeMillis: Long) : ScanState()
    data class Success(
        val imageUri: Uri,
        val summary: ScanSummary,
        val processingTimeSeconds: Double
    ) : ScanState()
    data class Error(val message: String, val processingTimeSeconds: Double? = null) : ScanState()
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

    fun analyzeImage(uri: Uri, crop: ImageCrop = ImageCrop()) {
        _selectedScan.value = null
        val startTimeMillis = SystemClock.elapsedRealtime()
        _scanState.value = ScanState.Analyzing(startTimeMillis)

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val bitmap = uriToBitmap(uri)
                if (bitmap != null) {
                    val analysisBitmap = bitmap.cropForAnalysis(crop)
                    when (val result = analyzer.analyzeImage(
                        bitmap = analysisBitmap,
                        originalImageWidth = bitmap.width,
                        originalImageHeight = bitmap.height
                    )) {
                        is AnalysisResult.Success -> {
                            val processingTimeSeconds = elapsedSecondsSince(startTimeMillis)
                            saveScanResult(
                                bitmap = analysisBitmap,
                                summary = result.summary,
                                processingTimeSeconds = processingTimeSeconds
                            )
                            _scanState.value = ScanState.Success(
                                imageUri = uri,
                                summary = result.summary,
                                processingTimeSeconds = processingTimeSeconds
                            )
                        }
                        is AnalysisResult.Error -> {
                            _scanState.value = ScanState.Error(
                                message = result.message,
                                processingTimeSeconds = elapsedSecondsSince(startTimeMillis)
                            )
                        }
                    }
                } else {
                    _scanState.value = ScanState.Error(
                        message = "Could not load image.",
                        processingTimeSeconds = elapsedSecondsSince(startTimeMillis)
                    )
                }
            } catch (e: Exception) {
                _scanState.value = ScanState.Error(
                    message = e.message ?: "Analysis failed",
                    processingTimeSeconds = elapsedSecondsSince(startTimeMillis)
                )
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

    private suspend fun saveScanResult(
        bitmap: Bitmap,
        summary: ScanSummary,
        processingTimeSeconds: Double
    ) {
        val imagePath = ImageStorageHelper.saveImage(getApplication(), bitmap)
        if (imagePath != null) {
            val record = ScanRecord(
                timestamp = System.currentTimeMillis(),
                imagePath = imagePath,
                cappedCount = summary.cappedCount,
                eggsCount = summary.eggsCount,
                larvaeCount = summary.larvaeCount,
                otherCount = summary.otherCount,
                processingTimeSeconds = processingTimeSeconds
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

    private fun elapsedSecondsSince(startTimeMillis: Long): Double =
        (SystemClock.elapsedRealtime() - startTimeMillis) / 1000.0

    private fun Bitmap.cropForAnalysis(crop: ImageCrop): Bitmap {
        val leftFraction = crop.left.coerceIn(0f, 0.99f)
        val topFraction = crop.top.coerceIn(0f, 0.99f)
        val rightFraction = crop.right.coerceIn(leftFraction + 0.01f, 1f)
        val bottomFraction = crop.bottom.coerceIn(topFraction + 0.01f, 1f)

        val left = (leftFraction * width).roundToInt().coerceIn(0, width - 1)
        val top = (topFraction * height).roundToInt().coerceIn(0, height - 1)
        val cropWidth = ((rightFraction - leftFraction) * width).roundToInt().coerceIn(1, width - left)
        val cropHeight = ((bottomFraction - topFraction) * height).roundToInt().coerceIn(1, height - top)

        if (left == 0 && top == 0 && cropWidth == width && cropHeight == height) return this
        return Bitmap.createBitmap(this, left, top, cropWidth, cropHeight)
    }

    override fun onCleared() {
        super.onCleared()
        analyzer.close()
    }
}
