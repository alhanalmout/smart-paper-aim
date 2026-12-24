package com.example.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import androidx.camera.core.ImageProxy
import com.example.data.NormalizedRect
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class FrameAnalysisMetrics(
    val paperFound: Boolean,
    val bounds: NormalizedRect?,
    val visibilityScore: Float,
    val sharpnessScore: Double,
    val edgeDensity: Float,
    val dHashHex: String,
    val motionSignature: IntArray,
    val contrastSpread: Int = 0,
    val outerMarginEdgeDensity: Float = 0f,
)

enum class VisualInputQualityLevel {
    GOOD,
    FAIR,
    LOW_QUALITY,
}

data class ImageQualityAssessment(
    val width: Int,
    val height: Int,
    val sharpnessScore: Double,
    val contrastSpread: Int,
    val edgeDensity: Float,
    val qualityLevel: VisualInputQualityLevel,
    val isUnreadableLikely: Boolean,
    val warnings: List<String> = emptyList(),
)

data class PreparedPaperImage(
    val bitmap: Bitmap,
    val originalBitmap: Bitmap,
    val originalWidth: Int,
    val originalHeight: Int,
    val processedWidth: Int,
    val processedHeight: Int,
    val exifOrientationApplied: Int = ExifInterface.ORIENTATION_NORMAL,
    val cropRegionInOriginal: NormalizedRect = NormalizedRect(0f, 0f, 1f, 1f),
    val wasAdaptivelyCropped: Boolean = false,
    val quality: ImageQualityAssessment,
)

object PaperImageProcessor {

    private const val ANALYSIS_MAX_DIM = 192
    private const val SIGNATURE_W = 32
    private const val SIGNATURE_H = 24
    internal const val MAX_OUTPUT_DIMENSION = 2048
    internal const val JPEG_QUALITY = 92
    private const val SAFE_CROP_PADDING = 0.06f
    private const val MIN_CROP_CONTRAST_SPREAD = 35
    private const val MIN_BORDER_CLEARANCE_FRACTION = 0.025f
    private const val MARGIN_TILE_SIZE = 24
    private const val MAX_MARGIN_TILE_ANOMALY_PIXELS = 6
    private const val MAX_MARGIN_STRIP_ANOMALY_RATIO = 0.004f

    /**
     * Analyzes the Y-plane (luminance) of a CameraX ImageProxy in upright orientation.
     * Avoids allocating full ARGB Bitmaps per frame for smooth operation on low-RAM devices
     * such as Samsung Galaxy A11 and Samsung Galaxy Tab A7.
     */
    fun analyzeYPlane(imageProxy: ImageProxy): FrameAnalysisMetrics {
        val plane = imageProxy.planes[0]
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val srcW = imageProxy.width
        val srcH = imageProxy.height
        val rotation = ((imageProxy.imageInfo.rotationDegrees % 360) + 360) % 360

        val uprightW = if (rotation == 90 || rotation == 270) srcH else srcW
        val uprightH = if (rotation == 90 || rotation == 270) srcW else srcH

        val scale = ANALYSIS_MAX_DIM.toFloat() / max(uprightW, uprightH).coerceAtLeast(1)
        val dstW = (uprightW * scale).toInt().coerceAtLeast(32)
        val dstH = (uprightH * scale).toInt().coerceAtLeast(32)

        val luma = IntArray(dstW * dstH)
        val hist = IntArray(256)
        val limit = buffer.limit()

        for (y in 0 until dstH) {
            val uY = (y * uprightH) / dstH
            for (x in 0 until dstW) {
                val uX = (x * uprightW) / dstW
                val (sX, sY) = when (rotation) {
                    90 -> uY to (srcH - 1 - uX)
                    180 -> (srcW - 1 - uX) to (srcH - 1 - uY)
                    270 -> (srcW - 1 - uY) to uX
                    else -> uX to uY
                }
                val cX = sX.coerceIn(0, srcW - 1)
                val cY = sY.coerceIn(0, srcH - 1)
                val offset = cY * rowStride + cX * pixelStride
                val value = if (offset in 0 until limit) buffer.get(offset).toInt() and 0xFF else 0
                luma[y * dstW + x] = value
                hist[value]++
            }
        }

        return analyzeLuminanceGrid(luma, dstW, dstH, hist)
    }

    /**
     * Analyzes an upright Bitmap directly (used for Photo Picker imports, preparation, & unit tests).
     */
    fun analyzeBitmap(bitmap: Bitmap): FrameAnalysisMetrics {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            throw IllegalStateException("Bitmap is recycled or invalid (${bitmap.width}x${bitmap.height}).")
        }
        val scale = ANALYSIS_MAX_DIM.toFloat() / max(bitmap.width, bitmap.height).coerceAtLeast(1)
        val dstW = (bitmap.width * scale).toInt().coerceAtLeast(32)
        val dstH = (bitmap.height * scale).toInt().coerceAtLeast(32)
        val scaled = Bitmap.createScaledBitmap(bitmap, dstW, dstH, true)
        val pixels = IntArray(dstW * dstH)
        scaled.getPixels(pixels, 0, dstW, 0, 0, dstW, dstH)
        if (scaled !== bitmap) scaled.recycle()

        val luma = IntArray(dstW * dstH)
        val hist = IntArray(256)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val y = ((77 * r + 150 * g + 29 * b) shr 8).coerceIn(0, 255)
            luma[i] = y
            hist[y]++
        }
        return analyzeLuminanceGrid(luma, dstW, dstH, hist)
    }

    private fun analyzeLuminanceGrid(
        luma: IntArray,
        w: Int,
        h: Int,
        hist: IntArray,
    ): FrameAnalysisMetrics {
        val total = w * h
        var sum = 0L
        for (i in 0..255) sum += i.toLong() * hist[i]
        val mean = (sum / total.coerceAtLeast(1)).toInt()

        var cumulative = 0
        var p30 = mean
        var p75 = mean
        for (i in 0..255) {
            cumulative += hist[i]
            if (cumulative >= total * 0.30 && p30 == mean) p30 = i
            if (cumulative >= total * 0.75) {
                p75 = i
                break
            }
        }

        // Paper sheets are bright relative to the surrounding desk surface.
        val contrastSpread = (p75 - p30).coerceAtLeast(0)
        val adaptiveThreshold = (p30 + contrastSpread * 0.58f).toInt().coerceIn(115, 220)

        val rowCounts = IntArray(h)
        val colCounts = IntArray(w)
        var brightTotal = 0

        for (y in 0 until h) {
            val rowOffset = y * w
            for (x in 0 until w) {
                if (luma[rowOffset + x] >= adaptiveThreshold) {
                    rowCounts[y]++
                    colCounts[x]++
                    brightTotal++
                }
            }
        }

        val minRowHits = (w * 0.24f).toInt().coerceAtLeast(6)
        val minColHits = (h * 0.24f).toInt().coerceAtLeast(6)

        var top = -1
        var bottom = -1
        for (y in 0 until h) {
            if (rowCounts[y] >= minRowHits) {
                if (top == -1) top = y
                bottom = y
            }
        }
        var left = -1
        var right = -1
        for (x in 0 until w) {
            if (colCounts[x] >= minColHits) {
                if (left == -1) left = x
                right = x
            }
        }

        val boundsValid = top in 0 until bottom && left in 0 until right
        val rawBounds = if (boundsValid) {
            NormalizedRect(
                left = (left.toFloat() / w).coerceIn(0f, 1f),
                top = (top.toFloat() / h).coerceIn(0f, 1f),
                right = ((right + 1).toFloat() / w).coerceIn(0f, 1f),
                bottom = ((bottom + 1).toFloat() / h).coerceIn(0f, 1f),
            )
        } else {
            null
        }

        var fillDensity = 0f
        var sharpness = 0.0
        var edgeDensity = 0f

        val roiLeft = (left.takeIf { it >= 0 } ?: (w * 0.1f).toInt()).coerceIn(1, w - 2)
        val roiTop = (top.takeIf { it >= 0 } ?: (h * 0.1f).toInt()).coerceIn(1, h - 2)
        val roiRight = (right.takeIf { it > roiLeft } ?: (w * 0.9f).toInt()).coerceIn(roiLeft + 1, w - 2)
        val roiBottom = (bottom.takeIf { it > roiTop } ?: (h * 0.9f).toInt()).coerceIn(roiTop + 1, h - 2)

        if (rawBounds != null) {
            var brightInBox = 0
            val boxArea = ((roiRight - roiLeft + 1) * (roiBottom - roiTop + 1)).coerceAtLeast(1)
            for (y in roiTop..roiBottom) {
                val off = y * w
                for (x in roiLeft..roiRight) {
                    if (luma[off + x] >= adaptiveThreshold) brightInBox++
                }
            }
            fillDensity = brightInBox.toFloat() / boxArea
        }

        // Laplacian variance (focus/sharpness) and edge ratio inside ROI.
        var lapSum = 0.0
        var lapSqSum = 0.0
        var edgeHits = 0
        var sampleCount = 0

        for (y in roiTop..roiBottom) {
            val rowOff = y * w
            for (x in roiLeft..roiRight) {
                val idx = rowOff + x
                val c = luma[idx]
                val lap = (luma[idx - 1] + luma[idx + 1] + luma[idx - w] + luma[idx + w] - 4 * c).toDouble()
                lapSum += lap
                lapSqSum += lap * lap

                val gx = abs(luma[idx + 1] - luma[idx - 1])
                val gy = abs(luma[idx + w] - luma[idx - w])
                if (gx + gy > 32) edgeHits++
                sampleCount++
            }
        }

        if (sampleCount > 0) {
            val lapMean = lapSum / sampleCount
            sharpness = (lapSqSum / sampleCount) - (lapMean * lapMean)
            edgeDensity = edgeHits.toFloat() / sampleCount
        }

        val brightFraction = brightTotal.toFloat() / total.coerceAtLeast(1)
        val area = rawBounds?.area ?: 0f
        val aspect = rawBounds?.let { if (it.height > 0.01f) it.width / it.height else 0f } ?: 0f

        val hasReasonableGeometry = rawBounds != null &&
            area in 0.14f..0.96f &&
            aspect in 0.42f..2.3f &&
            fillDensity >= 0.48f

        // Either clear bright page over darker surface OR close-up full-frame document with visible text edges.
        val isContrastPaper = hasReasonableGeometry && contrastSpread >= 24 && edgeDensity >= 0.025f
        val isCloseUpDocument = brightFraction >= 0.55f && mean >= 130 && edgeDensity >= 0.055f

        val paperFound = isContrastPaper || isCloseUpDocument
        val finalBounds = when {
            isContrastPaper -> rawBounds
            isCloseUpDocument -> NormalizedRect(0.05f, 0.05f, 0.95f, 0.95f)
            else -> rawBounds?.takeIf { area >= 0.10f }
        }

        val outerMarginEdgeDensity = if (finalBounds != null) {
            computeOuterMarginEdgeDensity(luma, w, h, padBounds(finalBounds, SAFE_CROP_PADDING))
        } else {
            0f
        }

        val visibilityScore = when {
            !paperFound -> (fillDensity * 0.4f + edgeDensity * 2.5f).coerceIn(0f, 0.55f)
            else -> (fillDensity * 0.65f + (area.coerceIn(0.2f, 0.9f)) * 0.25f + (edgeDensity * 2.5f).coerceIn(0f, 0.15f))
                .coerceIn(0.55f, 1.0f)
        }

        val hashCrop = finalBounds ?: NormalizedRect(0.08f, 0.08f, 0.92f, 0.92f)
        val dHashHex = computeDifferenceHashHex(luma, w, h, hashCrop)
        val signature = buildMotionSignature(luma, w, h, hashCrop)

        return FrameAnalysisMetrics(
            paperFound = paperFound,
            bounds = finalBounds,
            visibilityScore = visibilityScore,
            sharpnessScore = sharpness.coerceAtLeast(0.0),
            edgeDensity = edgeDensity,
            dHashHex = dHashHex,
            motionSignature = signature,
            contrastSpread = contrastSpread,
            outerMarginEdgeDensity = outerMarginEdgeDensity,
        )
    }

    private fun computeOuterMarginEdgeDensity(
        luma: IntArray,
        w: Int,
        h: Int,
        paddedBox: NormalizedRect,
    ): Float {
        if (w < 6 || h < 6) return 0f
        val leftPx = (paddedBox.left * w).toInt().coerceIn(1, w - 2)
        val topPx = (paddedBox.top * h).toInt().coerceIn(1, h - 2)
        val rightPx = (paddedBox.right * w).toInt().coerceIn(leftPx + 1, w - 2)
        val bottomPx = (paddedBox.bottom * h).toInt().coerceIn(topPx + 1, h - 2)

        var outerEdges = 0
        var outerPixels = 0
        for (y in 1 until h - 1) {
            val rowOff = y * w
            for (x in 1 until w - 1) {
                val inside = x in leftPx..rightPx && y in topPx..bottomPx
                if (!inside) {
                    val idx = rowOff + x
                    val gx = abs(luma[idx + 1] - luma[idx - 1])
                    val gy = abs(luma[idx + w] - luma[idx - w])
                    if (gx + gy > 36) outerEdges++
                    outerPixels++
                }
            }
        }
        return if (outerPixels > 0) outerEdges.toFloat() / outerPixels else 0f
    }

    /**
     * Prepares a captured/imported bitmap for Gemini visual understanding while:
     * 1. Preserving the original upright bitmap cleanly (`originalBitmap`).
     * 2. Only applying safe, padded adaptive cropping when high-confidence interior sheet bounds
     *    are detected and EVERY outer margin strip at full resolution (up to 2048px) is proven
     *    free of edge text, touching table borders, thin 1-2px diagram/circuit lines, and
     *    handwritten margin annotations.
     * 3. Preserving up to [MAX_OUTPUT_DIMENSION] (2048px) clarity without upscaling or distorting.
     */
    fun prepareImageForUnderstanding(
        uprightBitmap: Bitmap,
        exifOrientationApplied: Int = ExifInterface.ORIENTATION_NORMAL,
        enableSafeAdaptiveCrop: Boolean = true,
    ): PreparedPaperImage {
        if (uprightBitmap.isRecycled || uprightBitmap.width <= 0 || uprightBitmap.height <= 0) {
            throw IllegalStateException("Bitmap is recycled or invalid (${uprightBitmap.width}x${uprightBitmap.height}).")
        }
        val originalNormalized = scaleDownPreservingReference(uprightBitmap, MAX_OUTPUT_DIMENSION)
        val metrics = analyzeBitmap(originalNormalized)
        val quality = assessImageQuality(originalNormalized, metrics)

        val candidateBounds = metrics.bounds
        val padded = candidateBounds?.let { padBounds(it, SAFE_CROP_PADDING) }
        val hasSafeInteriorBounds = candidateBounds != null &&
            candidateBounds.left >= MIN_BORDER_CLEARANCE_FRACTION &&
            candidateBounds.top >= MIN_BORDER_CLEARANCE_FRACTION &&
            candidateBounds.right <= (1f - MIN_BORDER_CLEARANCE_FRACTION) &&
            candidateBounds.bottom <= (1f - MIN_BORDER_CLEARANCE_FRACTION)
        val hasMeaningfulMargin = padded != null && (
            padded.left >= 0.08f || padded.top >= 0.08f ||
                (1f - padded.right) >= 0.08f || (1f - padded.bottom) >= 0.08f
            )
        val safeCropBox = if (enableSafeAdaptiveCrop &&
            metrics.paperFound &&
            metrics.contrastSpread >= MIN_CROP_CONTRAST_SPREAD &&
            metrics.visibilityScore >= 0.60f &&
            hasSafeInteriorBounds &&
            padded != null &&
            hasMeaningfulMargin &&
            padded.area in 0.25f..0.88f &&
            areAllOuterStripsEmptyAtFullRes(originalNormalized, padded)
        ) {
            padded
        } else {
            null
        }

        val (processedBitmap, finalCropRect, cropped) = if (safeCropBox != null) {
            val cropX = (safeCropBox.left * originalNormalized.width).toInt().coerceIn(0, originalNormalized.width - 1)
            val cropY = (safeCropBox.top * originalNormalized.height).toInt().coerceIn(0, originalNormalized.height - 1)
            val cropW = ((safeCropBox.right * originalNormalized.width).toInt() - cropX)
                .coerceIn(1, originalNormalized.width - cropX)
            val cropH = ((safeCropBox.bottom * originalNormalized.height).toInt() - cropY)
                .coerceIn(1, originalNormalized.height - cropY)
            if (cropW >= 32 && cropH >= 32) {
                val croppedBmp = Bitmap.createBitmap(originalNormalized, cropX, cropY, cropW, cropH)
                Triple(croppedBmp, safeCropBox, true)
            } else {
                Triple(originalNormalized, NormalizedRect(0f, 0f, 1f, 1f), false)
            }
        } else {
            Triple(originalNormalized, NormalizedRect(0f, 0f, 1f, 1f), false)
        }

        return PreparedPaperImage(
            bitmap = processedBitmap,
            originalBitmap = originalNormalized,
            originalWidth = originalNormalized.width,
            originalHeight = originalNormalized.height,
            processedWidth = processedBitmap.width,
            processedHeight = processedBitmap.height,
            exifOrientationApplied = exifOrientationApplied,
            cropRegionInOriginal = finalCropRect,
            wasAdaptivelyCropped = cropped,
            quality = quality,
        )
    }

    fun assessImageQuality(
        bitmap: Bitmap,
        metrics: FrameAnalysisMetrics = analyzeBitmap(bitmap),
    ): ImageQualityAssessment {
        val w = bitmap.width
        val h = bitmap.height
        val minDim = min(w, h)
        val warnings = mutableListOf<String>()

        if (minDim < 240) {
            warnings.add("Image resolution is very small (${w}x${h}); small symbols or cells may be hard to read.")
        }
        if (metrics.sharpnessScore < 18.0 && metrics.edgeDensity < 0.01f) {
            warnings.add("Image appears heavily blurred or lacks readable text/line contrast.")
        }
        if (metrics.contrastSpread < 10 && metrics.edgeDensity < 0.01f) {
            warnings.add("Very low contrast detected; faint text or lines may be unreadable.")
        }

        val qualityLevel = when {
            warnings.size >= 2 || (minDim < 120 && metrics.edgeDensity < 0.01f) -> VisualInputQualityLevel.LOW_QUALITY
            warnings.isNotEmpty() || metrics.sharpnessScore < 45.0 -> VisualInputQualityLevel.FAIR
            else -> VisualInputQualityLevel.GOOD
        }

        return ImageQualityAssessment(
            width = w,
            height = h,
            sharpnessScore = metrics.sharpnessScore,
            contrastSpread = metrics.contrastSpread,
            edgeDensity = metrics.edgeDensity,
            qualityLevel = qualityLevel,
            isUnreadableLikely = qualityLevel == VisualInputQualityLevel.LOW_QUALITY,
            warnings = warnings,
        )
    }

    private fun padBounds(rect: NormalizedRect, pad: Float): NormalizedRect =
        NormalizedRect(
            left = (rect.left - pad).coerceIn(0f, 1f),
            top = (rect.top - pad).coerceIn(0f, 1f),
            right = (rect.right + pad).coerceIn(0f, 1f),
            bottom = (rect.bottom + pad).coerceIn(0f, 1f),
        )

    internal enum class MarginScanStrategy {
        REFERENCE_FULL_IMAGE,
        BAND_24,
        BAND_96,
        FIXED_AREA,
        WHOLE_STRIP,
    }

    internal data class MarginScanMetrics(
        val isEmpty: Boolean,
        val getPixelsCalls: Int,
        val pixelsRead: Long,
        val peakBufferBytes: Long,
    )

    private const val FIXED_AREA_MAX_PIXELS = MAX_OUTPUT_DIMENSION * (MARGIN_TILE_SIZE + 1)

    /**
     * Inspects each of the four outer margin strips independently at full normalized resolution
     * (`originalNormalized`, up to 2048px) using 24x24px localized tiles so that even a 1px thin
     * circuit line, small edge text, touching table border, or faint handwritten margin note
     * on ANY single side aborts cropping safely rather than being diluted by downscaling or averaging.
     *
     * Retains [MarginScanStrategy.REFERENCE_FULL_IMAGE] as the default until physical-device
     * Android ART benchmarks confirm the best speed/memory trade-off across target devices.
     */
    private fun areAllOuterStripsEmptyAtFullRes(
        bitmap: Bitmap,
        paddedBox: NormalizedRect,
    ): Boolean = areAllOuterStripsEmptyAtFullResWithStrategy(
        bitmap = bitmap,
        paddedBox = paddedBox,
        strategy = MarginScanStrategy.REFERENCE_FULL_IMAGE,
    )

    internal fun areAllOuterStripsEmptyAtFullResWithStrategy(
        bitmap: Bitmap,
        paddedBox: NormalizedRect,
        strategy: MarginScanStrategy,
        onMetrics: ((MarginScanMetrics) -> Unit)? = null,
    ): Boolean = when (strategy) {
        MarginScanStrategy.REFERENCE_FULL_IMAGE ->
            areAllOuterStripsEmptyAtFullResReference(bitmap, paddedBox, onMetrics)
        MarginScanStrategy.BAND_24 ->
            areAllOuterStripsEmptyAtFullResBandScan(bitmap, paddedBox, fixedBandRows = MARGIN_TILE_SIZE, useFixedArea = false, onMetrics = onMetrics)
        MarginScanStrategy.BAND_96 ->
            areAllOuterStripsEmptyAtFullResBandScan(bitmap, paddedBox, fixedBandRows = MARGIN_TILE_SIZE * 4, useFixedArea = false, onMetrics = onMetrics)
        MarginScanStrategy.FIXED_AREA ->
            areAllOuterStripsEmptyAtFullResBandScan(bitmap, paddedBox, fixedBandRows = MARGIN_TILE_SIZE, useFixedArea = true, onMetrics = onMetrics)
        MarginScanStrategy.WHOLE_STRIP ->
            areAllOuterStripsEmptyAtFullResBandScan(bitmap, paddedBox, fixedBandRows = null, useFixedArea = false, onMetrics = onMetrics)
    }

    /**
     * Preserved original full-image reference implementation for exact parity verification
     * and baseline benchmarking. Do not remove until physical-device evaluation completes.
     */
    internal fun areAllOuterStripsEmptyAtFullResReference(
        bitmap: Bitmap,
        paddedBox: NormalizedRect,
        onMetrics: ((MarginScanMetrics) -> Unit)? = null,
    ): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 8 || h < 8) {
            onMetrics?.invoke(MarginScanMetrics(isEmpty = false, getPixelsCalls = 0, pixelsRead = 0L, peakBufferBytes = 0L))
            return false
        }

        val cropLeft = (paddedBox.left * w).toInt().coerceIn(0, w - 1)
        val cropTop = (paddedBox.top * h).toInt().coerceIn(0, h - 1)
        val cropRight = (paddedBox.right * w).toInt().coerceIn(cropLeft + 1, w)
        val cropBottom = (paddedBox.bottom * h).toInt().coerceIn(cropTop + 1, h)

        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val luma = IntArray(w * h)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            luma[i] = ((77 * r + 150 * g + 29 * b) shr 8).coerceIn(0, 255)
        }
        val peakBytes = (pixels.size.toLong() + luma.size.toLong()) * 4L + 256L * 4L

        // Check each cropped strip independently:
        val result = when {
            cropTop > 0 && !isStripEmpty(luma, w, h, 0, 0, w, cropTop) -> false
            cropBottom < h && !isStripEmpty(luma, w, h, 0, cropBottom, w, h) -> false
            cropLeft > 0 && !isStripEmpty(luma, w, h, 0, cropTop, cropLeft, cropBottom) -> false
            cropRight < w && !isStripEmpty(luma, w, h, cropRight, cropTop, w, cropBottom) -> false
            else -> true
        }
        onMetrics?.invoke(
            MarginScanMetrics(
                isEmpty = result,
                getPixelsCalls = 1,
                pixelsRead = w.toLong() * h.toLong(),
                peakBufferBytes = peakBytes,
            )
        )
        return result
    }

    /**
     * Exact-parity strip-by-strip / band-by-band scanner that never allocates full-image
     * pixel or luminance arrays. Preserves disjoint strip order (top -> bottom -> left -> right),
     * exact integer luminance formula, exact median, exact 1px right/bottom halo reads,
     * 24x24px tile anomaly limits, and overall strip anomaly ratio check.
     */
    internal fun areAllOuterStripsEmptyAtFullResBandScan(
        bitmap: Bitmap,
        paddedBox: NormalizedRect,
        fixedBandRows: Int?,
        useFixedArea: Boolean,
        onMetrics: ((MarginScanMetrics) -> Unit)? = null,
    ): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 8 || h < 8) {
            onMetrics?.invoke(MarginScanMetrics(isEmpty = false, getPixelsCalls = 0, pixelsRead = 0L, peakBufferBytes = 0L))
            return false
        }

        val cropLeft = (paddedBox.left * w).toInt().coerceIn(0, w - 1)
        val cropTop = (paddedBox.top * h).toInt().coerceIn(0, h - 1)
        val cropRight = (paddedBox.right * w).toInt().coerceIn(cropLeft + 1, w)
        val cropBottom = (paddedBox.bottom * h).toInt().coerceIn(cropTop + 1, h)

        var getPixelsCalls = 0
        var pixelsRead = 0L
        var peakBufferBytes = 0L
        val hist = IntArray(256)
        peakBufferBytes = hist.size.toLong() * 4L

        var reusablePixels = IntArray(0)
        var reusableLuma = IntArray(0)
        var reusableTileHits = IntArray(0)

        fun ensurePixelCapacity(needed: Int): IntArray {
            if (reusablePixels.size < needed) {
                reusablePixels = IntArray(needed)
            }
            return reusablePixels
        }

        fun ensureLumaCapacity(needed: Int): IntArray {
            if (reusableLuma.size < needed) {
                reusableLuma = IntArray(needed)
            }
            return reusableLuma
        }

        fun ensureTileCapacity(tilesX: Int): IntArray {
            if (reusableTileHits.size < tilesX) {
                reusableTileHits = IntArray(tilesX)
            }
            return reusableTileHits
        }

        fun recordPeak() {
            val current = (reusablePixels.size.toLong() + reusableLuma.size.toLong() + hist.size.toLong() + reusableTileHits.size.toLong()) * 4L
            if (current > peakBufferBytes) peakBufferBytes = current
        }

        fun bandRowsFor(readWidth: Int, stripHeight: Int): Int = when {
            useFixedArea -> (FIXED_AREA_MAX_PIXELS / readWidth.coerceAtLeast(1)).coerceIn(1, stripHeight)
            fixedBandRows == null -> stripHeight
            else -> fixedBandRows.coerceIn(1, stripHeight)
        }

        fun isStripEmptyBandScan(xStart: Int, yStart: Int, xEnd: Int, yEnd: Int): Boolean {
            val stripW = xEnd - xStart
            val stripH = yEnd - yStart
            if (stripW <= 0 || stripH <= 0) return true

            val total = stripW * stripH
            hist.fill(0)

            // Pass 1: exact histogram over [xStart, xEnd) x [yStart, yEnd) without halo reads.
            val p1BandH = bandRowsFor(stripW, stripH)
            val p1Buf = ensurePixelCapacity(stripW * p1BandH)
            var y = yStart
            while (y < yEnd) {
                val bh = min(p1BandH, yEnd - y)
                bitmap.getPixels(p1Buf, 0, stripW, xStart, y, stripW, bh)
                getPixelsCalls++
                pixelsRead += stripW.toLong() * bh.toLong()
                val count = stripW * bh
                for (i in 0 until count) {
                    val c = p1Buf[i]
                    val r = (c shr 16) and 0xFF
                    val g = (c shr 8) and 0xFF
                    val b = c and 0xFF
                    val lumaVal = ((77 * r + 150 * g + 29 * b) shr 8).coerceIn(0, 255)
                    hist[lumaVal]++
                }
                y += bh
            }
            recordPeak()

            var median = 0
            var acc = 0
            val half = total / 2
            for (v in 0..255) {
                acc += hist[v]
                if (acc >= half) {
                    median = v
                    break
                }
            }

            // Pass 2: exact 1px right/bottom halo + monotonic tile-row anomaly counting.
            val hasRightHalo = xEnd < w
            val readW = stripW + if (hasRightHalo) 1 else 0
            val p2BandH = bandRowsFor(readW, stripH)
            val tilesX = ((stripW + MARGIN_TILE_SIZE - 1) / MARGIN_TILE_SIZE).coerceAtLeast(1)
            val tileHits = ensureTileCapacity(tilesX)
            var currentTileRow = -1
            var totalAnomalies = 0

            val maxReadRows = p2BandH + 1
            val p2Buf = ensurePixelCapacity(readW * maxReadRows)
            val lumaBuf = ensureLumaCapacity(readW * maxReadRows)
            recordPeak()

            y = yStart
            while (y < yEnd) {
                val bh = min(p2BandH, yEnd - y)
                val readRows = bh + if (y + bh < h) 1 else 0
                bitmap.getPixels(p2Buf, 0, readW, xStart, y, readW, readRows)
                getPixelsCalls++
                pixelsRead += readW.toLong() * readRows.toLong()

                val readCount = readW * readRows
                for (i in 0 until readCount) {
                    val c = p2Buf[i]
                    val r = (c shr 16) and 0xFF
                    val g = (c shr 8) and 0xFF
                    val b = c and 0xFF
                    lumaBuf[i] = ((77 * r + 150 * g + 29 * b) shr 8).coerceIn(0, 255)
                }

                for (localY in 0 until bh) {
                    val absY = y + localY
                    val ty = (absY - yStart) / MARGIN_TILE_SIZE
                    if (ty != currentTileRow) {
                        for (t in 0 until tilesX) tileHits[t] = 0
                        currentTileRow = ty
                    }
                    val rowOff = localY * readW
                    val nextYOff = if (absY + 1 < h) (localY + 1) * readW else rowOff
                    for (localX in 0 until stripW) {
                        val absX = xStart + localX
                        val idx = rowOff + localX
                        val c = lumaBuf[idx]
                        val nextX = if (absX + 1 < w) lumaBuf[idx + 1] else c
                        val nextY = lumaBuf[nextYOff + localX]
                        val isEdge = abs(nextX - c) >= 22 || abs(nextY - c) >= 22
                        val isInkOutlier = abs(c - median) >= 28
                        if (isEdge || isInkOutlier) {
                            totalAnomalies++
                            val tx = localX / MARGIN_TILE_SIZE
                            tileHits[tx]++
                            if (tileHits[tx] > MAX_MARGIN_TILE_ANOMALY_PIXELS) {
                                return false
                            }
                        }
                    }
                }
                y += bh
            }

            return (totalAnomalies.toFloat() / total) <= MAX_MARGIN_STRIP_ANOMALY_RATIO
        }

        val result = when {
            cropTop > 0 && !isStripEmptyBandScan(0, 0, w, cropTop) -> false
            cropBottom < h && !isStripEmptyBandScan(0, cropBottom, w, h) -> false
            cropLeft > 0 && !isStripEmptyBandScan(0, cropTop, cropLeft, cropBottom) -> false
            cropRight < w && !isStripEmptyBandScan(cropRight, cropTop, w, cropBottom) -> false
            else -> true
        }
        onMetrics?.invoke(
            MarginScanMetrics(
                isEmpty = result,
                getPixelsCalls = getPixelsCalls,
                pixelsRead = pixelsRead,
                peakBufferBytes = peakBufferBytes,
            )
        )
        return result
    }

    private fun isStripEmpty(
        luma: IntArray,
        w: Int,
        h: Int,
        xStart: Int,
        yStart: Int,
        xEnd: Int,
        yEnd: Int,
    ): Boolean {
        val stripW = xEnd - xStart
        val stripH = yEnd - yStart
        if (stripW <= 0 || stripH <= 0) return true

        val hist = IntArray(256)
        var total = 0
        for (y in yStart until yEnd) {
            val rowOff = y * w
            for (x in xStart until xEnd) {
                hist[luma[rowOff + x]]++
                total++
            }
        }
        if (total == 0) return true

        var median = 0
        var acc = 0
        val half = total / 2
        for (v in 0..255) {
            acc += hist[v]
            if (acc >= half) {
                median = v
                break
            }
        }

        val tilesX = ((stripW + MARGIN_TILE_SIZE - 1) / MARGIN_TILE_SIZE).coerceAtLeast(1)
        val tilesY = ((stripH + MARGIN_TILE_SIZE - 1) / MARGIN_TILE_SIZE).coerceAtLeast(1)
        val tileHits = IntArray(tilesX * tilesY)
        var totalAnomalies = 0

        for (y in yStart until yEnd) {
            val rowOff = y * w
            val nextYOff = min(y + 1, h - 1) * w
            val ty = ((y - yStart) / MARGIN_TILE_SIZE).coerceIn(0, tilesY - 1)
            for (x in xStart until xEnd) {
                val idx = rowOff + x
                val c = luma[idx]
                val nextX = if (x + 1 < w) luma[idx + 1] else c
                val nextY = luma[nextYOff + x]
                val isEdge = abs(nextX - c) >= 22 || abs(nextY - c) >= 22
                val isInkOutlier = abs(c - median) >= 28
                if (isEdge || isInkOutlier) {
                    totalAnomalies++
                    val tx = ((x - xStart) / MARGIN_TILE_SIZE).coerceIn(0, tilesX - 1)
                    val tileIdx = ty * tilesX + tx
                    tileHits[tileIdx]++
                    if (tileHits[tileIdx] > MAX_MARGIN_TILE_ANOMALY_PIXELS) {
                        return false
                    }
                }
            }
        }

        return (totalAnomalies.toFloat() / total) <= MAX_MARGIN_STRIP_ANOMALY_RATIO
    }

    /**
     * Computes a 64-bit perceptual difference hash (dHash) over a 9x8 grid of the paper region.
     * Comparing horizontal gradients makes it resilient to small brightness shifts while
     * catching duplicate sheets reliably.
     */
    fun computeDifferenceHashHex(
        luma: IntArray,
        w: Int,
        h: Int,
        bounds: NormalizedRect
    ): String {
        val gridW = 9
        val gridH = 8
        val samples = IntArray(gridW * gridH)

        val x0 = (bounds.left * w).toInt().coerceIn(0, w - 1)
        val x1 = (bounds.right * w).toInt().coerceIn(x0 + 1, w)
        val y0 = (bounds.top * h).toInt().coerceIn(0, h - 1)
        val y1 = (bounds.bottom * h).toInt().coerceIn(y0 + 1, h)
        val cropW = (x1 - x0).coerceAtLeast(1)
        val cropH = (y1 - y0).coerceAtLeast(1)

        for (gy in 0 until gridH) {
            val sy0 = y0 + (gy * cropH) / gridH
            val sy1 = (y0 + ((gy + 1) * cropH) / gridH).coerceAtLeast(sy0 + 1).coerceAtMost(h)
            for (gx in 0 until gridW) {
                val sx0 = x0 + (gx * cropW) / gridW
                val sx1 = (x0 + ((gx + 1) * cropW) / gridW).coerceAtLeast(sx0 + 1).coerceAtMost(w)
                var sum = 0
                var cnt = 0
                for (y in sy0 until sy1) {
                    val rowOff = y * w
                    for (x in sx0 until sx1) {
                        sum += luma[rowOff + x]
                        cnt++
                    }
                }
                samples[gy * gridW + gx] = if (cnt > 0) sum / cnt else 0
            }
        }

        var hash = 0L
        var bit = 0
        for (gy in 0 until gridH) {
            val rowOff = gy * gridW
            for (gx in 0 until 8) {
                if (samples[rowOff + gx] > samples[rowOff + gx + 1]) {
                    hash = hash or (1L shl bit)
                }
                bit++
            }
        }
        return hash.toULong().toString(16).padStart(16, '0').uppercase()
    }

    private fun buildMotionSignature(
        luma: IntArray,
        w: Int,
        h: Int,
        bounds: NormalizedRect
    ): IntArray {
        val sig = IntArray(SIGNATURE_W * SIGNATURE_H)
        val x0 = (bounds.left * w).toInt().coerceIn(0, w - 1)
        val x1 = (bounds.right * w).toInt().coerceIn(x0 + 1, w)
        val y0 = (bounds.top * h).toInt().coerceIn(0, h - 1)
        val y1 = (bounds.bottom * h).toInt().coerceIn(y0 + 1, h)
        val cropW = (x1 - x0).coerceAtLeast(1)
        val cropH = (y1 - y0).coerceAtLeast(1)

        for (sy in 0 until SIGNATURE_H) {
            val y = (y0 + (sy * cropH) / SIGNATURE_H).coerceIn(0, h - 1)
            val rowOff = y * w
            for (sx in 0 until SIGNATURE_W) {
                val x = (x0 + (sx * cropW) / SIGNATURE_W).coerceIn(0, w - 1)
                sig[sy * SIGNATURE_W + sx] = luma[rowOff + x]
            }
        }
        return sig
    }

    fun computeMeanAbsoluteDiff(a: IntArray, b: IntArray): Float {
        if (a.size != b.size || a.isEmpty()) return 255f
        var diffSum = 0L
        for (i in a.indices) {
            diffSum += abs(a[i] - b[i])
        }
        return diffSum.toFloat() / a.size
    }

    fun hammingDistance(hexA: String, hexB: String): Int {
        if (hexA.isBlank() || hexB.isBlank()) return 64
        return try {
            val a = hexA.toULong(16).toLong()
            val b = hexB.toULong(16).toLong()
            java.lang.Long.bitCount(a xor b)
        } catch (_: Exception) {
            64
        }
    }

    fun imageProxyToUprightBitmap(imageProxy: ImageProxy): Bitmap? {
        var exifOrientation = ExifInterface.ORIENTATION_NORMAL
        val bitmap = when (imageProxy.format) {
            ImageFormat.JPEG -> {
                val buffer = imageProxy.planes[0].buffer.duplicate()
                val bytes = ByteArray(buffer.remaining())
                buffer.get(bytes)
                exifOrientation = readExifOrientationFromBytes(bytes)
                decodeSampledFromBytes(bytes, MAX_OUTPUT_DIMENSION)
            }
            else -> imageProxy.toBitmap()
        } ?: return null

        val rotation = ((imageProxy.imageInfo.rotationDegrees % 360) + 360) % 360
        val oriented = when {
            rotation != 0 -> rotateBitmap(bitmap, rotation.toFloat())
            exifOrientation != ExifInterface.ORIENTATION_NORMAL -> applyExifTransform(bitmap, exifOrientation)
            else -> bitmap
        }

        return scaleDownIfNeeded(oriented, MAX_OUTPUT_DIMENSION)
    }

    fun decodeUriToScaledBitmap(context: Context, uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val imageDecoderAttempt = try {
                // ImageDecoder automatically applies EXIF orientation across API 28+.
                val source = ImageDecoder.createSource(context.contentResolver, uri)
                val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val maxDim = max(info.size.width, info.size.height)
                    if (maxDim > MAX_OUTPUT_DIMENSION) {
                        val scale = MAX_OUTPUT_DIMENSION.toFloat() / maxDim
                        decoder.setTargetSize(
                            (info.size.width * scale).toInt().coerceAtLeast(1),
                            (info.size.height * scale).toInt().coerceAtLeast(1)
                        )
                    }
                }
                scaleDownIfNeeded(decoded, MAX_OUTPUT_DIMENSION)
            } catch (_: Throwable) {
                null
            }
            if (imageDecoderAttempt != null) {
                return imageDecoderAttempt
            }
        }
        return decodeUriToScaledBitmapLegacy(context, uri, MAX_OUTPUT_DIMENSION)
    }

    internal fun decodeUriToScaledBitmapLegacy(
        context: Context,
        uri: Uri,
        maxDim: Int = MAX_OUTPUT_DIMENSION,
    ): Bitmap? {
        return try {
            // API 24-27: BitmapFactory does NOT apply EXIF orientation automatically.
            val exifOrientation = readExifOrientationFromUri(context, uri)
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            }
            val sampleSize = computeInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, maxDim)
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val raw = context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return null
            val upright = applyExifTransform(raw, exifOrientation)
            scaleDownIfNeeded(upright, maxDim)
        } catch (_: Exception) {
            null
        }
    }

    fun decodeBitmapFromBytesWithExif(
        bytes: ByteArray,
        maxDim: Int = MAX_OUTPUT_DIMENSION,
    ): Bitmap? {
        if (bytes.isEmpty()) return null
        val exifOrientation = readExifOrientationFromBytes(bytes)
        val raw = decodeSampledFromBytes(bytes, maxDim) ?: return null
        val upright = applyExifTransform(raw, exifOrientation)
        return scaleDownIfNeeded(upright, maxDim)
    }

    fun decodeFileToScaledBitmap(
        path: String,
        maxDim: Int = MAX_OUTPUT_DIMENSION,
    ): Bitmap? {
        return try {
            val file = File(path)
            if (!file.exists()) return null
            val exifOrientation = try {
                ExifInterface(path).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            } catch (_: Exception) {
                ExifInterface.ORIENTATION_NORMAL
            }
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, boundsOpts)
            val sampleSize = computeInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, maxDim)
            val raw = BitmapFactory.decodeFile(
                path,
                BitmapFactory.Options().apply { inSampleSize = sampleSize }
            ) ?: return null
            val upright = applyExifTransform(raw, exifOrientation)
            scaleDownIfNeeded(upright, maxDim)
        } catch (_: Exception) {
            null
        }
    }

    fun readExifOrientationFromBytes(bytes: ByteArray): Int = try {
        ByteArrayInputStream(bytes).use { stream ->
            ExifInterface(stream).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }
    } catch (_: Exception) {
        ExifInterface.ORIENTATION_NORMAL
    }

    fun readExifOrientationFromUri(context: Context, uri: Uri): Int = try {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            ExifInterface(stream).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        } ?: ExifInterface.ORIENTATION_NORMAL
    } catch (_: Exception) {
        ExifInterface.ORIENTATION_NORMAL
    }

    fun applyExifTransform(bitmap: Bitmap, exifOrientation: Int): Bitmap {
        val matrix = Matrix()
        var hasTransform = true
        when (exifOrientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
            else -> hasTransform = false
        }
        if (!hasTransform) return bitmap
        val transformed = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (transformed !== bitmap) bitmap.recycle()
        return transformed
    }

    private fun rotateBitmap(bitmap: Bitmap, degrees: Float): Bitmap {
        val matrix = Matrix().apply { postRotate(degrees) }
        val result = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (result !== bitmap) bitmap.recycle()
        return result
    }

    private fun decodeSampledFromBytes(bytes: ByteArray, maxDim: Int): Bitmap? {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
        val sampleSize = computeInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, maxDim)
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
    }

    internal fun computeInSampleSize(width: Int, height: Int, targetMaxDim: Int): Int {
        var inSampleSize = 1
        val maxActual = max(width, height)
        if (maxActual > targetMaxDim && targetMaxDim > 0) {
            var half = maxActual / 2
            while ((half / inSampleSize) >= targetMaxDim) {
                inSampleSize *= 2
            }
        }
        return inSampleSize.coerceAtLeast(1)
    }

    fun scaleDownIfNeeded(bitmap: Bitmap, maxDim: Int = MAX_OUTPUT_DIMENSION): Bitmap {
        val currentMax = max(bitmap.width, bitmap.height)
        if (currentMax <= maxDim) return bitmap
        val ratio = maxDim.toFloat() / currentMax
        val targetW = (bitmap.width * ratio).toInt().coerceAtLeast(1)
        val targetH = (bitmap.height * ratio).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }

    private fun scaleDownPreservingReference(bitmap: Bitmap, maxDim: Int): Bitmap {
        val currentMax = max(bitmap.width, bitmap.height)
        if (currentMax <= maxDim) return bitmap
        val ratio = maxDim.toFloat() / currentMax
        val targetW = (bitmap.width * ratio).toInt().coerceAtLeast(1)
        val targetH = (bitmap.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
    }

    fun saveCaptureJpeg(context: Context, bitmap: Bitmap, fileNameKey: String): String? {
        return try {
            val dir = File(context.filesDir, "captures").apply { mkdirs() }
            val safeName = fileNameKey.replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
            val file = File(dir, "$safeName.jpg")
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            }
            file.absolutePath
        } catch (_: Exception) {
            null
        }
    }

    fun deleteLocalCapture(path: String?) {
        if (path.isNullOrBlank()) return
        try {
            File(path).takeIf { it.exists() }?.delete()
        } catch (_: Exception) {
            // Ignore cleanup failure
        }
    }

    fun minHammingDistanceToKnown(hashHex: String, knownHashes: Collection<String>): Int? {
        if (knownHashes.isEmpty() || hashHex.isBlank()) return null
        return knownHashes.minOfOrNull { hammingDistance(hashHex, it) }
    }

    fun boundsShiftDistance(a: NormalizedRect?, b: NormalizedRect?): Float {
        if (a == null || b == null) return 1f
        return min(1f, abs(a.centerX - b.centerX) + abs(a.centerY - b.centerY))
    }
}
