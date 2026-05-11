package com.artificialigorots.locaclient

import com.artificialigorots.locaclient.ai.PostProcessingConfig
import com.artificialigorots.locaclient.ai.summarizeDetections
import com.artificialigorots.locaclient.ai.summarizeDetectionsWithDiagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HiveAnalyzerTest {
    @Test
    fun summarizeDetections_countsTopClassAndSuppressesDuplicates() {
        val output = emptyOutput()

        putCandidate(output, index = 0, cx = 100f, cy = 100f, w = 20f, h = 20f, classId = 0, score = 0.85f)
        putCandidate(output, index = 1, cx = 102f, cy = 101f, w = 20f, h = 20f, classId = 0, score = 0.80f)
        putCandidate(output, index = 2, cx = 200f, cy = 200f, w = 30f, h = 30f, classId = 1, score = 0.92f)
        putCandidate(output, index = 3, cx = 300f, cy = 300f, w = 25f, h = 25f, classId = 3, score = 0.70f)

        val summary = summarizeDetections(output)

        assertEquals(1, summary.cappedCount)
        assertEquals(1, summary.eggsCount)
        assertEquals(0, summary.larvaeCount)
        assertEquals(1, summary.otherCount)
    }

    @Test
    fun summarizeDetections_rejectsLowConfidenceNoise() {
        val output = emptyOutput()

        putCandidate(output, index = 0, cx = 100f, cy = 100f, w = 20f, h = 20f, classId = 0, score = 0.20f)
        putCandidate(output, index = 1, cx = 200f, cy = 200f, w = 20f, h = 20f, classId = 1, score = 0.35f)

        val summary = summarizeDetections(output)

        assertEquals(0, summary.totalCells)
    }

    @Test
    fun summarizeDetections_rejectsAmbiguousClassScores() {
        val output = emptyOutput()

        putCandidate(output, index = 0, cx = 100f, cy = 100f, w = 20f, h = 20f, classId = 1, score = 0.72f)
        output[0][6][0] = 0.71f

        val summary = summarizeDetections(output)

        assertEquals(0, summary.totalCells)
    }

    @Test
    fun summarizeDetections_rejectsUnreasonableBoxes() {
        val output = emptyOutput()

        putCandidate(output, index = 0, cx = 100f, cy = 100f, w = 2f, h = 20f, classId = 0, score = 0.90f)
        putCandidate(output, index = 1, cx = 200f, cy = 200f, w = 300f, h = 20f, classId = 1, score = 0.90f)
        putCandidate(output, index = 2, cx = 800f, cy = 200f, w = 20f, h = 20f, classId = 2, score = 0.90f)

        val summary = summarizeDetections(output)

        assertEquals(0, summary.totalCells)
    }

    @Test
    fun detectionSummary_marksNoDetectionsAsInvalidHiveScan() {
        val output = emptyOutput()

        val diagnostics = summarizeDetectionsWithDiagnostics(output)

        assertEquals(0, diagnostics.scanSummary.totalCells)
        assertFalse(diagnostics.isValidHiveScan)
    }

    @Test
    fun detectionSummary_marksAnyAcceptedDetectionAsValidHiveScan() {
        val output = emptyOutput()

        putCandidate(output, index = 0, cx = 100f, cy = 100f, w = 20f, h = 20f, classId = 0, score = 0.90f)

        val diagnostics = summarizeDetectionsWithDiagnostics(output)

        assertEquals(1, diagnostics.scanSummary.totalCells)
        assertTrue(diagnostics.isValidHiveScan)
    }

    @Test
    fun summarizeDetections_canUseCustomThresholdsForCalibration() {
        val output = emptyOutput()

        putCandidate(output, index = 0, cx = 100f, cy = 100f, w = 20f, h = 20f, classId = 1, score = 0.38f)

        val diagnostics = summarizeDetectionsWithDiagnostics(
            output,
            PostProcessingConfig(confidenceThresholds = floatArrayOf(0.45f, 0.35f, 0.60f, 0.55f))
        )

        assertEquals(1, diagnostics.scanSummary.eggsCount)
    }

    private fun emptyOutput(candidateCount: Int = 8400): Array<Array<FloatArray>> =
        Array(1) { Array(8) { FloatArray(candidateCount) } }

    private fun putCandidate(
        output: Array<Array<FloatArray>>,
        index: Int,
        cx: Float,
        cy: Float,
        w: Float,
        h: Float,
        classId: Int,
        score: Float
    ) {
        output[0][0][index] = cx
        output[0][1][index] = cy
        output[0][2][index] = w
        output[0][3][index] = h
        output[0][4 + classId][index] = score
    }
}
