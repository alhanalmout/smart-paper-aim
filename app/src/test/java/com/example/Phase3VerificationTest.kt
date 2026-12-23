package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Rect
import android.media.ExifInterface
import android.media.Image
import android.net.Uri
import androidx.camera.core.ImageInfo
import androidx.camera.core.ImageProxy
import androidx.camera.core.impl.TagBundle
import androidx.camera.core.impl.utils.ExifData
import androidx.test.core.app.ApplicationProvider
import com.example.ai.GeminiPaperSolver
import com.example.ai.VisualUncertaintyLevel
import com.example.ai.VisualUnderstandingValidator
import com.example.ai.VisualValidationStatus
import com.example.camera.PaperImageProcessor
import com.example.data.SolvedQuestion
import com.example.ui.solution.AdaptiveSolutionParser
import com.example.ui.solution.SolutionBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase3VerificationTest {

    // =========================================================================
    // 1. Table Extraction Reliability: Internal Consistency vs. Image Accuracy
    // =========================================================================

    @Test
    fun selfConsistencyBetweenExtractedTablesAndBlocks_doesNotEstablishImageLevelAccuracy() {
        val consistentJson = """
            {
              "summaryTitle": "Matching Table Structures",
              "subject": "Mathematics",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "Read the matrix.",
                  "finalAnswer": "Row sum = 15",
                  "steps": ["Sum row 1 values"],
                  "confidenceNote": "",
                  "questionType": "mathematics",
                  "visualExtraction": {
                    "overallUncertainty": "clear",
                    "canProceedWithReliableData": true,
                    "tables": [
                      {
                        "title": "Matrix A",
                        "headers": ["Col1", "Col2", "Col3"],
                        "rows": [
                          { "cells": ["4", "5", "6"] },
                          { "cells": ["1", "", "3"] },
                          { "cells": ["7", "8", "9"] }
                        ]
                      }
                    ]
                  },
                  "blocks": [
                    {
                      "type": "table",
                      "title": "Matrix A",
                      "headers": ["Col1", "Col2", "Col3"],
                      "rows": [
                        { "cells": ["4", "5", "6"] },
                        { "cells": ["1", "", "3"] },
                        { "cells": ["7", "8", "9"] }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val outcome = GeminiPaperSolver.parseAndValidateSolutionJson(consistentJson, "gemini-4-hydrogen")
        val visual = outcome.visualValidations.single()

        assertEquals(VisualValidationStatus.VERIFIED, visual.status)
        assertTrue(visual.structuralConsistencyVerified)
        assertFalse(visual.imageAccuracyIndependentlyVerified)
        assertTrue(visual.summaryMessage.contains("not independently verified", ignoreCase = true))
        assertFalse(visual.summaryMessage.contains("completely extracted", ignoreCase = true))
    }

    @Test
    fun falseCompletenessClaimEvenWhenStructuresAgree_preservesUncertainty() {
        val overconfidentJson = """
            {
              "summaryTitle": "Overconfident Table Claim",
              "subject": "Physics",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "Inspect measurements.",
                  "finalAnswer": "Table was completely extracted; all cells were clearly read.",
                  "steps": ["Computed mean"],
                  "confidenceNote": "",
                  "questionType": "physics",
                  "visualExtraction": {
                    "overallUncertainty": "clear",
                    "tables": [
                      {
                        "title": "Readings",
                        "headers": ["Trial", "V"],
                        "rows": [{ "cells": ["1", "4.5"] }]
                      }
                    ]
                  },
                  "blocks": [
                    {
                      "type": "table",
                      "title": "Readings",
                      "headers": ["Trial", "V"],
                      "rows": [{ "cells": ["1", "4.5"] }]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val outcome = GeminiPaperSolver.parseAndValidateSolutionJson(overconfidentJson, "gemini-4-hydrogen")
        val visual = outcome.visualValidations.single()

        assertEquals(VisualValidationStatus.VERIFIED_WITH_UNCERTAINTY, visual.status)
        assertFalse(visual.imageAccuracyIndependentlyVerified)
        assertTrue(
            visual.uncertaintyWarnings.any {
                it.contains("cannot be independently verified", ignoreCase = true)
            }
        )
    }

    @Test
    fun tableCellOrHeaderDivergenceBetweenRepresentations_detectsStructuralInconsistency() {
        val mismatchedJson = """
            {
              "summaryTitle": "Conflicting Table Cells",
              "subject": "Networking",
              "detectedLanguage": "ENGLISH",
              "questions": [
                {
                  "questionNumber": "Q1",
                  "questionText": "Find shortest delay.",
                  "finalAnswer": "Node B",
                  "steps": ["Compare table values"],
                  "confidenceNote": "",
                  "questionType": "networking",
                  "visualExtraction": {
                    "overallUncertainty": "clear",
                    "tables": [
                      {
                        "title": "Latency",
                        "headers": ["Node", "Delay"],
                        "rows": [
                          { "cells": ["A", "14"] },
                          { "cells": ["B", "8"] }
                        ]
                      }
                    ]
                  },
                  "blocks": [
                    {
                      "type": "table",
                      "title": "Latency",
                      "headers": ["Node", "Latency"],
                      "rows": [
                        { "cells": ["A", "18"] },
                        { "cells": ["B", "8"] }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val outcome = GeminiPaperSolver.parseAndValidateSolutionJson(mismatchedJson, "gemini-4-hydrogen")
        val visual = outcome.visualValidations.single()

        assertEquals(VisualValidationStatus.REQUIRES_CORRECTION, visual.status)
        assertFalse(visual.structuralConsistencyVerified)
        assertFalse(visual.imageAccuracyIndependentlyVerified)
        assertTrue(visual.structuralIssues.any { "header mismatch" in it.lowercase() })
        assertTrue(visual.structuralIssues.any { "'14'" in it && "'18'" in it })
    }

    @Test
    fun adaptiveParserAndValidator_preservePositionalEmptyAndUnreadableCells() {
        val blocksJson = """
            [
              {
                "type": "table",
                "title": "Sparse Grid",
                "headers": ["C1", "C2", "C3", "C4"],
                "rows": [
                  { "cells": [null, "10", "", "[UNREADABLE]"] },
                  ["", "", "42", null]
                ]
              }
            ]
        """.trimIndent()

        val parsed = AdaptiveSolutionParser.parse(blocksJson)
        val table = parsed.blocks.filterIsInstance<SolutionBlock.Table>().single()
        assertEquals(listOf("", "10", "", "[UNREADABLE]"), table.rows[0])
        assertEquals(listOf("", "", "42", ""), table.rows[1])

        val q = SolvedQuestion(
            number = "Q1",
            questionText = "Read sparse table.",
            finalAnswer = "Cell (1,4) is [UNREADABLE].",
            confidenceNote = "Cell (1,4) smudged.",
            blocksJson = blocksJson,
        )
        val visual = VisualUnderstandingValidator.validateQuestion(q)
        assertEquals(VisualValidationStatus.VERIFIED_WITH_UNCERTAINTY, visual.status)
        assertEquals(VisualUncertaintyLevel.UNREADABLE, visual.overallUncertainty)
        assertFalse(visual.imageAccuracyIndependentlyVerified)
    }

    // =========================================================================
    // 2. Adaptive Cropping Safety Tests (pixel-verified, zero no-op Canvas)
    // =========================================================================

    @Test
    fun adaptiveCrop_preservesTextNearAllFourEdges() {
        val w = 1600
        val h = 1600
        val buf = PixelBuffer(w, h, Color.rgb(35, 35, 40))
        buf.drawCenteredWorksheet(0.18f, 0.82f)

        // Draw crisp edge text-like horizontal/vertical bars 16px inside ALL 4 image edges
        val edgeColor = Color.WHITE
        buf.drawThickLine((w * 0.35f).toInt(), 16, (w * 0.65f).toInt(), 16, edgeColor, 3) // top
        buf.drawThickLine((w * 0.35f).toInt(), h - 16, (w * 0.65f).toInt(), h - 16, edgeColor, 3) // bottom
        buf.drawThickLine(16, (h * 0.35f).toInt(), 16, (h * 0.65f).toInt(), edgeColor, 3) // left
        buf.drawThickLine(w - 16, (h * 0.35f).toInt(), w - 16, (h * 0.65f).toInt(), edgeColor, 3) // right

        val bmp = buf.toBitmap()
        val metrics = PaperImageProcessor.analyzeBitmap(bmp)
        assertTrue("Sheet should be detected cleanly", metrics.paperFound)

        val prepared = PaperImageProcessor.prepareImageForUnderstanding(bmp)
        assertFalse(prepared.wasAdaptivelyCropped)
        assertEquals(w, prepared.processedWidth)
        assertEquals(h, prepared.processedHeight)
        assertSame(prepared.originalBitmap, prepared.bitmap)
        bmp.recycle()
    }

    @Test
    fun adaptiveCrop_doesNotTruncateTableTouchingImageBoundaries() {
        val w = 1600
        val h = 1600
        val buf = PixelBuffer(w, h, Color.WHITE)
        val grid = Color.BLACK
        for (col in 0..4) {
            val x = ((col * (w - 6)) / 4) + 3
            buf.drawThickLine(x, 0, x, h - 1, grid, 4)
        }
        for (row in 0..4) {
            val y = ((row * (h - 6)) / 4) + 3
            buf.drawThickLine(0, y, w - 1, y, grid, 4)
        }

        val bmp = buf.toBitmap()
        val prepared = PaperImageProcessor.prepareImageForUnderstanding(bmp)
        assertFalse(prepared.wasAdaptivelyCropped)
        assertEquals(w, prepared.processedWidth)
        assertEquals(h, prepared.processedHeight)
        assertSame(prepared.originalBitmap, prepared.bitmap)
        bmp.recycle()
    }

    @Test
    fun adaptiveCrop_preservesThinOneToTwoPixelDiagramAndCircuitLines() {
        val w = 1800
        val h = 1800
        val buf = PixelBuffer(w, h, Color.rgb(32, 32, 36))
        buf.drawCenteredWorksheet(0.20f, 0.80f)

        // Single 1px-2px thin circuit trace extending out into the right dark margin
        val traceColor = Color.WHITE
        buf.drawThickLine((w * 0.80f).toInt(), (h * 0.50f).toInt(), (w * 0.96f).toInt(), (h * 0.50f).toInt(), traceColor, 2)
        buf.drawThickLine((w * 0.96f).toInt(), (h * 0.44f).toInt(), (w * 0.96f).toInt(), (h * 0.56f).toInt(), traceColor, 2)

        val bmp = buf.toBitmap()
        val metrics = PaperImageProcessor.analyzeBitmap(bmp)
        assertTrue("Centered sheet should be detected", metrics.paperFound)

        val prepared = PaperImageProcessor.prepareImageForUnderstanding(bmp)
        assertFalse("Thin 2px circuit wire in margin MUST abort adaptive crop", prepared.wasAdaptivelyCropped)
        assertEquals(w, prepared.processedWidth)
        assertEquals(h, prepared.processedHeight)
        assertSame(prepared.originalBitmap, prepared.bitmap)
        bmp.recycle()
    }

    @Test
    fun adaptiveCrop_preservesHandwrittenMarginAnnotation() {
        val w = 1600
        val h = 1600
        val buf = PixelBuffer(w, h, Color.rgb(36, 36, 42))
        buf.drawCenteredWorksheet(0.18f, 0.82f)

        // Faint handwritten-style 'X' note localized in only ONE corner margin
        val noteColor = Color.rgb(125, 125, 130)
        buf.drawThickLine(50, 70, 110, 95, noteColor, 2)
        buf.drawThickLine(55, 95, 115, 70, noteColor, 2)

        val bmp = buf.toBitmap()
        val metrics = PaperImageProcessor.analyzeBitmap(bmp)
        assertTrue("Sheet should be detected cleanly", metrics.paperFound)

        val prepared = PaperImageProcessor.prepareImageForUnderstanding(bmp)
        assertFalse("Localized handwritten margin annotation MUST abort adaptive crop", prepared.wasAdaptivelyCropped)
        assertEquals(w, prepared.processedWidth)
        assertEquals(h, prepared.processedHeight)
        bmp.recycle()
    }

    @Test
    fun adaptiveCrop_disablesCroppingOnLowContrastInsufficientBoundaryConfidence() {
        val w = 1000
        val h = 1000
        val buf = PixelBuffer(w, h, Color.rgb(175, 175, 175))
        buf.fillRect(200, 200, 800, 800, Color.rgb(190, 190, 190))

        val bmp = buf.toBitmap()
        val prepared = PaperImageProcessor.prepareImageForUnderstanding(bmp)
        assertFalse(prepared.wasAdaptivelyCropped)
        assertSame(prepared.originalBitmap, prepared.bitmap)
        bmp.recycle()
    }

    @Test
    fun adaptiveCrop_cropsCleanDarkDeskWhileAlwaysKeepingOriginalBitmapFallback() {
        val w = 1600
        val h = 1600
        val buf = PixelBuffer(w, h, Color.rgb(32, 32, 36))
        buf.drawCenteredWorksheet(0.20f, 0.80f)

        val bmp = buf.toBitmap()
        val metrics = PaperImageProcessor.analyzeBitmap(bmp)
        assertTrue("Clean sheet on dark desk should pass detection", metrics.paperFound)
        assertTrue("Contrast spread should be high", metrics.contrastSpread >= 35)

        val prepared = PaperImageProcessor.prepareImageForUnderstanding(bmp)
        assertTrue("Clean desk with empty margins should safely adaptive-crop", prepared.wasAdaptivelyCropped)
        assertTrue(prepared.processedWidth < w)
        assertTrue(prepared.processedHeight < h)
        // Original uncropped reference MUST remain intact as fallback
        assertEquals(w, prepared.originalWidth)
        assertEquals(h, prepared.originalHeight)
        assertEquals(w, prepared.originalBitmap.width)
        assertEquals(h, prepared.originalBitmap.height)
        assertTrue(prepared.cropRegionInOriginal.left > 0.05f)
        assertTrue(prepared.cropRegionInOriginal.right < 0.95f)
        bmp.recycle()
    }

    // =========================================================================
    // 3. EXIF Orientation Coverage (All 8 Tags + All Decode & Retry Paths)
    // =========================================================================

    @Test
    fun applyExifTransform_allEightOrientationsRestoreExactUprightCornerQuadrants() {
        val uprightW = 120
        val uprightH = 80
        val canonicalUpright = createAsymmetricQuadrantBitmap(uprightW, uprightH)

        val allEightTags = listOf(
            ExifInterface.ORIENTATION_NORMAL,
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL,
            ExifInterface.ORIENTATION_ROTATE_180,
            ExifInterface.ORIENTATION_FLIP_VERTICAL,
            ExifInterface.ORIENTATION_TRANSPOSE,
            ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface.ORIENTATION_TRANSVERSE,
            ExifInterface.ORIENTATION_ROTATE_270,
        )

        allEightTags.forEach { tag ->
            val storedEncoded = createPreExifStoredBitmap(canonicalUpright, tag)
            val restored = PaperImageProcessor.applyExifTransform(storedEncoded, tag)
            assertEquals("Failed width for EXIF tag $tag", uprightW, restored.width)
            assertEquals("Failed height for EXIF tag $tag", uprightH, restored.height)
            assertUprightQuadrants(restored, "EXIF tag $tag")
            restored.recycle()
        }
        canonicalUpright.recycle()
    }

    @Test
    fun decodeBytesAndFileWithExif_allEightOrientationsDecodeUpright() {
        val uprightW = 240
        val uprightH = 160
        val canonicalUpright = createAsymmetricQuadrantBitmap(uprightW, uprightH)

        val allEightTags = listOf(
            ExifInterface.ORIENTATION_NORMAL,
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL,
            ExifInterface.ORIENTATION_ROTATE_180,
            ExifInterface.ORIENTATION_FLIP_VERTICAL,
            ExifInterface.ORIENTATION_TRANSPOSE,
            ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface.ORIENTATION_TRANSVERSE,
            ExifInterface.ORIENTATION_ROTATE_270,
        )

        allEightTags.forEach { tag ->
            val stored = createPreExifStoredBitmap(canonicalUpright, tag)
            val tempFile = File.createTempFile("exif_all8_${tag}_", ".jpg")
            try {
                tempFile.outputStream().use { stored.compress(Bitmap.CompressFormat.JPEG, 98, it) }
                ExifInterface(tempFile.absolutePath).apply {
                    setAttribute(ExifInterface.TAG_ORIENTATION, tag.toString())
                    saveAttributes()
                }
                val bytes = tempFile.readBytes()

                val fromFile = PaperImageProcessor.decodeFileToScaledBitmap(tempFile.absolutePath)
                assertNotNull("File decode null for tag $tag", fromFile)
                assertEquals("File width mismatch for tag $tag", uprightW, fromFile!!.width)
                assertEquals("File height mismatch for tag $tag", uprightH, fromFile.height)
                assertUprightQuadrants(fromFile, "decodeFile tag $tag")
                fromFile.recycle()

                val fromBytes = PaperImageProcessor.decodeBitmapFromBytesWithExif(bytes)
                assertNotNull("Bytes decode null for tag $tag", fromBytes)
                assertEquals("Bytes width mismatch for tag $tag", uprightW, fromBytes!!.width)
                assertEquals("Bytes height mismatch for tag $tag", uprightH, fromBytes.height)
                assertUprightQuadrants(fromBytes, "decodeBytes tag $tag")
                fromBytes.recycle()
            } finally {
                tempFile.delete()
                stored.recycle()
            }
        }
        canonicalUpright.recycle()
    }

    @Test
    fun decodeUriToScaledBitmap_modernAndLegacyPathsRotateOnceWithoutDoubleRotation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val uprightW = 240
        val uprightH = 160
        val canonicalUpright = createAsymmetricQuadrantBitmap(uprightW, uprightH)
        val storedRot90 = createPreExifStoredBitmap(canonicalUpright, ExifInterface.ORIENTATION_ROTATE_90)
        val tempFile = File.createTempFile("exif_uri_rot90_", ".jpg")
        try {
            tempFile.outputStream().use { storedRot90.compress(Bitmap.CompressFormat.JPEG, 98, it) }
            ExifInterface(tempFile.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }
            val uri = Uri.fromFile(tempFile)

            val modern = PaperImageProcessor.decodeUriToScaledBitmap(context, uri)
            assertNotNull(modern)
            assertEquals(uprightW, modern!!.width)
            assertEquals(uprightH, modern.height)
            assertUprightQuadrants(modern, "decodeUri modern")
            modern.recycle()

            val legacy = PaperImageProcessor.decodeUriToScaledBitmapLegacy(context, uri)
            assertNotNull(legacy)
            assertEquals(uprightW, legacy!!.width)
            assertEquals(uprightH, legacy.height)
            assertUprightQuadrants(legacy, "decodeUri legacy")
            legacy.recycle()
        } finally {
            tempFile.delete()
            storedRot90.recycle()
            canonicalUpright.recycle()
        }
    }

    @Test
    fun imageProxyToUprightBitmap_andSavedRetryRoundTrip_neverDoubleRotate() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val uprightW = 240
        val uprightH = 160
        val canonical = createAsymmetricQuadrantBitmap(uprightW, uprightH)
        val storedSensor90 = createPreExifStoredBitmap(canonical, ExifInterface.ORIENTATION_ROTATE_90)

        // Case A: rotationDegrees = 90 + EXIF = NORMAL -> rotated once cleanly
        val jpegNormalExif = encodeJpegBytesWithExif(storedSensor90, ExifInterface.ORIENTATION_NORMAL)
        val proxyA = createFakeJpegImageProxy(jpegNormalExif, storedSensor90.width, storedSensor90.height, rotationDegrees = 90)
        val uprightA = PaperImageProcessor.imageProxyToUprightBitmap(proxyA)!!
        assertEquals(uprightW, uprightA.width)
        assertEquals(uprightH, uprightA.height)
        assertUprightQuadrants(uprightA, "ImageProxy rotation=90 exif=NORMAL")

        // Case B: rotationDegrees = 0 + EXIF = ROTATE_90 -> rotated once via EXIF
        val jpegRot90Exif = encodeJpegBytesWithExif(storedSensor90, ExifInterface.ORIENTATION_ROTATE_90)
        val proxyB = createFakeJpegImageProxy(jpegRot90Exif, storedSensor90.width, storedSensor90.height, rotationDegrees = 0)
        val uprightB = PaperImageProcessor.imageProxyToUprightBitmap(proxyB)!!
        assertEquals(uprightW, uprightB.width)
        assertEquals(uprightH, uprightB.height)
        assertUprightQuadrants(uprightB, "ImageProxy rotation=0 exif=ROTATE_90")

        // Case C: rotationDegrees = 90 AND EXIF = ROTATE_90 -> MUST NOT double-rotate to 180!
        val proxyC = createFakeJpegImageProxy(jpegRot90Exif, storedSensor90.width, storedSensor90.height, rotationDegrees = 90)
        val uprightC = PaperImageProcessor.imageProxyToUprightBitmap(proxyC)!!
        assertEquals(uprightW, uprightC.width)
        assertEquals(uprightH, uprightC.height)
        assertUprightQuadrants(uprightC, "ImageProxy rotation=90 exif=ROTATE_90 (no double rotate)")

        // Case D: Save upright JPEG and reload via retry path -> stays upright without extra rotation
        val savedPath = PaperImageProcessor.saveCaptureJpeg(context, uprightC, "verify_retry_no_double_rot")
        assertNotNull(savedPath)
        val reloaded = PaperImageProcessor.decodeFileToScaledBitmap(savedPath!!)!!
        assertEquals(uprightW, reloaded.width)
        assertEquals(uprightH, reloaded.height)
        assertUprightQuadrants(reloaded, "Retry decodeFileToScaledBitmap")

        PaperImageProcessor.deleteLocalCapture(savedPath)
        reloaded.recycle()
        uprightA.recycle()
        uprightB.recycle()
        uprightC.recycle()
        storedSensor90.recycle()
        canonical.recycle()
    }

    // =========================================================================
    // Direct Pixel-Array Rasterizer (reliable across Robolectric & Android)
    // =========================================================================

    private class PixelBuffer(
        val width: Int,
        val height: Int,
        fillColor: Int,
    ) {
        val pixels = IntArray(width * height) { fillColor }

        fun fillRect(left: Int, top: Int, right: Int, bottom: Int, color: Int) {
            val x0 = left.coerceIn(0, width)
            val x1 = right.coerceIn(x0, width)
            val y0 = top.coerceIn(0, height)
            val y1 = bottom.coerceIn(y0, height)
            for (y in y0 until y1) {
                val off = y * width
                for (x in x0 until x1) {
                    pixels[off + x] = color
                }
            }
        }

        fun drawThickLine(x0: Int, y0: Int, x1: Int, y1: Int, color: Int, thickness: Int) {
            val steps = max(abs(x1 - x0), abs(y1 - y0)).coerceAtLeast(1)
            val r = (thickness - 1) / 2
            for (s in 0..steps) {
                val px = x0 + ((x1 - x0) * s) / steps
                val py = y0 + ((y1 - y0) * s) / steps
                fillRect(px - r, py - r, px + r + 1, py + r + 1, color)
            }
        }

        fun drawCenteredWorksheet(startFrac: Float, endFrac: Float) {
            val x0 = (width * startFrac).toInt()
            val y0 = (height * startFrac).toInt()
            val x1 = (width * endFrac).toInt()
            val y1 = (height * endFrac).toInt()
            fillRect(x0, y0, x1, y1, Color.rgb(245, 245, 242))
            for (i in 1..8) {
                val y = y0 + ((y1 - y0) * i) / 10
                drawThickLine(x0 + 40, y, x1 - 40, y, Color.BLACK, 4)
            }
        }

        fun toBitmap(): Bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun createAsymmetricQuadrantBitmap(w: Int, h: Int): Bitmap {
        val buf = PixelBuffer(w, h, Color.BLACK)
        val hw = w / 2
        val hh = h / 2
        buf.fillRect(0, 0, hw, hh, Color.rgb(230, 20, 20)) // TL = RED
        buf.fillRect(hw, 0, w, hh, Color.rgb(20, 220, 20)) // TR = GREEN
        buf.fillRect(0, hh, hw, h, Color.rgb(20, 20, 230)) // BL = BLUE
        buf.fillRect(hw, hh, w, h, Color.rgb(235, 235, 20)) // BR = YELLOW
        return buf.toBitmap()
    }

    /**
     * Exact pixel-by-pixel inverse mapping of each EXIF orientation tag [1..8],
     * independent of ShadowMatrix in Robolectric.
     */
    private fun createPreExifStoredBitmap(upright: Bitmap, exifTag: Int): Bitmap {
        val uw = upright.width
        val uh = upright.height
        val src = IntArray(uw * uh)
        upright.getPixels(src, 0, uw, 0, 0, uw, uh)

        val rotatedDims = exifTag in setOf(
            ExifInterface.ORIENTATION_TRANSPOSE,
            ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface.ORIENTATION_TRANSVERSE,
            ExifInterface.ORIENTATION_ROTATE_270,
        )
        val sw = if (rotatedDims) uh else uw
        val sh = if (rotatedDims) uw else uh
        val dst = IntArray(sw * sh)

        for (uy in 0 until uh) {
            for (ux in 0 until uw) {
                val (sx, sy) = when (exifTag) {
                    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> (uw - 1 - ux) to uy
                    ExifInterface.ORIENTATION_ROTATE_180 -> (uw - 1 - ux) to (uh - 1 - uy)
                    ExifInterface.ORIENTATION_FLIP_VERTICAL -> ux to (uh - 1 - uy)
                    ExifInterface.ORIENTATION_TRANSPOSE -> uy to ux
                    ExifInterface.ORIENTATION_ROTATE_90 -> uy to (uw - 1 - ux)
                    ExifInterface.ORIENTATION_TRANSVERSE -> (uh - 1 - uy) to (uw - 1 - ux)
                    ExifInterface.ORIENTATION_ROTATE_270 -> (uh - 1 - uy) to ux
                    else -> ux to uy
                }
                dst[sy * sw + sx] = src[uy * uw + ux]
            }
        }
        return Bitmap.createBitmap(dst, sw, sh, Bitmap.Config.ARGB_8888)
    }

    private fun assertUprightQuadrants(bmp: Bitmap, label: String) {
        val w = bmp.width
        val h = bmp.height
        val tl = bmp.getPixel(w / 4, h / 4)
        val tr = bmp.getPixel((w * 3) / 4, h / 4)
        val bl = bmp.getPixel(w / 4, (h * 3) / 4)
        val br = bmp.getPixel((w * 3) / 4, (h * 3) / 4)

        assertTrue("$label TL should be RED (was ${Integer.toHexString(tl)})", Color.red(tl) > 170 && Color.green(tl) < 80 && Color.blue(tl) < 80)
        assertTrue("$label TR should be GREEN (was ${Integer.toHexString(tr)})", Color.green(tr) > 170 && Color.red(tr) < 80 && Color.blue(tr) < 80)
        assertTrue("$label BL should be BLUE (was ${Integer.toHexString(bl)})", Color.blue(bl) > 170 && Color.red(bl) < 80 && Color.green(bl) < 80)
        assertTrue("$label BR should be YELLOW (was ${Integer.toHexString(br)})", Color.red(br) > 170 && Color.green(br) > 170 && Color.blue(br) < 80)
    }

    private fun encodeJpegBytesWithExif(bmp: Bitmap, exifTag: Int): ByteArray {
        val tmp = File.createTempFile("fake_proxy_", ".jpg")
        return try {
            tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 98, it) }
            ExifInterface(tmp.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, exifTag.toString())
                saveAttributes()
            }
            tmp.readBytes()
        } finally {
            tmp.delete()
        }
    }

    private fun createFakeJpegImageProxy(
        jpegBytes: ByteArray,
        w: Int,
        h: Int,
        rotationDegrees: Int,
    ): ImageProxy {
        val buf = ByteBuffer.wrap(jpegBytes)
        val plane = object : ImageProxy.PlaneProxy {
            override fun getRowStride(): Int = jpegBytes.size
            override fun getPixelStride(): Int = 1
            override fun getBuffer(): ByteBuffer = buf
        }
        val info = object : ImageInfo {
            override fun getTagBundle(): TagBundle = TagBundle.emptyBundle()
            override fun getTimestamp(): Long = 1000L
            override fun getRotationDegrees(): Int = rotationDegrees
            override fun populateExifData(exifBuilder: ExifData.Builder) = Unit
        }
        return object : ImageProxy {
            override fun close() = Unit
            override fun getCropRect(): Rect = Rect(0, 0, w, h)
            override fun setCropRect(rect: Rect?) = Unit
            override fun getFormat(): Int = ImageFormat.JPEG
            override fun getHeight(): Int = h
            override fun getWidth(): Int = w
            override fun getPlanes(): Array<ImageProxy.PlaneProxy> = arrayOf(plane)
            override fun getImageInfo(): ImageInfo = info
            override fun getImage(): Image? = null
        }
    }
}
