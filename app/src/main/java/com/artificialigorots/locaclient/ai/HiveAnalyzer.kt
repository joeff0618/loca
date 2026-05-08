package com.artificialigorots.locaclient.ai

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.support.common.FileUtil
import java.nio.ByteBuffer
import java.nio.ByteOrder
import androidx.core.graphics.scale

data class Detection(
    val cx: Float, val cy: Float, val w: Float, val h: Float,
    val confidence: Float, val classId: Int
)
data class AnalysisResult(
    val cappedCount: Int,
    val eggsCount: Int,
    val larvaeCount: Int,
    val otherCount: Int
) {
    override fun toString(): String {
        return "Scan Complete\nCapped: $cappedCount\nEggs: $eggsCount\nLarvae: $larvaeCount\nOther: $otherCount"
    }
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

class HiveAnalyzer(context: Context) {
    private var interpreter: Interpreter? = null
    private val INPUT_SIZE = 640

    init { loadModel(context) }

    private fun loadModel(context: Context) {
        try {
            val modelBuffer = FileUtil.loadMappedFile(context, "best_float32.tflite")
            val options = Interpreter.Options().apply { numThreads = 2 }
            interpreter = Interpreter(modelBuffer, options)
            val outputShape = interpreter?.getOutputTensor(0)?.shape()
            Log.d("HiveAnalyzer", "Model loaded. Output shape: ${outputShape?.contentToString()}")
            println("Model successfully loaded")
        } catch (e: Exception) {
            println("Error loading model: ${e.message}")
        }
    }

    fun analyzeImage(bitmap: Bitmap): AnalysisResult? {
        if (interpreter == null) return null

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

        // Y
        val outputTensor = interpreter?.getOutputTensor(0)
        val shape = outputTensor?.shape() ?: intArrayOf(1, 8, 8400)
        
        val isTransposed = shape[1] > shape[2] // e.g. [1, 8400, 8]
        val numAnchors = if (isTransposed) shape[1] else shape[2]
        val numFeatures = if (isTransposed) shape[2] else shape[1]

        val output = Array(1) { Array(shape[1]) { FloatArray(shape[2]) } }
        interpreter?.run(byteBuffer, output)

        val confidenceThreshold = 0.25f
        val iouThreshold = 0.45f
        val allDetections = mutableListOf<Detection>()
        var globalMaxConf = 0f

        for (i in 0 until numAnchors) {
            val cx: Float; val cy: Float; val w: Float; val h: Float
            val cappedConf: Float; val eggsConf: Float; val larvesConf: Float; val otherConf: Float

            if (isTransposed) {
                cx = output[0][i][0]; cy = output[0][i][1]; w = output[0][i][2]; h = output[0][i][3]
                if (numFeatures == 9) {
                    val objConf = output[0][i][4]
                    cappedConf = output[0][i][5] * objConf
                    eggsConf = output[0][i][6] * objConf
                    larvesConf = output[0][i][7] * objConf
                    otherConf = output[0][i][8] * objConf
                } else {
                    cappedConf = output[0][i][4]; eggsConf = output[0][i][5]; larvesConf = output[0][i][6]; otherConf = output[0][i][7]
                }
            } else {
                cx = output[0][0][i]; cy = output[0][1][i]; w = output[0][2][i]; h = output[0][3][i]
                if (numFeatures == 9) {
                    val objConf = output[0][4][i]
                    cappedConf = output[0][5][i] * objConf
                    eggsConf = output[0][6][i] * objConf
                    larvesConf = output[0][7][i] * objConf
                    otherConf = output[0][8][i] * objConf
                } else {
                    cappedConf = output[0][4][i]; eggsConf = output[0][5][i]; larvesConf = output[0][6][i]; otherConf = output[0][7][i]
                }
            }

            val maxConf = maxOf(cappedConf, eggsConf, larvesConf, otherConf)
            if (maxConf > globalMaxConf) globalMaxConf = maxConf

            if (maxConf > confidenceThreshold) {
                val classId = when (maxConf) {
                    cappedConf -> 0
                    eggsConf -> 1
                    larvesConf -> 2
                    else -> 3
                }
                Log.d("HiveAnalyzer", "Detection found: classId=$classId, conf=$maxConf at index $i")
                allDetections.add(Detection(cx, cy, w, h, maxConf, classId))
            }
        }

        Log.d("HiveAnalyzer", "Total detections before NMS: ${allDetections.size}, Global Max Conf: $globalMaxConf")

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

        var cappedCount = 0; var eggsCount = 0; var larvaeCount = 0; var otherCount = 0
        for (det in finalDetections) {
            when (det.classId) { 0 -> cappedCount++; 1 -> eggsCount++; 2 -> larvaeCount++; 3 -> otherCount++ }
        }

        Log.d("HiveAnalyzer", "Final counts: Capped=$cappedCount, Eggs=$eggsCount, Larvae=$larvaeCount, Other=$otherCount")
        return AnalysisResult(cappedCount, eggsCount, larvaeCount, otherCount)
    }

    fun close() { interpreter?.close() }
}