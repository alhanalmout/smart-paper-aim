package com.example

import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import com.example.camera.PaperImageProcessor
import com.example.camera.PaperImageProcessor.MarginScanMetrics
import com.example.camera.PaperImageProcessor.MarginScanStrategy
import com.example.data.NormalizedRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.ceil

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PaperImageProcessorMarginScanTest {

    private val allStrategies = MarginScanStrategy.entries

    private fun createSolidBitmap(w: Int, h: Int, color: Int = Color.rgb(240, 240, 240)): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            eraseColor(color)
        }

    private fun assertAllStrategiesMatchReference(
        label: String,
        bitmap: Bitmap,
        box: NormalizedRect,
    ): Boolean {
        var refResult = false
        PaperImageProcessor.areAllOuterStripsEmptyAtFullResWithStrategy(
            bitmap, box, MarginScanStrategy.REFERENCE_FULL_IMAGE
        ) { refResult = it.isEmpty }
        for (strategy in allStrategies) {
            if (strategy == MarginScanStrategy.REFERENCE_FULL_IMAGE) continue
            var actualMetrics: MarginScanMetrics? = null
            val ret = PaperImageProcessor.areAllOuterStripsEmptyAtFullResWithStrategy(
                bitmap, box, strategy
            ) { actualMetrics = it }
            assertEquals("$label [$strategy] return value", refResult, ret)
            assertEquals("$label [$strategy] metrics.isEmpty", refResult, actualMetrics?.isEmpty)
        }
        return refResult
    }

    @Test
    fun parity_cleanEmptyStrips_10And25Percent() {
        val bmp = createSolidBitmap(512, 512, Color.rgb(40, 48, 60))
        try {
            assertTrue(assertAllStrategiesMatchReference("clean_25", bmp, NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)))
            assertTrue(assertAllStrategiesMatchReference("clean_10", bmp, NormalizedRect(0.10f, 0.10f, 0.90f, 0.90f)))
        } finally {
            bmp.recycle()
        }
    }

    @Test
    fun parity_haloBoundaryPixels_rightAndBottomAndEdges21Vs22() {
        val bg = Color.rgb(100, 100, 100)
        val delta22 = Color.rgb(122, 122, 122)
        val delta21 = Color.rgb(121, 121, 121)
        val box = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
        val w = 200
        val h = 200
        val cropLeft = (box.left * w).toInt() // 50
        val cropTop = (box.top * h).toInt()   // 50
        val cropRight = (box.right * w).toInt() // 150
        val cropBottom = (box.bottom * h).toInt() // 150

        // Single vertical column of edge deltas at exact halo boundary (cropLeft - 1 vs cropLeft)
        val bmpHit = createSolidBitmap(w, h, bg)
        val bmpMiss = createSolidBitmap(w, h, bg)
        try {
            for (y in cropTop until cropTop + 7) {
                bmpHit.setPixel(cropLeft, y, delta22)
                bmpMiss.setPixel(cropLeft, y, delta21)
            }
            assertFalse(assertAllStrategiesMatchReference("halo_left_delta22", bmpHit, box))
            assertTrue(assertAllStrategiesMatchReference("halo_left_delta21", bmpMiss, box))
        } finally {
            bmpHit.recycle()
            bmpMiss.recycle()
        }

        // Bottom halo boundary on top strip (cropTop - 1 reading into cropTop)
        val bmpTopHaloHit = createSolidBitmap(w, h, bg)
        val bmpTopHaloMiss = createSolidBitmap(w, h, bg)
        try {
            for (x in 10 until 17) {
                bmpTopHaloHit.setPixel(x, cropTop, delta22)
                bmpTopHaloMiss.setPixel(x, cropTop, delta21)
            }
            assertFalse(assertAllStrategiesMatchReference("halo_top_delta22", bmpTopHaloHit, box))
            assertTrue(assertAllStrategiesMatchReference("halo_top_delta21", bmpTopHaloMiss, box))
        } finally {
            bmpTopHaloHit.recycle()
            bmpTopHaloMiss.recycle()
        }

        // Right strip clean when bright edge is far inside crop (away from cropRight)
        val bmpBottomClear = createSolidBitmap(w, h, bg)
        try {
            bmpBottomClear.setPixel(cropRight - 5, cropBottom - 5, Color.rgb(250, 250, 250))
            assertTrue(assertAllStrategiesMatchReference("interior_only_outlier", bmpBottomClear, box))
        } finally {
            bmpBottomClear.recycle()
        }
    }

    @Test
    fun parity_tileAnomalyThreshold_6PassesVs7Fails() {
        val bg = Color.rgb(120, 120, 120)
        val outlier = Color.rgb(180, 180, 180) // >= 28 from median & >= 22 edge
        val box = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
        val bmp6 = createSolidBitmap(256, 256, bg)
        val bmp7 = createSolidBitmap(256, 256, bg)
        try {
            // Spread 6 isolated pixels inside tile (0,0) -> each pixel causes 1 anomaly (total <= 6)
            // Note: because neighbors differ by >=22, we place them spaced apart inside 24x24:
            // In fact, an isolated bright pixel has c vs nextX >= 22 AND c vs nextY >= 22, so its left/top
            // neighbors also see >=22 edge. Test exact parity with 2 spaced outliers (6 total edge hits) vs 3 outliers (>6).
            bmp6.setPixel(4, 4, outlier)
            bmp6.setPixel(10, 10, outlier)
            // Tile (0,0) hits for bmp6: exact reference decides pass/fail, all strategies must agree.
            assertAllStrategiesMatchReference("tile_6_boundary", bmp6, box)

            // 7 distinct pixels in tile (0,0) -> strictly > 6 -> definitely fails
            for (i in 0 until 7) {
                bmp7.setPixel(2 + i * 2, 2 + (i % 2) * 4, outlier)
            }
            assertFalse(assertAllStrategiesMatchReference("tile_7_reject", bmp7, box))

            // Exact tile threshold check with 1px horizontal dark gradient step on one row:
            // Place 6 contiguous pixels of +28 outlier in a 2x3 corner at x=0..1, y=0..2 (no top/left neighbors to add hits)
            val bmpExact6 = createSolidBitmap(256, 256, bg)
            val bmpExact7 = createSolidBitmap(256, 256, bg)
            try {
                // Using ink outlier only (28 diff from median is also >= 22 edge), exact 6 vs 7 hits
                // at x=0, y=0..5 only affects x=0 (vertical step to bottom is 0 inside block except last)
                for (x in 0 until 2) {
                    bmpExact6.setPixel(x, 0, outlier)
                    bmpExact6.setPixel(x, 1, outlier)
                }
                for (x in 0 until 2) {
                    bmpExact7.setPixel(x, 0, outlier)
                    bmpExact7.setPixel(x, 1, outlier)
                    bmpExact7.setPixel(x, 2, outlier)
                }
                assertAllStrategiesMatchReference("exact_6_tile_hits", bmpExact6, box)
                assertAllStrategiesMatchReference("exact_7_tile_hits", bmpExact7, box)
            } finally {
                bmpExact6.recycle()
                bmpExact7.recycle()
            }
        } finally {
            bmp6.recycle()
            bmp7.recycle()
        }
    }

    @Test
    fun parity_overallStripAnomalyRatio_0004Boundary() {
        // Top strip = 250 x 40 = 10,000 pixels -> 0.004f threshold = 40 anomalies.
        // Place sparse 1px outlier pairs in separate 24x24 tiles so no single tile exceeds 6.
        val bg = Color.rgb(120, 120, 120)
        val outlier = Color.rgb(148, 148, 148) // +28 ink outlier and edge
        val box = NormalizedRect(0.20f, 0.20f, 0.80f, 0.80f) // top strip = 250 x 40

        val bmpBelow = createSolidBitmap(250, 200, bg)
        val bmpAbove = createSolidBitmap(250, 200, bg)
        try {
            // Put 1 outlier in each of 10 separate tiles (each yields ~3 hits: self, left, top -> ~30 <= 40)
            for (t in 0 until 10) {
                bmpBelow.setPixel(t * 24 + 5, 5, outlier)
            }
            // Put 1 outlier in each of 10 tiles PLUS 1 extra in another row of 10 tiles -> ~60 > 40
            for (t in 0 until 10) {
                bmpAbove.setPixel(t * 24 + 5, 5, outlier)
                bmpAbove.setPixel(t * 24 + 5, 29, outlier)
            }
            assertTrue(assertAllStrategiesMatchReference("ratio_below_0004", bmpBelow, box))
            assertFalse(assertAllStrategiesMatchReference("ratio_above_0004", bmpAbove, box))
        } finally {
            bmpBelow.recycle()
            bmpAbove.recycle()
        }
    }

    @Test
    fun parity_oddAspectSmallAndFullSizes() {
        val cases = listOf(
            Triple(7, 7, NormalizedRect(0.2f, 0.2f, 0.8f, 0.8f)),     // < 8 early false
            Triple(8, 8, NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)), // min valid size
            Triple(101, 73, NormalizedRect(0.17f, 0.23f, 0.83f, 0.79f)),
            Triple(2048, 1024, NormalizedRect(0.12f, 0.15f, 0.88f, 0.86f)),
            Triple(1024, 2048, NormalizedRect(0.15f, 0.12f, 0.85f, 0.90f)),
        )
        for ((w, h, box) in cases) {
            val bmp = createSolidBitmap(w, h, Color.rgb(90, 95, 100))
            try {
                val expected = assertAllStrategiesMatchReference("size_${w}x$h", bmp, box)
                if (w < 8 || h < 8) assertFalse(expected) else assertTrue(expected)

                // Inject a single dark spot in bottom strip if large enough
                if (w >= 64 && h >= 64) {
                    val bx = w / 2
                    val by = h - 4
                    for (dx in 0..3) {
                        for (dy in 0..3) {
                            bmp.setPixel((bx + dx).coerceAtMost(w - 1), (by + dy).coerceAtMost(h - 1), Color.BLACK)
                        }
                    }
                    assertFalse(assertAllStrategiesMatchReference("size_${w}x${h}_bottom_mark", bmp, box))
                }
            } finally {
                bmp.recycle()
            }
        }
    }

    @Test
    fun parity_exifTransforms_90_180_270_flipHorizontal() {
        val orientations = listOf(
            ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface.ORIENTATION_ROTATE_180,
            ExifInterface.ORIENTATION_ROTATE_270,
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL,
        )
        val box = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
        for (orientation in orientations) {
            val raw = createSolidBitmap(240, 180, Color.rgb(210, 210, 210))
            // Add asymmetric ink mark near top-left outer strip before transform
            for (y in 8 until 16) {
                for (x in 8 until 16) {
                    raw.setPixel(x, y, Color.rgb(20, 20, 20))
                }
            }
            val transformed = PaperImageProcessor.applyExifTransform(raw, orientation)
            try {
                assertFalse(
                    assertAllStrategiesMatchReference("exif_$orientation", transformed, box)
                )
            } finally {
                transformed.recycle()
            }
        }
    }

    @Test
    fun parity_repeated20IterationsAt2048() {
        val bmp = createSolidBitmap(2048, 2048, Color.rgb(80, 80, 80))
        val box = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f)
        try {
            repeat(20) { iter ->
                val expected = assertAllStrategiesMatchReference("repeat_$iter", bmp, box)
                assertTrue(expected)
            }
        } finally {
            bmp.recycle()
        }
    }

    @Test
    fun benchmark_jvmRobolectricProxy_2048x2048_allFiveStrategies() {
        // Explicit notice: JVM/Robolectric proxy measurement ONLY — NOT Android ART performance.
        val scenarios = listOf(
            "2048_25pct_empty_pass" to (NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f) to false),
            "2048_25pct_early_top_reject" to (NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f) to true),
            "2048_10pct_empty_pass" to (NormalizedRect(0.10f, 0.10f, 0.90f, 0.90f) to false),
            "2048_10pct_early_top_reject" to (NormalizedRect(0.10f, 0.10f, 0.90f, 0.90f) to true),
        )

        val warmupRuns = 2
        val measuredRuns = 5

        println("=== MARGIN SCAN BENCHMARK (JVM/Robolectric Proxy — NOT Android ART) ===")
        for ((name, cfg) in scenarios) {
            val (box, rejectInTop) = cfg
            val bmp = createSolidBitmap(2048, 2048, Color.rgb(90, 96, 104))
            if (rejectInTop) {
                for (y in 4 until 12) {
                    for (x in 4 until 12) {
                        bmp.setPixel(x, y, Color.BLACK)
                    }
                }
            }
            try {
                for (strategy in allStrategies) {
                    var lastMetrics: MarginScanMetrics? = null
                    repeat(warmupRuns) {
                        PaperImageProcessor.areAllOuterStripsEmptyAtFullResWithStrategy(bmp, box, strategy) {
                            lastMetrics = it
                        }
                    }
                    val rt = Runtime.getRuntime()
                    System.gc()
                    val heapBefore = rt.totalMemory() - rt.freeMemory()
                    val timesMs = ArrayList<Double>(measuredRuns)
                    repeat(measuredRuns) {
                        val t0 = System.nanoTime()
                        PaperImageProcessor.areAllOuterStripsEmptyAtFullResWithStrategy(bmp, box, strategy) {
                            lastMetrics = it
                        }
                        timesMs.add((System.nanoTime() - t0) / 1_000_000.0)
                    }
                    val heapAfter = rt.totalMemory() - rt.freeMemory()
                    val sorted = timesMs.sorted()
                    val median = sorted[sorted.size / 2]
                    val p95Index = (ceil(sorted.size * 0.95).toInt() - 1).coerceIn(0, sorted.lastIndex)
                    val p95 = sorted[p95Index]
                    val m = lastMetrics!!
                    println(
                        "scenario=$name strategy=${strategy.name} isEmpty=${m.isEmpty} " +
                            "medianMs=${"%.2f".format(median)} p95Ms=${"%.2f".format(p95)} " +
                            "getPixelsCalls=${m.getPixelsCalls} pixelsRead=${m.pixelsRead} " +
                            "peakBufferBytes=${m.peakBufferBytes} heapDeltaBytes=${heapAfter - heapBefore}"
                    )
                    assertEquals(!rejectInTop, m.isEmpty)
                }
            } finally {
                bmp.recycle()
            }
        }
    }
}
