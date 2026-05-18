package com.artificialigorots.locaclient

import com.artificialigorots.locaclient.ai.Detection
import com.artificialigorots.locaclient.ai.calculateIoU
import com.artificialigorots.locaclient.ai.classAwareNms
import com.artificialigorots.locaclient.ai.nonMaxSuppression
import com.artificialigorots.locaclient.ai.summarizeDetections
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Example local unit test, which will execute on the development machine (host).
 *
 * See [testing documentation](http://d.android.com/tools/testing).
 */
class ExampleUnitTest {
    @Test
    fun summarizeDetections_countsTopClassAndSuppressesDuplicates() {
        val output = Array(1) { Array(8) { FloatArray(8400) } }

        output[0][0][0] = 100f
        output[0][1][0] = 100f
        output[0][2][0] = 20f
        output[0][3][0] = 20f
        output[0][4][0] = 0.85f

        output[0][0][1] = 102f
        output[0][1][1] = 101f
        output[0][2][1] = 20f
        output[0][3][1] = 20f
        output[0][4][1] = 0.80f

        output[0][0][2] = 200f
        output[0][1][2] = 200f
        output[0][2][2] = 30f
        output[0][3][2] = 30f
        output[0][5][2] = 0.92f

        output[0][0][3] = 300f
        output[0][1][3] = 300f
        output[0][2][3] = 25f
        output[0][3][3] = 25f
        output[0][7][3] = 0.70f

        val summary = summarizeDetections(output)

        assertEquals(1, summary.cappedCount)
        assertEquals(1, summary.eggsCount)
        assertEquals(0, summary.larvaeCount)
        assertEquals(1, summary.otherCount)
    }

    @Test
    fun calculateIoU_returnsExpectedOverlapForSameCoordinateSystem() {
        val boxA = Detection(cx = 50f, cy = 50f, w = 20f, h = 20f, confidence = 0.9f, classId = 0)
        val boxB = Detection(cx = 60f, cy = 50f, w = 20f, h = 20f, confidence = 0.8f, classId = 0)

        assertEquals(0.333f, calculateIoU(boxA, boxB), 0.001f)
    }

    @Test
    fun nonMaxSuppression_discardsInvalidBoxesAndSortsByConfidence() {
        val detections = listOf(
            Detection(cx = 50f, cy = 50f, w = 20f, h = 20f, confidence = 0.70f, classId = 0),
            Detection(cx = 55f, cy = 50f, w = 20f, h = 20f, confidence = 0.90f, classId = 0),
            Detection(cx = 200f, cy = 200f, w = -1f, h = 20f, confidence = 0.99f, classId = 0)
        )

        val kept = nonMaxSuppression(detections, iouThreshold = 0.45f)

        assertEquals(1, kept.size)
        assertEquals(0.90f, kept[0].confidence, 0.001f)
    }

    @Test
    fun classAwareNms_doesNotSuppressDifferentClasses() {
        val detections = listOf(
            Detection(cx = 50f, cy = 50f, w = 20f, h = 20f, confidence = 0.90f, classId = 0),
            Detection(cx = 50f, cy = 50f, w = 20f, h = 20f, confidence = 0.80f, classId = 1)
        )

        val kept = classAwareNms(detections, iouThreshold = 0.45f)

        assertEquals(2, kept.size)
        assertTrue(kept.any { it.classId == 0 })
        assertTrue(kept.any { it.classId == 1 })
    }
}
