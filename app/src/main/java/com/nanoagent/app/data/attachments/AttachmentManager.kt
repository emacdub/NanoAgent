package com.nanoagent.app.data.attachments

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import com.nanoagent.app.data.db.AttachmentRef
import com.nanoagent.app.data.db.AttachmentType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

class AttachmentManager(private val context: Context) {

    private val attachmentsDir: File
        get() = File(context.filesDir, "attachments").apply { mkdirs() }

    private val cameraCacheDir: File
        get() = File(context.cacheDir, "camera").apply { mkdirs() }

    fun createCameraOutputUri(): Pair<Uri, File> {
        val file = File(cameraCacheDir, "photo_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        return uri to file
    }

    suspend fun importUri(uri: Uri): AttachmentRef = withContext(Dispatchers.IO) {
        val id = UUID.randomUUID().toString().take(12)
        val mimeType = context.contentResolver.getType(uri) ?: guessMimeFromUri(uri)
        val displayName = resolveDisplayName(uri) ?: "attachment_$id"
        val safeExtension = displayName.substringAfterLast('.', "").take(10)
        val targetName = if (safeExtension.isNotBlank()) "${id}.$safeExtension" else id
        val localFile = File(attachmentsDir, targetName)

        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(localFile).use { output ->
                input.copyTo(output)
            }
        } ?: error("Unable to open selected file")

        val type = classifyAttachment(mimeType, displayName)
        var extractedText: String? = null
        var renderedPages: List<String> = emptyList()

        when (type) {
            AttachmentType.TEXT_FILE -> {
                extractedText = runCatching {
                    localFile.readText(Charsets.UTF_8).take(MAX_EXTRACTED_CHARS)
                }.getOrNull()
            }
            AttachmentType.PDF -> {
                renderedPages = renderPdfPages(localFile, id, maxPages = 3)
            }
            AttachmentType.IMAGE, AttachmentType.OTHER_FILE -> Unit
        }

        AttachmentRef(
            id = id,
            displayName = displayName,
            mimeType = mimeType,
            localPath = localFile.absolutePath,
            type = type,
            sizeBytes = localFile.length(),
            extractedText = extractedText,
            renderedPagePaths = renderedPages
        )
    }

    suspend fun loadBitmapsForAttachment(
        attachment: AttachmentRef,
        maxDimension: Int = 1024
    ): List<Bitmap> = withContext(Dispatchers.IO) {
        when (attachment.type) {
            AttachmentType.IMAGE -> {
                decodeScaledBitmap(attachment.localPath, maxDimension)?.let { listOf(it) } ?: emptyList()
            }
            AttachmentType.PDF -> {
                attachment.renderedPagePaths.mapNotNull { path ->
                    decodeScaledBitmap(path, maxDimension)
                }
            }
            else -> emptyList()
        }
    }

    private fun renderPdfPages(pdfFile: File, idPrefix: String, maxPages: Int): List<String> {
        val outputPaths = mutableListOf<String>()
        runCatching {
            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val count = minOf(renderer.pageCount, maxPages)
                    for (i in 0 until count) {
                        renderer.openPage(i).use { page ->
                            val scale = minOf(1024f / page.width.coerceAtLeast(1), 1.5f)
                            val width = (page.width * scale).toInt().coerceAtLeast(1)
                            val height = (page.height * scale).toInt().coerceAtLeast(1)
                            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                            Canvas(bitmap).drawColor(Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

                            val outFile = File(attachmentsDir, "${idPrefix}_page_${i + 1}.jpg")
                            FileOutputStream(outFile).use { fos ->
                                bitmap.compress(Bitmap.CompressFormat.JPEG, 85, fos)
                            }
                            bitmap.recycle()
                            outputPaths += outFile.absolutePath
                        }
                    }
                }
            }
        }
        return outputPaths
    }

    private fun decodeScaledBitmap(path: String, maxDimension: Int): Bitmap? {
        val file = File(path)
        if (!file.exists()) return null

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while ((bounds.outWidth / sampleSize) > maxDimension * 2 ||
            (bounds.outHeight / sampleSize) > maxDimension * 2
        ) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(path, decodeOpts) ?: return null
        val largest = maxOf(decoded.width, decoded.height)
        if (largest <= maxDimension) return decoded

        val scale = maxDimension.toFloat() / largest.toFloat()
        val scaled = Bitmap.createScaledBitmap(
            decoded,
            (decoded.width * scale).toInt().coerceAtLeast(1),
            (decoded.height * scale).toInt().coerceAtLeast(1),
            true
        )
        if (scaled != decoded) decoded.recycle()
        return scaled
    }

    private fun resolveDisplayName(uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        return context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }

    private fun guessMimeFromUri(uri: Uri): String {
        val name = uri.lastPathSegment?.lowercase().orEmpty()
        return when {
            name.endsWith(".jpg") || name.endsWith(".jpeg") -> "image/jpeg"
            name.endsWith(".png") -> "image/png"
            name.endsWith(".webp") -> "image/webp"
            name.endsWith(".pdf") -> "application/pdf"
            name.endsWith(".txt") || name.endsWith(".md") -> "text/plain"
            name.endsWith(".json") -> "application/json"
            name.endsWith(".csv") -> "text/csv"
            else -> "application/octet-stream"
        }
    }

    private fun classifyAttachment(mimeType: String, fileName: String): AttachmentType {
        val lowerName = fileName.lowercase()
        val ext = lowerName.substringAfterLast('.', "")
        return when {
            mimeType.startsWith("image/") || ext in IMAGE_EXTENSIONS -> AttachmentType.IMAGE
            mimeType == "application/pdf" || ext == "pdf" -> AttachmentType.PDF
            mimeType.startsWith("text/") ||
                mimeType == "application/json" ||
                mimeType == "application/xml" ||
                ext in TEXT_EXTENSIONS -> AttachmentType.TEXT_FILE
            else -> AttachmentType.OTHER_FILE
        }
    }

    companion object {
        private const val MAX_EXTRACTED_CHARS = 8000
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif", "heic")
        private val TEXT_EXTENSIONS = setOf(
            "txt", "md", "markdown", "json", "csv", "tsv", "xml", "yaml", "yml",
            "kt", "java", "py", "js", "ts", "html", "css", "sql", "log", "sh", "toml", "ini"
        )
    }
}
