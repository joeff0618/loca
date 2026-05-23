package com.artificialigorots.locaclient.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.support.common.FileUtil
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.io.File
import java.io.FileOutputStream
import java.lang.StringBuilder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
            broodRatio >= 0.20f -> "Monitor"
            else -> "Needs attention: Spotty Brood"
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
private const val DEBUG = true
private const val DEBUG_COMPARE_PIPELINES = true
private const val BOX_CHANNEL_COUNT = 4
private const val EXPECTED_YOLO_CHANNEL_COUNT = BOX_CHANNEL_COUNT + 4
private const val EXPECTED_YOLO_640_CANDIDATE_COUNT = 8400
private const val STRICT_CONFIDENCE_THRESHOLD = 0.04f
private const val HIGH_CONFIDENCE_THRESHOLD = 0.50f
private const val TILE_SIZE = 640
private const val TILE_OVERLAP = 128
private const val TILE_STRIDE = TILE_SIZE - TILE_OVERLAP
private const val NMS_IOU_THRESHOLD = 0.45f
private const val MIN_RECOMMENDED_IMAGE_SIDE = 640
private val DEBUG_THRESHOLD_SWEEP_THRESHOLDS = floatArrayOf(0.05f, 0.10f, 0.20f, 0.30f, 0.40f, 0.50f, 0.60f)

// Confirmed from best_float32.tflite embedded metadata.json:
// names: {"0":"capped","1":"eggs","2":"larves","3":"other"}.
// TODO: Verify whether "larves" is a training YAML typo for the biological class "larvae".
private val MODEL_CLASS_NAMES = listOf("capped", "eggs", "larves", "other")
private val CLASS_NAMES = listOf("capped", "eggs", "larvae", "other")
private val OVERLAY_LABELS = listOf("capped", "egg", "larvae", "other")
private val OVERLAY_COLORS = intArrayOf(
    0xFF6D4C41.toInt(),
    0xFF00897B.toInt(),
    0xFF3949AB.toInt(),
    0xFF757575.toInt()
)

private enum class YoloOutputLayout {
    CHANNELS_FIRST,
    DETECTIONS_FIRST
}

private enum class YoloCoordinateMode {
    NORMALIZED_0_TO_1,
    PIXELS_0_TO_640,
    UNKNOWN_SCALE
}

private data class YoloOutputInfo(
    val layout: YoloOutputLayout,
    val candidateCount: Int,
    val channelCount: Int
)

private data class YoloCandidate(
    val cx: Float,
    val cy: Float,
    val w: Float,
    val h: Float,
    val rawClassScores: FloatArray,
    val classScores: FloatArray
)

private data class DecodedYoloCandidate(
    val raw: YoloCandidate,
    val cx: Float,
    val cy: Float,
    val w: Float,
    val h: Float
)

private data class ImageTile(
    val bitmap: Bitmap,
    val left: Int,
    val top: Int,
    val contentWidth: Int,
    val contentHeight: Int,
    val index: Int
)

private data class DetectionExtractionStats(
    val detections: List<Detection>,
    val candidateCount: Int,
    val rawClassCountsBeforeThreshold: IntArray,
    val classCountsAfterThreshold: IntArray,
    val rawTensorRows: List<DebugExportRow> = emptyList(),
    val detectionRowsAfterThreshold: List<DebugDetectionRow> = emptyList()
)

private data class DebugExportRow(
    val tileIndex: Int,
    val tileOriginX: Int,
    val tileOriginY: Int,
    val candidateIndex: Int,
    val rawCx: Float,
    val rawCy: Float,
    val rawW: Float,
    val rawH: Float,
    val decodedX1: Float,
    val decodedY1: Float,
    val decodedX2: Float,
    val decodedY2: Float,
    val fullImageX1: Float,
    val fullImageY1: Float,
    val fullImageX2: Float,
    val fullImageY2: Float,
    val rawCappedScore: Float,
    val rawEggsScore: Float,
    val rawLarvaeScore: Float,
    val rawOtherScore: Float,
    val cappedScore: Float,
    val eggsScore: Float,
    val larvaeScore: Float,
    val otherScore: Float,
    val selectedClassId: Int,
    val selectedClassName: String,
    val selectedConfidence: Float,
    val useSigmoidScores: Boolean,
    val coordinateMode: YoloCoordinateMode
)

private data class DebugDetectionRow(
    val detection: Detection,
    val row: DebugExportRow
)

private data class PipelineDebugStats(
    val label: String,
    val inputShape: String,
    val outputShape: String,
    val outputLayout: YoloOutputLayout,
    val candidateCount: Int,
    val confidenceThreshold: Float,
    val rawClassCountsBeforeThreshold: IntArray,
    val classCountsAfterThreshold: IntArray,
    val classCountsBeforeNms: IntArray,
    val classCountsAfterNms: IntArray,
    val detectionsBeforeNms: List<Detection>,
    val detectionsAfterNms: List<Detection>,
    val summary: ScanSummary,
    val elapsedMillis: Long,
    val thresholdSweep: List<ThresholdSweepStats> = emptyList()
)

private data class ThresholdSweepStats(
    val threshold: Float,
    val detectionsAfterThreshold: Int,
    val detectionsAfterNms: Int,
    val cappedCount: Int,
    val eggsCount: Int,
    val larvaeCount: Int,
    val otherCount: Int
) {
    val totalCount: Int
        get() = cappedCount + eggsCount + larvaeCount + otherCount
}

private data class MutableThresholdSweep(
    val threshold: Float,
    val detections: MutableList<Detection> = mutableListOf()
)

private data class SuppressedDetection(
    val detection: Detection,
    val suppressor: Detection,
    val iou: Float
)

private data class NmsDebugResult(
    val keptDetections: List<Detection>,
    val suppressedDetections: List<SuppressedDetection>,
    val invalidDetections: List<Detection>
)

internal fun calculateIoU(box1: Detection, box2: Detection): Float {
    if (!box1.hasValidBox() || !box2.hasValidBox()) return 0f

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

internal fun nonMaxSuppression(
    detections: List<Detection>,
    iouThreshold: Float = NMS_IOU_THRESHOLD
): List<Detection> {
    val finalDetections = mutableListOf<Detection>()
    val validDetections = detections
        .filter { it.hasValidBox() }
        .sortedByDescending { it.confidence }

    validDetections.forEach { detection ->
        val overlapsExisting = finalDetections.any { finalDet ->
            calculateIoU(detection, finalDet) > iouThreshold
        }
        if (!overlapsExisting) finalDetections.add(detection)
    }

    return finalDetections
}

internal fun classAwareNms(
    detections: List<Detection>,
    iouThreshold: Float = NMS_IOU_THRESHOLD
): List<Detection> {
    val validDetections = detections.filter { it.hasValidBox() }
    val finalDetections = validDetections
        .groupBy { it.classId }
        .values
        .flatMap { classDetections ->
            nonMaxSuppression(classDetections, iouThreshold)
        }
        .sortedByDescending { it.confidence }

    debugLog(
        "Class-aware NMS input=${detections.size} valid=${validDetections.size} " +
            "removedInvalid=${detections.size - validDetections.size} " +
            "removedByNms=${validDetections.size - finalDetections.size} output=${finalDetections.size} " +
            "iouThreshold=$iouThreshold"
    )

    return finalDetections
}

internal fun summarizeDetections(output: Array<Array<FloatArray>>): ScanSummary {
    return summarizeDetections(
        output,
        confidenceThreshold = STRICT_CONFIDENCE_THRESHOLD,
        useSigmoidScores = false
    )
}

internal fun summarizeDetections(
    output: Array<Array<FloatArray>>,
    confidenceThreshold: Float,
    useSigmoidScores: Boolean
): ScanSummary {
    val allDetections = extractDetections(
        output = output,
        confidenceThreshold = confidenceThreshold,
        useSigmoidScores = useSigmoidScores,
        offsetX = 0,
        offsetY = 0,
        validWidth = TILE_SIZE,
        validHeight = TILE_SIZE,
        imageWidth = TILE_SIZE,
        imageHeight = TILE_SIZE,
        label = "single output",
        tileIndex = 0
    )
    val finalDetections = applyNms(allDetections)
    return summarizeFinalDetections(
        finalDetections = finalDetections,
        confidenceThreshold = confidenceThreshold,
        useSigmoidScores = useSigmoidScores
    )
}

class HiveAnalyzer(context: Context) {
    private val appContext = context.applicationContext
    private var interpreter: Interpreter? = null

    init { loadModel(context) }

    private fun loadModel(context: Context) {
        try {
            val modelBuffer = FileUtil.loadMappedFile(context, "best_float32.tflite")
            val options = Interpreter.Options().apply { numThreads = 2 }
            interpreter = Interpreter(modelBuffer, options)
            val inputShape = interpreter?.getInputTensor(0)?.shape()?.contentToString()
            val outputShape = interpreter?.getOutputTensor(0)?.shape()?.contentToString()
            debugLog("Model loaded. inputShape=$inputShape outputShape=$outputShape")
            logClassMapping()
        } catch (e: Exception) {
            Log.e(TAG, "Error loading model", e)
        }
    }

    fun analyzeImage(
        bitmap: Bitmap,
        originalImageWidth: Int = bitmap.width,
        originalImageHeight: Int = bitmap.height
    ): AnalysisResult {
        val localInterpreter = interpreter ?: return AnalysisResult.Error("Model not loaded.")

        // Final inference pipeline:
        // image URI
        // -> EXIF-correct bitmap
        // -> optional user crop at original resolution
        // -> 640x640 tiles with 20% overlap
        // -> RGB float32 / 255.0
        // -> TFLite YOLO inference per tile
        // -> convert boxes to full-image coordinates
        // -> confidence threshold
        // -> global class-aware NMS
        // -> count by class
        // -> display estimated results
        debugLog(
            "Original image size width=$originalImageWidth height=$originalImageHeight " +
                "crop size passed to analyzer width=${bitmap.width} height=${bitmap.height}"
        )
        debugLog("HiveAnalyzer received decoded bitmap; URI decode layer is responsible for EXIF correction.")
        debugLog("Model input tensor shape=${localInterpreter.getInputTensor(0).shape().contentToString()}")
        logImageQualityWarnings(bitmap)

        return try {
            val outputShape = localInterpreter.getOutputTensor(0).shape()
            debugLog("Full model output tensor shape=${outputShape.contentToString()}")
            val outputInfo = detectYoloOutputLayout(outputShape)
            if (outputInfo == null) {
                warnLog("Unsupported or unexpected YOLO output shape: ${outputShape.contentToString()}")
                return AnalysisResult.Error("Unsupported model output shape.")
            }
            logYoloOutputInfo(outputInfo)

            val confidenceThreshold = STRICT_CONFIDENCE_THRESHOLD
            val finalSummary = if (DEBUG && DEBUG_COMPARE_PIPELINES) {
                val comparisonStartNanos = System.nanoTime()
                val oldPipelineStats = runOldStretchedPipelineForDebug(
                    interpreter = localInterpreter,
                    bitmap = bitmap,
                    inputShape = localInterpreter.getInputTensor(0).shape().contentToString(),
                    outputShape = outputShape,
                    outputInfo = outputInfo,
                    confidenceThreshold = confidenceThreshold
                )
                val newPipelineStats = runTiledPipeline(
                    interpreter = localInterpreter,
                    bitmap = bitmap,
                    inputShape = localInterpreter.getInputTensor(0).shape().contentToString(),
                    outputShape = outputShape,
                    outputInfo = outputInfo,
                    confidenceThreshold = confidenceThreshold
                )
                logPipelineDebugComparison(
                    originalImageWidth = originalImageWidth,
                    originalImageHeight = originalImageHeight,
                    cropWidth = bitmap.width,
                    cropHeight = bitmap.height,
                    oldPipeline = oldPipelineStats,
                    newPipeline = newPipelineStats,
                    totalElapsedMillis = elapsedMillisSince(comparisonStartNanos)
                )
                newPipelineStats.summary
            } else {
                runTiledPipeline(
                    interpreter = localInterpreter,
                    bitmap = bitmap,
                    inputShape = localInterpreter.getInputTensor(0).shape().contentToString(),
                    outputShape = outputShape,
                    outputInfo = outputInfo,
                    confidenceThreshold = confidenceThreshold
                ).summary
            }

            AnalysisResult.Success(finalSummary)
        } catch (e: Exception) {
            Log.e(TAG, "Inference failed", e)
            AnalysisResult.Error("Inference failed: ${e.message ?: "Unknown error"}")
        }
    }

    private fun runTiledPipeline(
        interpreter: Interpreter,
        bitmap: Bitmap,
        inputShape: String,
        outputShape: IntArray,
        outputInfo: YoloOutputInfo,
        confidenceThreshold: Float
    ): PipelineDebugStats {
        val startNanos = System.nanoTime()
        val tiles = createImageTiles(bitmap)
        val debugExportId = createDebugExportId()
        debugLog(
            "Running tiled inference tileSize=$TILE_SIZE overlap=$TILE_OVERLAP stride=$TILE_STRIDE " +
                "tileCount=${tiles.size} confidenceThreshold=$confidenceThreshold " +
                "highConfidenceThreshold=$HIGH_CONFIDENCE_THRESHOLD"
        )

        val globalDetections = mutableListOf<Detection>()
        val rawClassCountsBeforeThreshold = IntArray(CLASS_NAMES.size)
        val classCountsAfterThreshold = IntArray(CLASS_NAMES.size)
        val rawTensorRows = mutableListOf<DebugExportRow>()
        val detectionRowsBeforeNms = mutableListOf<DebugDetectionRow>()
        val thresholdSweeps = createMutableThresholdSweeps()
        var rawCandidatesAcrossTiles = 0
        var useSigmoidScoresForAnalysis = false
        tiles.forEach { tile ->
            saveDebugModelInputBitmap(tile.bitmap, appContext.cacheDir, tile.index, debugExportId)
            val normalizedOutput = runTileInference(
                interpreter = interpreter,
                tileBitmap = tile.bitmap,
                outputInfo = outputInfo
            )
            rawCandidatesAcrossTiles += detectYoloOutputLayout(normalizedOutput)?.candidateCount ?: 0
            if (tile.index == 0) {
                logOutputStats(outputShape, normalizedOutput)
                useSigmoidScoresForAnalysis = shouldUseSigmoidScores(normalizedOutput)
                debugLog(
                    "Using confidenceThreshold=$confidenceThreshold " +
                        "highConfidenceThreshold=$HIGH_CONFIDENCE_THRESHOLD " +
                        "useSigmoidScores=$useSigmoidScoresForAnalysis"
                )
            }

            val tileStats = extractDetectionStats(
                output = normalizedOutput,
                confidenceThreshold = confidenceThreshold,
                useSigmoidScores = useSigmoidScoresForAnalysis,
                offsetX = tile.left,
                offsetY = tile.top,
                validWidth = tile.contentWidth,
                validHeight = tile.contentHeight,
                imageWidth = bitmap.width,
                imageHeight = bitmap.height,
                label = "tile ${tile.index} (${tile.left},${tile.top})",
                tileIndex = tile.index
            )
            addClassCounts(rawClassCountsBeforeThreshold, tileStats.rawClassCountsBeforeThreshold)
            addClassCounts(classCountsAfterThreshold, tileStats.classCountsAfterThreshold)
            rawTensorRows.addAll(tileStats.rawTensorRows)
            detectionRowsBeforeNms.addAll(tileStats.detectionRowsAfterThreshold)
            globalDetections.addAll(tileStats.detections)
            collectTileThresholdSweepDetections(
                sweeps = thresholdSweeps,
                output = normalizedOutput,
                useSigmoidScores = useSigmoidScoresForAnalysis,
                tile = tile,
                imageWidth = bitmap.width,
                imageHeight = bitmap.height
            )
            tile.bitmap.recycle()
        }

        debugLog(
            "Global detection aggregate tiles=${tiles.size} rawCandidates=$rawCandidatesAcrossTiles " +
                "afterThreshold=${globalDetections.size}"
        )
        logTopDetections(label = "global before NMS", detections = globalDetections)
        saveRawTensorTileCsvs(
            rows = rawTensorRows,
            cacheDir = appContext.cacheDir
        )
        saveDetectionsBeforeNmsCsv(
            rows = detectionRowsBeforeNms,
            cacheDir = appContext.cacheDir
        )
        saveClassScoreAudit(
            rows = rawTensorRows,
            cacheDir = appContext.cacheDir
        )
        saveTopRawCandidatesCsv(
            rows = rawTensorRows,
            cacheDir = appContext.cacheDir
        )
        saveDebugDetectionOverlay(
            source = bitmap,
            detections = globalDetections,
            cacheDir = appContext.cacheDir,
            suffix = "new_tiled_pipeline_before_nms",
            fileName = "new_tiled_pipeline_before_nms_${debugExportId}.png"
        )
        val nmsDebugResult = classAwareNmsWithDiagnostics(globalDetections, NMS_IOU_THRESHOLD)
        val finalDetections = nmsDebugResult.keptDetections
        val detectionRowsAfterNms = findDebugRowsForDetections(finalDetections, detectionRowsBeforeNms)
        logNewTiledNmsDiagnostics(
            detectionsBeforeNms = globalDetections,
            nmsDebugResult = nmsDebugResult,
            iouThreshold = NMS_IOU_THRESHOLD
        )
        debugLog("Global detections after class-aware NMS=${finalDetections.size}")
        logTopDetections(label = "global after NMS", detections = finalDetections)
        saveDetectionsAfterNmsCsv(
            rows = detectionRowsAfterNms,
            cacheDir = appContext.cacheDir
        )
        saveDebugDetectionOverlay(
            source = bitmap,
            detections = finalDetections,
            cacheDir = appContext.cacheDir,
            suffix = "new_tiled_pipeline_after_nms",
            fileName = "new_tiled_pipeline_after_nms_${debugExportId}.png"
        )
        val finalSummary = summarizeFinalDetections(
            finalDetections = finalDetections,
            confidenceThreshold = confidenceThreshold,
            useSigmoidScores = useSigmoidScoresForAnalysis
        )

        return PipelineDebugStats(
            label = "NEW_TILED_PIPELINE",
            inputShape = inputShape,
            outputShape = outputShape.contentToString(),
            outputLayout = outputInfo.layout,
            candidateCount = rawCandidatesAcrossTiles,
            confidenceThreshold = confidenceThreshold,
            rawClassCountsBeforeThreshold = rawClassCountsBeforeThreshold,
            classCountsAfterThreshold = classCountsAfterThreshold,
            classCountsBeforeNms = countDetectionsByClass(globalDetections),
            classCountsAfterNms = countDetectionsByClass(finalDetections),
            detectionsBeforeNms = globalDetections,
            detectionsAfterNms = finalDetections,
            summary = finalSummary,
            elapsedMillis = elapsedMillisSince(startNanos),
            thresholdSweep = finalizeThresholdSweeps(thresholdSweeps)
        )
    }

    private fun runOldStretchedPipelineForDebug(
        interpreter: Interpreter,
        bitmap: Bitmap,
        inputShape: String,
        outputShape: IntArray,
        outputInfo: YoloOutputInfo,
        confidenceThreshold: Float
    ): PipelineDebugStats {
        val startNanos = System.nanoTime()
        val resizedBitmap = Bitmap.createScaledBitmap(bitmap, TILE_SIZE, TILE_SIZE, true)
        return try {
            val normalizedOutput = runTileInference(
                interpreter = interpreter,
                tileBitmap = resizedBitmap,
                outputInfo = outputInfo
            )
            val useSigmoidScores = shouldUseSigmoidScores(normalizedOutput)
            val extractionStats = extractDetectionStats(
                output = normalizedOutput,
                confidenceThreshold = confidenceThreshold,
                useSigmoidScores = useSigmoidScores,
                offsetX = 0,
                offsetY = 0,
                validWidth = TILE_SIZE,
                validHeight = TILE_SIZE,
                imageWidth = TILE_SIZE,
                imageHeight = TILE_SIZE,
                label = "OLD_PIPELINE stretched whole image",
                tileIndex = 0
            )
            val thresholdSweep = DEBUG_THRESHOLD_SWEEP_THRESHOLDS.map { threshold ->
                val sweepStats = extractDetectionStats(
                    output = normalizedOutput,
                    confidenceThreshold = threshold,
                    useSigmoidScores = useSigmoidScores,
                    offsetX = 0,
                    offsetY = 0,
                    validWidth = TILE_SIZE,
                    validHeight = TILE_SIZE,
                    imageWidth = TILE_SIZE,
                    imageHeight = TILE_SIZE,
                    label = "OLD_PIPELINE threshold sweep $threshold",
                    tileIndex = 0,
                    logDetails = false
                )
                toThresholdSweepStats(threshold, sweepStats.detections)
            }
            val finalDetections = applyNms(extractionStats.detections)
            val scaledFinalDetections = scaleDetections(
                detections = finalDetections,
                scaleX = bitmap.width.toFloat() / TILE_SIZE.toFloat(),
                scaleY = bitmap.height.toFloat() / TILE_SIZE.toFloat()
            )
            saveDebugDetectionOverlay(
                source = bitmap,
                detections = scaledFinalDetections,
                cacheDir = appContext.cacheDir,
                suffix = "old_pipeline_after_nms",
                fileName = "old_pipeline_after_nms.png"
            )
            val summary = summarizeFinalDetections(
                finalDetections = finalDetections,
                confidenceThreshold = confidenceThreshold,
                useSigmoidScores = useSigmoidScores
            )

            PipelineDebugStats(
                label = "OLD_PIPELINE",
                inputShape = inputShape,
                outputShape = outputShape.contentToString(),
                outputLayout = outputInfo.layout,
                candidateCount = extractionStats.candidateCount,
                confidenceThreshold = confidenceThreshold,
                rawClassCountsBeforeThreshold = extractionStats.rawClassCountsBeforeThreshold,
                classCountsAfterThreshold = extractionStats.classCountsAfterThreshold,
                classCountsBeforeNms = countDetectionsByClass(extractionStats.detections),
                classCountsAfterNms = countDetectionsByClass(finalDetections),
                detectionsBeforeNms = extractionStats.detections,
                detectionsAfterNms = finalDetections,
                summary = summary,
                elapsedMillis = elapsedMillisSince(startNanos),
                thresholdSweep = thresholdSweep
            )
        } finally {
            resizedBitmap.recycle()
        }
    }

    fun close() { interpreter?.close() }
}

private fun decodeScore(value: Float, useSigmoidScores: Boolean): Float {
    return if (useSigmoidScores) sigmoid(value) else value
}

private fun sigmoid(value: Float): Float {
    return (1.0 / (1.0 + kotlin.math.exp(-value.toDouble()))).toFloat()
}

private fun createImageTiles(bitmap: Bitmap): List<ImageTile> {
    val xOrigins = createTileOrigins(bitmap.width)
    val yOrigins = createTileOrigins(bitmap.height)
    val tiles = mutableListOf<ImageTile>()
    var index = 0

    for (top in yOrigins) {
        for (left in xOrigins) {
            val contentWidth = minOf(TILE_SIZE, bitmap.width - left)
            val contentHeight = minOf(TILE_SIZE, bitmap.height - top)
            tiles.add(
                ImageTile(
                    bitmap = createPaddedTile(bitmap, left, top, contentWidth, contentHeight),
                    left = left,
                    top = top,
                    contentWidth = contentWidth,
                    contentHeight = contentHeight,
                    index = index++
                )
            )
        }
    }

    return tiles
}

private fun createTileOrigins(length: Int): List<Int> {
    if (length <= TILE_SIZE) return listOf(0)

    val origins = mutableListOf<Int>()
    var origin = 0
    while (origin + TILE_SIZE < length) {
        origins.add(origin)
        origin += TILE_STRIDE
    }

    val finalOrigin = length - TILE_SIZE
    if (origins.lastOrNull() != finalOrigin) origins.add(finalOrigin)
    return origins
}

private fun createPaddedTile(
    source: Bitmap,
    left: Int,
    top: Int,
    contentWidth: Int,
    contentHeight: Int
): Bitmap {
    val tile = Bitmap.createBitmap(TILE_SIZE, TILE_SIZE, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(tile)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    canvas.drawColor(Color.rgb(114, 114, 114))
    val sourceTile = Bitmap.createBitmap(source, left, top, contentWidth, contentHeight)
    canvas.drawBitmap(sourceTile, 0f, 0f, paint)
    sourceTile.recycle()
    return tile
}

private fun runTileInference(
    interpreter: Interpreter,
    tileBitmap: Bitmap,
    outputInfo: YoloOutputInfo
): Array<Array<FloatArray>> {
    val byteBuffer = createInputBuffer(tileBitmap)
    byteBuffer.rewind()

    return when (outputInfo.layout) {
        YoloOutputLayout.CHANNELS_FIRST -> {
            val output = Array(1) { Array(outputInfo.channelCount) { FloatArray(outputInfo.candidateCount) } }
            interpreter.run(byteBuffer, output)
            output
        }
        YoloOutputLayout.DETECTIONS_FIRST -> {
            val rawOutput = Array(1) { Array(outputInfo.candidateCount) { FloatArray(outputInfo.channelCount) } }
            interpreter.run(byteBuffer, rawOutput)
            transposeOutput(rawOutput)
        }
    }
}

private fun createInputBuffer(bitmap: Bitmap): ByteBuffer {
    val byteBuffer = ByteBuffer.allocateDirect(4 * 3 * TILE_SIZE * TILE_SIZE)
    byteBuffer.order(ByteOrder.nativeOrder())

    val intValues = IntArray(TILE_SIZE * TILE_SIZE)
    bitmap.getPixels(intValues, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)

    var pixel = 0
    for (i in 0 until TILE_SIZE) {
        for (j in 0 until TILE_SIZE) {
            val pixelValue = intValues[pixel++]
            byteBuffer.putFloat(((pixelValue shr 16) and 0xFF) / 255.0f)
            byteBuffer.putFloat(((pixelValue shr 8) and 0xFF) / 255.0f)
            byteBuffer.putFloat((pixelValue and 0xFF) / 255.0f)
        }
    }

    return byteBuffer
}

private fun extractDetections(
    output: Array<Array<FloatArray>>,
    confidenceThreshold: Float,
    useSigmoidScores: Boolean,
    offsetX: Int,
    offsetY: Int,
    validWidth: Int,
    validHeight: Int,
    imageWidth: Int,
    imageHeight: Int,
    label: String,
    tileIndex: Int = 0
): List<Detection> {
    return extractDetectionStats(
        output = output,
        confidenceThreshold = confidenceThreshold,
        useSigmoidScores = useSigmoidScores,
        offsetX = offsetX,
        offsetY = offsetY,
        validWidth = validWidth,
        validHeight = validHeight,
        imageWidth = imageWidth,
        imageHeight = imageHeight,
        label = label,
        tileIndex = tileIndex
    ).detections
}

private fun extractDetectionStats(
    output: Array<Array<FloatArray>>,
    confidenceThreshold: Float,
    useSigmoidScores: Boolean,
    offsetX: Int,
    offsetY: Int,
    validWidth: Int,
    validHeight: Int,
    imageWidth: Int,
    imageHeight: Int,
    label: String,
    tileIndex: Int = 0,
    logDetails: Boolean = true
): DetectionExtractionStats {
    val detections = mutableListOf<Detection>()
    val outputInfo = detectYoloOutputLayout(output)
    if (outputInfo == null) {
        warnLog("Cannot extract detections for $label; unexpected normalized output layout.")
        return DetectionExtractionStats(
            detections = emptyList(),
            candidateCount = 0,
            rawClassCountsBeforeThreshold = IntArray(CLASS_NAMES.size),
            classCountsAfterThreshold = IntArray(CLASS_NAMES.size)
        )
    }

    val candidateCount = outputInfo.candidateCount
    val rawTensorRows = mutableListOf<DebugExportRow>()
    val detectionRowsAfterThreshold = mutableListOf<DebugDetectionRow>()
    val rawClassCountsBeforeThreshold = IntArray(CLASS_NAMES.size)
    val classCountsAfterThreshold = IntArray(CLASS_NAMES.size)
    val confidenceSums = FloatArray(CLASS_NAMES.size)
    val confidenceMins = FloatArray(CLASS_NAMES.size) { Float.POSITIVE_INFINITY }
    val confidenceMaxes = FloatArray(CLASS_NAMES.size) { Float.NEGATIVE_INFINITY }
    val coordinateMode = detectYoloCoordinateMode(output, outputInfo, useSigmoidScores)
    var boxAuditLogCount = 0

    if (logDetails) {
        debugLog("YOLO coordinate mode for $label: $coordinateMode")
    }

    for (i in 0 until candidateCount) {
        val rawCandidate = readYoloCandidate(output, outputInfo, i, useSigmoidScores) ?: continue
        val candidate = decodeYoloCandidate(rawCandidate, coordinateMode)
        val confidences = rawCandidate.classScores
        val maxConf = confidences.maxOrNull() ?: continue
        val classId = when (maxConf) {
            confidences[0] -> 0
            confidences[1] -> 1
            confidences[2] -> 2
            else -> 3
        }
        val debugRow = createDebugExportRow(
            tileIndex = tileIndex,
            tileOriginX = offsetX,
            tileOriginY = offsetY,
            candidateIndex = i,
            rawCandidate = rawCandidate,
            decodedCandidate = candidate,
            classId = classId,
            confidence = maxConf,
            useSigmoidScores = useSigmoidScores,
            coordinateMode = coordinateMode
        )
        rawTensorRows.add(debugRow)
        if (candidate.cx < 0f || candidate.cy < 0f ||
            candidate.cx > validWidth.toFloat() || candidate.cy > validHeight.toFloat()
        ) {
            continue
        }

        for (classIndex in confidences.indices) {
            val confidence = confidences[classIndex]
            confidenceSums[classIndex] += confidence
            confidenceMins[classIndex] = minOf(confidenceMins[classIndex], confidence)
            confidenceMaxes[classIndex] = maxOf(confidenceMaxes[classIndex], confidence)
        }

        rawClassCountsBeforeThreshold[classId]++
        if (maxConf > confidenceThreshold) {
            val globalDetection = Detection(
                cx = candidate.cx + offsetX,
                cy = candidate.cy + offsetY,
                w = candidate.w,
                h = candidate.h,
                confidence = maxConf,
                classId = classId
            )
            clipDetectionToBounds(globalDetection, imageWidth, imageHeight)?.let {
                if (logDetails) {
                    if (boxAuditLogCount < 50) {
                        logYoloBoxDecodeAudit(
                            label = label,
                            rawCandidate = rawCandidate,
                            decodedCandidate = candidate,
                            clippedDetection = it,
                            classId = classId,
                            confidence = maxConf,
                            offsetX = offsetX,
                            offsetY = offsetY
                        )
                        boxAuditLogCount++
                    }
                    logSuspiciousDecodedBoxIfNeeded(label, candidate, it, classId, maxConf)
                }
                classCountsAfterThreshold[classId]++
                detections.add(it)
                detectionRowsAfterThreshold.add(DebugDetectionRow(detection = it, row = debugRow))
            }
        }
    }

    if (logDetails) {
        logDetectionDebug(
            label = "$label before NMS",
            candidateCount = candidateCount,
            confidenceThreshold = confidenceThreshold,
            useSigmoidScores = useSigmoidScores,
            detections = detections,
            confidenceSums = confidenceSums,
            confidenceMins = confidenceMins,
            confidenceMaxes = confidenceMaxes
        )
    }

    return DetectionExtractionStats(
        detections = detections,
        candidateCount = candidateCount,
        rawClassCountsBeforeThreshold = rawClassCountsBeforeThreshold,
        classCountsAfterThreshold = classCountsAfterThreshold,
        rawTensorRows = rawTensorRows,
        detectionRowsAfterThreshold = detectionRowsAfterThreshold
    )
}

private fun applyNms(detections: List<Detection>): List<Detection> {
    return classAwareNms(detections, NMS_IOU_THRESHOLD)
}

private fun classAwareNmsWithDiagnostics(
    detections: List<Detection>,
    iouThreshold: Float
): NmsDebugResult {
    val validDetections = detections.filter { it.hasValidBox() }
    val invalidDetections = detections.filterNot { it.hasValidBox() }
    val keptDetections = mutableListOf<Detection>()
    val suppressedDetections = mutableListOf<SuppressedDetection>()

    validDetections
        .groupBy { it.classId }
        .values
        .forEach { classDetections ->
            val keptForClass = mutableListOf<Detection>()
            classDetections
                .sortedByDescending { it.confidence }
                .forEach { detection ->
                    val suppressorWithIou = keptForClass
                        .map { kept -> kept to calculateIoU(detection, kept) }
                        .firstOrNull { (_, iou) -> iou > iouThreshold }

                    if (suppressorWithIou == null) {
                        keptForClass.add(detection)
                    } else {
                        suppressedDetections.add(
                            SuppressedDetection(
                                detection = detection,
                                suppressor = suppressorWithIou.first,
                                iou = suppressorWithIou.second
                            )
                        )
                    }
                }
            keptDetections.addAll(keptForClass)
        }

    return NmsDebugResult(
        keptDetections = keptDetections.sortedByDescending { it.confidence },
        suppressedDetections = suppressedDetections.sortedByDescending { it.detection.confidence },
        invalidDetections = invalidDetections
    )
}

private fun detectYoloCoordinateMode(
    output: Array<Array<FloatArray>>,
    outputInfo: YoloOutputInfo,
    useSigmoidScores: Boolean
): YoloCoordinateMode {
    val sampledCandidates = mutableListOf<YoloCandidate>()
    for (candidateIndex in 0 until outputInfo.candidateCount) {
        val candidate = readYoloCandidate(output, outputInfo, candidateIndex, useSigmoidScores) ?: continue
        val maxConfidence = candidate.classScores.maxOrNull() ?: continue
        if (maxConfidence < 0.05f) continue
        sampledCandidates.add(candidate)
        if (sampledCandidates.size >= 200) break
    }

    if (sampledCandidates.isEmpty()) {
        warnLog("YOLO coordinate mode could not be detected: no finite candidates above 0.05 confidence.")
        return YoloCoordinateMode.UNKNOWN_SCALE
    }

    val normalizedCount = sampledCandidates.count { candidate ->
        listOf(candidate.cx, candidate.cy, candidate.w, candidate.h).all { it in -0.05f..1.05f }
    }
    val pixelCount = sampledCandidates.count { candidate ->
        candidate.cx in -1f..(TILE_SIZE + 1f) &&
            candidate.cy in -1f..(TILE_SIZE + 1f) &&
            candidate.w in 0f..(TILE_SIZE + 1f) &&
            candidate.h in 0f..(TILE_SIZE + 1f) &&
            listOf(candidate.cx, candidate.cy, candidate.w, candidate.h).any { it > 1.05f }
    }
    val normalizedRatio = normalizedCount.toFloat() / sampledCandidates.size
    val pixelRatio = pixelCount.toFloat() / sampledCandidates.size
    val mode = when {
        normalizedRatio >= 0.80f -> YoloCoordinateMode.NORMALIZED_0_TO_1
        pixelRatio >= 0.80f -> YoloCoordinateMode.PIXELS_0_TO_640
        else -> YoloCoordinateMode.UNKNOWN_SCALE
    }

    debugLog(
        "YOLO coordinate mode detected=$mode sampled=${sampledCandidates.size} " +
            "normalizedCount=$normalizedCount normalizedRatio=$normalizedRatio " +
            "pixelCount=$pixelCount pixelRatio=$pixelRatio"
    )
    if (mode == YoloCoordinateMode.UNKNOWN_SCALE) {
        warnLog(
            "YOLO coordinate mode is UNKNOWN_SCALE. Raw boxes will not be rescaled; inspect BOX_DECODE_AUDIT logs."
        )
    }
    return mode
}

private fun decodeYoloCandidate(
    candidate: YoloCandidate,
    coordinateMode: YoloCoordinateMode
): DecodedYoloCandidate {
    val multiplier = when (coordinateMode) {
        YoloCoordinateMode.NORMALIZED_0_TO_1 -> TILE_SIZE.toFloat()
        YoloCoordinateMode.PIXELS_0_TO_640,
        YoloCoordinateMode.UNKNOWN_SCALE -> 1f
    }
    return DecodedYoloCandidate(
        raw = candidate,
        cx = candidate.cx * multiplier,
        cy = candidate.cy * multiplier,
        w = candidate.w * multiplier,
        h = candidate.h * multiplier
    )
}

private fun logYoloBoxDecodeAudit(
    label: String,
    rawCandidate: YoloCandidate,
    decodedCandidate: DecodedYoloCandidate,
    clippedDetection: Detection,
    classId: Int,
    confidence: Float,
    offsetX: Int,
    offsetY: Int
) {
    val x1 = decodedCandidate.cx - decodedCandidate.w / 2f
    val y1 = decodedCandidate.cy - decodedCandidate.h / 2f
    val x2 = decodedCandidate.cx + decodedCandidate.w / 2f
    val y2 = decodedCandidate.cy + decodedCandidate.h / 2f
    debugLog(
        "BOX_DECODE_AUDIT $label rawCx=${rawCandidate.cx} rawCy=${rawCandidate.cy} " +
            "rawW=${rawCandidate.w} rawH=${rawCandidate.h} decodedX1=$x1 decodedY1=$y1 " +
            "decodedX2=$x2 decodedY2=$y2 finalClippedWidth=${clippedDetection.w} " +
            "finalClippedHeight=${clippedDetection.h} class=${CLASS_NAMES.getOrElse(classId) { "unknown" }} " +
            "confidence=$confidence tileOriginX=$offsetX tileOriginY=$offsetY"
    )
}

private fun logSuspiciousDecodedBoxIfNeeded(
    label: String,
    decodedCandidate: DecodedYoloCandidate,
    clippedDetection: Detection,
    classId: Int,
    confidence: Float
) {
    val className = CLASS_NAMES.getOrElse(classId) { "unknown" }
    if (decodedCandidate.w > TILE_SIZE * 0.75f || decodedCandidate.h > TILE_SIZE * 0.75f) {
        warnLog(
            "Decoded box is unrealistically large for $label class=$className confidence=$confidence " +
                "decodedWidth=${decodedCandidate.w} decodedHeight=${decodedCandidate.h} " +
                "clippedWidth=${clippedDetection.w} clippedHeight=${clippedDetection.h}"
        )
    }
    if (decodedCandidate.w < 1f || decodedCandidate.h < 1f) {
        warnLog(
            "Decoded box is near zero for $label class=$className confidence=$confidence " +
                "decodedWidth=${decodedCandidate.w} decodedHeight=${decodedCandidate.h} " +
                "clippedWidth=${clippedDetection.w} clippedHeight=${clippedDetection.h}"
        )
    }
}

private fun clipDetectionToBounds(detection: Detection, imageWidth: Int, imageHeight: Int): Detection? {
    val left = (detection.cx - detection.w / 2f).coerceIn(0f, imageWidth.toFloat())
    val top = (detection.cy - detection.h / 2f).coerceIn(0f, imageHeight.toFloat())
    val right = (detection.cx + detection.w / 2f).coerceIn(0f, imageWidth.toFloat())
    val bottom = (detection.cy + detection.h / 2f).coerceIn(0f, imageHeight.toFloat())
    val clippedWidth = right - left
    val clippedHeight = bottom - top

    if (clippedWidth <= 0f || clippedHeight <= 0f) return null

    return detection.copy(
        cx = left + clippedWidth / 2f,
        cy = top + clippedHeight / 2f,
        w = clippedWidth,
        h = clippedHeight
    )
}

private fun Detection.hasValidBox(): Boolean =
    cx.isFinite() && cy.isFinite() && w.isFinite() && h.isFinite() && w > 0f && h > 0f

private fun summarizeFinalDetections(
    finalDetections: List<Detection>,
    confidenceThreshold: Float,
    useSigmoidScores: Boolean
): ScanSummary {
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

    logPostNmsSummary(
        confidenceThreshold = confidenceThreshold,
        useSigmoidScores = useSigmoidScores,
        detectionCount = finalDetections.size,
        cappedCount = cappedCount,
        eggsCount = eggsCount,
        larvaeCount = larvaeCount,
        otherCount = otherCount
    )

    return ScanSummary(
        cappedCount = cappedCount,
        eggsCount = eggsCount,
        larvaeCount = larvaeCount,
        otherCount = otherCount
    )
}

private fun elapsedMillisSince(startNanos: Long): Long =
    (System.nanoTime() - startNanos) / 1_000_000L

private fun addClassCounts(target: IntArray, source: IntArray) {
    for (index in target.indices) {
        target[index] += source.getOrElse(index) { 0 }
    }
}

private fun countDetectionsByClass(detections: List<Detection>): IntArray {
    val counts = IntArray(CLASS_NAMES.size)
    detections.forEach { detection ->
        if (detection.classId in counts.indices) counts[detection.classId]++
    }
    return counts
}

private fun scaleDetections(
    detections: List<Detection>,
    scaleX: Float,
    scaleY: Float
): List<Detection> {
    return detections.map { detection ->
        detection.copy(
            cx = detection.cx * scaleX,
            cy = detection.cy * scaleY,
            w = detection.w * scaleX,
            h = detection.h * scaleY
        )
    }
}

private fun logNewTiledNmsDiagnostics(
    detectionsBeforeNms: List<Detection>,
    nmsDebugResult: NmsDebugResult,
    iouThreshold: Float
) {
    if (!DEBUG || !DEBUG_COMPARE_PIPELINES) return

    val detectionsAfterNms = nmsDebugResult.keptDetections
    val removedByClass = countSuppressedByClass(nmsDebugResult.suppressedDetections)
    val boxStats = calculateBoxStats(detectionsBeforeNms)
    val averageSuppressedIou = nmsDebugResult.suppressedDetections
        .takeIf { it.isNotEmpty() }
        ?.map { it.iou }
        ?.average()
        ?: 0.0
    val countsWithNms = countDetectionsByClass(detectionsAfterNms)
    val countsWithoutNms = countDetectionsByClass(detectionsBeforeNms)

    debugLog(
        "NEW_TILED_PIPELINE NMS_DIAGNOSTICS iouThreshold=$iouThreshold " +
            "beforeNms=${detectionsBeforeNms.size} afterNms=${detectionsAfterNms.size} " +
            "removedByNms=${nmsDebugResult.suppressedDetections.size} " +
            "removedInvalid=${nmsDebugResult.invalidDetections.size}"
    )
    debugLog("NEW_TILED_PIPELINE NMS_REMOVED_PER_CLASS ${formatClassCounts(removedByClass)}")
    debugLog(
        "NEW_TILED_PIPELINE BOX_STATS_BEFORE_NMS avgWidth=${boxStats.averageWidth} " +
            "avgHeight=${boxStats.averageHeight} minWidth=${boxStats.minWidth} maxWidth=${boxStats.maxWidth} " +
            "minHeight=${boxStats.minHeight} maxHeight=${boxStats.maxHeight}"
    )
    debugLog("NEW_TILED_PIPELINE NMS_SUPPRESSED_AVG_IOU averageIoU=$averageSuppressedIou")
    debugLog("NEW_TILED_PIPELINE COUNTS_WITH_NMS ${formatClassCounts(countsWithNms)} total=${detectionsAfterNms.size}")
    debugLog("NEW_TILED_PIPELINE COUNTS_WITHOUT_NMS ${formatClassCounts(countsWithoutNms)} total=${detectionsBeforeNms.size}")

    nmsDebugResult.suppressedDetections
        .take(20)
        .forEachIndexed { index, suppressed ->
            val detection = suppressed.detection
            val suppressor = suppressed.suppressor
            debugLog(
                "NEW_TILED_PIPELINE TOP_SUPPRESSED_${index + 1} " +
                    "class=${CLASS_NAMES.getOrElse(detection.classId) { "unknown" }} " +
                    "confidence=${detection.confidence} " +
                    "box=${formatBox(detection)} suppressedByConfidence=${suppressor.confidence} " +
                    "suppressedByBox=${formatBox(suppressor)} iou=${suppressed.iou}"
            )
        }
}

private data class BoxStats(
    val averageWidth: Float,
    val averageHeight: Float,
    val minWidth: Float,
    val maxWidth: Float,
    val minHeight: Float,
    val maxHeight: Float
)

private fun calculateBoxStats(detections: List<Detection>): BoxStats {
    if (detections.isEmpty()) {
        return BoxStats(
            averageWidth = 0f,
            averageHeight = 0f,
            minWidth = 0f,
            maxWidth = 0f,
            minHeight = 0f,
            maxHeight = 0f
        )
    }

    return BoxStats(
        averageWidth = detections.map { it.w }.average().toFloat(),
        averageHeight = detections.map { it.h }.average().toFloat(),
        minWidth = detections.minOf { it.w },
        maxWidth = detections.maxOf { it.w },
        minHeight = detections.minOf { it.h },
        maxHeight = detections.maxOf { it.h }
    )
}

private fun countSuppressedByClass(suppressedDetections: List<SuppressedDetection>): IntArray {
    val counts = IntArray(CLASS_NAMES.size)
    suppressedDetections.forEach { suppressed ->
        val classId = suppressed.detection.classId
        if (classId in counts.indices) counts[classId]++
    }
    return counts
}

private fun formatBox(detection: Detection): String {
    val left = detection.cx - detection.w / 2f
    val top = detection.cy - detection.h / 2f
    val right = detection.cx + detection.w / 2f
    val bottom = detection.cy + detection.h / 2f
    return "x1=$left,y1=$top,x2=$right,y2=$bottom,cx=${detection.cx},cy=${detection.cy},w=${detection.w},h=${detection.h}"
}

private fun createMutableThresholdSweeps(): List<MutableThresholdSweep> {
    return DEBUG_THRESHOLD_SWEEP_THRESHOLDS.map { threshold ->
        MutableThresholdSweep(threshold = threshold)
    }
}

private fun collectTileThresholdSweepDetections(
    sweeps: List<MutableThresholdSweep>,
    output: Array<Array<FloatArray>>,
    useSigmoidScores: Boolean,
    tile: ImageTile,
    imageWidth: Int,
    imageHeight: Int
) {
    if (!DEBUG || !DEBUG_COMPARE_PIPELINES) return

    sweeps.forEach { sweep ->
        val stats = extractDetectionStats(
            output = output,
            confidenceThreshold = sweep.threshold,
            useSigmoidScores = useSigmoidScores,
            offsetX = tile.left,
            offsetY = tile.top,
            validWidth = tile.contentWidth,
            validHeight = tile.contentHeight,
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            label = "NEW_TILED_PIPELINE threshold sweep ${sweep.threshold} tile ${tile.index}",
            tileIndex = tile.index,
            logDetails = false
        )
        sweep.detections.addAll(stats.detections)
    }
}

private fun finalizeThresholdSweeps(sweeps: List<MutableThresholdSweep>): List<ThresholdSweepStats> {
    if (!DEBUG || !DEBUG_COMPARE_PIPELINES) return emptyList()
    return sweeps.map { sweep ->
        toThresholdSweepStats(sweep.threshold, sweep.detections)
    }
}

private fun toThresholdSweepStats(threshold: Float, detectionsAfterThreshold: List<Detection>): ThresholdSweepStats {
    val detectionsAfterNms = applyNms(detectionsAfterThreshold)
    val classCounts = countDetectionsByClass(detectionsAfterNms)
    return ThresholdSweepStats(
        threshold = threshold,
        detectionsAfterThreshold = detectionsAfterThreshold.size,
        detectionsAfterNms = detectionsAfterNms.size,
        cappedCount = classCounts.getOrElse(0) { 0 },
        eggsCount = classCounts.getOrElse(1) { 0 },
        larvaeCount = classCounts.getOrElse(2) { 0 },
        otherCount = classCounts.getOrElse(3) { 0 }
    )
}

private fun logPipelineDebugComparison(
    originalImageWidth: Int,
    originalImageHeight: Int,
    cropWidth: Int,
    cropHeight: Int,
    oldPipeline: PipelineDebugStats,
    newPipeline: PipelineDebugStats,
    totalElapsedMillis: Long
) {
    if (!DEBUG || !DEBUG_COMPARE_PIPELINES) return

    debugLog(
        "PIPELINE_COMPARISON originalImageSize=${originalImageWidth}x$originalImageHeight " +
            "cropSizePassedToAnalyzer=${cropWidth}x$cropHeight totalProcessingTimeSeconds=${totalElapsedMillis / 1000.0}"
    )
    logPipelineDebugStats(oldPipeline)
    logPipelineDebugStats(newPipeline)
    logThresholdSweepStats(oldPipeline)
    logThresholdSweepStats(newPipeline)
}

private fun logPipelineDebugStats(stats: PipelineDebugStats) {
    debugLog(
        "${stats.label} inputTensorShape=${stats.inputShape} outputTensorShape=${stats.outputShape} " +
            "outputLayout=${stats.outputLayout} candidateCount=${stats.candidateCount} " +
            "confidenceThreshold=${stats.confidenceThreshold}"
    )
    debugLog("${stats.label} rawDetectionsBeforeThreshold=${formatClassCounts(stats.rawClassCountsBeforeThreshold)}")
    debugLog("${stats.label} detectionsAfterThreshold=${formatClassCounts(stats.classCountsAfterThreshold)}")
    debugLog("${stats.label} detectionsBeforeNms=${formatClassCounts(stats.classCountsBeforeNms)}")
    debugLog("${stats.label} detectionsAfterNms=${formatClassCounts(stats.classCountsAfterNms)}")
    debugLog(
        "${stats.label} totalDetectionsAfterNms=${stats.detectionsAfterNms.size} " +
            "finalCapped=${stats.summary.cappedCount} finalEggs=${stats.summary.eggsCount} " +
            "finalLarvae=${stats.summary.larvaeCount} finalOther=${stats.summary.otherCount} " +
            "pipelineProcessingTimeSeconds=${stats.elapsedMillis / 1000.0}"
    )
}

private fun logThresholdSweepStats(stats: PipelineDebugStats) {
    if (stats.thresholdSweep.isEmpty()) return

    stats.thresholdSweep.forEach { sweep ->
        debugLog(
            "${stats.label} THRESHOLD_SWEEP threshold=${sweep.threshold} " +
                "detectionsAfterThreshold=${sweep.detectionsAfterThreshold} " +
                "detectionsAfterNms=${sweep.detectionsAfterNms} " +
                "capped=${sweep.cappedCount} eggs=${sweep.eggsCount} larvae=${sweep.larvaeCount} " +
                "other=${sweep.otherCount} total=${sweep.totalCount}"
        )
    }
}

private fun formatClassCounts(counts: IntArray): String {
    return CLASS_NAMES.indices.joinToString(prefix = "{", postfix = "}") { index ->
        "${CLASS_NAMES[index]}=${counts.getOrElse(index) { 0 }}"
    }
}

private fun debugLog(message: String) {
    if (!DEBUG) return
    try {
        Log.d(TAG, message)
    } catch (_: RuntimeException) {
        // Android Log is unavailable in local JVM unit tests.
    }
}

private fun warnLog(message: String) {
    try {
        Log.w(TAG, message)
    } catch (_: RuntimeException) {
        // Android Log is unavailable in local JVM unit tests.
    }
}

private fun logImageQualityWarnings(bitmap: Bitmap) {
    if (!DEBUG) return

    if (bitmap.width < MIN_RECOMMENDED_IMAGE_SIDE || bitmap.height < MIN_RECOMMENDED_IMAGE_SIDE) {
        warnLog(
            "Image quality warning: bitmap is smaller than one model tile. " +
                "width=${bitmap.width} height=${bitmap.height} recommendedMinimum=$MIN_RECOMMENDED_IMAGE_SIDE"
        )
    }
}

// Debug-only snapshot for verifying preprocessing mismatch between the selected crop and model input.
private fun saveDebugModelInputBitmap(bitmap: Bitmap, cacheDir: File, tileIndex: Int, debugExportId: String) {
    if (!DEBUG) return

    try {
        val outputFile = File(cacheDir, "hive_model_input_${debugExportId}_tile_$tileIndex.png")
        FileOutputStream(outputFile).use { outputStream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, outputStream)
        }
        debugLog("Saved debug export model input tile=$tileIndex path=${outputFile.absolutePath}")
    } catch (e: Exception) {
        Log.e(TAG, "Failed to save debug model input bitmap", e)
    }
}

private fun createDebugExportId(): String =
    SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())

private fun createDebugExportRow(
    tileIndex: Int,
    tileOriginX: Int,
    tileOriginY: Int,
    candidateIndex: Int,
    rawCandidate: YoloCandidate,
    decodedCandidate: DecodedYoloCandidate,
    classId: Int,
    confidence: Float,
    useSigmoidScores: Boolean,
    coordinateMode: YoloCoordinateMode
): DebugExportRow {
    val decodedX1 = decodedCandidate.cx - decodedCandidate.w / 2f
    val decodedY1 = decodedCandidate.cy - decodedCandidate.h / 2f
    val decodedX2 = decodedCandidate.cx + decodedCandidate.w / 2f
    val decodedY2 = decodedCandidate.cy + decodedCandidate.h / 2f
    return DebugExportRow(
        tileIndex = tileIndex,
        tileOriginX = tileOriginX,
        tileOriginY = tileOriginY,
        candidateIndex = candidateIndex,
        rawCx = rawCandidate.cx,
        rawCy = rawCandidate.cy,
        rawW = rawCandidate.w,
        rawH = rawCandidate.h,
        decodedX1 = decodedX1,
        decodedY1 = decodedY1,
        decodedX2 = decodedX2,
        decodedY2 = decodedY2,
        fullImageX1 = decodedX1 + tileOriginX,
        fullImageY1 = decodedY1 + tileOriginY,
        fullImageX2 = decodedX2 + tileOriginX,
        fullImageY2 = decodedY2 + tileOriginY,
        rawCappedScore = rawCandidate.rawClassScores.getOrElse(0) { 0f },
        rawEggsScore = rawCandidate.rawClassScores.getOrElse(1) { 0f },
        rawLarvaeScore = rawCandidate.rawClassScores.getOrElse(2) { 0f },
        rawOtherScore = rawCandidate.rawClassScores.getOrElse(3) { 0f },
        cappedScore = rawCandidate.classScores.getOrElse(0) { 0f },
        eggsScore = rawCandidate.classScores.getOrElse(1) { 0f },
        larvaeScore = rawCandidate.classScores.getOrElse(2) { 0f },
        otherScore = rawCandidate.classScores.getOrElse(3) { 0f },
        selectedClassId = classId,
        selectedClassName = CLASS_NAMES.getOrElse(classId) { "unknown" },
        selectedConfidence = confidence,
        useSigmoidScores = useSigmoidScores,
        coordinateMode = coordinateMode
    )
}

private fun saveRawTensorTileCsvs(rows: List<DebugExportRow>, cacheDir: File) {
    if (!DEBUG) return

    rows.groupBy { it.tileIndex }.toSortedMap().forEach { (tileIndex, tileRows) ->
        try {
            val outputFile = File(cacheDir, "raw_tensor_tile_$tileIndex.csv")
            FileOutputStream(outputFile).use { outputStream ->
                outputStream.write(RAW_TENSOR_CSV_HEADER.toByteArray())
                tileRows.sortedBy { it.candidateIndex }.forEach { row ->
                    outputStream.write(row.toRawTensorCsvLine().toByteArray())
                }
            }
            debugLog("Saved debug export raw tensor tile=$tileIndex rows=${tileRows.size} path=${outputFile.absolutePath}")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save debug export raw tensor tile=$tileIndex", e)
        }
    }
}

private fun saveDetectionsBeforeNmsCsv(rows: List<DebugDetectionRow>, cacheDir: File) {
    if (!DEBUG) return

    try {
        val outputFile = File(cacheDir, "detections_before_nms.csv")
        FileOutputStream(outputFile).use { outputStream ->
            outputStream.write(DETECTIONS_BEFORE_NMS_CSV_HEADER.toByteArray())
            rows.forEach { debugRow ->
                outputStream.write(debugRow.row.toDetectionBeforeNmsCsvLine().toByteArray())
            }
        }
        debugLog("Saved debug export detections before NMS rows=${rows.size} path=${outputFile.absolutePath}")
    } catch (e: Exception) {
        Log.e(TAG, "Failed to save debug export detections before NMS", e)
    }
}

private fun saveDetectionsAfterNmsCsv(rows: List<DebugDetectionRow>, cacheDir: File) {
    if (!DEBUG) return

    try {
        val outputFile = File(cacheDir, "detections_after_nms.csv")
        FileOutputStream(outputFile).use { outputStream ->
            outputStream.write(DETECTIONS_AFTER_NMS_CSV_HEADER.toByteArray())
            rows.forEach { debugRow ->
                outputStream.write(debugRow.toDetectionAfterNmsCsvLine().toByteArray())
            }
        }
        debugLog("Saved debug export detections after NMS rows=${rows.size} path=${outputFile.absolutePath}")
    } catch (e: Exception) {
        Log.e(TAG, "Failed to save debug export detections after NMS", e)
    }
}

private fun saveClassScoreAudit(rows: List<DebugExportRow>, cacheDir: File) {
    if (!DEBUG) return

    try {
        val outputFile = File(cacheDir, "class_score_audit.txt")
        FileOutputStream(outputFile).use { outputStream ->
            outputStream.write(createClassScoreAuditText(rows).toByteArray())
        }
        debugLog("Saved debug export class score audit path=${outputFile.absolutePath}")
    } catch (e: Exception) {
        Log.e(TAG, "Failed to save debug export class score audit", e)
    }
}

private fun saveTopRawCandidatesCsv(rows: List<DebugExportRow>, cacheDir: File) {
    if (!DEBUG) return

    try {
        val topRows = rows.sortedByDescending { it.rawMaxConfidence() }.take(100)
        val outputFile = File(cacheDir, "top_100_candidates.csv")
        FileOutputStream(outputFile).use { outputStream ->
            outputStream.write(RAW_TENSOR_CSV_HEADER.toByteArray())
            topRows.forEach { row ->
                outputStream.write(row.toRawTensorCsvLine().toByteArray())
            }
        }
        debugLog("Saved debug export top 100 raw candidates rows=${topRows.size} path=${outputFile.absolutePath}")
    } catch (e: Exception) {
        Log.e(TAG, "Failed to save debug export top 100 raw candidates", e)
    }
}

private const val RAW_TENSOR_CSV_HEADER =
    "tileIndex,tileOriginX,tileOriginY,candidateIndex,rawCx,rawCy,rawW,rawH," +
        "scoreCapped,scoreEggs,scoreLarvae,scoreOther,maxClassId,maxClassName,maxConfidence\n"

private const val DETECTIONS_BEFORE_NMS_CSV_HEADER =
    "tileIndex,tileOriginX,tileOriginY,candidateIndex,rawCx,rawCy,rawW,rawH," +
        "decodedX1,decodedY1,decodedX2,decodedY2,fullImageX1,fullImageY1,fullImageX2,fullImageY2," +
        "classId,className,confidence,coordinateMode,usedSigmoid\n"

private const val DETECTIONS_AFTER_NMS_CSV_HEADER =
    "classId,className,confidence,x1,y1,x2,y2,width,height,sourceTileIndex,sourceTileX,sourceTileY\n"

private fun DebugExportRow.toRawTensorCsvLine(): String {
    val maxClassId = rawMaxClassId()
    return StringBuilder()
        .append(tileIndex).append(',')
        .append(tileOriginX).append(',')
        .append(tileOriginY).append(',')
        .append(candidateIndex).append(',')
        .append(rawCx).append(',')
        .append(rawCy).append(',')
        .append(rawW).append(',')
        .append(rawH).append(',')
        .append(rawCappedScore).append(',')
        .append(rawEggsScore).append(',')
        .append(rawLarvaeScore).append(',')
        .append(rawOtherScore).append(',')
        .append(maxClassId).append(',')
        .append(CLASS_NAMES.getOrElse(maxClassId) { "unknown" }).append(',')
        .append(rawMaxConfidence())
        .append('\n')
        .toString()
}

private fun DebugExportRow.toDetectionBeforeNmsCsvLine(): String {
    return StringBuilder()
        .append(tileIndex).append(',')
        .append(tileOriginX).append(',')
        .append(tileOriginY).append(',')
        .append(candidateIndex).append(',')
        .append(rawCx).append(',')
        .append(rawCy).append(',')
        .append(rawW).append(',')
        .append(rawH).append(',')
        .append(decodedX1).append(',')
        .append(decodedY1).append(',')
        .append(decodedX2).append(',')
        .append(decodedY2).append(',')
        .append(fullImageX1).append(',')
        .append(fullImageY1).append(',')
        .append(fullImageX2).append(',')
        .append(fullImageY2).append(',')
        .append(selectedClassId).append(',')
        .append(selectedClassName).append(',')
        .append(selectedConfidence).append(',')
        .append(coordinateMode).append(',')
        .append(useSigmoidScores)
        .append('\n')
        .toString()
}

private fun DebugDetectionRow.toDetectionAfterNmsCsvLine(): String {
    val x1 = detection.cx - detection.w / 2f
    val y1 = detection.cy - detection.h / 2f
    val x2 = detection.cx + detection.w / 2f
    val y2 = detection.cy + detection.h / 2f
    return StringBuilder()
        .append(detection.classId).append(',')
        .append(CLASS_NAMES.getOrElse(detection.classId) { "unknown" }).append(',')
        .append(detection.confidence).append(',')
        .append(x1).append(',')
        .append(y1).append(',')
        .append(x2).append(',')
        .append(y2).append(',')
        .append(detection.w).append(',')
        .append(detection.h).append(',')
        .append(row.tileIndex).append(',')
        .append(row.tileOriginX).append(',')
        .append(row.tileOriginY)
        .append('\n')
        .toString()
}

private fun createClassScoreAuditText(rows: List<DebugExportRow>): String {
    val count = rows.size.coerceAtLeast(1)
    val highestCounts = IntArray(CLASS_NAMES.size)
    rows.forEach { row ->
        highestCounts[row.rawMaxClassId()]++
    }

    return StringBuilder()
        .append("max capped score: ").append(rows.maxOfOrNull { it.rawCappedScore } ?: 0f).append('\n')
        .append("max eggs score: ").append(rows.maxOfOrNull { it.rawEggsScore } ?: 0f).append('\n')
        .append("max larvae score: ").append(rows.maxOfOrNull { it.rawLarvaeScore } ?: 0f).append('\n')
        .append("max other score: ").append(rows.maxOfOrNull { it.rawOtherScore } ?: 0f).append('\n')
        .append("average capped score: ").append(rows.sumOf { it.rawCappedScore.toDouble() } / count).append('\n')
        .append("average eggs score: ").append(rows.sumOf { it.rawEggsScore.toDouble() } / count).append('\n')
        .append("average larvae score: ").append(rows.sumOf { it.rawLarvaeScore.toDouble() } / count).append('\n')
        .append("average other score: ").append(rows.sumOf { it.rawOtherScore.toDouble() } / count).append('\n')
        .append("number of candidates where capped is highest: ").append(highestCounts.getOrElse(0) { 0 }).append('\n')
        .append("number of candidates where eggs is highest: ").append(highestCounts.getOrElse(1) { 0 }).append('\n')
        .append("number of candidates where larvae is highest: ").append(highestCounts.getOrElse(2) { 0 }).append('\n')
        .append("number of candidates where other is highest: ").append(highestCounts.getOrElse(3) { 0 }).append('\n')
        .toString()
}

private fun DebugExportRow.rawMaxClassId(): Int {
    val scores = floatArrayOf(rawCappedScore, rawEggsScore, rawLarvaeScore, rawOtherScore)
    val maxScore = scores.maxOrNull() ?: return 0
    return when (maxScore) {
        scores[0] -> 0
        scores[1] -> 1
        scores[2] -> 2
        else -> 3
    }
}

private fun DebugExportRow.rawMaxConfidence(): Float =
    maxOf(rawCappedScore, rawEggsScore, rawLarvaeScore, rawOtherScore)

private fun findDebugRowsForDetections(
    detections: List<Detection>,
    debugRows: List<DebugDetectionRow>
): List<DebugDetectionRow> {
    val remainingRows = debugRows.toMutableList()
    return detections.mapNotNull { detection ->
        val index = remainingRows.indexOfFirst { it.detection == detection }
        if (index < 0) null else remainingRows.removeAt(index)
    }
}

private fun DebugExportRow.toCsvLine(): String {
    return StringBuilder()
        .append(tileIndex).append(',')
        .append(tileOriginX).append(',')
        .append(tileOriginY).append(',')
        .append(candidateIndex).append(',')
        .append(rawCx).append(',')
        .append(rawCy).append(',')
        .append(rawW).append(',')
        .append(rawH).append(',')
        .append(decodedX1).append(',')
        .append(decodedY1).append(',')
        .append(decodedX2).append(',')
        .append(decodedY2).append(',')
        .append(rawCappedScore).append(',')
        .append(rawEggsScore).append(',')
        .append(rawLarvaeScore).append(',')
        .append(rawOtherScore).append(',')
        .append(cappedScore).append(',')
        .append(eggsScore).append(',')
        .append(larvaeScore).append(',')
        .append(otherScore).append(',')
        .append(selectedClassId).append(',')
        .append(selectedClassName).append(',')
        .append(selectedConfidence).append(',')
        .append(useSigmoidScores).append(',')
        .append(coordinateMode)
        .append('\n')
        .toString()
}

// Debug-only overlay for checking whether detections match real cells or duplicate/background regions.
private fun saveDebugDetectionOverlay(
    source: Bitmap,
    detections: List<Detection>,
    cacheDir: File,
    suffix: String,
    fileName: String? = null
) {
    if (!DEBUG) return

    try {
        val overlay = source.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(overlay)
        val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = maxOf(1.5f, source.width / 1200f)
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
            textSize = maxOf(12f, source.width / 72f)
        }
        val textBackgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        detections.sortedByDescending { it.confidence }.forEach { detection ->
            if (
                !detection.cx.isFinite() ||
                !detection.cy.isFinite() ||
                !detection.w.isFinite() ||
                !detection.h.isFinite()
            ) {
                return@forEach
            }

            val left = (detection.cx - detection.w / 2f).coerceIn(0f, source.width.toFloat())
            val top = (detection.cy - detection.h / 2f).coerceIn(0f, source.height.toFloat())
            val right = (detection.cx + detection.w / 2f).coerceIn(0f, source.width.toFloat())
            val bottom = (detection.cy + detection.h / 2f).coerceIn(0f, source.height.toFloat())
            if (right <= left || bottom <= top) return@forEach

            val classColor = OVERLAY_COLORS.getOrElse(detection.classId) { Color.WHITE }
            val label = OVERLAY_LABELS.getOrElse(detection.classId) { "unknown" }
            val labelText = "$label ${String.format(Locale.US, "%.1f", detection.confidence)}"

            boxPaint.color = classColor
            textBackgroundPaint.color = classColor
            canvas.drawRect(left, top, right, bottom, boxPaint)

            val textPadding = 3f
            val textWidth = textPaint.measureText(labelText)
            val textHeight = textPaint.textSize
            val labelLeft = left
            val labelTop = (top - textHeight - textPadding * 2).coerceAtLeast(0f)
            val labelRight = (labelLeft + textWidth + textPadding * 2).coerceAtMost(source.width.toFloat())
            val labelBottom = labelTop + textHeight + textPadding * 2

            canvas.drawRect(labelLeft, labelTop, labelRight, labelBottom, textBackgroundPaint)
            canvas.drawText(labelText, labelLeft + textPadding, labelBottom - textPadding, textPaint)
        }

        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val outputFile = File(cacheDir, fileName ?: "hive_detection_overlay_${suffix}_$timestamp.png")
        FileOutputStream(outputFile).use { outputStream ->
            overlay.compress(Bitmap.CompressFormat.PNG, 100, outputStream)
        }
        overlay.recycle()
        debugLog("Saved detection overlay suffix=$suffix detections=${detections.size} path=${outputFile.absolutePath}")
    } catch (e: Exception) {
        Log.e(TAG, "Failed to save debug detection overlay", e)
    }
}

private fun logDetectionDebug(
    label: String,
    candidateCount: Int,
    confidenceThreshold: Float,
    useSigmoidScores: Boolean,
    detections: List<Detection>,
    confidenceSums: FloatArray,
    confidenceMins: FloatArray,
    confidenceMaxes: FloatArray
) {
    if (!DEBUG) return

    debugLog(
        "Detections $label threshold=$confidenceThreshold useSigmoidScores=$useSigmoidScores " +
            "rawCandidates=$candidateCount aboveThreshold=${detections.size}"
    )

    for (classIndex in CLASS_NAMES.indices) {
        val minConfidence = if (candidateCount == 0) 0f else confidenceMins[classIndex]
        val maxConfidence = if (candidateCount == 0) 0f else confidenceMaxes[classIndex]
        val averageConfidence = if (candidateCount == 0) 0f else confidenceSums[classIndex] / candidateCount
        debugLog(
            "Confidence ${CLASS_NAMES[classIndex]} min=$minConfidence max=$maxConfidence avg=$averageConfidence"
        )
    }

    logTopDetections(
        label = label,
        detections = detections
    )
}

private fun logTopDetections(label: String, detections: List<Detection>) {
    if (!DEBUG) return

    detections
        .sortedByDescending { it.confidence }
        .take(20)
        .forEachIndexed { index, detection ->
            debugLog(
                "Top ${index + 1} $label class=${CLASS_NAMES.getOrElse(detection.classId) { "unknown" }} " +
                    "confidence=${detection.confidence} cx=${detection.cx} cy=${detection.cy} " +
                    "w=${detection.w} h=${detection.h}"
            )
        }
}

private fun logClassMapping() {
    debugLog(
        "Class index mapping modelMetadata=$MODEL_CLASS_NAMES appLabels=$CLASS_NAMES " +
            "reporting capped=${CLASS_NAMES[0]} eggs=${CLASS_NAMES[1]} larvae=${CLASS_NAMES[2]} other=${CLASS_NAMES[3]}"
    )
    if (MODEL_CLASS_NAMES[2] != CLASS_NAMES[2]) {
        warnLog(
            "Model metadata class 2 is '${MODEL_CLASS_NAMES[2]}'; app reports it as '${CLASS_NAMES[2]}'. " +
                "Confirm this spelling mismatch against /kaggle/working/deepbee-yolo.yaml."
        )
    }
}

private fun logPostNmsSummary(
    confidenceThreshold: Float,
    useSigmoidScores: Boolean,
    detectionCount: Int,
    cappedCount: Int,
    eggsCount: Int,
    larvaeCount: Int,
    otherCount: Int
) {
    debugLog(
        "After NMS threshold=$confidenceThreshold useSigmoidScores=$useSigmoidScores " +
            "detections=$detectionCount capped=$cappedCount eggs=$eggsCount " +
            "larvae=$larvaeCount other=$otherCount"
    )
}

private fun detectYoloOutputLayout(shape: IntArray): YoloOutputInfo? {
    if (shape.size != 3 || shape[0] != 1) {
        warnLog("Unexpected YOLO output rank/batch. shape=${shape.contentToString()}")
        return null
    }

    val dim1 = shape[1]
    val dim2 = shape[2]
    val outputInfo = when {
        dim1 >= EXPECTED_YOLO_CHANNEL_COUNT && dim2 > EXPECTED_YOLO_CHANNEL_COUNT -> {
            YoloOutputInfo(
                layout = YoloOutputLayout.CHANNELS_FIRST,
                candidateCount = dim2,
                channelCount = dim1
            )
        }
        dim2 >= EXPECTED_YOLO_CHANNEL_COUNT && dim1 > EXPECTED_YOLO_CHANNEL_COUNT -> {
            YoloOutputInfo(
                layout = YoloOutputLayout.DETECTIONS_FIRST,
                candidateCount = dim1,
                channelCount = dim2
            )
        }
        else -> null
    }

    if (outputInfo == null) {
        warnLog("YOLO tensor layout looks unexpected. shape=${shape.contentToString()}")
        return null
    }

    validateYoloOutputInfo(outputInfo, shape.contentToString())
    return outputInfo
}

private fun detectYoloOutputLayout(output: Array<Array<FloatArray>>): YoloOutputInfo? {
    if (output.size != 1 || output[0].isEmpty()) {
        warnLog("Unexpected YOLO output array structure.")
        return null
    }

    val dim1 = output[0].size
    val dim2 = output[0][0].size
    return detectYoloOutputLayout(intArrayOf(output.size, dim1, dim2))
}

private fun validateYoloOutputInfo(outputInfo: YoloOutputInfo, shapeText: String) {
    if (outputInfo.channelCount < EXPECTED_YOLO_CHANNEL_COUNT) {
        warnLog(
            "YOLO channel count is too small. shape=$shapeText channelCount=${outputInfo.channelCount}"
        )
    }

    if (outputInfo.candidateCount != EXPECTED_YOLO_640_CANDIDATE_COUNT) {
        warnLog(
            "YOLO candidate count is not the expected 640-input count. " +
                "shape=$shapeText candidateCount=${outputInfo.candidateCount} " +
                "expected=$EXPECTED_YOLO_640_CANDIDATE_COUNT"
        )
    }
}

private fun logYoloOutputInfo(outputInfo: YoloOutputInfo) {
    debugLog(
        "YOLO output layout=${outputInfo.layout} candidateCount=${outputInfo.candidateCount} " +
            "channelCount=${outputInfo.channelCount}"
    )
}

private fun readYoloCandidate(
    output: Array<Array<FloatArray>>,
    outputInfo: YoloOutputInfo,
    candidateIndex: Int,
    useSigmoidScores: Boolean
): YoloCandidate? {
    if (candidateIndex !in 0 until outputInfo.candidateCount) return null

    val cx = readYoloValue(output, outputInfo, channelIndex = 0, candidateIndex = candidateIndex)
    val cy = readYoloValue(output, outputInfo, channelIndex = 1, candidateIndex = candidateIndex)
    val w = readYoloValue(output, outputInfo, channelIndex = 2, candidateIndex = candidateIndex)
    val h = readYoloValue(output, outputInfo, channelIndex = 3, candidateIndex = candidateIndex)

    if (!cx.isFinite() || !cy.isFinite() || !w.isFinite() || !h.isFinite()) {
        warnLog("Skipping candidate $candidateIndex with non-finite box values: cx=$cx cy=$cy w=$w h=$h")
        return null
    }

    val rawClassScores = FloatArray(CLASS_NAMES.size) { classIndex ->
        readYoloValue(
            output = output,
            outputInfo = outputInfo,
            channelIndex = BOX_CHANNEL_COUNT + classIndex,
            candidateIndex = candidateIndex
        )
    }
    val classScores = FloatArray(CLASS_NAMES.size) { classIndex ->
        decodeScore(rawClassScores[classIndex], useSigmoidScores = useSigmoidScores)
    }

    if (rawClassScores.any { !it.isFinite() } || classScores.any { !it.isFinite() }) {
        warnLog(
            "Skipping candidate $candidateIndex with non-finite class scores: ${classScores.contentToString()}"
        )
        return null
    }

    return YoloCandidate(
        cx = cx,
        cy = cy,
        w = w,
        h = h,
        rawClassScores = rawClassScores,
        classScores = classScores
    )
}

private fun readYoloValue(
    output: Array<Array<FloatArray>>,
    outputInfo: YoloOutputInfo,
    channelIndex: Int,
    candidateIndex: Int
): Float {
    return when (outputInfo.layout) {
        YoloOutputLayout.CHANNELS_FIRST -> output[0][channelIndex][candidateIndex]
        YoloOutputLayout.DETECTIONS_FIRST -> output[0][candidateIndex][channelIndex]
    }
}

private fun shouldUseSigmoidScores(output: Array<Array<FloatArray>>): Boolean {
    val outputInfo = detectYoloOutputLayout(output) ?: return false
    var maxScore = Float.NEGATIVE_INFINITY
    var minScore = Float.POSITIVE_INFINITY

    for (candidateIndex in 0 until outputInfo.candidateCount) {
        for (classIndex in CLASS_NAMES.indices) {
            val score = readYoloValue(
                output = output,
                outputInfo = outputInfo,
                channelIndex = BOX_CHANNEL_COUNT + classIndex,
                candidateIndex = candidateIndex
            )
            if (score.isFinite()) {
                maxScore = maxOf(maxScore, score)
                minScore = minOf(minScore, score)
            }
        }
    }

    if (!maxScore.isFinite() || !minScore.isFinite()) return false
    return minScore < 0f || maxScore > 1f
}

private fun transposeOutput(rawOutput: Array<Array<FloatArray>>): Array<Array<FloatArray>> {
    val candidateCount = rawOutput[0].size
    val channelCount = rawOutput[0][0].size
    val normalized = Array(1) { Array(channelCount) { FloatArray(candidateCount) } }
    for (candidateIndex in 0 until candidateCount) {
        for (channelIndex in 0 until channelCount) {
            normalized[0][channelIndex][candidateIndex] = rawOutput[0][candidateIndex][channelIndex]
        }
    }
    return normalized
}

private fun logOutputStats(
    outputShape: IntArray,
    output: Array<Array<FloatArray>>
) {
    val outputInfo = detectYoloOutputLayout(output)
    if (outputInfo == null) {
        warnLog("Cannot log output stats; unexpected normalized output layout.")
        return
    }
    val candidateCount = outputInfo.candidateCount
    val classMins = FloatArray(CLASS_NAMES.size) { Float.POSITIVE_INFINITY }
    val classMaxes = FloatArray(CLASS_NAMES.size) { Float.NEGATIVE_INFINITY }

    for (candidateIndex in 0 until candidateCount) {
        for (classIndex in CLASS_NAMES.indices) {
            val score = readYoloValue(
                output = output,
                outputInfo = outputInfo,
                channelIndex = BOX_CHANNEL_COUNT + classIndex,
                candidateIndex = candidateIndex
            )
            if (score.isFinite()) {
                classMins[classIndex] = minOf(classMins[classIndex], score)
                classMaxes[classIndex] = maxOf(classMaxes[classIndex], score)
            }
        }
    }

    debugLog(
        "Output shape=${outputShape.contentToString()} candidates=$candidateCount " +
            "capped=[${safeConfidenceMin(classMins[0])},${safeConfidenceMax(classMaxes[0])}] " +
            "eggs=[${safeConfidenceMin(classMins[1])},${safeConfidenceMax(classMaxes[1])}] " +
            "larvae=[${safeConfidenceMin(classMins[2])},${safeConfidenceMax(classMaxes[2])}] " +
            "other=[${safeConfidenceMin(classMins[3])},${safeConfidenceMax(classMaxes[3])}]"
    )
}

private fun safeConfidenceMin(value: Float): Float =
    if (value == Float.POSITIVE_INFINITY) 0f else value

private fun safeConfidenceMax(value: Float): Float =
    if (value == Float.NEGATIVE_INFINITY) 0f else value
