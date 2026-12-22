package com.example

import com.example.camera.PaperImageProcessor
import com.example.data.NormalizedRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaperImageProcessorTest {

    @Test
    fun differenceHash_isDeterministic16CharHex() {
        val w = 36
        val h = 32
        val luma = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            ((x * 6 + y * 3) % 256)
        }
        val bounds = NormalizedRect(0f, 0f, 1f, 1f)
        val hash1 = PaperImageProcessor.computeDifferenceHashHex(luma, w, h, bounds)
        val hash2 = PaperImageProcessor.computeDifferenceHashHex(luma, w, h, bounds)

        assertEquals(16, hash1.length)
        assertEquals(hash1, hash2)
        assertTrue(hash1.matches(Regex("^[0-9A-F]{16}$")))
    }

    @Test
    fun hammingDistance_detectsIdenticalAndDistinctHashes() {
        assertEquals(0, PaperImageProcessor.hammingDistance("A1B2C3D4E5F60718", "A1B2C3D4E5F60718"))
        assertEquals(1, PaperImageProcessor.hammingDistance("0000000000000000", "0000000000000001"))
        assertEquals(64, PaperImageProcessor.hammingDistance("0000000000000000", "FFFFFFFFFFFFFFFF"))
        assertEquals(64, PaperImageProcessor.hammingDistance("INVALID", "0000000000000000"))
    }

    @Test
    fun minHammingDistanceToKnown_returnsNullWhenEmptyAndClosestOtherwise() {
        assertNull(PaperImageProcessor.minHammingDistanceToKnown("0000000000000000", emptyList()))
        val closest = PaperImageProcessor.minHammingDistanceToKnown(
            "000000000000000F",
            listOf("FFFFFFFFFFFFFFFF", "0000000000000007")
        )
        assertEquals(1, closest)
    }

    @Test
    fun differenceHash_distinguishesOppositeGradients() {
        val w = 36
        val h = 32
        val leftToRight = IntArray(w * h) { idx -> ((idx % w) * 7).coerceIn(0, 255) }
        val rightToLeft = IntArray(w * h) { idx -> ((w - 1 - (idx % w)) * 7).coerceIn(0, 255) }
        val bounds = NormalizedRect(0f, 0f, 1f, 1f)

        val h1 = PaperImageProcessor.computeDifferenceHashHex(leftToRight, w, h, bounds)
        val h2 = PaperImageProcessor.computeDifferenceHashHex(rightToLeft, w, h, bounds)

        assertNotEquals(h1, h2)
        assertTrue(PaperImageProcessor.hammingDistance(h1, h2) > 32)
    }

    @Test
    fun meanAbsoluteDiff_distinguishesStableAndMovedFrames() {
        val a = IntArray(64) { 120 }
        val slightNoise = IntArray(64) { if (it % 2 == 0) 122 else 119 }
        val moved = IntArray(64) { if (it % 2 == 0) 200 else 40 }

        assertEquals(0f, PaperImageProcessor.computeMeanAbsoluteDiff(a, a), 0.001f)
        assertTrue(PaperImageProcessor.computeMeanAbsoluteDiff(a, slightNoise) < 5f)
        assertTrue(PaperImageProcessor.computeMeanAbsoluteDiff(a, moved) > 50f)
    }

    @Test
    fun boundsShiftDistance_computesCenterDrift() {
        val a = NormalizedRect(0.1f, 0.1f, 0.9f, 0.9f)
        val b = NormalizedRect(0.12f, 0.1f, 0.92f, 0.9f)
        assertEquals(0.02f, PaperImageProcessor.boundsShiftDistance(a, b), 0.001f)
        assertEquals(1f, PaperImageProcessor.boundsShiftDistance(a, null), 0.001f)
    }
}
