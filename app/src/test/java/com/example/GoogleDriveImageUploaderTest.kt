package com.example

import com.example.cloud.DriveUploadResult
import com.example.cloud.GoogleDriveImageUploader
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GoogleDriveImageUploaderTest {

    @Test
    fun buildMultipartJpegBody_containsOnlyImageMetadataAndJpegBytes() {
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x01, 0x02)
        val payload = GoogleDriveImageUploader.buildMultipartJpegBody(
            boundary = "test_boundary",
            fileName = "paper_123.jpg",
            folderId = "folder_abc",
            jpegBytes = fakeJpeg,
        )
        val asText = payload.toString(Charsets.ISO_8859_1)

        val jsonStart = asText.indexOf('{')
        val jsonEnd = asText.indexOf('}')
        assertTrue(jsonStart in 0 until jsonEnd)
        val metadata = JSONObject(asText.substring(jsonStart, jsonEnd + 1))

        assertEquals("paper_123.jpg", metadata.getString("name"))
        assertEquals("image/jpeg", metadata.getString("mimeType"))
        assertEquals("folder_abc", metadata.getJSONArray("parents").getString(0))
        assertEquals(setOf("name", "mimeType", "parents"), metadata.keys().asSequence().toSet())
        assertTrue(asText.contains("Content-Type: image/jpeg"))
        assertFalse(asText.contains("questions"))
        assertFalse(asText.contains("finalAnswer"))
        assertFalse(asText.contains("steps"))
        assertFalse(asText.contains("blocks"))
        assertTrue(asText.contains(fakeJpeg.toString(Charsets.ISO_8859_1)))
    }

    @Test
    fun sanitizeImageFileName_enforcesJpegExtension() {
        assertEquals("capture_1.jpg", GoogleDriveImageUploader.sanitizeImageFileName("capture_1.jpg"))
        assertEquals("capture_2.jpeg", GoogleDriveImageUploader.sanitizeImageFileName("capture_2.jpeg"))
        assertEquals("capture_3.jpg", GoogleDriveImageUploader.sanitizeImageFileName("capture_3.png"))
        assertTrue(GoogleDriveImageUploader.sanitizeImageFileName("   ").endsWith(".jpg"))
    }

    @Test
    fun uploadCapturedImageOnly_missingFile_failsGracefully() = runTest {
        val missing = File("/tmp/definitely_missing_smart_paper_${System.nanoTime()}.jpg")
        val result = GoogleDriveImageUploader.uploadCapturedImageOnly(
            accessToken = "dummy_token",
            imageFile = missing,
            cachedFolderId = "",
        )
        assertTrue(result is DriveUploadResult.Failed)
    }
}
