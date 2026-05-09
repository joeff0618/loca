package com.artificialigorots.locaclient.ai

import android.content.Context
import android.graphics.Bitmap
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.support.common.FileUtil
import java.nio.ByteBuffer
import java.nio.ByteOrder
import androidx.core.graphics.scale

data class Detection(
    val cx: Float, val cy: Float, val w: Float, val h: Float,
    val confidence: Float, val classId: Int
)

data class ScanSummary(
    val cappedCount: Int,
    val eggsCount: Int,
    val larvaeCount: Int,
    val otherCount: Int
) {
    val totalCells: Int
        get() = cappedCount + eggsCount + larvaeCount + otherCount

    val broodCells: Int
        get() = cappedCount + eggsCount + larvaeCount

    val broodRatio: Float
        get() = if (totalCells == 0) 0f else broodCells.toFloat() / totalCells

    val cappedRatio: Float
        get() = if (broodCells == 0) 0f else cappedCount.toFloat() / broodCells

    val larvaeRatio: Float
        get() = if (broodCells == 0) 0f else larvaeCount.toFloat() / broodCells

    val healthStatus: String
        get() = when {
            totalCells == 0 -> "No cells detected"
            otherCount >= broodCells -> "Needs review"
            broodRatio >= 0.75f && cappedCount >= eggsCount -> "Healthy"
            broodRatio >= 0.50f -> "Monitor"
            else -> "Needs attention"
        }

    val healthReason: String
        get() = when {
            totalCells == 0 -> "The model did not find enough cells to score this frame."
            otherCount >= broodCells -> "Non-brood cells dominate this scan, so the hive should be checked manually."
            broodRatio >= 0.75f && cappedCount >= eggsCount -> "Brood cells dominate the scan and capped brood is leading."
            broodRatio >= 0.50f -> "Brood is present, but the distribution is mixed."
            else -> "Brood detection is low relative to other cells."
        }

    fun percent(value: Int, total: Int = totalCells): Int =
        if (total == 0) 0 else ((value.toFloat() / total) * 100).toInt()

    fun toDisplayText(): String =
        "Scan Complete\nCapped: $cappedCount\nEggs: $eggsCount\nLarvae: $larvaeCount\nOther: $otherCount"
}

sealed class AnalysisResult {
    data class Success(val summary: ScanSummary) : AnalysisResult()
    data class Error(val message: String) : AnalysisResult()
}

fun calculateIoU(box1: Detection, box2: Detection): Float {
    val x1 = maxOf(box1.cx - box1.w / 2, box2.cx - box2.w / 2)
    val y1 = maxOf(box1.cy - box1.h / 2, box2.cy - box2.h / 2)
    val x2 = minOf(box1.cx + box1.w / 2, box2.cx + box2.w / 2)
    val y2 = minOf(box1.cy + box1.h / 2, box2.cy + box2.h / 2)

    val intersectionArea = maxOf(0f, x2 - x1) * maxOf(0f, y2 - y1)
    val box1Area = box1.w * box1.h
    val box2Area = box2.w * box2.h
    val unionArea = box1Area + box2Area - intersectionArea
    return if (unionArea > 0) intersectionArea / unionArea else 0f
}

internal fun summarizeDetections(output: Array<Array<FloatArray>>): ScanSummary {
    val confidenceThreshold = 0.40f
    val iouThreshold = 0.45f
    val allDetections = mutableListOf<Detection>()

    for (i in 0 until 8400) {
        val cappedConf = output[0][4][i]
        val eggsConf = output[0][5][i]
        val larvaeConf = output[0][6][i]
        val otherConf = output[0][7][i]

        val maxConf = maxOf(cappedConf, eggsConf, larvaeConf, otherConf)

        if (maxConf > confidenceThreshold) {
            val classId = when (maxConf) {
                cappedConf -> 0
                eggsConf -> 1
                larvaeConf -> 2
                else -> 3
            }
            val cx = output[0][0][i]
            val cy = output[0][1][i]
            val w = output[0][2][i]
            val h = output[0][3][i]
            allDetections.add(Detection(cx, cy, w, h, maxConf, classId))
        }
    }

    allDetections.sortByDescending { it.confidence }
    val finalDetections = mutableListOf<Detection>()
    for (detection in allDetections) {
        var isDuplicate = false
        for (finalDet in finalDetections) {
            if (detection.classId == finalDet.classId && calculateIoU(detection, finalDet) > iouThreshold) {
                isDuplicate = true
                break
            }
        }
        if (!isDuplicate) finalDetections.add(detection)
    }

    var cappedCount = 0
    var eggsCount = 0
    var larvaeCount = 0
    var otherCount = 0
    for (det in finalDetections) {
        when (det.classId) {
            0 -> cappedCount++
            1 -> eggsCount++
            2 -> larvaeCount++
            3 -> otherCount++
        }
    }

    return ScanSummary(
        cappedCount = cappedCount,
        eggsCount = eggsCount,
        larvaeCount = larvaeCount,
        otherCount = otherCount
    )
}

class HiveAnalyzer(context: Context) {
    private var interpreter: Interpreter? = null
    private val INPUT_SIZE = 640

    init { loadModel(context) }

    private fun loadModel(context: Context) {
        try {
            val modelBuffer = FileUtil.loadMappedFile(context, "best_float32.tflite")
            val options = Interpreter.Options().apply { numThreads = 2 }
            interpreter = Interpreter(modelBuffer, options)
            println("Model successfully loaded")
        } catch (e: Exception) {
            println("Error loading model: ${e.message}")
        }
    }

    fun analyzeImage(bitmap: Bitmap): AnalysisResult {
        val localInterpreter = interpreter ?: return AnalysisResult.Error("Model not loaded.")

        val resizedBitmap = bitmap.scale(INPUT_SIZE, INPUT_SIZE)
        val byteBuffer = ByteBuffer.allocateDirect(4 * 3 * INPUT_SIZE * INPUT_SIZE)
        byteBuffer.order(ByteOrder.nativeOrder())

        val intValues = IntArray(INPUT_SIZE * INPUT_SIZE)
        resizedBitmap.getPixels(intValues, 0, resizedBitmap.width, 0, 0, resizedBitmap.width, resizedBitmap.height)

        var pixel = 0
        for (i in 0 until INPUT_SIZE) {
            for (j in 0 until INPUT_SIZE) {
                val pixelValue = intValues[pixel++]
                byteBuffer.putFloat(((pixelValue shr 16) and 0xFF) / 255.0f)
                byteBuffer.putFloat(((pixelValue shr 8) and 0xFF) / 255.0f)
                byteBuffer.putFloat((pixelValue and 0xFF) / 255.0f)
            }
        }

        val output = Array(1) { Array(8) { FloatArray(8400) } }
        return try {
            localInterpreter.run(byteBuffer, output)
            AnalysisResult.Success(summarizeDetections(output))
        } catch (e: Exception) {
            AnalysisResult.Error("Inference failed: ${e.message ?: "Unknown error"}")
        }
    }

    fun close() { interpreter?.close() }
}
