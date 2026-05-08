package com.artificialigorots.locaclient.viewmodel

import android.app.Application
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.artificialigorots.locaclient.ai.HiveAnalyzer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed class ScanState {
    object Idle : ScanState()
    object Analyzing : ScanState()
    data class Success(val imageUri: Uri, val rawResults: String) : ScanState()
    data class Error(val message: String) : ScanState()
}

class HiveViewModel(application: Application) : AndroidViewModel(application) {
    private val analyzer = HiveAnalyzer(application)
    private val _scanState = MutableStateFlow<ScanState>(ScanState.Idle)
    val scanState = _scanState.asStateFlow()

    fun analyzeImage(uri: Uri) {
        _scanState.value = ScanState.Analyzing

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val bitmap = uriToBitmap(uri)
                if (bitmap != null) {
                    val finalResults = analyzer.analyzeImage(bitmap)
                    _scanState.value = ScanState.Success(uri, finalResults)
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