package com.artificialigorots.locaclient.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.Log
import androidx.core.graphics.createBitmap
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.support.common.FileUtil
import java.nio.ByteBuffer
import java.nio.ByteOrder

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

private const val TAG = "HiveAnalyzer"
private const val INPUT_SIZE = 640
private const val CLASS_CAPPED = 0
private const val CLASS_EGGS = 1
private const val CLASS_LARVAE = 2
private const val CLASS_OTHER = 3
private const val MIN_VALID_DETECTIONS = 1
private const val MIN_MEAN_LUMINANCE = 15f
private const val MAX_MEAN_LUMINANCE = 245f
private const val MIN_LUMINANCE_STD_DEV = 8f
private const val MIN_EDGE_ACTIVITY = 1.5f

private data class ImageQuality(
    val meanLuminance: Float,
    val luminanceStdDev: Float,
    val edgeActivity: Float
) {
    val isUsable: Boolean
        get() = meanLuminance in MIN_MEAN_LUMINANCE..MAX_MEAN_LUMINANCE &&
            luminanceStdDev >= MIN_LUMINANCE_STD_DEV &&
            edgeActivity >= MIN_EDGE_ACTIVITY

    val rejectionReason: String
        get() = when {
            meanLuminance < MIN_MEAN_LUMINANCE -> "The image is too dark for reliable cell detection."
            meanLuminance > MAX_MEAN_LUMINANCE -> "The image is overexposed for reliable cell detection."
            luminanceStdDev < MIN_LUMINANCE_STD_DEV -> "The image has too little contrast for reliable cell detection."
            edgeActivity < MIN_EDGE_ACTIVITY -> "The image is too blurry or lacks cell detail."
            else -> "The image quality is too low for reliable cell detection."
        }
}

internal data class PostProcessingConfig(
    val confidenceThresholds: FloatArray = floatArrayOf(0.35f, 0.40f, 0.40f, 0.35f),
    val minClassMargin: Float = 0.02f,
    val iouThreshold: Float = 0.45f,
    val minBoxSize: Float = 1f,
    val maxBoxSize: Float = 220f,
    val minAspectRatio: Float = 0.35f,
    val maxAspectRatio: Float = 2.85f,
    val maxDetections: Int = 500
) {
    init {
        require(confidenceThresholds.size == 4) { "Expected 4 class thresholds." }
    }
}

internal data class DetectionSummary(
    val scanSummary: ScanSummary,
    val detections: List<Detection>
) {
    val averageConfidence: Float
        get() = if (detections.isEmpty()) 0f else detections.sumOf { it.confidence.toDouble() }.toFloat() / detections.size

    val isValidHiveScan: Boolean
        get() = detections.size >= MIN_VALID_DETECTIONS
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
    return summarizeDetectionsWithDiagnostics(output).scanSummary
}

internal fun summarizeDetections(
    output: Array<Array<FloatArray>>,
    confidenceThreshold: Float
): ScanSummary {
    return summarizeDetectionsWithDiagnostics(
        output,
        PostProcessingConfig(confidenceThresholds = FloatArray(4) { confidenceThreshold })
    ).scanSummary
}

internal fun summarizeDetectionsWithDiagnostics(
    output: Array<Array<FloatArray>>,
    config: PostProcessingConfig = PostProcessingConfig()
): DetectionSummary {
    val allDetections = mutableListOf<Detection>()
    val candidateCount = output[0][0].size

    for (i in 0 until candidateCount) {
        val classScores = floatArrayOf(
            output[0][4][i],
            output[0][5][i],
            output[0][6][i],
            output[0][7][i]
        )
        val bestClass = classScores.indices.maxBy { classScores[it] }
        val bestScore = classScores[bestClass]
        val secondBestScore = classScores
            .filterIndexed { index, _ -> index != bestClass }
            .maxOrNull() ?: 0f

        val cx = output[0][0][i]
        val cy = output[0][1][i]
        val w = output[0][2][i]
        val h = output[0][3][i]

        if (
            bestScore >= config.confidenceThresholds[bestClass] &&
            bestScore - secondBestScore >= config.minClassMargin &&
            isReasonableCellBox(cx, cy, w, h, config)
        ) {
            allDetections.add(Detection(cx, cy, w, h, bestScore, bestClass))
        }
    }

    allDetections.sortByDescending { it.confidence }
    val finalDetections = mutableListOf<Detection>()
    for (detection in allDetections) {
        var isDuplicate = false
        for (finalDet in finalDetections) {
            if (detection.classId == finalDet.classId && calculateIoU(detection, finalDet) > config.iouThreshold) {
                isDuplicate = true
                break
            }
        }
        if (!isDuplicate) finalDetections.add(detection)
        if (finalDetections.size >= config.maxDetections) break
    }

    var cappedCount = 0
    var eggsCount = 0
    var larvaeCount = 0
    var otherCount = 0
    for (det in finalDetections) {
        when (det.classId) {
            CLASS_CAPPED -> cappedCount++
            CLASS_EGGS -> eggsCount++
            CLASS_LARVAE -> larvaeCount++
            CLASS_OTHER -> otherCount++
        }
    }

    return DetectionSummary(
        scanSummary = ScanSummary(
            cappedCount = cappedCount,
            eggsCount = eggsCount,
            larvaeCount = larvaeCount,
            otherCount = otherCount
        ),
        detections = finalDetections
    )
}

class HiveAnalyzer(context: Context) {
    private var interpreter: Interpreter? = null

    init { loadModel(context) }

    private fun loadModel(context: Context) {
        try {
            val modelBuffer = FileUtil.loadMappedFile(context, "best_float32.tflite")
            val options = Interpreter.Options().apply { numThreads = 2 }
            interpreter = Interpreter(modelBuffer, options)
            val inputShape = interpreter?.getInputTensor(0)?.shape()?.contentToString()
            val outputShape = interpreter?.getOutputTensor(0)?.shape()?.contentToString()
            Log.d(TAG, "Model loaded. inputShape=$inputShape outputShape=$outputShape")
        } catch (e: Exception) {
            Log.e(TAG, "Error loading model", e)
        }
    }

    fun analyzeImage(bitmap: Bitmap): AnalysisResult {
        val localInterpreter = interpreter ?: return AnalysisResult.Error("Model not loaded.")

        val imageQuality = bitmap.evaluateImageQuality()
        if (!imageQuality.isUsable) {
            Log.d(
                TAG,
                "Rejected image quality mean=${imageQuality.meanLuminance} " +
                    "stdDev=${imageQuality.luminanceStdDev} edge=${imageQuality.edgeActivity}"
            )
            return AnalysisResult.Error(imageQuality.rejectionReason)
        }

        val resizedBitmap = bitmap.letterbox(INPUT_SIZE)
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

        return try {
            val outputShape = localInterpreter.getOutputTensor(0).shape()
            byteBuffer.rewind()
            val normalizedOutput = when {
                outputShape.size == 3 && outputShape[0] == 1 && outputShape[1] == 8 -> {
                    val output = Array(1) { Array(8) { FloatArray(outputShape[2]) } }
            localInterpreter.run(byteBuffer, output)
            output
        }
                outputShape.size == 3 && outputShape[0] == 1 && outputShape[2] == 8 -> {
                    val rawOutput = Array(1) { Array(outputShape[1]) { FloatArray(8) } }
                    localInterpreter.run(byteBuffer, rawOutput)
                    transposeOutput(rawOutput)
                }
                else -> {
                    Log.e(TAG, "Unsupported output shape: ${outputShape.contentToString()}")
                    return AnalysisResult.Error("Unsupported model output shape.")
                }
            }

            logOutputStats(outputShape, normalizedOutput)

            val detectionSummary = summarizeDetectionsWithDiagnostics(normalizedOutput)

            Log.d(
                TAG,
                "Detection parse result total=${detectionSummary.scanSummary.totalCells} " +
                    "avgConfidence=${detectionSummary.averageConfidence} " +
                    "validHive=${detectionSummary.isValidHiveScan}"
            )

            if (!detectionSummary.isValidHiveScan) {
                AnalysisResult.Error("No reliable hive cells detected. Try a clearer image or move slightly closer to the comb.")
            } else {
                AnalysisResult.Success(detectionSummary.scanSummary)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Inference failed", e)
            AnalysisResult.Error("Inference failed: ${e.message ?: "Unknown error"}")
        }
    }

    fun close() { interpreter?.close() }
}

private fun transposeOutput(rawOutput: Array<Array<FloatArray>>): Array<Array<FloatArray>> {
    val candidateCount = rawOutput[0].size
    val normalized = Array(1) { Array(8) { FloatArray(candidateCount) } }
    for (candidateIndex in 0 until candidateCount) {
        for (channelIndex in 0 until 8) {
            normalized[0][channelIndex][candidateIndex] = rawOutput[0][candidateIndex][channelIndex]
        }
    }
    return normalized
}

private fun logOutputStats(
    outputShape: IntArray,
    output: Array<Array<FloatArray>>
) {
    val candidateCount = output[0][0].size
    val cappedMax = output[0][4].maxOrNull() ?: 0f
    val eggsMax = output[0][5].maxOrNull() ?: 0f
    val larvaeMax = output[0][6].maxOrNull() ?: 0f
    val otherMax = output[0][7].maxOrNull() ?: 0f
    val cappedMin = output[0][4].minOrNull() ?: 0f
    val eggsMin = output[0][5].minOrNull() ?: 0f
    val larvaeMin = output[0][6].minOrNull() ?: 0f
    val otherMin = output[0][7].minOrNull() ?: 0f

    Log.d(
        TAG,
        "Output shape=${outputShape.contentToString()} candidates=$candidateCount " +
            "capped=[$cappedMin,$cappedMax] eggs=[$eggsMin,$eggsMax] " +
            "larvae=[$larvaeMin,$larvaeMax] other=[$otherMin,$otherMax]"
    )
}

private fun isReasonableCellBox(
    cx: Float,
    cy: Float,
    w: Float,
    h: Float,
    config: PostProcessingConfig
): Boolean {
    if (cx !in 0f..INPUT_SIZE.toFloat() || cy !in 0f..INPUT_SIZE.toFloat()) return false
    if (w < config.minBoxSize || h < config.minBoxSize) return false
    if (w > config.maxBoxSize || h > config.maxBoxSize) return false

    val aspectRatio = w / h
    return aspectRatio in config.minAspectRatio..config.maxAspectRatio
}

private fun Bitmap.letterbox(size: Int): Bitmap {
    val output = createBitmap(size, size)
    val canvas = Canvas(output)
    canvas.drawColor(Color.rgb(114, 114, 114))

    val scale = minOf(size.toFloat() / width, size.toFloat() / height)
    val scaledWidth = width * scale
    val scaledHeight = height * scale
    val left = (size - scaledWidth) / 2f
    val top = (size - scaledHeight) / 2f
    val destRect = RectF(left, top, left + scaledWidth, top + scaledHeight)

    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    canvas.drawBitmap(this, null, destRect, paint)
    return output
}

private fun Bitmap.evaluateImageQuality(): ImageQuality {
    val stepX = maxOf(1, width / 96)
    val stepY = maxOf(1, height / 96)
    var count = 0
    var sum = 0.0
    var sumSquares = 0.0
    var edgeSum = 0.0
    var edgeCount = 0

    var y = 0
    while (y < height) {
        var x = 0
        while (x < width) {
            val luminance = getPixel(x, y).luminance()
            sum += luminance
            sumSquares += luminance * luminance
            count++

            val rightX = x + stepX
            val bottomY = y + stepY
            if (rightX < width) {
                edgeSum += kotlin.math.abs(luminance - getPixel(rightX, y).luminance())
                edgeCount++
            }
            if (bottomY < height) {
                edgeSum += kotlin.math.abs(luminance - getPixel(x, bottomY).luminance())
                edgeCount++
            }
            x += stepX
        }
        y += stepY
    }

    val mean = (sum / count).toFloat()
    val variance = (sumSquares / count) - (mean * mean)
    val stdDev = kotlin.math.sqrt(maxOf(0.0, variance)).toFloat()
    val edgeActivity = if (edgeCount == 0) 0f else (edgeSum / edgeCount).toFloat()
    return ImageQuality(mean, stdDev, edgeActivity)
}

private fun Int.luminance(): Double {
    val red = (this shr 16) and 0xFF
    val green = (this shr 8) and 0xFF
    val blue = this and 0xFF
    return 0.299 * red + 0.587 * green + 0.114 * blue
}
