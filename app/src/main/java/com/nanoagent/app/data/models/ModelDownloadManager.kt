package com.nanoagent.app.data.models

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

enum class ModelInstallStatus {
    NOT_INSTALLED,
    DOWNLOADING,
    EXTRACTING,
    INSTALLED,
    FAILED
}

data class ModelDownloadState(
    val modelId: String,
    val status: ModelInstallStatus = ModelInstallStatus.NOT_INSTALLED,
    val progress: Float = 0f, // 0f..1f
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val message: String = ""
)

/**
 * Manages local storage, HTTP streaming download with progress, .tar.bz2 extraction,
 * custom .litertlm file import, and deletion of on-device VAD, ASR, TTS, and LiteRT-LM models.
 */
class ModelDownloadManager(private val context: Context) {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val modelsRoot: File
        get() = File(context.filesDir, "models").apply { mkdirs() }

    private val _states = MutableStateFlow<Map<String, ModelDownloadState>>(emptyMap())
    val states: StateFlow<Map<String, ModelDownloadState>> = _states.asStateFlow()

    init {
        refreshInstalledStates()
    }

    fun refreshInstalledStates() {
        val current = _states.value.toMutableMap()
        for (spec in OnDeviceModelCatalog.ALL_MODELS) {
            val existing = current[spec.id]
            if (existing?.status == ModelInstallStatus.DOWNLOADING ||
                existing?.status == ModelInstallStatus.EXTRACTING
            ) {
                continue
            }
            val installed = isInstalled(spec)
            current[spec.id] = ModelDownloadState(
                modelId = spec.id,
                status = if (installed) ModelInstallStatus.INSTALLED else ModelInstallStatus.NOT_INSTALLED,
                progress = if (installed) 1f else 0f,
                message = if (installed) "Installed on device" else "~${spec.approxSizeMb} MB"
            )
        }
        _states.value = current
    }

    fun getModelDirectory(spec: DownloadableModelSpec): File = File(modelsRoot, spec.dirName)

    fun getSingleFilePath(spec: DownloadableModelSpec): File {
        val dir = getModelDirectory(spec)
        val fileName = spec.primaryFileName ?: "${spec.id}.bin"
        return File(dir, fileName)
    }

    /**
     * Resolves the extracted inner model directory (tarballs typically contain one top-level folder).
     */
    fun getExtractedModelRoot(spec: DownloadableModelSpec): File {
        val base = getModelDirectory(spec)
        if (!base.exists()) return base
        val children = base.listFiles()?.filter { it.name != ".installed" }.orEmpty()
        return if (children.size == 1 && children.first().isDirectory) {
            children.first()
        } else {
            base
        }
    }

    fun isInstalled(spec: DownloadableModelSpec): Boolean {
        return when (spec.archiveFormat) {
            ArchiveFormat.SINGLE_FILE -> {
                val f = getSingleFilePath(spec)
                f.exists() && f.length() > 100_000L
            }
            ArchiveFormat.TAR_BZ2 -> {
                val marker = File(getModelDirectory(spec), ".installed")
                marker.exists() && getExtractedModelRoot(spec).listFiles()?.isNotEmpty() == true
            }
        }
    }

    fun isInstalled(modelId: String): Boolean {
        val spec = OnDeviceModelCatalog.findById(modelId) ?: return false
        return isInstalled(spec)
    }

    suspend fun downloadModel(spec: DownloadableModelSpec): Result<File> = withContext(Dispatchers.IO) {
        if (isInstalled(spec)) {
            refreshInstalledStates()
            return@withContext Result.success(
                if (spec.archiveFormat == ArchiveFormat.SINGLE_FILE) getSingleFilePath(spec)
                else getExtractedModelRoot(spec)
            )
        }

        updateState(
            spec.id,
            ModelDownloadState(
                modelId = spec.id,
                status = ModelInstallStatus.DOWNLOADING,
                progress = 0f,
                message = "Connecting..."
            )
        )

        val targetDir = getModelDirectory(spec).apply { mkdirs() }
        val tempFile = File(context.cacheDir, "${spec.id}.download")

        try {
            val request = Request.Builder()
                .url(spec.downloadUrl)
                .header("User-Agent", "NanoAgent/1.1 (Android On-Device AI)")
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    error("HTTP ${response.code} downloading ${spec.displayName}")
                }
                val body = response.body ?: error("Empty response body")
                val totalBytes = body.contentLength().coerceAtLeast(spec.approxSizeMb * 1024L * 1024L)

                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buf = ByteArray(64 * 1024)
                        var copied = 0L
                        var lastEmit = 0L
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                            copied += read
                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 200L) {
                                lastEmit = now
                                val progress = (copied.toFloat() / totalBytes.toFloat()).coerceIn(0f, 0.99f)
                                updateState(
                                    spec.id,
                                    ModelDownloadState(
                                        modelId = spec.id,
                                        status = ModelInstallStatus.DOWNLOADING,
                                        progress = progress,
                                        downloadedBytes = copied,
                                        totalBytes = totalBytes,
                                        message = "Downloading ${formatMb(copied)} / ${formatMb(totalBytes)}"
                                    )
                                )
                            }
                        }
                    }
                }
            }

            val finalTarget: File = when (spec.archiveFormat) {
                ArchiveFormat.SINGLE_FILE -> {
                    val out = getSingleFilePath(spec)
                    if (out.exists()) out.delete()
                    if (!tempFile.renameTo(out)) {
                        tempFile.copyTo(out, overwrite = true)
                        tempFile.delete()
                    }
                    out
                }
                ArchiveFormat.TAR_BZ2 -> {
                    updateState(
                        spec.id,
                        ModelDownloadState(
                            modelId = spec.id,
                            status = ModelInstallStatus.EXTRACTING,
                            progress = 0.99f,
                            message = "Extracting ${spec.displayName}..."
                        )
                    )
                    targetDir.deleteRecursively()
                    targetDir.mkdirs()
                    extractTarBz2(tempFile, targetDir)
                    tempFile.delete()
                    File(targetDir, ".installed").writeText("ok")
                    getExtractedModelRoot(spec)
                }
            }

            updateState(
                spec.id,
                ModelDownloadState(
                    modelId = spec.id,
                    status = ModelInstallStatus.INSTALLED,
                    progress = 1f,
                    message = "Installed on device"
                )
            )
            Result.success(finalTarget)
        } catch (e: Exception) {
            tempFile.delete()
            updateState(
                spec.id,
                ModelDownloadState(
                    modelId = spec.id,
                    status = ModelInstallStatus.FAILED,
                    progress = 0f,
                    message = e.localizedMessage ?: "Download failed"
                )
            )
            Result.failure(e)
        }
    }

    suspend fun deleteModel(spec: DownloadableModelSpec) = withContext(Dispatchers.IO) {
        when (spec.archiveFormat) {
            ArchiveFormat.SINGLE_FILE -> getSingleFilePath(spec).delete()
            ArchiveFormat.TAR_BZ2 -> getModelDirectory(spec).deleteRecursively()
        }
        refreshInstalledStates()
    }

    suspend fun importCustomLiteRtModel(uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val llmDir = File(modelsRoot, "llm").apply { mkdirs() }
            val outFile = File(llmDir, "custom_model.litertlm")
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(outFile).use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            } ?: error("Cannot read selected .litertlm file")
            outFile.absolutePath
        }
    }

    private fun extractTarBz2(archiveFile: File, destDir: File) {
        val canonicalDest = destDir.canonicalPath
        FileInputStream(archiveFile).use { fis ->
            BufferedInputStream(fis, 64 * 1024).use { bis ->
                BZip2CompressorInputStream(bis).use { bzis ->
                    TarArchiveInputStream(bzis).use { tar ->
                        while (true) {
                            val entry = tar.nextEntry ?: break
                            val outFile = File(destDir, entry.name)
                            val canonicalOut = outFile.canonicalPath
                            if (!canonicalOut.startsWith(canonicalDest + File.separator) && canonicalOut != canonicalDest) {
                                continue // Protect against zip-slip
                            }
                            if (entry.isDirectory) {
                                outFile.mkdirs()
                            } else {
                                outFile.parentFile?.mkdirs()
                                FileOutputStream(outFile).use { fos ->
                                    tar.copyTo(fos, bufferSize = 32 * 1024)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun updateState(modelId: String, state: ModelDownloadState) {
        _states.update { it + (modelId to state) }
    }

    private fun formatMb(bytes: Long): String = String.format("%.1f MB", bytes / (1024.0 * 1024.0))
}
