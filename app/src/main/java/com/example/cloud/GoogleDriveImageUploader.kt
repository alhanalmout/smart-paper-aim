package com.example.cloud

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

private const val TAG = "GoogleDriveUploader"

sealed interface DriveAuthResult {
    data class Authorized(val accessToken: String) : DriveAuthResult
    data class NeedsConsent(val pendingIntent: PendingIntent) : DriveAuthResult
    data class Failed(val message: String) : DriveAuthResult
}

sealed interface DriveUploadResult {
    data class Success(val fileId: String, val fileName: String, val folderId: String) : DriveUploadResult
    data class NeedsReauth(val message: String) : DriveUploadResult
    data class Failed(val message: String) : DriveUploadResult
}

sealed interface DriveUploadStatus {
    data object Idle : DriveUploadStatus
    data class Uploading(val fileName: String) : DriveUploadStatus
    data class Success(val fileName: String, val fileId: String, val uploadedAtMs: Long) : DriveUploadStatus
    data class NeedsReauth(val message: String) : DriveUploadStatus
    data class Error(val message: String) : DriveUploadStatus
}

interface DriveImageUploaderGateway {
    suspend fun authorize(context: Context): DriveAuthResult
    suspend fun uploadCapturedImageOnly(
        accessToken: String,
        imageFile: File,
        cachedFolderId: String,
        onFolderResolved: suspend (String) -> Unit = {},
    ): DriveUploadResult
}

/**
 * Uploads **only** captured JPEG image files to the user's Google Drive using the
 * least-privilege `drive.file` scope via Google Identity Services [AuthorizationClient].
 * Never uploads solutions, JSON, text, or metadata documents.
 */
object GoogleDriveImageUploader : DriveImageUploaderGateway {

    const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
    const val DRIVE_FOLDER_NAME = "Smart Paper AI Captures"
    private const val FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"
    private const val JPEG_MIME_TYPE = "image/jpeg"
    private const val DRIVE_FILES_API = "https://www.googleapis.com/drive/v3/files"
    private const val DRIVE_UPLOAD_API = "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id,name"
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000

    override suspend fun authorize(context: Context): DriveAuthResult {
        return try {
            val request = AuthorizationRequest.builder()
                .setRequestedScopes(listOf(Scope(DRIVE_FILE_SCOPE)))
                .build()
            val result = Identity.getAuthorizationClient(context).authorize(request).await()
            val pendingIntent = result.pendingIntent
            val token = result.accessToken
            when {
                result.hasResolution() && pendingIntent != null ->
                    DriveAuthResult.NeedsConsent(pendingIntent)
                !token.isNullOrBlank() ->
                    DriveAuthResult.Authorized(token)
                else ->
                    DriveAuthResult.Failed("Google Drive authorization returned no access token.")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Drive authorization failed: ${e.javaClass.simpleName}: ${e.message}")
            DriveAuthResult.Failed(e.localizedMessage ?: "Google Drive authorization failed.")
        }
    }

    fun parseAuthorizationResult(context: Context, data: Intent?): DriveAuthResult {
        if (data == null) {
            return DriveAuthResult.Failed("Google Drive authorization was cancelled.")
        }
        return try {
            val result = Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data)
            val token = result.accessToken
            if (!token.isNullOrBlank()) {
                DriveAuthResult.Authorized(token)
            } else {
                DriveAuthResult.Failed("No access token granted for Google Drive.")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse Drive authorization result: ${e.javaClass.simpleName}")
            DriveAuthResult.Failed(e.localizedMessage ?: "Google Drive authorization failed.")
        }
    }

    override suspend fun uploadCapturedImageOnly(
        accessToken: String,
        imageFile: File,
        cachedFolderId: String,
        onFolderResolved: suspend (String) -> Unit,
    ): DriveUploadResult {
        if (!imageFile.exists() || imageFile.length() <= 0L) {
            return DriveUploadResult.Failed("Captured image file is missing or empty.")
        }

        val jpegBytes = try {
            imageFile.readBytes()
        } catch (e: Exception) {
            return DriveUploadResult.Failed("Could not read captured image file.")
        }

        val fileName = sanitizeImageFileName(imageFile.name)

        return try {
            var folderId = cachedFolderId.trim()
            if (folderId.isNotEmpty() && !verifyFolderExists(accessToken, folderId)) {
                folderId = ""
            }
            if (folderId.isEmpty()) {
                folderId = findOrCreateCapturesFolder(accessToken)
                if (folderId.isNotEmpty()) {
                    onFolderResolved(folderId)
                }
            }

            val result = executeMultipartImageUpload(
                accessToken = accessToken,
                fileName = fileName,
                folderId = folderId,
                jpegBytes = jpegBytes,
            )
            when (result) {
                is HttpUploadResponse.Success -> DriveUploadResult.Success(
                    fileId = result.fileId,
                    fileName = result.fileName.ifBlank { fileName },
                    folderId = folderId,
                )
                is HttpUploadResponse.Unauthorized -> DriveUploadResult.NeedsReauth(
                    "Google Drive access expired. Reconnect in Session settings."
                )
                is HttpUploadResponse.Failure -> DriveUploadResult.Failed(result.message)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Drive image upload failed: ${e.javaClass.simpleName}: ${e.message}")
            DriveUploadResult.Failed(e.localizedMessage ?: "Failed to upload image to Google Drive.")
        }
    }

    internal fun sanitizeImageFileName(rawName: String): String {
        val base = rawName.trim().ifBlank { "smart_paper_${System.currentTimeMillis()}.jpg" }
        return if (base.endsWith(".jpg", ignoreCase = true) || base.endsWith(".jpeg", ignoreCase = true)) {
            base
        } else {
            "${base.substringBeforeLast('.')}.jpg"
        }
    }

    /**
     * Builds the Drive v3 multipart/related payload containing ONLY file metadata
     * (`name`, `mimeType: image/jpeg`, optional `parents`) and raw JPEG image bytes.
     * Never includes solution text, JSON payloads, or academic content.
     */
    internal fun buildMultipartJpegBody(
        boundary: String,
        fileName: String,
        folderId: String,
        jpegBytes: ByteArray,
    ): ByteArray {
        val metadataJson = JSONObject().apply {
            put("name", fileName)
            put("mimeType", JPEG_MIME_TYPE)
            if (folderId.isNotBlank()) {
                put("parents", JSONArray().put(folderId))
            }
        }.toString()

        val out = ByteArrayOutputStream(jpegBytes.size + metadataJson.length + 256)
        val headerPart = buildString {
            append("--").append(boundary).append("\r\n")
            append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
            append(metadataJson).append("\r\n")
            append("--").append(boundary).append("\r\n")
            append("Content-Type: ").append(JPEG_MIME_TYPE).append("\r\n\r\n")
        }
        val footerPart = "\r\n--$boundary--\r\n"
        out.write(headerPart.toByteArray(Charsets.UTF_8))
        out.write(jpegBytes)
        out.write(footerPart.toByteArray(Charsets.UTF_8))
        return out.toByteArray()
    }

    private sealed interface HttpUploadResponse {
        data class Success(val fileId: String, val fileName: String) : HttpUploadResponse
        data object Unauthorized : HttpUploadResponse
        data class Failure(val message: String) : HttpUploadResponse
    }

    private fun verifyFolderExists(accessToken: String, folderId: String): Boolean {
        val url = URL("$DRIVE_FILES_API/$folderId?fields=id,trashed,mimeType")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Authorization", "Bearer $accessToken")
        }
        return try {
            if (conn.responseCode in 200..299) {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(body)
                !json.optBoolean("trashed", false) && json.optString("mimeType") == FOLDER_MIME_TYPE
            } else {
                false
            }
        } catch (_: Exception) {
            false
        } finally {
            conn.disconnect()
        }
    }

    private fun findOrCreateCapturesFolder(accessToken: String): String {
        val query = "name='$DRIVE_FOLDER_NAME' and mimeType='$FOLDER_MIME_TYPE' and trashed=false"
        val encoded = URLEncoder.encode(query, Charsets.UTF_8.name())
        val searchUrl = URL("$DRIVE_FILES_API?q=$encoded&fields=files(id,name)&pageSize=1")
        val searchConn = (searchUrl.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Authorization", "Bearer $accessToken")
        }
        try {
            if (searchConn.responseCode in 200..299) {
                val body = searchConn.inputStream.bufferedReader().use { it.readText() }
                val files = JSONObject(body).optJSONArray("files")
                if (files != null && files.length() > 0) {
                    val existingId = files.optJSONObject(0)?.optString("id").orEmpty()
                    if (existingId.isNotBlank()) return existingId
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Drive folder lookup failed: ${e.javaClass.simpleName}")
        } finally {
            searchConn.disconnect()
        }

        val createUrl = URL("$DRIVE_FILES_API?fields=id")
        val createConn = (createUrl.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        }
        return try {
            val payload = JSONObject().apply {
                put("name", DRIVE_FOLDER_NAME)
                put("mimeType", FOLDER_MIME_TYPE)
            }.toString().toByteArray(Charsets.UTF_8)
            createConn.outputStream.use { it.write(payload) }
            if (createConn.responseCode in 200..299) {
                val body = createConn.inputStream.bufferedReader().use { it.readText() }
                JSONObject(body).optString("id").orEmpty()
            } else {
                ""
            }
        } catch (e: Exception) {
            Log.w(TAG, "Drive folder creation failed: ${e.javaClass.simpleName}")
            ""
        } finally {
            createConn.disconnect()
        }
    }

    private fun executeMultipartImageUpload(
        accessToken: String,
        fileName: String,
        folderId: String,
        jpegBytes: ByteArray,
    ): HttpUploadResponse {
        val boundary = "smart_paper_${UUID.randomUUID()}"
        val bodyBytes = buildMultipartJpegBody(boundary, fileName, folderId, jpegBytes)
        val conn = (URL(DRIVE_UPLOAD_API).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setFixedLengthStreamingMode(bodyBytes.size)
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
        }
        return try {
            conn.outputStream.use { it.write(bodyBytes) }
            val code = conn.responseCode
            when {
                code in 200..299 -> {
                    val responseText = conn.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(responseText)
                    HttpUploadResponse.Success(
                        fileId = json.optString("id"),
                        fileName = json.optString("name"),
                    )
                }
                code == HttpURLConnection.HTTP_UNAUTHORIZED || code == HttpURLConnection.HTTP_FORBIDDEN -> {
                    HttpUploadResponse.Unauthorized
                }
                else -> {
                    val errText = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty().take(180)
                    HttpUploadResponse.Failure("Google Drive upload failed (HTTP $code)${if (errText.isNotBlank()) ": $errText" else "."}")
                }
            }
        } finally {
            conn.disconnect()
        }
    }
}
