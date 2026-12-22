package com.example.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import androidx.camera.core.ImageProxy
import com.example.data.NormalizedRect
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
)

object PaperImageProcessor {

    private const val ANALYSIS_MAX_DIM = 144
    private const val SIGNATURE_W = 32
    private const val SIGNATURE_H = 24
    private const val MAX_OUTPUT_DIMENSION = 1440
    private const val JPEG_QUALITY = 82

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
     * Analyzes an upright Bitmap directly (used for Photo Picker imports & unit tests).
     */
    fun analyzeBitmap(bitmap: Bitmap): FrameAnalysisMetrics {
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

        // Compute fill density and edge/text density inside the candidate paper rectangle.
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

        // Laplacian variance (focus/sharpness) and Sobel edge ratio inside ROI.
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
        )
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
        val bitmap = when (imageProxy.format) {
            ImageFormat.JPEG -> {
                val buffer = imageProxy.planes[0].buffer
                val bytes = ByteArray(buffer.remaining())
                buffer.get(bytes)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }
            else -> imageProxy.toBitmap()
        } ?: return null

        val rotation = imageProxy.imageInfo.rotationDegrees
        val rotated = if (rotation != 0) {
            val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
            val result = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (result !== bitmap) bitmap.recycle()
            result
        } else {
            bitmap
        }

        return scaleDownIfNeeded(rotated, MAX_OUTPUT_DIMENSION)
    }

    fun decodeUriToScaledBitmap(context: Context, uri: Uri): Bitmap? {
        return try {
            val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val source = ImageDecoder.createSource(context.contentResolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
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
            } else {
                @Suppress("DEPRECATION")
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
            } ?: return null
            scaleDownIfNeeded(raw, MAX_OUTPUT_DIMENSION)
        } catch (_: Exception) {
            null
        }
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
